# WatchClaude : installation et connexion à claude.ai depuis l'ordinateur (Windows, PowerShell).
#
# Lancer dans PowerShell :
#   irm https://raw.githubusercontent.com/Kianouch/WatchClaude/main/install.ps1 | iex
#
# Étapes : connexion ADB sans fil à la montre, téléchargement de la dernière version (bonne
# architecture), installation, puis connexion à claude.ai : e-mail tapé ici, code (ou lien) reçu
# par mail collé ici. Rien à taper sur la montre.

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # téléchargements bien plus rapides sans la barre de progression

$Repo = 'Kianouch/WatchClaude'
$Package = 'net.kianouch.watchclaude'
$Activity = "$Package/.MainActivity"
$WorkDir = Join-Path $env:LOCALAPPDATA 'WatchClaude'
$LastFile = Join-Path $WorkDir 'derniere-montre.txt'
New-Item -ItemType Directory -Force -Path $WorkDir | Out-Null

function Say($text, $color = 'Gray') { Write-Host $text -ForegroundColor $color }
function Step($text) { Write-Host ''; Write-Host "== $text ==" -ForegroundColor Cyan }
function Fail($text) { Write-Host $text -ForegroundColor Red; throw 'Arrêt.' }

function Ask($question, $default = '') {
    $suffix = if ($default) { " [$default]" } else { '' }
    $answer = Read-Host "$question$suffix"
    if ([string]::IsNullOrWhiteSpace($answer)) { return $default }
    return $answer.Trim()
}

function YesNo($question, $defaultYes = $true) {
    $hint = if ($defaultYes) { 'O/n' } else { 'o/N' }
    $answer = Read-Host "$question ($hint)"
    if ([string]::IsNullOrWhiteSpace($answer)) { return $defaultYes }
    return $answer.Trim().ToLower().StartsWith('o') -or $answer.Trim().ToLower().StartsWith('y')
}

# ---------------------------------------------------------------- adb

function Find-Adb {
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    $local = Join-Path $WorkDir 'platform-tools\adb.exe'
    if (Test-Path $local) { return $local }
    Say 'adb est introuvable.' Yellow
    if (-not (YesNo 'Télécharger les outils Android officiels (platform-tools, ~7 Mo) ?')) { Fail 'adb est nécessaire.' }
    $zip = Join-Path $WorkDir 'platform-tools.zip'
    Invoke-WebRequest 'https://dl.google.com/android/repository/platform-tools-latest-windows.zip' -OutFile $zip -UseBasicParsing
    Expand-Archive $zip -DestinationPath $WorkDir -Force
    Remove-Item $zip
    return $local
}

$Adb = Find-Adb
$Device = $null

function AdbRun {
    # adb avec la montre choisie ; renvoie la sortie en texte.
    $all = @()
    if ($Device) { $all += @('-s', $Device) }
    $all += $args
    # adb écrit des avertissements sur stderr (ex. « intent has been delivered… ») : ce ne sont pas
    # des erreurs. Windows PowerShell les transformerait en erreur fatale avec 'Stop'.
    $ErrorActionPreference = 'Continue'
    $out = & $Adb @all 2>&1 | ForEach-Object { "$_" } | Out-String
    return $out.Trim()
}

function Shell($command) { return AdbRun shell $command }

function Wake { Shell 'input keyevent KEYCODE_WAKEUP' | Out-Null }

# ---------------------------------------------------------------- 1. connexion à la montre

Step '1. Connexion à la montre'
Say 'Sur la montre : Paramètres > Options de développement > Débogage sans fil (activé).'
Say "L'adresse et le port affichés changent à chaque activation."

if (YesNo "Première fois avec cet ordinateur (il faut d'abord appairer) ?" $false) {
    Say 'Sur la montre : Débogage sans fil > Associer un nouvel appareil.'
    $pairAddr = Ask "Adresse:port d'appairage (ex. 192.168.1.20:41235)"
    $pairCode = Ask "Code d'appairage à 6 chiffres"
    $out = AdbRun pair $pairAddr $pairCode
    Say $out.Trim()
    if ($out -notmatch 'Successfully paired') { Fail "L'appairage a échoué. Vérifie l'adresse, le port et le code, puis relance." }
}

$last = if (Test-Path $LastFile) { (Get-Content $LastFile -Raw).Trim() } else { '' }
$lastIp = if ($last -match '^([^:]+):') { $Matches[1] } else { '' }
$addr = Ask "Adresse:port de la montre (écran Débogage sans fil, ex. 192.168.1.20:37000 ; le port seul suffit si l'adresse n'a pas changé)" $last
if ($addr -match '^\d+$' -and $lastIp) {
    $addr = "${lastIp}:$addr"          # seul le port a changé
} elseif ($addr -notmatch ':') {
    $port = Ask 'Port'
    $addr = "${addr}:$port"
}
$out = AdbRun connect $addr
Say $out.Trim()
if ($out -notmatch 'connected to') { Fail "Connexion impossible. La montre et l'ordinateur sont-ils sur le même Wi-Fi ? Le port a-t-il changé ?" }
$Device = $addr
Set-Content -Path $LastFile -Value $addr
$model = Shell 'getprop ro.product.model'
Say "Montre connectée : $model" Green

# ---------------------------------------------------------------- 2. téléchargement

Step '2. Téléchargement de la dernière version'
$abis = Shell 'getprop ro.product.cpu.abilist'
$abi = if ($abis -match 'arm64-v8a') { 'arm64-v8a' } else { 'armeabi-v7a' }
Say "Processeur de la montre : $abis -> version $abi"

$release = Invoke-RestMethod "https://api.github.com/repos/$Repo/releases/latest" -Headers @{ 'User-Agent' = 'WatchClaude-install' }
$asset = $release.assets | Where-Object { $_.name -like "*-$abi.apk" } | Select-Object -First 1
if (-not $asset) { $asset = $release.assets | Where-Object { $_.name -like '*.apk' } | Select-Object -First 1 }
if (-not $asset) { Fail "Aucun APK dans la dernière version ($($release.tag_name))." }
$apk = Join-Path $WorkDir $asset.name
if ((Test-Path $apk) -and ((Get-Item $apk).Length -eq $asset.size)) {
    Say "Déjà téléchargé : $($asset.name)"
} else {
    Say "Téléchargement de $($asset.name) ($([math]::Round($asset.size / 1MB)) Mo)…"
    Invoke-WebRequest $asset.browser_download_url -OutFile $apk -UseBasicParsing
}

# ---------------------------------------------------------------- 3. installation

Step '3. Installation sur la montre'
$installed = Shell "dumpsys package $Package | grep versionName"
$latest = $release.tag_name.TrimStart('v')
$skip = $false
if ($installed -match "versionName=$([regex]::Escape($latest))\s*$") {
    $skip = -not (YesNo "WatchClaude $latest est déjà installé. Réinstaller quand même ?" $false)
}
if ($skip) {
    $out = 'Success'
} else {
    Say "Envoi vers la montre (une à deux minutes en Wi-Fi)…"
    $out = AdbRun install -r $apk
}
Say $out
if ($out -match 'INSTALL_FAILED_UPDATE_INCOMPATIBLE|signatures do not match') {
    if (YesNo "Une version signée autrement est installée. La désinstaller puis réinstaller ?") {
        AdbRun uninstall $Package | Out-Null
        $out = AdbRun install $apk
        Say $out
    }
}
if ($out -notmatch 'Success') { Fail "L'installation a échoué." }
# Autorisations accordées d'ici : rien à valider sur la montre.
foreach ($perm in 'android.permission.RECORD_AUDIO', 'android.permission.POST_NOTIFICATIONS') {
    Shell "pm grant $Package $perm" | Out-Null
}
Say "WatchClaude $($release.tag_name) installé." Green

# ---------------------------------------------------------------- 4. connexion à claude.ai

Step '4. Connexion à claude.ai'
if (-not (YesNo 'Te connecter à claude.ai maintenant ?')) {
    Wake
    Shell "am start -n $Activity" | Out-Null
    Say 'Terminé. WatchClaude est ouvert sur la montre.' Green
    return
}

Wake
Shell "am start -n $Activity" | Out-Null
Say 'Chargement de claude.ai sur la montre…'
Start-Sleep -Seconds 8

$email = Ask 'Ton adresse e-mail claude.ai'
if (-not $email) { Fail 'Adresse e-mail vide.' }
Wake
Shell "am start -n $Activity --es login_email '$email'" | Out-Null
Say "E-mail envoyé à la page de connexion. claude.ai t'envoie un mail." Green

while ($true) {
    Write-Host ''
    $value = Ask 'Colle le code reçu par mail (ou le lien de connexion du mail ; "e" pour renvoyer l''e-mail, "q" pour quitter)'
    if (-not $value -or $value -eq 'q') { break }
    Wake
    if ($value -eq 'e') {
        Shell "am start -n $Activity --es login_email '$email'" | Out-Null
        Say 'E-mail renvoyé.'
        continue
    }
    if ($value -match '^https://') {
        Shell "am start -n $Activity --es login_url '$value'" | Out-Null
        Say 'Lien ouvert sur la montre.' Green
    } else {
        $code = ($value -replace '\s', '')
        Shell "am start -n $Activity --es login_code '$code'" | Out-Null
        Say 'Code envoyé.' Green
    }
    if (YesNo 'Sur la montre, la conversation claude.ai est-elle affichée (connexion réussie) ?') { break }
}

Write-Host ''
Say "C'est prêt. Sur la montre : touche le micro (ou appuie sur la touche choisie) et parle." Green
