param(
    [string]$DeviceSerial = "",
    [string]$AdbPath = "adb",
    [switch]$DisableSamsungBloat,
    [switch]$RebootAfter
)

$ErrorActionPreference = "Stop"

function Resolve-Adb {
    if (Test-Path "C:\Android\adb.exe") { return "C:\Android\adb.exe" }
    return $AdbPath
}

$adb = Resolve-Adb
$devices = (& $adb devices -l | Select-String "\s+device\s+")
if (-not $devices) {
    Write-Host "❌ Không tìm thấy điện thoại Samsung nào qua ADB. Hãy cắm cáp USB và bật Gỡ lỗi USB!" -ForegroundColor Red
    exit 1
}

if (-not $DeviceSerial) {
    $samsungLine = $devices | Where-Object { $_ -match "SM_|Galaxy|samsung|b5q|q5q|F731" } | Select-Object -First 1
    if (-not $samsungLine) { $samsungLine = $devices | Select-Object -First 1 }
    $DeviceSerial = ($samsungLine.ToString().Trim() -split "\s+")[0]
}

Write-Host "============================================================" -ForegroundColor Cyan
Write-Host "  🚀 DUYBOX ULTRA — BIẾN SAMSUNG THÀNH SIÊU TV BOX (ADB)" -ForegroundColor Cyan
Write-Host "  Thiết bị mục tiêu: $DeviceSerial" -ForegroundColor Yellow
Write-Host "============================================================" -ForegroundColor Cyan

$model = (& $adb -s $DeviceSerial shell getprop ro.product.model).Trim()
$soc = (& $adb -s $DeviceSerial shell getprop ro.soc.model).Trim()
$sdk = (& $adb -s $DeviceSerial shell getprop ro.build.version.sdk).Trim()
Write-Host "Model: $model | SoC: $soc | Android API: $sdk" -ForegroundColor Green

Write-Host "`n[1/6] Bật xuất màn hình HDMI độc lập Full 16:9 (không viền đen 22:9, tắt cửa sổ freeform nhỏ)..."
& $adb -s $DeviceSerial shell settings put global force_desktop_mode_on_external_displays 1
& $adb -s $DeviceSerial shell settings put global enable_freeform_support 0
& $adb -s $DeviceSerial shell settings put global enable_non_resizable_multi_window 1

Write-Host "[2/6] Cấp quyền tự khởi động khi có điện (BOOT_COMPLETED) + LAN Remote + Micro..."
foreach ($pkg in @("com.duytv.app", "com.duytv.launcher")) {
    & $adb -s $DeviceSerial shell appops set $pkg SYSTEM_ALERT_WINDOW allow 2>$null
    & $adb -s $DeviceSerial shell appops set $pkg WRITE_SETTINGS allow 2>$null
    & $adb -s $DeviceSerial shell pm grant $pkg android.permission.RECORD_AUDIO 2>$null
    & $adb -s $DeviceSerial shell dumpsys deviceidle whitelist +$pkg 2>$null
}

Write-Host "[3/6] Tắt khóa màn hình, tắt tự ngủ & giữ HDMI sống 24/7 khi cấp nguồn ngoài..."
& $adb -s $DeviceSerial shell settings put global stay_on_while_plugged_in 7
& $adb -s $DeviceSerial shell settings put system screen_off_timeout 2147483647
& $adb -s $DeviceSerial shell locksettings set-disabled true 2>$null

Write-Host "[4/6] Bật Bảo vệ pin Samsung mức Tối đa (phòng trường hợp test trước khi mod bỏ pin)..."
& $adb -s $DeviceSerial shell settings put global protect_battery 1 2>$null

if ($DisableSamsungBloat) {
    Write-Host "[5/6] Tắt dịch vụ nền gây nóng máy (Bixby / GOS / Tips)..."
    foreach ($bloat in @("com.samsung.android.bixby.agent", "com.samsung.android.game.gos", "com.samsung.android.app.tips")) {
        & $adb -s $DeviceSerial shell pm disable-user --user 0 $bloat 2>$null
    }
} else {
    Write-Host "[5/6] Giữ nguyên app hệ thống Samsung (thêm -DisableSamsungBloat nếu muốn tắt Bixby/GOS)."
}

Write-Host "[6/6] Kích hoạt tự động Chế độ Siêu TV Box (LAN :8888 + DLNA + 16:9 HDMI) trong DuyTV..."
& $adb -s $DeviceSerial shell am start -n com.duytv.app/.MainActivity --ez enable_super_tvbox true 2>$null

Write-Host "`n=== KIỂM TRA TRẠNG THÁI HIỆN TẠI ===" -ForegroundColor Cyan
& $adb -s $DeviceSerial shell dumpsys battery | Select-String "present|voltage|temperature|level"
& $adb -s $DeviceSerial shell dumpsys display | Select-String "DisplayDeviceInfo" | Select-Object -First 3

if ($RebootAfter) {
    Write-Host "`n🔄 Đang khởi động lại điện thoại để kích hoạt Force Desktop Mode 16:9 trên HDMI..." -ForegroundColor Yellow
    & $adb -s $DeviceSerial reboot
} else {
    Write-Host "`n✅ HOÀN TẤT! Anh hãy KHỞI ĐỘNG LẠI máy 1 lần để Android kích hoạt xuất HDMI 16:9 độc lập." -ForegroundColor Green
}
