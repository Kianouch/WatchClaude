# WatchClaude

> Projet personnel, **non officiel**, sans lien avec Anthropic ni Samsung. « Claude » est une marque d'Anthropic.

WatchClaude est une appli Wear OS qui met Claude au poignet, sur la **Samsung Galaxy Watch Ultra 2** (écran rond). Elle est cousine d'[OttoClaude](https://github.com/Kianouch/OttoClaude) (même compilation, mêmes mises à jour intégrées).

## Comment ça marche

- Depuis la 0.4, l'appli parle directement à l'**API Anthropic** avec le SDK Java officiel, avec **ta clé API** (facturée à l'usage sur la Console Anthropic, séparément de l'abonnement claude.ai). Plus de moteur web : appli légère, réponses rapides, peu de batterie.
- Réponses courtes en français, sans mise en forme, adaptées à l'écran rond. **Recherche web** intégrée pour la météo, l'actualité, etc.
- **Modèle au choix** dans le menu : Opus 5.5 (par défaut), Sonnet 5.5, Haiku 5.5 (le moins cher).
- La conversation est gardée tant que l'appli est ouverte ; elle repart de zéro après 30 min sans question.

## Utilisation

| Bouton | Action |
|---|---|
| 🎙️ Micro (orange, au centre) | Dicte ta question ; pendant une réponse : stop ; pendant la lecture : se taire |
| ⌨️ Clavier (à gauche) | Écrire la question |
| ⋯ Menu (à droite) | Nouvelle conversation, questions rapides, modèle, lecture à voix haute, écoute dès l'ouverture, taille du texte, clé API, mises à jour |

La réponse s'affiche pendant que Claude l'écrit, puis la montre vibre. Fais défiler au doigt.

## Clé API

1. Crée une clé sur la [Console Anthropic](https://console.anthropic.com/settings/keys).
2. Le plus simple, depuis l'ordinateur relié en débogage sans fil (voir plus bas) :
   ```
   adb shell am start -n net.kianouch.watchclaude/.MainActivity --es api_key sk-ant-...
   ```
   Sinon : menu ⋯ > Clé API, au clavier de la montre.
3. La clé est chiffrée sur la montre (coffre Android) et n'est jamais dans le dépôt. Le menu n'en affiche que le début et la fin.

## Ouvrir WatchClaude comme un assistant

- **Double appui sur la touche Accueil** (le plus fiable) : Paramètres > Fonctions avancées (ou Boutons et gestes) > Double appui > Ouvrir une appli > WatchClaude. La dictée démarre dès l'ouverture.
- **Appui long** : sur les Galaxy Watch, Samsung ne propose que Bixby ou Gemini (Google Assistant) ; une appli tierce n'y figure normalement pas. WatchClaude se déclare quand même comme appli d'assistance (`ASSIST`, `VOICE_COMMAND`) : si la montre propose un choix d'« appli d'assistance numérique » (Paramètres > Applis > Choisir les applis par défaut), il y apparaîtra.
- **« OK Claude »** : pas possible pour une appli tierce. La détection du mot d'activation est réservée aux assistants intégrés au système (accès au micro basse consommation), et une écoute permanente par l'appli viderait la batterie et serait coupée par Wear OS.

## Installer sur la montre

1. Télécharge `WatchClaude-X.Y.apk` depuis les [releases](https://github.com/Kianouch/WatchClaude/releases).
2. Sur la montre : **Paramètres > À propos de la montre > Informations sur le logiciel**, touche 5 fois **Version du logiciel**.
3. **Options de développement** : active **Débogage ADB** puis **Débogage sans fil** (même Wi-Fi que l'ordinateur), puis **Associer un nouvel appareil**.
4. Sur l'ordinateur :
   ```
   adb pair IP:PORT_ASSOCIATION
   adb connect IP:PORT_DEBOGAGE
   adb install WatchClaude-X.Y.apk
   ```
5. Envoie la clé API (voir plus haut), puis ouvre WatchClaude.

Ensuite, les mises à jour se font depuis l'appli (menu > Mises à jour, ou automatiquement).

## Clé de signature

La compilation lit quatre Secrets du dépôt (Settings > Secrets and variables > Actions) :
`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
WatchClaude a sa propre clé, distincte de celle d'OttoClaude : à conserver précieusement, sans elle plus aucune mise à jour ne s'installe par-dessus l'appli.

## Mises à jour

- Compilation automatique par GitHub Actions à chaque envoi sur `main`, publiée comme release `vX.Y`.
- L'appli vérifie les releases (au retour dans l'appli, et toutes les 3 h en arrière-plan) et propose l'installation.
- Numéro de version : `appVersion` dans `app/build.gradle` ; historique dans `CHANGELOG.md`.
