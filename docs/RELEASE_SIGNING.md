# Release Signing Guide

BatteryLens never commits private signing keys or passwords to Git.

## 1. Generate a Release Keystore (once)

```bash
keytool -genkeypair -v -keystore batterylens-release.jks -keyalg RSA -keysize 4096 -validity 10000 -alias batterylens
```

Keep `batterylens-release.jks` backed up safely outside the repository and ensure `*.jks` and `release.signing.properties` remain in `.gitignore`.

## 2. Configure Locally (`release.signing.properties`)

Create `C:\Users\user\projects\BatteryLens-v3.4\release.signing.properties` (never commit):

```properties
storeFile=path/to/batterylens-release.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=batterylens
keyPassword=YOUR_KEY_PASSWORD
```

Or pass environment variables in CI:

- `BATTERYLENS_STORE_FILE`
- `BATTERYLENS_STORE_PASSWORD`
- `BATTERYLENS_KEY_ALIAS`
- `BATTERYLENS_KEY_PASSWORD`

When none are configured, `app/build.gradle` safely falls back to the local debug signing config for personal sideload updates.
