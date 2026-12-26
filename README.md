# GKD Snapshot Manager

Android application for importing GKD snapshots, generating and certifying rules, staging multiple rules, and publishing them to the user's standalone subscription.

## Subscription target

The app writes only to the isolated incoming-rule file in the standalone subscription repository:

- Repository: `yf9571341941-cmd/Personal-GKD-only-YF`
- APP upload file: `incoming/gkd.json5`
- Published subscription: `dist/gkd.json5`
- Version check: `dist/gkd.version.json5`
- Subscription ID: `957135`

The build uses `source/gkd.json5` as its local full-snapshot baseline and merges only rules from `incoming/gkd.json5`. The legacy `custom/gkd.json5` file is not read by the build and is not an upload target.

Uploaded rules are merged into the matching APP and same-named rule group. If the APP or group does not exist in the baseline, it is created. Existing snapshot rules are retained; duplicate rules with the same matcher and action are skipped, and newly added rules receive unused rule keys within that APP. The builder validates the incoming file's basic structure and verifies the resulting subscription structure before publishing.

The published subscription uses ID `957135`. Its numeric version increases by exactly one when the published rule payload changes; a no-op build keeps the current version. Failed validation does not publish a new version.

The app monitors the public version and checks that the expected uploaded rules appear in the published subscription before clearing the corresponding staged entries. If publication cannot be confirmed, staged rules are retained.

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


## License

This project is licensed under [GNU GPL-3.0-only](LICENSE). Third-party components and their provenance are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
