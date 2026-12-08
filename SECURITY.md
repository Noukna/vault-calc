# Modèle de sécurité

## Chiffrement
- Clé maîtresse (32 octets aléatoires), jamais stockée en clair.
- Elle est enveloppée deux fois : (1) AES-256-GCM avec une clé dérivée du code par **Argon2id** (64 Mio, 3 itérations, sel 16 octets), puis (2) AES-256-GCM avec une clé **non exportable de l'Android Keystore** (StrongBox si disponible, sinon TEE).
- Aucun hash du code n'est stocké : un code est bon seulement si le déchiffrement authentifié réussit.
- Chaque fichier a sa propre clé (32 octets), et est chiffré en flux **AES-256-GCM-HKDF (Tink)**, segments de 1 Mio : lecture à accès aléatoire sans fichier temporaire.
- Index (noms, types, tailles, dossiers, clés de fichiers) chiffré en AES-256-GCM, écriture atomique (temporaire, fsync, renommage) avec version précédente conservée.
- Fichiers sur disque : noms aléatoires, sans extension, dans le stockage privé de l'appli.
- Aucun fichier déchiffré n'est écrit sur disque (lecture en mémoire / flux).

## Protège contre
Téléphone perdu ou volé, copie ou analyse du stockage de l'appli, copie hors de l'appareil (inutilisable sans la clé du téléphone).

## Ne protège pas contre
Appareil rooté avec lecture de la mémoire coffre ouvert, logiciel malveillant avec accessibilité, keylogger, contrainte, perte du téléphone sans sauvegarde. La copie dans la galerie / Google Photos / corbeille de la galerie du fabricant reste à gérer vous-même.

## Limites connues
- Le code tapé existe brièvement en mémoire sous forme de texte (non effaçable en Java).
- Suppression des originaux : définitive, mais sur mémoire flash aucun effacement n'est garanti.
