# Installs MyFileShare on the phone that is connected with a cable, and opens it. The app then shows what to switch on.
#   powershell -ExecutionPolicy Bypass -File .\install-on-phone.ps1
# Why with a cable: Google Play Protect blocks downloaded apps that contain an accessibility service, and that is the only way
# Android lets an app notice that you copied something.
param([string]$Apk = "$PSScriptRoot\MyFileShare-full.apk", [string]$Phone)
$ErrorActionPreference = 'Stop'

# adb is Android's own tool for talking to a phone over USB. It comes with the Android SDK. Only one that is signed by Google will do.
$places = @((Get-Command adb.exe -ErrorAction SilentlyContinue).Source) + @(@($PSScriptRoot, $env:ANDROID_HOME, "$env:LOCALAPPDATA\Android\Sdk", 'D:\Android\Sdk') | Where-Object { $_ } | ForEach-Object { "$_\platform-tools\adb.exe" })
$adb = $places | Where-Object { $_ -and (Test-Path $_) } | Where-Object {
    $signature = Get-AuthenticodeSignature $_
    $signature.Status -eq 'Valid' -and $signature.SignerCertificate.Subject -match 'O=Google LLC'
} | Select-Object -First 1
if (-not $adb) { Write-Host 'adb was not found. Download "SDK Platform-Tools" from https://developer.android.com/tools/releases/platform-tools and unzip it next to this script, so that there is a folder platform-tools here.'; exit 1 }
if (-not (Test-Path $Apk)) { Write-Host "There is no app at $Apk"; exit 1 }

if (-not $Phone) {
    $lines = & $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\S' -and $_ -notmatch '^emulator-' }
    if ($lines -match 'unauthorized') { Write-Host 'Your phone asks whether this laptop may use USB debugging. Allow it, then run this again.'; exit 1 }
    $phones = @($lines | Where-Object { $_ -match '\tdevice$' } | ForEach-Object { ($_ -split '\t')[0] })
    if ($phones.Count -eq 0) {
        Write-Host 'No phone found. Connect it with a cable and switch on USB debugging:'
        Write-Host '  Settings > About phone: tap the build number seven times. Then Settings > System > Developer options > USB debugging.'
        exit 1
    }
    if ($phones.Count -gt 1) { Write-Host "More than one phone is connected. Run this again with -Phone and one of: $($phones -join ', ')"; exit 1 }
    $Phone = $phones[0]
}

Write-Host "Installing on $(& $adb -s $Phone shell getprop ro.product.model). Your phone may ask you to confirm."
& $adb -s $Phone install -r $Apk
if ($LASTEXITCODE -ne 0) { Write-Host 'That did not work. The line above says why.'; exit 1 }
& $adb -s $Phone shell am start -n com.zidarc.myfileshare/.MainActivity | Out-Null
if ($LASTEXITCODE -ne 0) { Write-Host 'It is installed, but did not open. Open MyFileShare on your phone.'; exit 1 }
Write-Host 'Done. MyFileShare is open on your phone. You can unplug it.'
