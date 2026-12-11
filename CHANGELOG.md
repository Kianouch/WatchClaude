# Versions

## 0.16
- **Home Assistant depuis la montre** : Claude pilote ta maison via le serveur MCP officiel de Home Assistant, appelé par l'API Anthropic (connecteur MCP). Adresse externe et jeton longue durée envoyés depuis le PC (`install.ps1`, étape 6, saisie masquée, vérifiés avant envoi), jeton chiffré sur la montre. Menu ⋯ > Home Assistant : activer / couper. Par défaut, seulement les appareils exposés à Assist.
- **Mémoire importée : diagnostic** dans menu ⋯ > Mémoire (adresse, dernière tentative, code HTTP, taille reçue, cause probable) et bouton **Recharger**. Le script vérifie aussi depuis le PC que le fichier est lisible avec le jeton avant de l'envoyer.

## 0.15
- **Retour au 100 % API** (ton choix) : le mode claude.ai et son moteur web sont supprimés, ainsi que tout ce qui servait à la connexion web (cookie, e-mail, code). Appli bien plus légère, **une seule APK** pour toutes les montres. On garde Haiku 5.5 par défaut, l'écoute dans l'appli, la lecture à voix haute, l'assistant par défaut, le Wi-Fi proposé avant une mise à jour.
- **Mémoire de la montre** : « Retiens que… », « Mémorise… », « Souviens-toi que… », « N'oublie pas que… » notent l'information sur la montre (sans appel à l'API). Elle est donnée à Claude au début de chaque conversation. Menu ⋯ > Mémoire : tout voir, oublier un élément, ajouter, tout effacer.
- **Mémoire importée** (facultative) : un fichier privé (profil, préférences, mémoire) lu à une adresse configurée depuis l'ordinateur, par exemple un dépôt GitHub privé avec un jeton en lecture seule. Vérifiée à l'ouverture de l'appli, au plus une fois par heure, téléchargée seulement si elle a changé : pas de tâche de fond, rien sur la batterie.
- **Script `install.ps1`** simplifié : connexion ADB, installation, clé API en saisie masquée, puis mémoire importée si tu veux (jeton en saisie masquée).

## 0.14
- Script `install.ps1` : plus de blocage possible après le collage du cookie. Chaque commande adb a un délai maximal, une ligne de progression s'affiche pendant l'attente de la montre, et un message clair apparaît si la montre ne répond pas.
- Journal de connexion de l'appli plus visible (niveau avertissement), pour que le script le lise sur les montres Samsung.

## 0.13
- **Connexion par le cookie du navigateur** : le script `install.ps1` propose de coller la valeur du cookie `sessionKey` de claude.ai copiée depuis Firefox (F12 > Stockage > Cookies). L'appli la pose dans son moteur et recharge claude.ai : connecté, sans mail ni code. Extra adb : `--es login_cookie`.
- **Connexion par e-mail fiabilisée** : le bouton « Continuer avec l'e-mail » est bien visé (jamais « Continuer avec Google »), et la saisie passe par les événements que la page attend.
- **Le script montre ce qui se passe sur la montre** : e-mail reçu par la page, rempli, envoyé, écran du code, message d'erreur de claude.ai, vérification anti-robot, connecté.
- L'allègement ne touche plus jamais la connexion ni les vérifications anti-robot (Cloudflare, Google).

## 0.12
- **Installation et connexion depuis l'ordinateur** : script Windows `install.ps1` (une ligne à coller dans PowerShell, voir « Installer sur la montre »). Il connecte la montre par ADB, télécharge et installe la bonne version, puis fait la connexion claude.ai : e-mail tapé sur l'ordinateur, code (ou lien) du mail collé sur l'ordinateur. Rien à taper sur la montre.
- L'appli accepte `--es login_email`, `--es login_code` et `--es login_url` envoyés par adb.
- **Encore moins de chauffe** : la page claude.ai ne fait plus aucun travail quand l'appli est cachée ou au repos, et elle est fermée 30 secondes après le passage en arrière-plan (au lieu de 2 minutes), sauf pendant une réponse ou une connexion en cours.

## 0.11
- **Tout allégé pour que la montre reste fluide en mode claude.ai** :
  - la page claude.ai ne s'affiche et ne tourne à pleine vitesse que quand on en a besoin (vue complète, réponse en cours, premier chargement) ; le reste du temps elle est cachée et en veille ;
  - plus d'images, de vidéos, de polices téléchargées ni de pisteurs (statistiques, publicité) : seul le texte est chargé ;
  - plus d'animations ni d'effets de flou dans la page ;
  - moteur réglé pour la montre : un seul onglet en mode mobile, moins de processus en mémoire, pas de listes de sécurité à télécharger ;
  - l'écran rond s'affiche tout de suite, claude.ai démarre juste après ;
  - après 2 minutes en arrière-plan, claude.ai est fermé pour libérer la mémoire (la conversation reprend à la réouverture).

## 0.10
- **Correction : impossible de taper son e-mail sur la page de connexion claude.ai.** La page reçoit maintenant le focus du clavier de la montre quand on touche un champ.
- **Bouton ⌨ dans la vue claude.ai** (à gauche du ←) : saisie native de la montre (clavier, dictée), le texte est placé dans le champ de la page puis validé. Sert pour l'e-mail, puis pour le code reçu par mail.
- **« Continuer avec Google »** : les pages de connexion Google s'ouvrent maintenant dans l'appli au lieu de ne rien faire (Google peut toutefois refuser une connexion depuis un navigateur intégré ; dans ce cas, passe par l'e-mail et le code).

## 0.9
- **Mode claude.ai (par défaut)** : WatchClaude repasse par ton compte claude.ai (moteur Firefox embarqué, comme OttoClaude) et sait donc tout ce que sait ton Claude : mémoire, historique, projets, connecteurs. Tout en gardant la nouvelle interface : écoute dans l'appli, lecture à voix haute, assistant par défaut. Première fois : connexion sur la page claude.ai (« Continuer avec l'e-mail »).
- **Mode API** toujours disponible : menu ⋯ > Mode (clé API, modèle au choix).
- Menu ⋯ > Voir claude.ai : la vraie page (connexion, historique), bouton ← pour revenir.
- **Mises à jour : proposition d'activer le Wi-Fi** si la montre n'y est pas (l'APK pèse une centaine de Mo). Android ne laisse pas une appli l'allumer elle-même : le réglage Wi-Fi s'ouvre et la mise à jour reprend toute seule une fois connecté. Désactivable : menu > Proposer le Wi-Fi.
- Retour aux **APK par processeur** : `armeabi-v7a` (32 bits, Galaxy Watch Ultra 2) et `arm64-v8a` ; la mise à jour intégrée choisit la bonne.

## 0.8
- **Assistant par défaut** : au démarrage, tant que WatchClaude n'est pas l'assistant de la montre, il propose de le devenir (Oui / Plus tard / Ne plus demander). « Oui » demande le rôle à Android, ou ouvre le réglage des applis par défaut si la montre ne permet pas la demande directe.
- Même réglage dans le menu ⋯ > Assistant par défaut.

## 0.7
- **Vrai assistant vocal** : plus de grand écran Google pour la dictée. WatchClaude écoute lui-même : « Je t'écoute… », ta phrase s'affiche en direct sur l'écran rond, le bouton micro bat au rythme de ta voix, et la question part toute seule quand tu te tais (ou touche le micro pour l'envoyer tout de suite).
- **Réponses lues à voix haute** par défaut (voix française de la montre) ; désactivable dans le menu > Lecture à voix haute.
- Si la montre ne propose pas la reconnaissance vocale aux applis, retour automatique à l'écran de dictée du système.

## 0.6
- **Correction : erreur 400 à la 2e question** (« Invalid `signature` in `thinking` block »). Le message système changeait à chaque minute (il contenait l'heure), ce qui invalidait la réflexion de Claude gardée dans l'historique. Il est maintenant figé pour toute la conversation, l'heure part avec chaque question, et un bloc de réflexion qui ne correspond plus (changement de modèle…) est simplement écarté.
- Si l'API refuse quand même l'historique, la question est reposée dans une conversation neuve.
- Messages d'erreur raccourcis pour l'écran rond.

## 0.5
- **Haiku 5.5 par défaut** : le modèle le plus rapide et le moins cher. Opus 5.5 et Sonnet 5.5 restent au choix dans le menu > Modèle (un choix déjà fait dans le menu est conservé).

## 0.4
- **Passage à l'API Anthropic** : plus de moteur web ni de claude.ai dans l'appli. Appli bien plus légère, réponses plus rapides, moins de batterie.
- **Clé API** : saisie une fois (depuis l'ordinateur avec adb, ou au clavier de la montre), gardée chiffrée sur la montre (coffre Android). Jamais dans le dépôt.
- **Choix du modèle** dans le menu : Opus 5.5 (par défaut), Sonnet 5.5, Haiku 5.5.
- **Recherche web** intégrée (météo, actualité…), réponses courtes sans mise en forme, en français.
- **Ouverture en mode assistant** : WatchClaude se déclare comme appli d'assistance ; ouverte ainsi (ou depuis le double appui d'une touche), la dictée démarre tout de suite. Réglable : menu > Écoute dès l'ouverture.
- La conversation repart de zéro après 30 min sans question (ou menu > Nouvelle conversation).
- Une seule APK (plus besoin de choisir 32 / 64 bits).

## 0.3
- **Une APK par type de processeur**, deux fois plus légère : `armeabi-v7a` (32 bits, Galaxy Watch Ultra 2) et `arm64-v8a` (64 bits).
- La mise à jour intégrée choisit toute seule l'APK qui correspond à la montre.

## 0.2
- **S'installe enfin sur la Galaxy Watch Ultra 2** : l'APK contient aussi la version 32 bits (armeabi-v7a) du moteur, celle qu'utilise la montre. La 0.1 était refusée avec « INSTALL_FAILED_NO_MATCHING_ABIS ».

## 0.1
- Première version, sur le modèle d'OttoClaude : claude.ai dans le moteur Firefox (GeckoView) embarqué, avec ton compte.
- **Interface ronde** pour la Galaxy Watch Ultra 2 : gros bouton micro, clavier, menu ; la réponse s'affiche en gros et défile au doigt (ou à la couronne).
- **Dictée** : le bouton micro ouvre la reconnaissance vocale de la montre (français), la question part directement dans claude.ai.
- **Réponse en direct** pendant que Claude écrit, petite vibration quand elle est terminée ; l'écran reste allumé pendant l'attente. Le bouton micro devient « stop » pendant la réponse.
- **Réponses courtes** (activé par défaut) : une consigne « réponds brièvement » est ajoutée à la question (elle n'est pas affichée sur la montre).
- Menu ⋯ : nouvelle conversation, questions rapides (modifiables), lecture à voix haute, taille du texte, vue complète de claude.ai, mode vocal de claude.ai (essai), mises à jour.
- **Connexion** : la première fois, la page de connexion de claude.ai s'affiche ; « Continuer avec l'e-mail » puis le code reçu. Retour automatique à l'interface ronde une fois connecté.
- Rouvre la dernière conversation au lancement ; pas de réseau : nouvel essai toutes les 5 s.
- Mise à jour intégrée depuis les releases GitHub (comme OttoClaude).
