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

$AdbTimeout = 60   # secondes ; l'installation a droit à plus

function AdbRun {
    # adb avec la montre choisie ; renvoie la sortie (stdout + stderr) en texte.
    # Jamais bloquant : au-delà du délai, adb est arrêté et on continue.
    # (Les avertissements d'adb sur stderr ne sont pas des erreurs.)
    $all = @()
    if ($Device) { $all += @('-s', $Device) }
    $all += $args
    $quoted = $all | ForEach-Object { $a = "$_"; if ($a -match '[\s"'']' -or $a -eq '') { '"' + ($a -replace '"', '\"') + '"' } else { $a } }
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $Adb
    $psi.Arguments = ($quoted -join ' ')
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.CreateNoWindow = $true
    $p = [System.Diagnostics.Process]::Start($psi)
    $outTask = $p.StandardOutput.ReadToEndAsync()
    $errTask = $p.StandardError.ReadToEndAsync()
    if (-not $p.WaitForExit($AdbTimeout * 1000)) {
        try { $p.Kill() } catch { }
        return "(adb ne répond pas après $AdbTimeout s)"
    }
    $p.WaitForExit()
    return ($outTask.Result + $errTask.Result).Trim()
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
    $AdbTimeout = 900
    $out = AdbRun install -r $apk
}
Say $out
if ($out -match 'INSTALL_FAILED_UPDATE_INCOMPATIBLE|signatures do not match') {
    if (YesNo "Une version signée autrement est installée. La désinstaller puis réinstaller ?") {
        AdbRun uninstall $Package | Out-Null
        $AdbTimeout = 900
        $out = AdbRun install $apk
        Say $out
    }
}
$AdbTimeout = 60
if ($out -notmatch 'Success') { Fail "L'installation a échoué." }
# Autorisations accordées d'ici : rien à valider sur la montre.
foreach ($perm in 'android.permission.RECORD_AUDIO', 'android.permission.POST_NOTIFICATIONS') {
    Shell "pm grant $Package $perm" | Out-Null
}
Say "WatchClaude $($release.tag_name) installé." Green

# ---------------------------------------------------------------- 4. connexion à claude.ai

Step '4. Connexion à claude.ai'

function Send-ToApp($extra, $value) {
    Wake
    Shell "am start -n $Activity --es $extra '$value'" | Out-Null
}

# Suit la connexion sur la montre (journal de l'appli) et affiche chaque étape.
# Renvoie 'ok', 'code_screen', 'error', 'captcha' ou 'timeout'.
function Watch-Login($seconds) {
    $seen = 0
    $deadline = (Get-Date).AddSeconds($seconds)
    Write-Host "   Attente de la montre ($seconds s max) " -NoNewline
    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Seconds 2
        Write-Host '.' -NoNewline
        $lines = @((AdbRun logcat -d -s 'WatchClaude:V') -split "`r?`n" | Where-Object { $_ -match 'WatchClaude' })
        for ($k = $seen; $k -lt $lines.Count; $k++) {
            $msg = ($lines[$k] -replace '^.*?WatchClaude\s*:\s*', '')
            Write-Host ''
            Say "   montre : $msg" DarkGray
            if ($msg -match 'page login=false ready=true|logged_in') { return 'ok' }
            if ($msg -match ' code_screen') { return 'code_screen' }
            if ($msg -match ' (error|no_field|no_button) ') { return 'error' }
            if ($msg -match ' captcha') { return 'captcha' }
        }
        $seen = $lines.Count
    }
    Write-Host ''
    Say "   Pas de nouvelles de la montre en $seconds s. Regarde son écran : elle est peut-être déjà connectée." Yellow
    return 'timeout'
}

function Read-Secret($question) {
    $sec = Read-Host $question -AsSecureString
    $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
    try { return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr).Trim() }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr) }
}

Wake
Shell "am start -n $Activity" | Out-Null
Say 'Chargement de claude.ai sur la montre…'
Start-Sleep -Seconds 6

Write-Host ''
Say 'Deux façons de se connecter :'
Say '  1. Cookie de ton navigateur (le plus simple si tu es déjà connecté à claude.ai sur ce PC)'
Say '  2. E-mail + code reçu par mail'
Say '  0. Passer'
$choice = Ask 'Ton choix' '1'
$done = $false

if ($choice -eq '1') {
    Say "Dans Firefox, sur claude.ai : F12 > onglet Stockage > Cookies > https://claude.ai > ligne « sessionKey » : double-clique sur la valeur et copie-la."
    Say "(Chrome/Edge : F12 > Application > Cookies.) La valeur commence par sk-ant-sid. Elle ne sera ni affichée ni enregistrée."
    while (-not $done) {
        $cookie = Read-Secret 'Colle la valeur de sessionKey (rien = annuler)'
        if (-not $cookie) { break }
        if ($cookie -notmatch '^sk-ant-') { Say "Ça ne ressemble pas à un sessionKey (sk-ant-…). J'essaie quand même." Yellow }
        if ($cookie -notmatch '^[A-Za-z0-9_\-]+$') { Say 'La valeur contient des caractères inattendus (espace, guillemet…). Recopie-la.' Yellow; continue }
        Say 'Cookie reçu, envoi à la montre…'
        AdbRun logcat -c | Out-Null
        Send-ToApp 'login_cookie' $cookie
        $cookie = $null
        $r = Watch-Login 40
        if ($r -eq 'ok') { $done = $true; Say 'Connecté à claude.ai sur la montre !' Green }
        elseif (YesNo 'Sur la montre, la conversation claude.ai est-elle affichée (connexion réussie) ?' $false) { $done = $true }
        else { Say "Pas de connexion ($r). Vérifie la valeur copiée, ou choisis l'e-mail ensuite." Yellow; if (-not (YesNo 'Réessayer avec un autre cookie ?')) { break } }
    }
    if (-not $done) { $choice = if (YesNo "Essayer l'e-mail + code ?") { '2' } else { '0' } }
}

if ($choice -eq '2' -and -not $done) {
    $email = Ask 'Ton adresse e-mail claude.ai'
    if ($email) {
        AdbRun logcat -c | Out-Null
        Send-ToApp 'login_email' $email
        $r = Watch-Login 40
        switch ($r) {
            'code_screen' { Say "claude.ai a envoyé le mail. Regarde ta boîte (et les indésirables)." Green }
            'captcha'     { Say "claude.ai affiche une vérification anti-robot sur la montre : touche-la sur la montre, puis reviens ici." Yellow }
            'error'       { Say "claude.ai a refusé (voir le message ci-dessus)." Yellow }
            'ok'          { $done = $true }
            default       { Say "Pas de confirmation de la page. Le mail est peut-être parti quand même ; regarde ta boîte." Yellow }
        }
        while (-not $done) {
            Write-Host ''
            $value = Ask 'Colle le code reçu (ou le lien du mail ; "e" pour renvoyer l''e-mail, "q" pour quitter)'
            if (-not $value -or $value -eq 'q') { break }
            AdbRun logcat -c | Out-Null
            if ($value -eq 'e') { Send-ToApp 'login_email' $email; Watch-Login 40 | Out-Null; continue }
            if ($value -match '^https://') { Send-ToApp 'login_url' $value }
            else { Send-ToApp 'login_code' ($value -replace '\s', '') }
            if ((Watch-Login 40) -eq 'ok') { $done = $true; Say 'Connecté à claude.ai sur la montre !' Green }
            else { Say "Pas encore connecté. Regarde l'écran de la montre." Yellow }
        }
    }
}

Write-Host ''
if ($done) {
    Say "C'est prêt. Sur la montre : touche le micro (ou appuie sur la touche choisie) et parle." Green
} else {
    Say 'Installation terminée. Pour te connecter plus tard : relance ce script (il ne réinstalle pas si la version est à jour).'
}
