# Android wrapper

Ecko VP is still authored as a static web app. This native Android shell bundles those files into the APK and serves them from a loopback-only HTTP server, which gives Android WebView a stable secure context for service workers, offline storage and media permissions. It also provides Android's document picker for local files, camera permission forwarding for Attention Pause, fullscreen video and save dialogs for Blob-based exports.

- **Minimum Android:** Android 12 / API 31
- **Target Android:** API 35
- **Package:** `com.ultradre.eckovp`
- **Network:** the app UI is bundled; stream/catalogue search needs a connection unless the media is already available offline.

## Build

Install a JDK, Android SDK Platform 35 and Android SDK Build Tools (including `aapt2`, `d8`, `apksigner` and `zipalign`), then run from the repository root:

```sh
export ANDROID_SDK_ROOT="$HOME/Android/Sdk"
./android/build-apk.sh
```

The script copies the current PWA files into the APK at build time, compiles the small native shell, and writes `artifacts/Ecko-VP-Android.apk`. Set `ANDROID_JAR`, `AAPT2`, `D8`, `APKSIGNER`, `ZIPALIGN`, `JAVA`, `JAVAC` or `KEYTOOL` if the tools are not discoverable from the SDK / `PATH`. For a nonstandard standalone toolchain, `ECJ_JAR`, `D8_JAR` and `APKSIGNER_JAR` can be supplied instead.

A local signing keystore is created as the ignored `android/ecko-vp-debug.keystore` on first build. Keep that file and its alias/password if later APK builds must install as updates over the same app. This sideloadable build is locally signed; Play Store distribution needs a release signing key and the usual store review process.
