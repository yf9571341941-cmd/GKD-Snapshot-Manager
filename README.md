# GKD Snapshot Manager

Android application for importing GKD snapshots, generating and certifying rules, staging multiple rules, and publishing them to the user's standalone subscription.

## Subscription target

The app writes only to:

- Repository: `yf9571341941-cmd/Personal-GKD-only-YF`
- User rule file: `custom/gkd.json5`
- Published subscription: `dist/gkd.json5`
- Version check: `dist/gkd.version.json5`
- Subscription ID: `957134`

The standalone subscription builder merges user-owned custom rules into the local snapshot. User rules are preserved, placed ahead of matching snapshot rules, and are never overwritten by snapshot data. A rule change increments the published numeric version exactly once per build; a no-op rebuild keeps the current version. Failed validation does not publish a new version.

The previous repository `yf9571341941-cmd/My-GKD-Subscription` is not modified by this app.

## GitHub Token

Create a Fine-grained personal access token and grant repository access to `yf9571341941-cmd/Personal-GKD-only-YF` only, with:

- `Contents: Read and write`
- Metadata read-only (default)

Actions write permission is not required. The app reads the public Actions status and published version to confirm that a rule upload has completed. The token can be encrypted locally with Android Keystore when the remember-token option is enabled.

## Build

- Android Gradle Plugin project; JDK 17.
- Run unit tests: `gradle :app:testDebugUnitTest`
- Build APK: `gradle :app:assembleDebug`
- APK output: `app/build/outputs/apk/debug/app-debug.apk`
- GitHub Actions builds the Debug APK and uploads it as a workflow artifact.
