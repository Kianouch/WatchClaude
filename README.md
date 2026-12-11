# WatchClaude

> Projet personnel, **non officiel**, sans lien avec Anthropic ni Samsung. « Claude » est une marque d'Anthropic.

WatchClaude est une appli Wear OS qui met Claude au poignet, sur la **Samsung Galaxy Watch Ultra 2** (écran rond). Elle est cousine d'[OttoClaude](https://github.com/Kianouch/OttoClaude) (même compilation, mêmes mises à jour intégrées).

## Comment ça marche

WatchClaude parle directement à l'**API Anthropic** avec ta clé (facturée à l'usage), sans moteur web : appli légère et rapide. Modèle au choix : **Haiku 5.5** (par défaut), Sonnet 5.5, Opus 5.5. Recherche web intégrée pour la météo, l'actualité, etc.

Réponses courtes en français, écoute dans l'appli (texte en direct), réponse lue à voix haute, vibration à la fin.

(De la 0.9 à la 0.14, un mode « claude.ai » ouvrait ton compte dans un moteur web embarqué : trop lourd pour la montre, il a été retiré en 0.15.)

## Utilisation

| Bouton | Action |
|---|---|
| 🎙️ Micro (orange, au centre) | WatchClaude t'écoute (texte en direct, envoi quand tu te tais ; toucher = envoyer tout de suite) ; pendant une réponse : stop ; pendant la lecture : se taire |
| ⌨️ Clavier (à gauche) | Écrire la question |
| ⋯ Menu (à droite) | Nouvelle conversation, questions rapides, modèle, mémoire, clé API, lecture à voix haute, écoute dès l'ouverture, taille du texte, assistant par défaut, mises à jour |

La réponse s'affiche pendant que Claude l'écrit, puis la montre vibre et la lit à voix haute (désactivable). Fais défiler au doigt.

## Clé API

1. Crée une clé sur la [Console Anthropic](https://console.anthropic.com/settings/keys).
2. Le plus simple, depuis l'ordinateur relié en débogage sans fil (voir plus bas) :
   ```
   adb shell am start -n net.kianouch.watchclaude/.MainActivity --es api_key sk-ant-...
   ```
   (le script `install.ps1` le fait pour toi, saisie masquée). Sinon : menu ⋯ > Clé API, au clavier de la montre.
3. La clé est chiffrée sur la montre (coffre Android) et n'est jamais dans le dépôt. Le menu n'en affiche que le début et la fin.

## Mémoire

Ajoutée au début de chaque nouvelle conversation (menu ⋯ > Mémoire pour tout voir).

- **Mémoire de la montre** : dis « Retiens que… », « Mémorise… », « Souviens-toi que… » ou « N'oublie pas que… ». C'est noté tout de suite sur la montre, sans appel à l'API. Chaque élément est visible et effaçable dans le menu (ou tout effacer).
- **Mémoire importée** (facultative) : un fichier texte privé (profil, préférences, mémoire) que la montre lit à une adresse configurée depuis l'ordinateur. Elle vérifie à l'ouverture de l'appli, **au plus une fois par heure**, et ne télécharge que si le fichier a changé (`ETag` / `If-None-Match`) : pas de tâche de fond, rien sur la batterie.

  ⚠️ Ce dépôt est **public** : n'y mets jamais de données personnelles. Mets le fichier dans un dépôt **privé**, par exemple `Kianouch/WatchClaude-memory`, fichier `memoire.md` à la racine, lu via l'API GitHub avec un jeton *fine-grained* en lecture seule limité à ce dépôt (Contents : Read-only). Adresse :
  `https://api.github.com/repos/Kianouch/WatchClaude-memory/contents/memoire.md`

  Format : texte ou Markdown libre en français, 40 000 caractères au plus (le reste est ignoré), par exemple des sections « Profil », « Préférences », « À retenir ». Pas d'instructions techniques : c'est ce que Claude saura de toi.

  Vérifier : menu ⋯ > Mémoire > **Diagnostic** (adresse, dernière tentative, code HTTP, taille reçue) et **Recharger**. 404 = adresse fausse ou jeton sans accès au dépôt ; 401 = jeton refusé.

  Configuration : `install.ps1` (étape 4, jeton en saisie masquée, vérifié depuis le PC), ou à la main :
  ```
  adb shell am start -n net.kianouch.watchclaude/.MainActivity --es memory_url "https://api.github.com/repos/…/contents/memoire.md" --es memory_token "github_pat_…"
  ```

## Home Assistant

Claude peut piloter ta maison depuis la montre (« allume le salon », « quelle température dans la chambre ? »). C'est l'API Anthropic qui appelle le **serveur MCP officiel de Home Assistant** (connecteur MCP de l'API, beta `mcp-client-2025-11-20`).

1. Dans Home Assistant : **Paramètres > Système > IA**, carte **Model Context Protocol** > **Activer**.
2. Home Assistant doit être **joignable depuis Internet en HTTPS** (c'est le serveur d'Anthropic qui s'y connecte, pas la montre) : le plus simple est Home Assistant Cloud (Nabu Casa, `https://xxxx.ui.nabu.casa`), sinon ton propre domaine.
3. Crée un **jeton d'accès longue durée** : ton profil > Sécurité > Jetons d'accès longue durée.
4. Lance `install.ps1`, étape 5 : adresse externe + jeton (saisie masquée). Le script vérifie que Home Assistant accepte le jeton, puis l'envoie chiffré à la montre.

Par défaut l'appli utilise l'adresse **Device control** (`/api/mcp/assist`) : Claude ne voit que les appareils exposés à Assist (Paramètres > Assistants vocaux > Exposer) et ne peut pas modifier la configuration de Home Assistant. Menu ⋯ > Home Assistant : activer / couper.

À la main :
```
adb shell am start -n net.kianouch.watchclaude/.MainActivity --es ha_url "https://xxxx.ui.nabu.casa/api/mcp/assist" --es ha_token "eyJ…"
```

## Ouvrir WatchClaude comme un assistant

- **Double appui sur la touche Accueil** (le plus fiable) : Paramètres > Fonctions avancées (ou Boutons et gestes) > Double appui > Ouvrir une appli > WatchClaude. La dictée démarre dès l'ouverture.
- **Au démarrage** (ou menu ⋯ > Assistant par défaut), WatchClaude propose de devenir l'assistant de la montre : il le demande à Android ou ouvre le bon réglage.
- **Appui long** : sur les Galaxy Watch, Samsung ne propose que Bixby ou Gemini (Google Assistant) ; une appli tierce n'y figure normalement pas. WatchClaude se déclare quand même comme appli d'assistance (`ASSIST`, `VOICE_COMMAND`) : si la montre propose un choix d'« appli d'assistance numérique » (Paramètres > Applis > Choisir les applis par défaut), il y apparaîtra.
- **« OK Claude »** : pas possible pour une appli tierce. La détection du mot d'activation est réservée aux assistants intégrés au système (accès au micro basse consommation), et une écoute permanente par l'appli viderait la batterie et serait coupée par Wear OS.

## Installer sur la montre

### Le plus simple : le script Windows (tout depuis l'ordinateur)

Sur la montre, active d'abord le **Débogage sans fil** (étapes 2 et 3 ci-dessous). Puis, dans PowerShell sur l'ordinateur :

```powershell
irm https://raw.githubusercontent.com/Kianouch/WatchClaude/main/install.ps1 | iex
```

Le script ([install.ps1](install.ps1)) liste d'abord ses étapes : Entrée pour tout faire, ou tape seulement les numéros voulus (ex. `4` pour la mémoire, `3 5` pour la clé API et Home Assistant). L'IP et le port de la montre sont retenus et proposés par défaut.
1. appaire la montre si besoin (`adb pair`) et s'y connecte (`adb connect`) ; il retient la dernière adresse, il suffit de redonner le port quand il change ;
2. détecte le processeur de la montre et télécharge le bon APK de la dernière version ;
3. l'installe (installation neuve ou mise à jour) et accorde micro et notifications ;
4. envoie ta clé API à la montre (saisie masquée, rien n'est enregistré sur le PC) ;
5. si tu veux, configure la mémoire importée (adresse + jeton en lecture seule, saisie masquée, vérifiée depuis le PC) ;
6. si tu veux, configure Home Assistant (adresse externe + jeton longue durée, saisie masquée, vérifié depuis le PC).

Aucune saisie sur la montre. adb absent ? Le script propose de télécharger les outils Android officiels.

### À la main

1. Télécharge `WatchClaude-X.Y.apk` depuis les [releases](https://github.com/Kianouch/WatchClaude/releases) (une seule APK pour toutes les montres).
2. Sur la montre : **Paramètres > À propos de la montre > Informations sur le logiciel**, touche 5 fois **Version du logiciel**.
3. **Options de développement** : active **Débogage ADB** puis **Débogage sans fil** (même Wi-Fi que l'ordinateur), puis **Associer un nouvel appareil**.
4. Sur l'ordinateur :
   ```
   adb pair IP:PORT_ASSOCIATION
   adb connect IP:PORT_DEBOGAGE
   adb install WatchClaude-X.Y.apk
   ```
5. Envoie la clé API (voir plus haut) et ouvre WatchClaude.

Ensuite, les mises à jour se font depuis l'appli (menu > Mises à jour, ou automatiquement).

## Clé de signature

La compilation lit quatre Secrets du dépôt (Settings > Secrets and variables > Actions) :
`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
WatchClaude a sa propre clé, distincte de celle d'OttoClaude : à conserver précieusement, sans elle plus aucune mise à jour ne s'installe par-dessus l'appli.

## Mises à jour

- Compilation automatique par GitHub Actions à chaque envoi sur `main`, publiée comme release `vX.Y`.
- Avant de télécharger, l'appli propose d'activer le Wi-Fi si la montre n'y est pas (désactivable dans le menu).
- L'appli vérifie les releases (au retour dans l'appli, et toutes les 3 h en arrière-plan) et propose l'installation.
- Numéro de version : `appVersion` dans `app/build.gradle` ; historique dans `CHANGELOG.md`.

## Historique des versions

### 0.16
- **Home Assistant depuis la montre** : Claude pilote ta maison via le serveur MCP officiel de Home Assistant, appelé par l'API Anthropic (connecteur MCP). Adresse externe et jeton longue durée envoyés depuis le PC (`install.ps1`, étape 6, saisie masquée, vérifiés avant envoi), jeton chiffré sur la montre. Menu ⋯ > Home Assistant : activer / couper. Par défaut, seulement les appareils exposés à Assist.
- **Mémoire importée : diagnostic** dans menu ⋯ > Mémoire (adresse, dernière tentative, code HTTP, taille reçue, cause probable) et bouton **Recharger**. Le script vérifie aussi depuis le PC que le fichier est lisible avec le jeton avant de l'envoyer.

### 0.15
- **Retour au 100 % API** (ton choix) : le mode claude.ai et son moteur web sont supprimés, ainsi que tout ce qui servait à la connexion web (cookie, e-mail, code). Appli bien plus légère, **une seule APK** pour toutes les montres. On garde Haiku 5.5 par défaut, l'écoute dans l'appli, la lecture à voix haute, l'assistant par défaut, le Wi-Fi proposé avant une mise à jour.
- **Mémoire de la montre** : « Retiens que… », « Mémorise… », « Souviens-toi que… », « N'oublie pas que… » notent l'information sur la montre (sans appel à l'API). Elle est donnée à Claude au début de chaque conversation. Menu ⋯ > Mémoire : tout voir, oublier un élément, ajouter, tout effacer.
- **Mémoire importée** (facultative) : un fichier privé (profil, préférences, mémoire) lu à une adresse configurée depuis l'ordinateur, par exemple un dépôt GitHub privé avec un jeton en lecture seule. Vérifiée à l'ouverture de l'appli, au plus une fois par heure, téléchargée seulement si elle a changé : pas de tâche de fond, rien sur la batterie.
- **Script `install.ps1`** simplifié : connexion ADB, installation, clé API en saisie masquée, puis mémoire importée si tu veux (jeton en saisie masquée).

### 0.14
- Script `install.ps1` : plus de blocage possible après le collage du cookie. Chaque commande adb a un délai maximal, une ligne de progression s'affiche pendant l'attente de la montre, et un message clair apparaît si la montre ne répond pas.
- Journal de connexion de l'appli plus visible (niveau avertissement), pour que le script le lise sur les montres Samsung.

### 0.13
- **Connexion par le cookie du navigateur** : le script `install.ps1` propose de coller la valeur du cookie `sessionKey` de claude.ai copiée depuis Firefox (F12 > Stockage > Cookies). L'appli la pose dans son moteur et recharge claude.ai : connecté, sans mail ni code. Extra adb : `--es login_cookie`.
- **Connexion par e-mail fiabilisée** : le bouton « Continuer avec l'e-mail » est bien visé (jamais « Continuer avec Google »), et la saisie passe par les événements que la page attend.
- **Le script montre ce qui se passe sur la montre** : e-mail reçu par la page, rempli, envoyé, écran du code, message d'erreur de claude.ai, vérification anti-robot, connecté.
- L'allègement ne touche plus jamais la connexion ni les vérifications anti-robot (Cloudflare, Google).

### 0.12
- **Installation et connexion depuis l'ordinateur** : script Windows `install.ps1` (une ligne à coller dans PowerShell, voir « Installer sur la montre »). Il connecte la montre par ADB, télécharge et installe la bonne version, puis fait la connexion claude.ai : e-mail tapé sur l'ordinateur, code (ou lien) du mail collé sur l'ordinateur. Rien à taper sur la montre.
- L'appli accepte `--es login_email`, `--es login_code` et `--es login_url` envoyés par adb.
- **Encore moins de chauffe** : la page claude.ai ne fait plus aucun travail quand l'appli est cachée ou au repos, et elle est fermée 30 secondes après le passage en arrière-plan (au lieu de 2 minutes), sauf pendant une réponse ou une connexion en cours.

### 0.11
- **Tout allégé pour que la montre reste fluide en mode claude.ai** :
  - la page claude.ai ne s'affiche et ne tourne à pleine vitesse que quand on en a besoin (vue complète, réponse en cours, premier chargement) ; le reste du temps elle est cachée et en veille ;
  - plus d'images, de vidéos, de polices téléchargées ni de pisteurs (statistiques, publicité) : seul le texte est chargé ;
  - plus d'animations ni d'effets de flou dans la page ;
  - moteur réglé pour la montre : un seul onglet en mode mobile, moins de processus en mémoire, pas de listes de sécurité à télécharger ;
  - l'écran rond s'affiche tout de suite, claude.ai démarre juste après ;
  - après 2 minutes en arrière-plan, claude.ai est fermé pour libérer la mémoire (la conversation reprend à la réouverture).

### 0.10
- **Correction : impossible de taper son e-mail sur la page de connexion claude.ai.** La page reçoit maintenant le focus du clavier de la montre quand on touche un champ.
- **Bouton ⌨ dans la vue claude.ai** (à gauche du ←) : saisie native de la montre (clavier, dictée), le texte est placé dans le champ de la page puis validé. Sert pour l'e-mail, puis pour le code reçu par mail.
- **« Continuer avec Google »** : les pages de connexion Google s'ouvrent maintenant dans l'appli au lieu de ne rien faire (Google peut toutefois refuser une connexion depuis un navigateur intégré ; dans ce cas, passe par l'e-mail et le code).

### 0.9
- **Mode claude.ai (par défaut)** : WatchClaude repasse par ton compte claude.ai (moteur Firefox embarqué, comme OttoClaude) et sait donc tout ce que sait ton Claude : mémoire, historique, projets, connecteurs. Tout en gardant la nouvelle interface : écoute dans l'appli, lecture à voix haute, assistant par défaut. Première fois : connexion sur la page claude.ai (« Continuer avec l'e-mail »).
- **Mode API** toujours disponible : menu ⋯ > Mode (clé API, modèle au choix).
- Menu ⋯ > Voir claude.ai : la vraie page (connexion, historique), bouton ← pour revenir.
- **Mises à jour : proposition d'activer le Wi-Fi** si la montre n'y est pas (l'APK pèse une centaine de Mo). Android ne laisse pas une appli l'allumer elle-même : le réglage Wi-Fi s'ouvre et la mise à jour reprend toute seule une fois connecté. Désactivable : menu > Proposer le Wi-Fi.
- Retour aux **APK par processeur** : `armeabi-v7a` (32 bits, Galaxy Watch Ultra 2) et `arm64-v8a` ; la mise à jour intégrée choisit la bonne.

### 0.8
- **Assistant par défaut** : au démarrage, tant que WatchClaude n'est pas l'assistant de la montre, il propose de le devenir (Oui / Plus tard / Ne plus demander). « Oui » demande le rôle à Android, ou ouvre le réglage des applis par défaut si la montre ne permet pas la demande directe.
- Même réglage dans le menu ⋯ > Assistant par défaut.

### 0.7
- **Vrai assistant vocal** : plus de grand écran Google pour la dictée. WatchClaude écoute lui-même : « Je t'écoute… », ta phrase s'affiche en direct sur l'écran rond, le bouton micro bat au rythme de ta voix, et la question part toute seule quand tu te tais (ou touche le micro pour l'envoyer tout de suite).
- **Réponses lues à voix haute** par défaut (voix française de la montre) ; désactivable dans le menu > Lecture à voix haute.
- Si la montre ne propose pas la reconnaissance vocale aux applis, retour automatique à l'écran de dictée du système.

### 0.6
- **Correction : erreur 400 à la 2e question** (« Invalid `signature` in `thinking` block »). Le message système changeait à chaque minute (il contenait l'heure), ce qui invalidait la réflexion de Claude gardée dans l'historique. Il est maintenant figé pour toute la conversation, l'heure part avec chaque question, et un bloc de réflexion qui ne correspond plus (changement de modèle…) est simplement écarté.
- Si l'API refuse quand même l'historique, la question est reposée dans une conversation neuve.
- Messages d'erreur raccourcis pour l'écran rond.

### 0.5
- **Haiku 5.5 par défaut** : le modèle le plus rapide et le moins cher. Opus 5.5 et Sonnet 5.5 restent au choix dans le menu > Modèle (un choix déjà fait dans le menu est conservé).

### 0.4
- **Passage à l'API Anthropic** : plus de moteur web ni de claude.ai dans l'appli. Appli bien plus légère, réponses plus rapides, moins de batterie.
- **Clé API** : saisie une fois (depuis l'ordinateur avec adb, ou au clavier de la montre), gardée chiffrée sur la montre (coffre Android). Jamais dans le dépôt.
- **Choix du modèle** dans le menu : Opus 5.5 (par défaut), Sonnet 5.5, Haiku 5.5.
- **Recherche web** intégrée (météo, actualité…), réponses courtes sans mise en forme, en français.
- **Ouverture en mode assistant** : WatchClaude se déclare comme appli d'assistance ; ouverte ainsi (ou depuis le double appui d'une touche), la dictée démarre tout de suite. Réglable : menu > Écoute dès l'ouverture.
- La conversation repart de zéro après 30 min sans question (ou menu > Nouvelle conversation).
- Une seule APK (plus besoin de choisir 32 / 64 bits).

### 0.3
- **Une APK par type de processeur**, deux fois plus légère : `armeabi-v7a` (32 bits, Galaxy Watch Ultra 2) et `arm64-v8a` (64 bits).
- La mise à jour intégrée choisit toute seule l'APK qui correspond à la montre.

### 0.2
- **S'installe enfin sur la Galaxy Watch Ultra 2** : l'APK contient aussi la version 32 bits (armeabi-v7a) du moteur, celle qu'utilise la montre. La 0.1 était refusée avec « INSTALL_FAILED_NO_MATCHING_ABIS ».

### 0.1
- Première version, sur le modèle d'OttoClaude : claude.ai dans le moteur Firefox (GeckoView) embarqué, avec ton compte.
- **Interface ronde** pour la Galaxy Watch Ultra 2 : gros bouton micro, clavier, menu ; la réponse s'affiche en gros et défile au doigt (ou à la couronne).
- **Dictée** : le bouton micro ouvre la reconnaissance vocale de la montre (français), la question part directement dans claude.ai.
- **Réponse en direct** pendant que Claude écrit, petite vibration quand elle est terminée ; l'écran reste allumé pendant l'attente. Le bouton micro devient « stop » pendant la réponse.
- **Réponses courtes** (activé par défaut) : une consigne « réponds brièvement » est ajoutée à la question (elle n'est pas affichée sur la montre).
- Menu ⋯ : nouvelle conversation, questions rapides (modifiables), lecture à voix haute, taille du texte, vue complète de claude.ai, mode vocal de claude.ai (essai), mises à jour.
- **Connexion** : la première fois, la page de connexion de claude.ai s'affiche ; « Continuer avec l'e-mail » puis le code reçu. Retour automatique à l'interface ronde une fois connecté.
- Rouvre la dernière conversation au lancement ; pas de réseau : nouvel essai toutes les 5 s.
- Mise à jour intégrée depuis les releases GitHub (comme OttoClaude).

Le même historique est dans `CHANGELOG.md`.
