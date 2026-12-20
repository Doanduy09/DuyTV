# 🎬 DuyTV Full Edition (`v2.16.46`), DuyLauncher (`v2.2.1`) & DuyBox Ultra (`v6.3.5`)

[![Auto-Pilot 24/7](https://github.com/Doanduy09/DuyTV/actions/workflows/auto-pilot.yml/badge.svg)](https://github.com/Doanduy09/DuyTV/actions/workflows/auto-pilot.yml)
[![Kiểm Tra Nguồn Phim](https://github.com/Doanduy09/DuyTV/actions/workflows/health-check.yml/badge.svg)](https://github.com/Doanduy09/DuyTV/actions/workflows/health-check.yml)
[![Tự Động Build APK](https://github.com/Doanduy09/DuyTV/actions/workflows/build-apk.yml/badge.svg)](https://github.com/Doanduy09/DuyTV/actions/workflows/build-apk.yml)
[![Phiên bản mới nhất](https://img.shields.io/github/v/release/Doanduy09/DuyTV?label=Phi%C3%AAn%20b%E1%BA%A3n%20m%E1%BB%9Bi%20nh%E1%BA%A5t&color=red)](https://github.com/Doanduy09/DuyTV/releases/latest)

Hệ sinh thái giải trí Android **siêu nhẹ (~3.5 MB APK · ~45 MB RAM thực đo trên Xiaomi Mi Box 3 2GB RAM)**, không quảng cáo, tự nhận dạng phần cứng và tự tối ưu giao diện cho **Android TV / Google TV (Sharp, Casper, Sony, Xiaomi, Nvidia Shield, TV Box 1.5–4GB RAM)**, **Máy tính bảng** và **Điện thoại / Z Fold**.

---

## 📥 Tải Về Cài Đặt (Universal APK — 1 Bản Cho Mọi Thiết Bị Android)

- 👉 [Tải DuyTV Full mới nhất (`DuyTV-Full-Latest.apk`)](https://github.com/Doanduy09/DuyTV/releases/latest/download/DuyTV-Full-Latest.apk)
- 👉 [Tải DuyLauncher mới nhất (`DuyLauncher-Latest.apk`)](https://github.com/Doanduy09/DuyTV/releases/latest/download/DuyLauncher-Latest.apk)
- 👉 [Tải DuyBox Ultra mới nhất (`DuyBox-Ultra-Latest.apk`)](https://github.com/Doanduy09/DuyTV/releases/latest/download/DuyBox-Ultra-Latest.apk)
- 🌐 [Mở trực tiếp DuyTV Web / PWA trên trình duyệt (`doanduy09.github.io/DuyTV`)](https://doanduy09.github.io/DuyTV/)
- 👉 [Xem ghi chú phát hành & mã kiểm chứng SHA-256 (`/releases/latest`)](https://github.com/Doanduy09/DuyTV/releases/latest)

---

## ⚡ Điểm Nổi Bật Công Nghệ (`v2.16.46` + `DuyLauncher v2.2.1` + `DuyBox Ultra v6.3.5`)

1. **📡 Tự Hành 24/7 Trên GitHub (`Auto-Pilot` & `Health-Check`):**
   - Quét 47 kênh truyền hình Việt Nam chuẩn hóa (VTV1–9, THVL1–4, HTV1–9, 15 kênh SCTV HD, ANTV, QPVN & đài tỉnh thành), soi sâu 2 tầng tận 1KB phân đoạn `.ts`/`.m4s`, tự tìm link dự phòng từ 9 kho M3U cộng đồng và tự xóa link chết cứng.
   - **Lịch phát sóng EPG Việt Nam thời gian thực** (`config/epg_vn.json`, ~25KB gzip) tự đồng bộ từ XMLTV thật, hiện tên chương trình đang chiếu & thanh tiến trình trực tiếp trên từng thẻ kênh và OSD.
   - Tự kiểm định & tự vá domain 5 kho phim (`KKPhim`, `VSMov`, `NguonC`, `CoBePhim`, `YTS 4K`) + 6 nguồn bóng đá trực tiếp, tự dọn sạch Releases/Tags/Actions cũ giữ gọn 3 bản mới nhất.
2. **⚡ Trình Phát Media3 `1.5.1` Siêu Mượt & Chịu Lỗi Tức Thì:**
   - **Fast-Fail Manifest (`<0.5s`)**: tự nhảy link dự phòng tức thì khi Manifest trả `403/404/410` nhưng vẫn giữ retry cho từng phân đoạn `.ts` đơn lẻ chống rớt luồng Live.
   - **Tự phục hồi mạng Wi-Fi / Mesh** (`ConnectivityManager.NetworkCallback`), chặn quảng cáo chèn giữa luồng HLS, **Chế độ Đêm DRC phần cứng (`DynamicsProcessing`)**, chọn Track Âm thanh / Phụ đề, Ngăn kéo chọn tập ngay trong trình phát, nút `⚡ Về Trực Tiếp` và **công tắc AFR khớp tần số quét**.
   - **Jetpack Baseline Profiles (`profileinstaller`)** biên dịch sẵn AOT giúp giảm thời gian khởi động lạnh ~25–30% trên TV RAM yếu + lá chắn `onTrimMemory` chống OOM khi chạy 24/7.
3. **🎙️ Trợ Lý Giọng Nói Tiếng Việt & Hệ Sinh Thái Điều Khiển Nội Bộ LAN:**
   - Thay thế nút Google Voice bằng `VoiceInteractionService` riêng của DuyTV, nhận diện ngôn ngữ tự nhiên tiếng Việt (*"mở VTV1"*, *"tăng âm lượng 60%"*, *"hẹn giờ tắt 30 phút"*...).
   - **Chế độ Companion trên Điện thoại / Tablet**: điều khiển đa TV trong mạng Wi-Fi/Mesh qua TCP `8990` / HTTP `8888`, kéo video về điện thoại, nghe riêng qua tai nghe và **đồng bộ 2 chiều Lịch sử xem & Kênh yêu thích nội bộ LAN (không cần tài khoản Cloud)**.
4. **🖼️ DuyLauncher v2.2.1, DuyBox Ultra v6.3.5 & Phòng Lab Google Cloud Android 14:**
   - Giao diện kính lỏng (*Liquid Glass*), 40 hình nền 4K tự đổi theo 4 mùa Lịch Âm/Dương Việt Nam + Bing Daily + chế độ đêm dịu mắt, kèm bộ kiểm thử tự động trên 4 máy ảo Android 14 chính chủ Google (Google TV · Phone · Tablet · Foldable).

---

## 🛠️ Cấu Trúc Kho Mã Nguồn

| Thư Mục / Tệp | Vai Trò |
| :--- | :--- |
| `app/` | Ứng dụng chính **DuyTV** (Jetpack Compose + Media3 `1.5.1` + Voice AI + LAN Server) |
| `launcher/` | Màn hình chính **DuyLauncher** (Liquid Glass + 4K Seasonal Wallpapers) |
| `duybox/` | Ứng dụng **DuyBox Ultra** (Smart Box & Router Relay Engine) |
| `config/` | Cấu hình động tự đồng bộ: `sources.json`, `tv_channels_clean.m3u`, `epg_vn.json`, `version.json`, `launcher_version.json`, `duybox_version.json`, `wallpapers.json`, 48 logo kênh offline |
| `scripts/` | Bộ tự hành Node.js 24: `auto_pilot_sources.js`, `epg_sync.js`, `health_check.js`, `clean_old_releases.js`, `test_auto_pilot_logic.js` |
| `.github/workflows/` | CI/CD chuẩn Node 24: `auto-pilot.yml`, `health-check.yml`, `build-apk.yml`, `verify-android.yml`, `real-device-cloud-lab.yml` |
