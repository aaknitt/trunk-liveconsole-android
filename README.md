# Live console for Android

An Android app for the [Live console](https://github.com/aaknitt/trunk-liveconsole), the interface for
[Trunk Recorder Pro](https://github.com/TrunkRecorder/trunk-recorder-pro) that plays and scans talkgroups
live. A phone's browser stops the audio when the screen turns off; this app keeps it playing.

It is a thin shell: it shows the console your recorder serves in a WebView, and a foreground
"media playback" service (with a notification, a CPU wake lock and a Wi-Fi lock) keeps the process,
and so the page's audio and connection, running with the screen off. The console itself is not
in the app, so a console update needs no app update.

## Using it

1. Install the APK from the [releases](https://github.com/aaknitt/trunk-liveconsole-android/releases) (or
   a build's artifact): open it on the phone and allow installs from that source.
2. **Add instance**: a name, and the address of the recorder's Live console, for example
   `https://my-pc.tailnet.ts.net:8443` (see the console's README for Tailscale Serve). A name containing
   `.ts.net` defaults to https, anything else to http.
3. Tap the instance. Turn a card's audio on, turn the screen off.
4. On the instances page, **Allow background use (battery)** exempts the app from battery optimisation,
   which some phones need to keep it alive for long.

Several instances can be saved, each with its own layouts (the console keeps them per address). The
notification has **Instances** (opens the list over the running console without interrupting it) and
**Stop**. Back puts the app away without stopping it.

The console needs a version newer than 0.1.1 (its `main` branch, until the next release) for compact cards
and for skipping its "Resume audio" button in this app (it recognises the app by its user agent, `LiveConsoleApp/<version>`).

## Building

JDK 17 or newer and the Android SDK (platform 36, build-tools 36). Android Studio opens the folder as is.

```
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

`local.properties` (not in git) points at the SDK: `sdk.dir=/path/to/Android/Sdk`.

### CI and releases

`.github/workflows/build.yml` builds an APK on every push and pull request (download it from the run's
**Artifacts**), and when a tag `v<versionName>` is pushed it publishes the signed APK and its checksum as
a release.

Release signing uses a key that never goes in the repository. Make one once and keep it safe: **an app
can only be updated by an APK signed with the same key, so losing it means everyone must uninstall
(and lose their instances) to take a new one.**

```
keytool -genkeypair -keystore release.jks -alias liveconsole -keyalg RSA -keysize 4096 -validity 36500
base64 -w0 release.jks     # the value of KEYSTORE_BASE64
```

Set the repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`.
Without them the workflow builds a debug APK, which a signed one can't update (uninstall first).
For a local signed build, set `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`
and run `./gradlew assembleRelease`.

To make a release: raise `versionCode` and `versionName` in `app/build.gradle.kts`, commit, and push the tag
`v<versionName>`.

## License

GPL-3.0-or-later, as the console.
