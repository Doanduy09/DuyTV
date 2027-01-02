# Huong Dan Nap ESP32-C3 Voice Puck (Bao Mat)

Khong luu san `bin/firmware.bin` trong Git (tranh lo mat khau Wi-Fi trong `.rodata`).

1. Sao chep `secrets.h.example` thanh `secrets.h` (da duoc `.gitignore`).
2. Dien `WIFI_SSID_1`, `WIFI_SSID_2` va `WIFI_PASSWORD` cua nha ban vao `secrets.h`.
3. Bien dich va nap truc tiep bang PlatformIO: `pio run -t upload --upload-port COM3`.
