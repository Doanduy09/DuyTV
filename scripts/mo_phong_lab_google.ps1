<#
.SYNOPSIS
    DuyTV Google Official Real-Android-Device Virtual Lab Controller (Windows PowerShell 5.1)
.DESCRIPTION
    Quan ly Phong Lab thiet bi Android that tai tu nguon Cloud chinh chu Google (dl.google.com/android/repository):
      - DuyLab_GoogleTV_14 : Google TV 14 (1920x1080, Leanback, Remote D-pad)
      - DuyLab_Phone_14    : Pixel 8 Android 14 (1080x2400, Cam ung, Tu xoay ngang, 4G/Wi-Fi)
      - DuyLab_Tablet_14   : Pixel Tablet Android 14 (2560x1600, NavigationRail, Chia doi man hinh)
      - DuyLab_Foldable_14 : Foldable 7.6" Android 14 (Gap/Mo, TextureView)
.EXAMPLE
    .\scripts\mo_phong_lab_google.ps1 -List
    .\scripts\mo_phong_lab_google.ps1 -Start TV
    .\scripts\mo_phong_lab_google.ps1 -TestDevice TV -AppApk .\app-release.apk -LauncherApk .\launcher-release.apk
    .\scripts\mo_phong_lab_google.ps1 -StopAll
#>
param(
    [switch]$List,
    [ValidateSet("", "TV", "Phone", "Tablet", "Fold")]
    [string]$Start = "",
    [ValidateSet("", "TV", "Phone", "Tablet", "Fold")]
    [string]$TestDevice = "",
    [string]$AppApk = "",
    [string]$LauncherApk = "",
    [string]$OutDir = "",
    [switch]$StopAll
)

$ErrorActionPreference = "Continue"
$env:ANDROID_SERIAL = $null
$env:ADB_VENDOR_KEYS = "$env:USERPROFILE\.android\adbkey;C:\Android\.android\adbkey"
$SdkRoot = Join-Path $env:LOCALAPPDATA "Android\Sdk"
$EmulatorExe = Join-Path $SdkRoot "emulator\emulator.exe"
$AdbExe = Join-Path $SdkRoot "platform-tools\adb.exe"
$AvdMap = @{
    "TV"     = "DuyLab_GoogleTV_14"
    "Phone"  = "DuyLab_Phone_14"
    "Tablet" = "DuyLab_Tablet_14"
    "Fold"   = "DuyLab_Foldable_14"
}

if (-not (Test-Path $EmulatorExe)) {
    Write-Host "[LOI] Chua cai Google Android Emulator tai $EmulatorExe" -ForegroundColor Red
    exit 1
}

if ($List -or (-not $Start -and -not $TestDevice -and -not $StopAll)) {
    Write-Host "=== DANH SACH THIET BI ANDROID THAT TRONG PHONG LAB GOOGLE ===" -ForegroundColor Cyan
    & $EmulatorExe -list-avds
    Write-Host "`n=== THIET BI DANG CHAY (ADB) ===" -ForegroundColor Cyan
    & $AdbExe devices -l
    exit 0
}

if ($StopAll) {
    $emus = (& $AdbExe devices) | Select-String -Pattern "^(emulator-\d+)\s" | ForEach-Object { $_.Matches[0].Groups[1].Value }
    foreach ($e in $emus) {
        Write-Host "Dang tat $e ..." -ForegroundColor Yellow
        & $AdbExe -s $e emu kill | Out-Null
    }
    Write-Host "Da tat toan bo thiet bi Lab." -ForegroundColor Green
    exit 0
}

function Start-LabAvd([string]$key, [switch]$Headless) {
    $avdName = $AvdMap[$key]
    $argsList = @("-avd", $avdName, "-no-boot-anim", "-gpu", "auto", "-no-snapshot-save")
    if ($Headless) { $argsList += "-no-window" }
    Write-Host "Dang khoi dong thiet bi that Google AVD: $avdName ..." -ForegroundColor Cyan
    Start-Process -FilePath $EmulatorExe -ArgumentList $argsList
}

if ($Start) {
    Start-LabAvd $Start
    exit 0
}

if ($TestDevice) {
    $avdName = $AvdMap[$TestDevice]
    $targetOut = if ($OutDir) { $OutDir } else { Join-Path $env:TEMP "DuyTV_GoogleLab_Proof" }
    New-Item -ItemType Directory -Force -Path $targetOut | Out-Null

    $unauth = (& $AdbExe devices) | Select-String -Pattern "^(emulator-\d+)\s+unauthorized"
    if ($unauth) {
        & $AdbExe kill-server | Out-Null
        & $AdbExe start-server | Out-Null
        Start-Sleep -Seconds 2
    }
    $running = (& $AdbExe devices) | Select-String -Pattern "^(emulator-\d+)\s+device" | ForEach-Object { $_.Matches[0].Groups[1].Value }
    $serial = $null
    foreach ($r in $running) {
        $rName = ((& $AdbExe -s $r emu avd name 2>$null) | Select-Object -First 1)
        if ($rName -and $rName.Trim() -eq $avdName) { $serial = $r; break }
    }
    if (-not $serial) {
        Start-LabAvd $TestDevice -Headless
        Write-Host "Dang cho Android OS khoi dong hoan tat (sys.boot_completed=1)..."
        $deadline = (Get-Date).AddMinutes(4)
        while ((Get-Date) -lt $deadline) {
            Start-Sleep -Seconds 4
            $cands = (& $AdbExe devices) | Select-String -Pattern "^(emulator-\d+)\s+device" | ForEach-Object { $_.Matches[0].Groups[1].Value }
            foreach ($cand in $cands) {
                $cName = ((& $AdbExe -s $cand emu avd name 2>$null) | Select-Object -First 1)
                if ($cName -and $cName.Trim() -eq $avdName) {
                    $booted = (& $AdbExe -s $cand shell getprop sys.boot_completed 2>$null).Trim()
                    if ($booted -eq "1") { $serial = $cand; break }
                }
            }
            if ($serial) { break }
        }
    }
    if (-not $serial) {
        Write-Host "[LOI] Het thoi gian cho thiet bi Lab $avdName khoi dong!" -ForegroundColor Red
        exit 1
    }

    Write-Host "Thiet bi Lab san sang: $serial ($avdName)" -ForegroundColor Green
    if ($AppApk -and (Test-Path $AppApk)) {
        & $AdbExe -s $serial install -r $AppApk
        & $AdbExe -s $serial shell "pm grant com.duytv.app android.permission.RECORD_AUDIO 2>/dev/null"
    }
    if ($TestDevice -eq "TV" -and $LauncherApk -and (Test-Path $LauncherApk)) {
        & $AdbExe -s $serial install -r $LauncherApk
        & $AdbExe -s $serial shell "am start -n com.duytv.launcher/.MainActivity"
        Start-Sleep -Seconds 5
        & $AdbExe -s $serial shell "screencap -p /sdcard/lab_tv_launcher.png"
        & $AdbExe -s $serial pull "/sdcard/lab_tv_launcher.png" "$targetOut\lab_tv_launcher.png"
    }
    if ($AppApk -and (Test-Path $AppApk)) {
        & $AdbExe -s $serial shell "am start -n com.duytv.app/.MainActivity"
        Start-Sleep -Seconds 6
        & $AdbExe -s $serial shell "screencap -p /sdcard/lab_${TestDevice}_duytv.png"
        & $AdbExe -s $serial pull "/sdcard/lab_${TestDevice}_duytv.png" "$targetOut\lab_${TestDevice}_duytv.png"
    }
    Write-Host "Hoan tat kiem thu thiet bi that $avdName. Anh luu tai: $targetOut" -ForegroundColor Green
}
