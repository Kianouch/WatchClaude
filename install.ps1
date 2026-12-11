# WatchClaude : installation et réglages depuis l'ordinateur (Windows, PowerShell).
#
# Lancer dans PowerShell :
#   irm https://raw.githubusercontent.com/Kianouch/WatchClaude/main/install.ps1 | iex
#
# Étapes : connexion ADB sans fil à la montre, téléchargement de la dernière version, installation,
# clé API (saisie masquée), puis, si tu veux, la mémoire importée (adresse + jeton en lecture seule).
# Rien à taper sur la montre. Aucune donnée personnelle dans ce script ni dans le dépôt.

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

function Send-ToApp($extras) {
    # $extras : liste de paires nom/valeur, envoyées à l'appli en une fois (rien n'est affiché).
    $cmd = "am start -n $Activity"
    foreach ($k in $extras.Keys) { $cmd += " --es $k '$($extras[$k])'" }
    Wake
    Shell $cmd | Out-Null
}

function Read-Secret($question) {
    $sec = Read-Host $question -AsSecureString
    $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
    try { return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr).Trim() }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr) }
}

# Petit appel gratuit (liste des modèles) pour vérifier la clé avant de l'envoyer à la montre.
function Test-ApiKey($k) {
    try {
        Invoke-RestMethod 'https://api.anthropic.com/v1/models?limit=1' -Headers @{ 'x-api-key' = $k; 'anthropic-version' = '2023-06-01' } -TimeoutSec 20 | Out-Null
        return 'ok'
    } catch {
        $code = 0
        try { $code = [int]$_.Exception.Response.StatusCode } catch { }
        if ($code -eq 401 -or $code -eq 403) { return 'refusée' }
        if ($code) { return "erreur $code" }
        return 'pas de réseau'
    }
}

# ---------------------------------------------------------------- choix des étapes

Write-Host ''
Write-Host 'WatchClaude : installation et réglages de la montre' -ForegroundColor Cyan
Say '  1. Connexion à la montre (toujours faite)'
Say '  2. Installer / mettre à jour l''appli'
Say '  3. Clé API'
Say '  4. Mémoire importée'
Say '  5. Home Assistant'
$choice = Ask 'Étapes à faire (ex. « 4 » ou « 3 5 » ; Entrée = toutes)' ''
$Chosen = @($choice -split '[\s,;]+' | Where-Object { $_ -match '^[2-5]$' } | ForEach-Object { [int]$_ })
$explicit = $Chosen.Count -gt 0
function Want($n) { return (-not $explicit) -or ($Chosen -contains $n) }

# ---------------------------------------------------------------- 1. connexion à la montre

Step '1. Connexion à la montre'
Say "Sur la montre : Paramètres > Options de développement > Débogage sans fil (activé)."

if (YesNo "Première fois avec cet ordinateur (il faut d'abord appairer) ?" $false) {
    Say 'Sur la montre : Débogage sans fil > Associer un nouvel appareil.'
    $pairAddr = Ask "Adresse:port d'appairage (ex. 192.168.1.20:41235)"
    $pairCode = Ask "Code d'appairage à 6 chiffres"
    $out = AdbRun pair $pairAddr $pairCode
    Say $out.Trim()
    if ($out -notmatch 'Successfully paired') { Fail "L'appairage a échoué. Vérifie l'adresse, le port et le code, puis relance." }
}

# L'IP et le port sont retenus et proposés par défaut (Entrée pour garder).
$last = if (Test-Path $LastFile) { (Get-Content $LastFile -Raw).Trim() } else { '' }
$lastIp = ($last -split ':')[0]
$lastPort = if ($last -match ':(\d+)$') { $Matches[1] } else { '' }
$ip = ''
while (-not $ip) { $ip = Ask "Adresse IP de la montre (écran Débogage sans fil)" $lastIp }
$ip = ($ip -split ':')[0]
$port = ''
while ($port -notmatch '^\d{2,5}$') { $port = Ask 'Port' $lastPort }
$addr = "${ip}:$port"
$out = AdbRun connect $addr
Say $out.Trim()
if ($out -notmatch 'connected to') { Fail "Connexion impossible. La montre et l'ordinateur sont-ils sur le même Wi-Fi ? Le port a-t-il changé ?" }
$Device = $addr
Set-Content -Path $LastFile -Value $addr
$model = Shell 'getprop ro.product.model'
Say "Montre connectée : $model" Green

# ---------------------------------------------------------------- 2. installation

if (Want 2) {
    Step '2. Installation / mise à jour'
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
}

# ---------------------------------------------------------------- 3. clé API

if (Want 3) {
    Step '3. Clé API'
    Say 'WatchClaude parle directement à Claude avec ta clé API Anthropic (console.anthropic.com > API Keys).'
    Say 'Elle est enregistrée chiffrée sur la montre uniquement, jamais sur cet ordinateur.'
    while ($true) {
        $key = Read-Secret 'Colle ta clé API (sk-ant-…). Une nouvelle clé remplace l''ancienne ; rien = garder celle de la montre'
        if (-not $key) { Say 'Clé de la montre conservée.'; break }
        if ($key -notmatch '^sk-ant-[A-Za-z0-9_\-]+$') { Say "Ça ne ressemble pas à une clé API Anthropic (sk-ant-…). Recopie-la." Yellow; continue }
        $check = Test-ApiKey $key
        if ($check -eq 'refusée') { Say "Clé refusée par Anthropic (invalide ou désactivée). Recolle la bonne clé." Yellow; continue }
        if ($check -ne 'ok') {
            Say "Impossible de vérifier la clé ($check)." Yellow
            if (-not (YesNo "L'envoyer quand même à la montre ?" $false)) { continue }
        } else {
            Say 'Clé vérifiée auprès d''Anthropic.' Green
        }
        Send-ToApp @{ api_key = $key }
        $key = $null
        Say 'Clé envoyée à la montre.' Green
        break
    }
}

# ---------------------------------------------------------------- 4. mémoire importée

if (Want 4) {
    Step '4. Mémoire importée'
    Say "La montre peut lire un fichier de mémoire/profil privé (memoire.md dans un dépôt GitHub PRIVÉ),"
    Say "vérifié au plus une fois par heure, et téléchargé seulement s'il a changé."
    if ($explicit -or (YesNo 'Configurer la mémoire importée ?' $false)) {
        $defaultUrl = 'https://api.github.com/repos/Kianouch/WatchClaude-memory/contents/memoire.md'
        $url = Ask 'Adresse du fichier' $defaultUrl
        Say 'Jeton GitHub « fine-grained » : github.com > Settings > Developer settings > Fine-grained tokens >'
        Say 'Resource owner = Kianouch, Repository access = Only select repositories > WatchClaude-memory,'
        Say 'Permissions > Repository > Contents : Read-only.'
        while ($true) {
            $tok = Read-Secret 'Colle le jeton (rien = annuler)'
            if (-not $tok) { Say 'Mémoire importée : rien envoyé.'; break }
            # Vérification depuis le PC : exactement la requête que fera la montre.
            $code = 0
            try {
                $h = @{ 'User-Agent' = 'WatchClaude-install'; Accept = 'application/vnd.github.raw'; Authorization = "Bearer $tok" }
                $r = Invoke-WebRequest $url -Headers $h -UseBasicParsing -TimeoutSec 20
                $code = 200
            } catch {
                try { $code = [int]$_.Exception.Response.StatusCode } catch { }
            }
            if ($code -eq 200) {
                Say "Fichier lu depuis ce PC ($($r.RawContentLength) octets)." Green
                Send-ToApp @{ memory_url = $url; memory_token = $tok }
                $tok = $null
                Say 'Envoyé à la montre : elle télécharge la mémoire maintenant (menu ⋯ > Mémoire > Diagnostic).' Green
                break
            }
            $tok = $null
            switch ($code) {
                401 { Say 'HTTP 401 : jeton refusé (mal copié, expiré ou révoqué).' Yellow }
                403 { Say 'HTTP 403 : le jeton n''a pas la permission Contents : Read-only sur ce dépôt.' Yellow }
                404 {
                    Say 'HTTP 404 : GitHub cache un dépôt privé quand le jeton n''y a pas accès. Causes probables :' Yellow
                    Say '  - le dépôt WatchClaude-memory n''est pas coché dans « Only select repositories » ;' Yellow
                    Say '  - la permission « Contents : Read-only » manque ;' Yellow
                    Say '  - « Resource owner » n''est pas ton compte Kianouch ;' Yellow
                    Say '  - le jeton attend une approbation, ou l''adresse du fichier est fausse.' Yellow
                }
                0 { Say 'Pas de réponse de GitHub (réseau ?).' Yellow }
                default { Say "HTTP $code : erreur inattendue." Yellow }
            }
            if (-not (YesNo 'Réessayer avec un autre jeton ?')) { Say 'Mémoire importée : rien envoyé.'; break }
        }
    }
}

# ---------------------------------------------------------------- 5. Home Assistant

if (Want 5) {
    Step '5. Home Assistant'
    Say "Claude peut piloter ta maison depuis la montre via le serveur MCP de Home Assistant."
    Say "Prérequis dans Home Assistant : Paramètres > Système > IA, carte « Model Context Protocol » > Activer,"
    Say "et une adresse joignable depuis Internet (Home Assistant Cloud / Nabu Casa, ou ton domaine en HTTPS)."
    if ($explicit -or (YesNo 'Configurer Home Assistant ?' $false)) {
        while ($true) {
            $haBase = Ask 'Adresse externe de Home Assistant (ex. https://xxxx.ui.nabu.casa)'
            if (-not $haBase) { break }
            $haBase = $haBase.TrimEnd('/')
            if ($haBase -notmatch '^https://') { Say "Il faut une adresse https:// joignable depuis Internet (pas homeassistant.local)." Yellow; continue }
            $root = ($haBase -replace '/api/mcp.*$', '')
            $mcpUrl = if ($haBase -match '/api/mcp') { $haBase } else { "$root/api/mcp/assist" }
            Say "Profil Home Assistant > Sécurité > Jetons d'accès longue durée > Créer un jeton, puis copie-le."
            $haTok = Read-Secret 'Colle le jeton longue durée'
            if (-not $haTok) { break }
            try {
                Invoke-RestMethod "$root/api/" -Headers @{ Authorization = "Bearer $haTok" } -TimeoutSec 20 | Out-Null
                Say 'Home Assistant répond et accepte le jeton.' Green
            } catch {
                $code = 0
                try { $code = [int]$_.Exception.Response.StatusCode } catch { }
                if ($code -eq 401 -or $code -eq 403) { Say 'Jeton refusé par Home Assistant. Recommence.' Yellow; $haTok = $null; continue }
                Say "Home Assistant ne répond pas depuis ce PC ($(if ($code) { "erreur $code" } else { 'pas de réponse' }))." Yellow
                if (-not (YesNo "Envoyer quand même à la montre ?" $false)) { $haTok = $null; continue }
            }
            Send-ToApp @{ ha_url = $mcpUrl; ha_token = $haTok }
            $haTok = $null
            Say "Home Assistant configuré ($mcpUrl). Menu ⋯ > Home Assistant pour l'activer ou le couper." Green
            break
        }
    }
}

Wake
Shell "am start -n $Activity" | Out-Null
Write-Host ''
Say "C'est prêt. Sur la montre : touche le micro (ou appuie sur la touche choisie) et parle." Green
Say "Pour refaire une seule étape plus tard, relance le script et tape son numéro."
