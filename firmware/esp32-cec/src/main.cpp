/*
 * DuyBox Ultra — ESP32-C3/S3 2-Way HDMI-CEC Bridge & 25kHz PWM Fan Controller
 * Hardware-safe design (Red Team & Council verified):
 * - Safe GPIOs (GPIO 4 TX, GPIO 5 RX, GPIO 6 Fan PWM — avoids ESP32-C3 Flash GPIO 12..17).
 * - Low-side BSS138/2N7002 MOSFET on CEC TX (with 10k Gate pulldown -> never drags HDMI Pin 13 LOW on power loss).
 * - Inverted TX logic: GPIO HIGH = pull CEC bus LOW; GPIO LOW = release bus (open-drain).
 * - IRAM_ATTR edge-capture RX decoder -> forwards TV Remote keys (0x44) to DuyBox/DuyTV :8888/api/command.
 * - 25kHz 10-bit LEDC PWM fan driver with 500ms 100% kick-start & 25% minimum non-stall clamp.
 */

#include <Arduino.h>
#include <WiFi.h>
#include <WebServer.h>
#include <HTTPClient.h>
#include <Preferences.h>

#ifndef PIN_CEC_TX
#define PIN_CEC_TX 4
#endif
#ifndef PIN_CEC_RX
#define PIN_CEC_RX 5
#endif
#ifndef PIN_FAN_PWM
#define PIN_FAN_PWM 6
#endif

// Default credentials — override via HTTP /api/config (saved in NVS Preferences)
static String wifiSsid = "YOUR_WIFI_SSID";
static String wifiPass = "YOUR_WIFI_PASSWORD";
static String duyBoxIp = "192.168.1.100"; // IP of Samsung Z Flip5 running DuyTV/DuyBox
static uint16_t cecPhysicalAddr = 0x1000; // HDMI 1 = 0x1000, HDMI 2 = 0x2000, HDMI 3 = 0x3000
static const uint8_t CEC_LOGICAL_ADDR = 0x04; // Playback Device 1

// LEDC PWM (25 kHz @ 10-bit = 0..1023 -> APB 80MHz / 25kHz = 3200 fits cleanly in 10-bit)
static const uint32_t FAN_PWM_FREQ_HZ = 25000;
static const uint8_t FAN_PWM_RES_BITS = 10;
static const int FAN_PWM_MAX = (1 << FAN_PWM_RES_BITS) - 1;
static int currentFanDutyPct = 30;

Preferences prefs;
WebServer server(8080);

// --- HDMI-CEC Low-Level Open-Drain Driver (Inverted BSS138/2N7002 Gate) ---
static inline void cecDriveLow() { digitalWrite(PIN_CEC_TX, HIGH); }
static inline void cecRelease()  { digitalWrite(PIN_CEC_TX, LOW);  }
static inline bool cecReadLine() { return digitalRead(PIN_CEC_RX) == HIGH; }

// Edge capture ring buffer for non-blocking IRAM_ATTR RX decoding
struct CecPulse {
    uint32_t lowUs;
    uint32_t periodUs;
};
static volatile uint32_t rxLastFallUs = 0;
static volatile uint32_t rxLastRiseUs = 0;
static volatile bool rxWasLow = false;
static volatile CecPulse rxRing[128];
static volatile uint8_t rxHead = 0;
static volatile uint8_t rxTail = 0;
static volatile bool cecTxActive = false;

static String lastRxHex = "";
static uint8_t rxFrameBuf[16];
static uint8_t rxFrameLen = 0;
static uint8_t rxCurByte = 0;
static uint8_t rxBitIdx = 0;
static bool rxInFrame = false;

void IRAM_ATTR onCecEdge() {
    if (cecTxActive) return;
    uint32_t now = micros();
    bool high = digitalRead(PIN_CEC_RX) == HIGH;
    if (!high) {
        // Falling edge: closes previous period
        if (rxWasLow && rxLastFallUs > 0 && rxLastRiseUs >= rxLastFallUs) {
            uint8_t next = (rxHead + 1) & 127;
            if (next != rxTail) {
                rxRing[rxHead].lowUs = rxLastRiseUs - rxLastFallUs;
                rxRing[rxHead].periodUs = now - rxLastFallUs;
                rxHead = next;
            }
        }
        rxLastFallUs = now;
        rxWasLow = true;
    } else {
        rxLastRiseUs = now;
    }
}

static bool waitBusFreeMs(uint32_t freeMs) {
    uint32_t start = millis();
    uint32_t idleStart = millis();
    while (millis() - start < 250) {
        if (!cecReadLine()) {
            idleStart = millis();
        } else if (millis() - idleStart >= freeMs) {
            return true;
        }
        delay(1);
    }
    return false;
}

static void sendCecBit(bool one) {
    cecDriveLow();
    delayMicroseconds(one ? 600 : 1500);
    cecRelease();
    delayMicroseconds(one ? 1800 : 900);
}

static bool sendCecByte(uint8_t value, bool eom, bool broadcast) {
    for (int i = 7; i >= 0; --i) {
        sendCecBit(((value >> i) & 1) != 0);
    }
    sendCecBit(eom);

    // ACK bit slot: initiator pulls LOW 600us, releases, samples at 1050us
    cecDriveLow();
    delayMicroseconds(600);
    cecRelease();
    delayMicroseconds(450);
    bool lineHigh = cecReadLine();
    delayMicroseconds(1350);

    // Direct message ACK = follower pulls LOW (!lineHigh); Broadcast ACK = no error (lineHigh)
    return broadcast ? lineHigh : !lineHigh;
}

static bool transmitCecFrame(const uint8_t* data, size_t len) {
    if (len == 0 || len > 16) return false;
    bool broadcast = ((data[0] & 0x0F) == 0x0F);

    for (int attempt = 0; attempt < 3; ++attempt) {
        if (!waitBusFreeMs(17)) continue;
        cecTxActive = true;

        // Start bit: 3700us LOW + 800us HIGH = 4500us
        cecDriveLow();
        delayMicroseconds(3700);
        cecRelease();
        delayMicroseconds(800);

        bool ackOk = true;
        for (size_t i = 0; i < len; ++i) {
            bool eom = (i == len - 1);
            if (!sendCecByte(data[i], eom, broadcast)) {
                ackOk = false;
                break;
            }
        }
        cecRelease();
        cecTxActive = false;
        if (ackOk) return true;
        delay(25);
    }
    return false;
}

// --- High-Level CEC Commands ---
static bool cecSendPowerOnAndActiveSource() {
    uint8_t imgOn[2] = { (uint8_t)((CEC_LOGICAL_ADDR << 4) | 0x00), 0x04 }; // Image View On -> TV(0)
    bool ok1 = transmitCecFrame(imgOn, sizeof(imgOn));
    delay(80);
    uint8_t activeSrc[4] = {
        (uint8_t)((CEC_LOGICAL_ADDR << 4) | 0x0F),
        0x82,
        (uint8_t)((cecPhysicalAddr >> 8) & 0xFF),
        (uint8_t)(cecPhysicalAddr & 0xFF)
    };
    bool ok2 = transmitCecFrame(activeSrc, sizeof(activeSrc));
    return ok1 || ok2;
}

static bool cecSendStandby() {
    uint8_t standby[2] = { (uint8_t)((CEC_LOGICAL_ADDR << 4) | 0x00), 0x36 };
    return transmitCecFrame(standby, sizeof(standby));
}

static bool cecSendVolumeKey(uint8_t keyCode) {
    // Try TV (0x00) and Audio System (0x05)
    uint8_t pressTv[3] = { (uint8_t)((CEC_LOGICAL_ADDR << 4) | 0x00), 0x44, keyCode };
    uint8_t relTv[2]   = { (uint8_t)((CEC_LOGICAL_ADDR << 4) | 0x00), 0x45 };
    bool ok = transmitCecFrame(pressTv, sizeof(pressTv));
    delay(40);
    transmitCecFrame(relTv, sizeof(relTv));
    return ok;
}

// --- Forward TV Remote Pass-Through (Opcode 0x44) -> DuyTV/DuyBox :8888 ---
static String mapCecRemoteKeyToCommand(uint8_t key) {
    switch (key) {
        case 0x00: return "ok";
        case 0x01: return "lên";
        case 0x02: return "xuống";
        case 0x03: return "trái";
        case 0x04: return "phải";
        case 0x0D: return "quay lại";
        case 0x30: return "kênh tiếp";
        case 0x31: return "kênh trước";
        case 0x41: return "tăng âm lượng";
        case 0x42: return "giảm âm lượng";
        case 0x43: return "tắt tiếng";
        default:
            if (key >= 0x20 && key <= 0x29) {
                return String("mở kênh ") + String(key - 0x20);
            }
            return "";
    }
}

static void forwardRemoteCommandToDuyBox(const String& cmd) {
    if (cmd.isEmpty() || duyBoxIp.isEmpty() || WiFi.status() != WL_CONNECTED) return;
    HTTPClient http;
    http.setTimeout(1500);
    http.begin("http://" + duyBoxIp + ":8888/api/command");
    http.addHeader("Content-Type", "application/json");
    http.POST("{\"command\":\"" + cmd + "\"}");
    http.end();
}

static void handleDecodedCecFrame(const uint8_t* frame, uint8_t len) {
    if (len < 2) return;
    String hex;
    for (uint8_t i = 0; i < len; ++i) {
        char buf[4];
        snprintf(buf, sizeof(buf), "%02X ", frame[i]);
        hex += buf;
    }
    lastRxHex = hex;
    uint8_t dest = frame[0] & 0x0F;
    uint8_t opcode = frame[1];
    if ((dest == CEC_LOGICAL_ADDR || dest == 0x0F) && opcode == 0x44 && len >= 3) {
        String cmd = mapCecRemoteKeyToCommand(frame[2]);
        if (!cmd.isEmpty()) forwardRemoteCommandToDuyBox(cmd);
    }
}

static void pumpCecRx() {
    while (rxTail != rxHead) {
        CecPulse p;
        p.lowUs = rxRing[rxTail].lowUs;
        p.periodUs = rxRing[rxTail].periodUs;
        rxTail = (rxTail + 1) & 127;

        // Start bit detection (3.5..3.9ms LOW, 4.3..4.7ms period)
        if (p.lowUs >= 3400 && p.lowUs <= 4100 && p.periodUs >= 4200 && p.periodUs <= 5000) {
            rxInFrame = true;
            rxFrameLen = 0;
            rxCurByte = 0;
            rxBitIdx = 0;
            continue;
        }
        if (!rxInFrame) continue;

        bool bitVal = (p.lowUs < 1050); // ~600us = '1', ~1500us = '0'
        if (rxBitIdx < 8) {
            rxCurByte = (rxCurByte << 1) | (bitVal ? 1 : 0);
            rxBitIdx++;
        } else if (rxBitIdx == 8) {
            // EOM bit
            if (rxFrameLen < sizeof(rxFrameBuf)) rxFrameBuf[rxFrameLen++] = rxCurByte;
            rxBitIdx++;
            if (bitVal) {
                // End of message
                handleDecodedCecFrame(rxFrameBuf, rxFrameLen);
                rxInFrame = false;
            }
        } else {
            // ACK bit finished -> reset for next byte
            rxCurByte = 0;
            rxBitIdx = 0;
        }
    }
}

// --- 25kHz 10-Bit Fan PWM with Anti-Stall Kick-Start ---
static void setFanDutyPct(int pct) {
    int clamped = constrain(pct, 0, 100);
    if (clamped > 0 && clamped < 25) clamped = 25; // Prevent 5V motor stall/overheating

    if (currentFanDutyPct == 0 && clamped > 0 && clamped < 100) {
        // 500ms 100% kick-start from dead stop
        ledcWrite(PIN_FAN_PWM, FAN_PWM_MAX);
        delay(500);
    }
    currentFanDutyPct = clamped;
    int dutyRaw = (clamped * FAN_PWM_MAX) / 100;
    ledcWrite(PIN_FAN_PWM, dutyRaw);
}

// --- HTTP API Handlers ---
static void setupHttpRoutes() {
    server.on("/api/status", HTTP_GET, []() {
        String json = "{\"device\":\"DuyBox-ESP32-CEC\",\"ip\":\"" + WiFi.localIP().toString() +
                      "\",\"rssi\":" + String(WiFi.RSSI()) +
                      ",\"fan_duty\":" + String(currentFanDutyPct) +
                      ",\"duybox_ip\":\"" + duyBoxIp +
                      "\",\"last_cec_rx\":\"" + lastRxHex + "\"}";
        server.send(200, "application/json", json);
    });

    server.on("/api/cec/power_on", HTTP_GET, []() {
        bool ok = cecSendPowerOnAndActiveSource();
        server.send(ok ? 200 : 502, "application/json", ok ? "{\"ok\":true,\"action\":\"power_on\"}" : "{\"ok\":false}");
    });

    server.on("/api/cec/active_source", HTTP_GET, []() {
        bool ok = cecSendPowerOnAndActiveSource();
        server.send(ok ? 200 : 502, "application/json", ok ? "{\"ok\":true,\"action\":\"active_source\"}" : "{\"ok\":false}");
    });

    server.on("/api/cec/standby", HTTP_GET, []() {
        bool ok = cecSendStandby();
        server.send(ok ? 200 : 502, "application/json", ok ? "{\"ok\":true,\"action\":\"standby\"}" : "{\"ok\":false}");
    });

    server.on("/api/cec/vol_up", HTTP_GET, []() {
        bool ok = cecSendVolumeKey(0x41);
        server.send(ok ? 200 : 502, "application/json", ok ? "{\"ok\":true,\"action\":\"vol_up\"}" : "{\"ok\":false}");
    });

    server.on("/api/cec/vol_down", HTTP_GET, []() {
        bool ok = cecSendVolumeKey(0x42);
        server.send(ok ? 200 : 502, "application/json", ok ? "{\"ok\":true,\"action\":\"vol_down\"}" : "{\"ok\":false}");
    });

    server.on("/api/fan", HTTP_GET, []() {
        int duty = server.hasArg("duty") ? server.arg("duty").toInt() : currentFanDutyPct;
        setFanDutyPct(duty);
        server.send(200, "application/json", "{\"ok\":true,\"fan_duty\":" + String(currentFanDutyPct) + "}");
    });

    server.on("/api/config", HTTP_GET, []() {
        if (server.hasArg("duybox_ip")) {
            duyBoxIp = server.arg("duybox_ip");
            prefs.putString("duybox_ip", duyBoxIp);
        }
        if (server.hasArg("ssid") && server.hasArg("pass")) {
            wifiSsid = server.arg("ssid");
            wifiPass = server.arg("pass");
            prefs.putString("ssid", wifiSsid);
            prefs.putString("pass", wifiPass);
        }
        server.send(200, "application/json", "{\"ok\":true,\"duybox_ip\":\"" + duyBoxIp + "\"}");
    });

    server.begin();
}

void setup() {
    Serial.begin(115200);
    pinMode(PIN_CEC_TX, OUTPUT);
    cecRelease();
    pinMode(PIN_CEC_RX, INPUT);
    attachInterrupt(digitalPinToInterrupt(PIN_CEC_RX), onCecEdge, CHANGE);

    // Arduino-ESP32 v3 LEDC API (25kHz, 10-bit)
    ledcAttach(PIN_FAN_PWM, FAN_PWM_FREQ_HZ, FAN_PWM_RES_BITS);
    setFanDutyPct(30);

    prefs.begin("duybox_cec", false);
    wifiSsid = prefs.getString("ssid", wifiSsid);
    wifiPass = prefs.getString("pass", wifiPass);
    duyBoxIp = prefs.getString("duybox_ip", duyBoxIp);

    WiFi.mode(WIFI_STA);
    WiFi.setAutoReconnect(true);
    WiFi.begin(wifiSsid.c_str(), wifiPass.c_str());
    setupHttpRoutes();
}

void loop() {
    server.handleClient();
    pumpCecRx();
}
