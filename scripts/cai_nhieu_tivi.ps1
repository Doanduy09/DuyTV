<#
.SYNOPSIS
    DuyTV Multi-TV & TV-Box Auto-Discovery & 1-Click Installer (Windows PowerShell 5.1)
.DESCRIPTION
    1. -Scan        : Tu dong quet & nhan dang tat ca TV / TV Box trong mang Wi-Fi/Mesh (UDP 8991 + TCP 8990 + ADB 5555).
    2. -Ips         : Cai dat 1-click DuyTV + DuyLauncher & tu dong toi uu cho 1 hoac nhieu IP TV/Box.
    3. -InstallAll  : Quet tat ca TV/Box dang mo ADB 5555 tren mang va cai dat hang loat.
    4. -RenameIp / -Name : Doi ten phong cho TV/Box qua LAN TCP 8990 (khong can ADB).
.EXAMPLE
    .\scripts\cai_nhieu_tivi.ps1 -Scan
    .\scripts\cai_nhieu_tivi.ps1 -Ips "192.168.1.164,192.168.1.25"
    .\scripts\cai_nhieu_tivi.ps1 -RenameIp "192.168.1.164" -Name "Phong Ngu Casper"
#>
param(
    [switch]$Scan,
    [string[]]$Ips,
    [switch]$InstallAll,
    [string]$AppApk = "",
    [string]$LauncherApk = "",
    [string]$RenameIp = "",
    [string]$Name = "",
    [string]$AdbPath = ""
)

$ErrorActionPreference = "Continue"

function Resolve-Adb {
    if ($AdbPath -and (Test-Path $AdbPath)) { return $AdbPath }
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $sdkAdb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
    if (Test-Path $sdkAdb) { return $sdkAdb }
    return ""
}

function Get-LocalSubnetPrefix {
    $cfg = Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
        Where-Object { $_.IPAddress -match '^(192\.168\.|10\.|172\.(1[6-9]|2[0-9]|3[0-1])\.)' -and $_.InterfaceAlias -notmatch 'vEthernet|WSL|Loopback|Virtual' } |
        Select-Object -First 1
    if ($cfg) {
        $parts = $cfg.IPAddress.Split('.')
        return "$($parts[0]).$($parts[1]).$($parts[2])"
    }
    return "192.168.1"
}

function Query-DuyTvTcpInfo([string]$ip, [int]$timeoutMs = 350) {
    try {
        $tcp = New-Object System.Net.Sockets.TcpClient
        $ar = $tcp.BeginConnect($ip, 8990, $null, $null)
        if (-not $ar.AsyncWaitHandle.WaitOne($timeoutMs, $false)) { $tcp.Close(); return $null }
        $tcp.EndConnect($ar)
        $tcp.ReceiveTimeout = 600
        $tcp.SendTimeout = 600
        $stream = $tcp.GetStream()
        $bytes = [System.Text.Encoding]::UTF8.GetBytes('{"action":"info"}' + "`n")
        $stream.Write($bytes, 0, $bytes.Length)
        $reader = New-Object System.IO.StreamReader($stream, [System.Text.Encoding]::UTF8)
        $line = $reader.ReadLine()
        $tcp.Close()
        if ($line) { return ($line | ConvertFrom-Json) }
    } catch {}
    return $null
}

function Test-TcpPort([string]$ip, [int]$port, [int]$timeoutMs = 250) {
    try {
        $tcp = New-Object System.Net.Sockets.TcpClient
        $ar = $tcp.BeginConnect($ip, $port, $null, $null)
        $ok = $ar.AsyncWaitHandle.WaitOne($timeoutMs, $false)
        if ($ok) { $tcp.EndConnect($ar) }
        $tcp.Close()
        return $ok
    } catch { return $false }
}

function Invoke-LanScan {
    $prefix = Get-LocalSubnetPrefix
    Write-Host "`n================================================================" -ForegroundColor Cyan
    Write-Host "  DUYTV AUTO-DISCOVERY: DANG QUET TV & TV BOX TREN $prefix.0/24" -ForegroundColor Cyan
    Write-Host "================================================================" -ForegroundColor Cyan

    $found = @{}

    # 1. UDP Broadcast 8991 (nhanh 0.8s)
    try {
        $udp = New-Object System.Net.Sockets.UdpClient
        $udp.EnableBroadcast = $true
        $udp.Client.ReceiveTimeout = 400
        $payload = [System.Text.Encoding]::UTF8.GetBytes("DUYTV_DISCOVER")
        $ep = New-Object System.Net.IPEndPoint([System.Net.IPAddress]::Broadcast, 8991)
        [void]$udp.Send($payload, $payload.Length, $ep)
        $deadline = (Get-Date).AddMilliseconds(900)
        while ((Get-Date) -lt $deadline) {
            try {
                $remote = New-Object System.Net.IPEndPoint([System.Net.IPAddress]::Any, 0)
                $resp = $udp.Receive([ref]$remote)
                $json = ([System.Text.Encoding]::UTF8.GetString($resp)) | ConvertFrom-Json
                if ($json -and $json.app -eq "DuyTV") {
                    $ip = if ($json.ip) { $json.ip } else { $remote.Address.ToString() }
                    $found[$ip] = [PSCustomObject]@{
                        IP = $ip; TenThietBi = $json.name; Loai = $json.device_type
                        Model = "$($json.brand) $($json.model)".Trim(); RAM = "$($json.ram_mb)MB"
                        DuyTV = $json.version; ADB5555 = (Test-TcpPort $ip 5555 250)
                    }
                }
            } catch { break }
        }
        $udp.Close()
    } catch {}

    # 2. Quet ARP + TCP 8990 / 5555 (xuyen qua moi router chan broadcast)
    $arpIps = @()
    (arp -a) | ForEach-Object {
        if ($_ -match "($([regex]::Escape($prefix))\.\d+)") {
            $cand = $Matches[1]
            if ($cand -notmatch '\.(0|1|255)$' -and $arpIps -notcontains $cand) { $arpIps += $cand }
        }
    }
    foreach ($ip in $arpIps) {
        if ($found.ContainsKey($ip)) { continue }
        $info = Query-DuyTvTcpInfo $ip 250
        $hasAdb = Test-TcpPort $ip 5555 200
        if ($info) {
            $found[$ip] = [PSCustomObject]@{
                IP = $ip; TenThietBi = $info.name; Loai = $info.device_type
                Model = "$($info.brand) $($info.model)".Trim(); RAM = "$($info.ram_mb)MB"
                DuyTV = $info.version; ADB5555 = $hasAdb
            }
        } elseif ($hasAdb) {
            $found[$ip] = [PSCustomObject]@{
                IP = $ip; TenThietBi = "(TV/Box chua cai DuyTV)"; Loai = "ADB_READY"
                Model = "Phat hien cong ADB 5555"; RAM = "?"; DuyTV = "Chua cai"; ADB5555 = $true
            }
        }
    }

    if ($found.Count -eq 0) {
        Write-Host "Khong tim thay TV/Box nao dang bat tren $prefix.0/24." -ForegroundColor Yellow
        return @()
    }
    $list = $found.Values | Sort-Object IP
    $list | Format-Table -AutoSize
    return $list
}

function Download-LatestReleaseApks {
    $tmpDir = Join-Path $env:TEMP "DuyTV_MultiInstall"
    New-Item -ItemType Directory -Force -Path $tmpDir | Out-Null
    $rel = Invoke-RestMethod -Uri "https://api.github.com/repos/Doanduy09/DuyTV/releases/latest" -Headers @{ "User-Agent" = "DuyTV-Installer" }
    $appAsset = $rel.assets | Where-Object { $_.name -like "*DuyTV-Full*" -and $_.name -like "*.apk" } | Select-Object -First 1
    $lchAsset = $rel.assets | Where-Object { $_.name -like "*Launcher*" -and $_.name -like "*.apk" } | Select-Object -First 1
    $appOut = ""; $lchOut = ""
    if ($appAsset) {
        $appOut = Join-Path $tmpDir $appAsset.name
        Write-Host "Dang tai $($appAsset.name) ($($rel.tag_name))..." -ForegroundColor Cyan
        Invoke-WebRequest -Uri $appAsset.browser_download_url -OutFile $appOut -UseBasicParsing
    }
    if ($lchAsset) {
        $lchOut = Join-Path $tmpDir $lchAsset.name
        Write-Host "Dang tai $($lchAsset.name)..." -ForegroundColor Cyan
        Invoke-WebRequest -Uri $lchAsset.browser_download_url -OutFile $lchOut -UseBasicParsing
    }
    return @{ App = $appOut; Launcher = $lchOut }
}

function Install-And-OptimizeDevice([string]$adb, [string]$ip, [string]$appPath, [string]$launcherPath, [string]$customName) {
    $serial = if ($ip -match ":") { $ip } else { "${ip}:5555" }
    $hostOnly = $serial.Split(':')[0]
    Write-Host "`n>>> Xu ly thiet bi $serial ..." -ForegroundColor Green
    if (-not (Test-TcpPort $hostOnly 5555 500)) {
        Write-Host "   [BO QUA] Cong ADB 5555 dang dong tren $hostOnly (hay bat USB/Network Debugging tren TV)." -ForegroundColor Yellow
        return
    }
    & $adb connect $serial | Out-Null
    $state = (& $adb -s $serial get-state 2>&1)
    if ($state -ne "device") {
        Write-Host "   [LOI] Chua cap quyen ADB tren TV ($state). Hay bam 'Cho phep' tren man hinh TV." -ForegroundColor Red
        return
    }

    $brand = (& $adb -s $serial shell getprop ro.product.manufacturer).Trim()
    $model = (& $adb -s $serial shell getprop ro.product.model).Trim()
    $sdk = (& $adb -s $serial shell getprop ro.build.version.sdk).Trim()
    Write-Host "   Nhan dang phan cung: $brand $model (Android SDK $sdk)" -ForegroundColor Cyan

    if ($appPath -and (Test-Path $appPath)) {
        Write-Host "   Cai dat DuyTV Universal APK..."
        & $adb -s $serial install -r $appPath
    }
    if ($launcherPath -and (Test-Path $launcherPath)) {
        Write-Host "   Cai dat DuyLauncher Universal APK..."
        & $adb -s $serial install -r $launcherPath
    }

    # Cap quyen giong noi, OTA, Accessibility, DAT DUYTV LAM TRO LY MAC DINH (triet tieu Google Voice) & toi uu da thiet bi
    & $adb -s $serial shell "pm grant com.duytv.app android.permission.RECORD_AUDIO 2>/dev/null; appops set com.duytv.app REQUEST_INSTALL_PACKAGES allow 2>/dev/null; appops set com.duytv.launcher REQUEST_INSTALL_PACKAGES allow 2>/dev/null"
    & $adb -s $serial shell "cmd role add-role-holder android.app.role.ASSISTANT com.duytv.app 2>/dev/null; settings put secure voice_interaction_service com.duytv.app/com.duytv.app.service.DuyVoiceInteractionService; settings put secure assistant com.duytv.app/com.duytv.app.service.DuyVoiceInteractionService"
    & $adb -s $serial shell "settings put secure enabled_accessibility_services com.duytv.app/com.duytv.app.service.DuyVoiceAccessibilityService; settings put secure accessibility_enabled 1"
    & $adb -s $serial shell "dumpsys deviceidle whitelist +com.duytv.app >/dev/null 2>&1; dumpsys deviceidle whitelist +com.duytv.launcher >/dev/null 2>&1"
    & $adb -s $serial shell "settings put global window_animation_scale 0.5; settings put global transition_animation_scale 0.5; settings put global animator_duration_scale 0.5"
    & $adb -s $serial shell "cmd package compile -m speed com.duytv.app >/dev/null 2>&1; cmd package compile -m speed com.duytv.launcher >/dev/null 2>&1"
    & $adb -s $serial shell "am start -n com.duytv.app/.MainActivity >/dev/null 2>&1"
    Start-Sleep -Seconds 3

    if ($customName) {
        try {
            $tcp = New-Object System.Net.Sockets.TcpClient($hostOnly, 8990)
            $bytes = [System.Text.Encoding]::UTF8.GetBytes((@{ action = "rename"; name = $customName } | ConvertTo-Json -Compress) + "`n")
            $tcp.GetStream().Write($bytes, 0, $bytes.Length)
            $tcp.Close()
        } catch {}
    }

    $info = Query-DuyTvTcpInfo $hostOnly 1000
    if ($info) {
        Write-Host "   [THANH CONG] $($info.name) ($($info.device_type) | $($info.soc) | $($info.ram_mb)MB | DuyTV $($info.version))" -ForegroundColor Green
    } else {
        Write-Host "   [HOAN TAT] Da cai xong tren $serial." -ForegroundColor Yellow
    }
}

# === ENTRYPOINT ===
if ($RenameIp -and $Name) {
    try {
        $tcp = New-Object System.Net.Sockets.TcpClient($RenameIp, 8990)
        $tcp.ReceiveTimeout = 1500
        $payload = (@{ action = "rename"; name = $Name } | ConvertTo-Json -Compress) + "`n"
        $bytes = [System.Text.Encoding]::UTF8.GetBytes($payload)
        $tcp.GetStream().Write($bytes, 0, $bytes.Length)
        $reader = New-Object System.IO.StreamReader($tcp.GetStream(), [System.Text.Encoding]::UTF8)
        Write-Host "Ket qua doi ten: $($reader.ReadLine())" -ForegroundColor Green
        $tcp.Close()
    } catch {
        Write-Host "Khong ket noi duoc toi ${RenameIp}:8990 ($($_.Exception.Message))" -ForegroundColor Red
    }
    exit 0
}

if ($Scan -or (-not $Ips -and -not $InstallAll)) {
    $discovered = Invoke-LanScan
    if (-not $InstallAll) { exit 0 }
    $Ips = ($discovered | Where-Object { $_.ADB5555 } | ForEach-Object { $_.IP })
}

if ($Ips -and $Ips.Count -gt 0) {
    $adb = Resolve-Adb
    if (-not $adb) {
        Write-Host "Khong tim thay adb.exe! Hay truyen -AdbPath hoac cai Android Platform Tools." -ForegroundColor Red
        exit 1
    }
    if (-not $AppApk) {
        $dl = Download-LatestReleaseApks
        $AppApk = $dl.App
        if (-not $LauncherApk) { $LauncherApk = $dl.Launcher }
    }
    $flatIps = $Ips | ForEach-Object { $_.Split(',') } | ForEach-Object { $_.Trim() } | Where-Object { $_ }
    foreach ($targetIp in $flatIps) {
        Install-And-OptimizeDevice -adb $adb -ip $targetIp -appPath $AppApk -launcherPath $LauncherApk -customName $Name
    }
}
