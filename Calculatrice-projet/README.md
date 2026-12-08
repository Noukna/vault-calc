# Calculatrice (coffre chiffré caché)

Appli Android qui se présente comme une calculatrice normale. Sans coffre, "=" calcule comme d'habitude.

## Utilisation

- **Premier usage** : tapez un code d'au moins **8 chiffres** (jusqu'à 20) puis `=`. Ce code devient votre code d'accès et le coffre s'ouvre (un écran affiche le code une seule fois : notez-le).
- **Ensuite** : tapez votre code puis `=` pour ouvrir le coffre. Un mauvais code se comporte comme un simple nombre dans la calculatrice (aucun message).
- Dans le coffre : dossiers, import de tous types de fichiers (chiffrés), lecture directe (vidéo/audio en flux avec avance/recul, images, PDF, texte), export, déplacement, renommage, suppression, tri, filtre, recherche, sélection multiple.
- Réglages : verrouillage automatique, suppression des originaux, changement de code, sauvegarde/restauration.

## Compiler sur GitHub (sans Android Studio)

1. Sur github.com : **New repository** > nom `calculatrice` > **Private** (important, voir plus bas) > Create.
2. Décompressez le zip sur votre PC. Dans le dépôt : **uploading an existing file** > glissez TOUT le contenu du dossier décompressé (pas le zip) > **Commit changes**.
3. Vérifiez que le fichier `.github/workflows/build.yml` est bien présent dans le dépôt. S'il manque : **Add file > Create new file**, nom `.github/workflows/build.yml`, collez le contenu du fichier fourni, commit.
4. Onglet **Actions** > run "Build APK" (il se lance tout seul, ou bouton **Run workflow**). Durée : 5 à 10 min.
5. Quand il est vert : cliquez sur le run > section **Artifacts** en bas > **Calculatrice-APK** > décompressez > `app-release.apk`.
6. Copiez l'APK sur le téléphone et installez-le (autoriser les sources inconnues), ou `adb install -r app-release.apk`.

Si le run est rouge : ouvrez-le, copiez les dernières lignes d'erreur et envoyez-les pour correction.

## À savoir

- **Gardez le dépôt PRIVÉ** : la clé de signature (`app/release.keystore`) est dans le dépôt. Elle est volontairement fixe : ainsi une nouvelle version s'installe PAR-DESSUS l'ancienne sans effacer le coffre. Si vous désinstallez l'appli, le coffre est perdu.
- Les fichiers sont liés à ce téléphone (clé dans la puce sécurisée). **Faites une sauvegarde** (Réglages) avec une phrase de passe, et gardez-la ailleurs.
- Aucune permission, aucun accès internet.
- Garder l'appli au premier plan pendant un gros import.
