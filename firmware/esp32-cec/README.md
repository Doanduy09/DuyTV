# DuyBox Ultra — Firmware Mạch Cầu Nối HDMI-CEC 2 Chiều & Quạt PWM 25kHz (ESP32-C3 / ESP32-S3)

Bù đắp hoàn toàn thiếu sót phần cứng HDMI-CEC trên Samsung Galaxy Z Flip5 (cổng USB-C DP Alt Mode không nối chân 13 CEC) và bổ sung điều tốc quạt tản nhiệt 5V PWM siêu êm giống NVIDIA SHIELD TV.

## 1. Sơ Đồ Đấu Nối An Toàn (Chống Treo Bus HDMI Khi Mất Nguồn)

| Chân ESP32-C3 / S3 | Kết Nối | Linh Kiện Bảo Vệ Bắt Buộc |
| :--- | :--- | :--- |
| **GPIO 4** (`PIN_CEC_TX`) | Gate MOSFET **BSS138** hoặc **2N7002** (KHÔNG dùng GPIO 12–17 trên ESP32-C3 vì là chân Flash nội!) | Điện trở **10kΩ kéo Gate xuống GND** (đảm bảo khi ESP32 mất điện, MOSFET khóa chặt, không kéo sập bus CEC của Tivi!) |
| Drain MOSFET + **GPIO 5** (`PIN_CEC_RX`) | **HDMI Chân 13 (CEC)** | Điện trở **27kΩ pull-up lên 3.3V** (chuẩn HDMI-CEC 1.4b) + Diode Schottky bảo vệ |
| Source MOSFET + **GND** | **HDMI Chân 17 (DDC/CEC GND)** | Nối chung Mass |
| **GPIO 6** (`PIN_FAN_PWM`) | Chân PWM quạt 5V (4 dây) hoặc Gate MOSFET N-ch công suất (AO3400 / IRLZ44N) cho quạt 2 dây | Nếu dùng quạt 2 dây: bắt buộc gắn **Diode 1N5819 dập xung ngược** song song 2 cực quạt |

## 2. API HTTP Mạch ESP32 (`:8080`) — Kết Nối Tự Động Với App `DuyBox Ultra`

- `GET /api/status` — Kiểm tra IP, RSSI, % quạt hiện tại và khung lệnh CEC vừa nhận.
- `GET /api/cec/power_on` — Bật Tivi (`Image View On 0x04`) + tự nhảy cổng HDMI (`Active Source 0x82`).
- `GET /api/cec/standby` — Tắt Tivi về Standby (`0x36`).
- `GET /api/cec/vol_up` / `GET /api/cec/vol_down` — Tăng / giảm âm lượng Tivi qua CEC (`0x44 0x41/0x42`).
- `GET /api/fan?duty=25..100` — Điều chỉnh quạt PWM 25kHz 10-bit (tự kick-start 100% 500ms khi khởi động từ 0%).
- **Chiều ngược (2-Way RX)**: Khi Anh bấm nút điều hướng / số `0–9` / OK / Back trên **Remote Tivi Sharp/Samsung/LG**, ESP32 giải mã khung CEC `0x44` và đẩy thẳng sang `http://<IP_ZFlip5>:8888/api/command` để điều khiển DuyTV tức thì!

## 3. Biên Dịch & Nạp Firmware

```bash
cd firmware/esp32-cec
pio run -e esp32-c3-supermini -t upload
```
