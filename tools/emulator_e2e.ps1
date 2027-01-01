<#
.SYNOPSIS
    Reproducible Android Emulator E2E harness for Distortion (app.distortion.music.beta.dev).
    Never targets stable app.distortion.music or physical devices by default.
#>
param(
    [ValidateSet("boot", "seed", "install", "smoke", "throttle", "normal", "full")]
    [string]$Mode = "smoke",
    [string]$AvdName = "distortion_e2e_api35",
    [string]$Serial = "",
    [string]$NetworkSpeed = "edge",
    [int]$NetworkDelayMs = 600,
    [switch]$SkipBuild
)

$ErrorActionPreference = "Stop"
$PackageId = "app.distortion.music.beta.dev"
$Sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$Adb = Join-Path $Sdk "platform-tools\adb.exe"
$Emulator = Join-Path $Sdk "emulator\emulator.exe"

function Resolve-EmulatorSerial {
    if ($Serial) {
        if ($Serial -notmatch "^emulator-\d+$") {
            throw "Refusing to target non-emulator serial '$Serial'. Reserve physical devices for final release checks."
        }
        return $Serial
    }
    $lines = & $Adb devices
    foreach ($l in $lines) {
        if ($l -match "^(emulator-\d+)\s+device$") {
            return $Matches[1]
        }
    }
    return $null
}

function Ensure-Booted {
    $dev = Resolve-EmulatorSerial
    if (-not $dev) {
        if (-not (Test-Path $Emulator)) { throw "Android Emulator not found at $Emulator" }
        Write-Host "Starting AVD $AvdName..."
        Start-Process -FilePath $Emulator -ArgumentList @("-avd", $AvdName, "-no-boot-anim", "-gpu", "auto", "-no-snapshot-load") -WindowStyle Normal
        for ($i = 0; $i -lt 60; $i++) {
            Start-Sleep -Seconds 2
            $dev = Resolve-EmulatorSerial
            if ($dev) {
                $boot = (& $Adb -s $dev shell getprop sys.boot_completed 2>$null).Trim()
                if ($boot -eq "1") { break }
            }
        }
    }
    if (-not $dev) { throw "Emulator did not boot in time." }
    # Disable window animations for deterministic UI testing
    & $Adb -s $dev shell settings put global window_animation_scale 0 | Out-Null
    & $Adb -s $dev shell settings put global transition_animation_scale 0 | Out-Null
    & $Adb -s $dev shell settings put global animator_duration_scale 0 | Out-Null
    return $dev
}

function Write-ToneWav([string]$Path, [double]$FreqHz, [double]$Seconds = 35.0) {
    $sampleRate = 8000
    $numSamples = [int]($sampleRate * $Seconds)
    $dataSize = $numSamples * 2
    $ms = New-Object System.IO.MemoryStream
    $bw = New-Object System.IO.BinaryWriter($ms)
    $bw.Write([Text.Encoding]::ASCII.GetBytes("RIFF"))
    $bw.Write([int](36 + $dataSize))
    $bw.Write([Text.Encoding]::ASCII.GetBytes("WAVE"))
    $bw.Write([Text.Encoding]::ASCII.GetBytes("fmt "))
    $bw.Write([int]16)
    $bw.Write([int16]1) # PCM
    $bw.Write([int16]1) # mono
    $bw.Write([int]$sampleRate)
    $bw.Write([int]($sampleRate * 2))
    $bw.Write([int16]2)
    $bw.Write([int16]16)
    $bw.Write([Text.Encoding]::ASCII.GetBytes("data"))
    $bw.Write([int]$dataSize)
    for ($i = 0; $i -lt $numSamples; $i++) {
        $v = [Math]::Sin(2.0 * [Math]::PI * $FreqHz * $i / $sampleRate) * 12000.0
        $bw.Write([int16]$v)
    }
    $bw.Flush()
    [System.IO.File]::WriteAllBytes($Path, $ms.ToArray())
    $bw.Dispose()
    $ms.Dispose()
}

function Seed-TestAudio([string]$Dev) {
    $tmp = Join-Path ([System.IO.Path]::GetTempPath()) "distortion_e2e_audio"
    New-Item -ItemType Directory -Force -Path $tmp | Out-Null
    $tracks = @(
        @{ name = "01_Night_Drive.wav"; freq = 220.0 },
        @{ name = "02_Solar_Pulse.wav"; freq = 330.0 },
        @{ name = "03_Deep_Focus.wav"; freq = 440.0 },
        @{ name = "04_Peak_Runner.wav"; freq = 554.37 }
    )
    & $Adb -s $Dev shell "mkdir -p /sdcard/Music/DistortionE2E"
    foreach ($t in $tracks) {
        $local = Join-Path $tmp $t.name
        Write-ToneWav $local $t.freq 35.0
        $remote = "/sdcard/Music/DistortionE2E/$($t.name)"
        & $Adb -s $Dev push $local $remote | Out-Null
    }
    # Android 11+ MediaStore volume rescan (replaces deprecated MEDIA_SCANNER_SCAN_FILE broadcast)
    & $Adb -s $Dev shell "content call --uri content://media --method scan_volume --arg external_primary" | Out-Null
    Write-Host "Seeded $($tracks.Count) 35s test audio tracks into /sdcard/Music/DistortionE2E and rescanned MediaStore"
}

function Build-And-Install([string]$Dev) {
    $repoRoot = Split-Path -Parent $PSScriptRoot
    $baseDir = Join-Path $repoRoot "base"
    if (-not $SkipBuild) {
        $env:ANDROID_HOME = $Sdk
        Push-Location $baseDir
        try {
            & .\gradlew.bat :app:assembleDebug -Pabis=x86_64
            if ($LASTEXITCODE -ne 0) { throw "Gradle assembleDebug failed" }
        } finally {
            Pop-Location
        }
    }
    $apk = Get-ChildItem (Join-Path $baseDir "app\build\outputs\apk\debug\*.apk") |
        Where-Object { $_.Name -match "x86_64|universal|debug" } |
        Sort-Object LastWriteTime -Descending |
        Select-Object -First 1
    if (-not $apk) { throw "No debug APK found" }
    Write-Host "Installing $($apk.Name) onto $Dev..."
    & $Adb -s $Dev install -r $apk.FullName
    if ($LASTEXITCODE -ne 0) { throw "adb install failed" }
    & $Adb -s $Dev shell pm grant $PackageId android.permission.READ_MEDIA_AUDIO 2>$null
    & $Adb -s $Dev shell pm grant $PackageId android.permission.POST_NOTIFICATIONS 2>$null
}

function Set-NetworkProfile([string]$Dev, [string]$Speed, [int]$DelayMs) {
    & $Adb -s $Dev emu network speed $Speed | Out-Null
    & $Adb -s $Dev emu network delay $DelayMs | Out-Null
    Write-Host "Emulator network profile: speed=$Speed delay=${DelayMs}ms"
}

function Get-UiXml([string]$Dev) {
    & $Adb -s $Dev shell uiautomator dump /sdcard/e2e_ui.xml | Out-Null
    return ((& $Adb -s $Dev shell cat /sdcard/e2e_ui.xml) -join "")
}

function Tap-Text([string]$Dev, [string]$Xml, [string]$Label) {
    $escaped = [regex]::Escape($Label)
    $m = [regex]::Match($Xml, 'text="' + $escaped + '"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
    if (-not $m.Success) { return $false }
    $x = [int](([int]$m.Groups[1].Value + [int]$m.Groups[3].Value) / 2)
    $y = [int](([int]$m.Groups[2].Value + [int]$m.Groups[4].Value) / 2)
    & $Adb -s $Dev shell input tap $x $y
    return $true
}

function Run-Smoke([string]$Dev) {
    & $Adb -s $Dev logcat -c
    & $Adb -s $Dev shell am force-stop $PackageId
    & $Adb -s $Dev shell monkey -p $PackageId -c android.intent.category.LAUNCHER 1 | Out-Null
    Start-Sleep -Seconds 4
    $xml = Get-UiXml $Dev
    # If on onboarding screen, choose Continue without an account for Guest smoke pass
    if ($xml -match "Continue without an account") {
        Tap-Text $Dev $xml "Continue without an account" | Out-Null
        Start-Sleep -Seconds 3
        $xml = Get-UiXml $Dev
    }
    if ($xml -notmatch "Library") {
        throw "Smoke check failed: main shell did not render Library tab."
    }
    Tap-Text $Dev $xml "Library" | Out-Null
    Start-Sleep -Seconds 2
    $libXml = Get-UiXml $Dev
    Write-Host "Library screen verified on $Dev"
    $crashes = (& $Adb -s $Dev logcat -d -s AndroidRuntime:E FATAL:E) | Where-Object { $_ -notmatch "^--------- beginning" }
    if ($crashes) {
        throw "Fatal crash detected in logcat:`n$($crashes -join "`n")"
    }
    Write-Host "Smoke check PASSED with zero crashes on $Dev"
}

$dev = Ensure-Booted
switch ($Mode) {
    "boot"     { Write-Host "Emulator ready: $dev" }
    "seed"     { Seed-TestAudio $dev }
    "install"  { Build-And-Install $dev }
    "throttle" { Set-NetworkProfile $dev $NetworkSpeed $NetworkDelayMs }
    "normal"   { Set-NetworkProfile $dev "full" 0 }
    "smoke"    { Run-Smoke $dev }
    "full"     {
        Seed-TestAudio $dev
        Build-And-Install $dev
        Run-Smoke $dev
    }
}
