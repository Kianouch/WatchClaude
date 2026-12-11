# Versions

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
