# Release the phone app

For the people who make the releases. Every version must be signed with the same key: phones refuse an update with another one. Keep a copy of the key and its passwords in a safe place outside this repository. GitHub never shows a stored secret again.

## Build it on GitHub

Open **Actions > Phone app > Run workflow**. It runs the tests, builds the APK, signs it and checks that the key is the right one. The APK is under **Artifacts** on the page of that run. Nothing is published.

The key is in four secrets of the repository, under **Settings > Secrets and variables > Actions**: `ANDROID_KEYSTORE` (the key file as Base64), `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD`.

## Build it in Android Studio

**Build > Generate Signed App Bundle or APK > APK**, then the key and the variant **release**. The file is `app/release/app-release.apk`.

## Make a release

1. Set the version and release the server first, as in [its guide](../../server/documentation/release.md). App and server share one version number.
2. Build the app on GitHub as above, install it on a phone over the version before, and check that it connects.
3. Tag the same commit, for example `git tag 3.0.1` and `git push origin 3.0.1`. The tag has no `server-` in front: the app finds its updates by it. GitHub makes a draft release with the APK.
4. Write what changed and publish the draft.
