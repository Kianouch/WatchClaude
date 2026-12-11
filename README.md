# WatchClaude

> Projet personnel, **non officiel**, sans lien avec Anthropic ni Samsung. « Claude » est une marque d'Anthropic.

WatchClaude est une appli Wear OS qui met claude.ai au poignet, sur la **Samsung Galaxy Watch Ultra 2** (écran rond), avec ton compte claude.ai. C'est le même principe qu'[OttoClaude](https://github.com/Kianouch/OttoClaude) pour la voiture.

## Comment ça marche

- L'appli embarque son propre moteur web à jour (**GeckoView**, celui de Firefox) et y ouvre claude.ai, connecté à ton compte. Pas de clé d'API : ce sont tes conversations claude.ai habituelles, que tu retrouves ensuite sur le téléphone et l'ordinateur.
- Par-dessus, une **interface ronde** faite pour la montre. Un petit module interne (extension GeckoView limitée à claude.ai) tape ta question dans claude.ai, l'envoie, et renvoie la réponse à l'écran de la montre.
- **Seul claude.ai** s'ouvre dans l'appli, en HTTPS uniquement.

Pourquoi pas simplement le navigateur de la montre ? claude.ai n'y est pas utilisable sur un écran de 1,5 pouce, et la dictée n'y passe pas (même constat qu'avec la box de la voiture).

## Utilisation

| Bouton | Action |
|---|---|
| 🎙️ Micro (orange, au centre) | Dicte ta question ; pendant une réponse : stop ; pendant la lecture : se taire |
| ⌨️ Clavier (à gauche) | Écrire la question |
| ⋯ Menu (à droite) | Nouvelle conversation, questions rapides, lecture à voix haute, réponses courtes, taille du texte, voir claude.ai, mode vocal (essai), mises à jour |

- La réponse s'affiche pendant que Claude l'écrit, puis la montre vibre. Fais défiler au doigt.
- **Réponses courtes** (par défaut) : la question est envoyée avec « Réponds brièvement : je lis sur l'écran rond d'une montre ». Désactivable dans le menu.
- **Bouton retour** : depuis la vue complète, revient à l'interface ronde ; sinon, met l'appli de côté (elle reste ouverte et répond plus vite la fois suivante).

## Installer sur la montre

Wear OS n'installe pas une APK téléchargée depuis la montre : il faut l'envoyer une fois depuis un ordinateur (ou un téléphone), par le **débogage sans fil**. Ensuite, les mises à jour se font depuis l'appli.

1. Télécharge l'APK depuis les [releases](https://github.com/Kianouch/WatchClaude/releases) : `WatchClaude-X.Y-armeabi-v7a.apk` (32 bits) pour la Galaxy Watch Ultra 2, `WatchClaude-X.Y-arm64-v8a.apk` (64 bits) pour une montre en 64 bits. Pour savoir : `adb shell getprop ro.product.cpu.abilist`, le premier de la liste l'emporte.
2. Sur la montre : **Paramètres > À propos de la montre > Informations sur le logiciel**, touche 5 fois **Version du logiciel** : les « Options de développement » apparaissent.
3. **Paramètres > Options de développement** : active **Débogage ADB** puis **Débogage sans fil** (montre et ordinateur sur le même Wi-Fi). Touche **Associer un nouvel appareil** : la montre affiche une adresse `IP:port` et un code.
4. Sur l'ordinateur, avec les [outils ADB](https://developer.android.com/tools/releases/platform-tools) :
   ```
   adb pair IP:PORT_ASSOCIATION        (saisir le code affiché)
   adb connect IP:PORT_DEBOGAGE        (l'adresse affichée sur l'écran « Débogage sans fil »)
   adb install WatchClaude-X.Y-armeabi-v7a.apk
   ```
   Sans ordinateur : une appli Android comme « Bugjaeger » ou « Easy Fire Tools » sur le téléphone fait la même chose.
5. Ouvre **WatchClaude** dans la liste des applis de la montre. La première fois : **Continuer avec l'e-mail**, puis saisis le code reçu par e-mail (la connexion Google est souvent bloquée dans les applis).
6. Tu peux ensuite désactiver le débogage ADB (il consomme de la batterie).

## Clé de signature

Comme OttoClaude, la compilation lit quatre Secrets du dépôt (Settings > Secrets and variables > Actions) :
`KEYSTORE_BASE64` (le fichier .jks encodé en base64), `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
Sans eux, la compilation s'arrête avec « Secret KEYSTORE_BASE64 manquant ». WatchClaude a sa propre clé, distincte de celle d'OttoClaude : à conserver précieusement, sans elle plus aucune mise à jour ne s'installe par-dessus l'appli.

## Mises à jour

- Compilation automatique par GitHub Actions à chaque envoi sur `main`, publiée comme release `vX.Y`.
- L'appli vérifie les releases (au retour dans l'appli, et toutes les 3 h en arrière-plan) et propose l'installation. Le dépôt doit être **public** pour cela.
- Android n'installe une mise à jour que si elle est signée avec la même clé.
- Numéro de version : `appVersion` dans `app/build.gradle` ; historique dans `CHANGELOG.md`.

## Limites connues

- Le moteur web embarqué alourdit l'appli (environ 90 Mo) et consomme plus de batterie qu'une appli de montre classique : l'écran ne reste allumé que pendant l'attente d'une réponse.
- L'appli lit la page de claude.ai : si Anthropic change sa page, l'envoi ou la lecture de la réponse peut casser. En secours, la question passe par une nouvelle conversation (`claude.ai/new?q=…`), et **Menu > Voir claude.ai** montre toujours la vraie page.
- Le **mode vocal** de claude.ai sur la montre est un essai : il dépend du micro et du haut-parleur de la montre dans le moteur web.
