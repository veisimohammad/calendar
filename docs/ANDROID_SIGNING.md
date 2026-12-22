# Stable Android release signing

GitHub Actions builds a debug APK until all four signing secrets are configured. Once configured, it builds and uploads a signed release APK.

## Create the upload keystore

Create one upload keystore on a trusted local computer and keep a secure offline backup. Never commit the keystore or its passwords to this repository.

```bash
keytool -genkeypair -v -keystore calendar-upload-key.jks -keyalg RSA -keysize 2048 -validity 10000 -alias upload
```

Convert the keystore to Base64 for the repository secret:

```bash
base64 -w 0 calendar-upload-key.jks
```

On systems without `-w 0`, use the platform's Base64 command without line wrapping.

## Configure GitHub Actions secrets

Open the repository Settings → Secrets and variables → Actions → New repository secret and add:

| Secret | Value |
|---|---|
| `KEYSTORE_BASE64` | Complete Base64 output of the JKS file |
| `KEYSTORE_PASSWORD` | Keystore password |
| `KEY_ALIAS` | The alias used when creating the key (for the example above: `upload`) |
| `KEY_PASSWORD` | Password for the key alias |

After all four secrets are present, pushes to the main branch or a `calendar-improvements-*` branch will produce a signed release APK. Until then, Actions intentionally produces a debug APK.

## Important

- Keep the same keystore, alias, and passwords for every future update.
- Back up the keystore and passwords securely. Losing them can prevent updates from being installed over the existing signed app.
- Do not upload the JKS file, Base64 value, or passwords to GitHub as ordinary repository files, issues, or chat messages.
- If an already-installed APK was signed with a different key, Android may require uninstalling that earlier build before installing the first APK signed with this key. Back up app data first.
