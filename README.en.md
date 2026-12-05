# FuocoAriaTv

*[Leggi questo in italiano](README.md)*

A Fire TV app compatible with Screen Mirroring from iPhone and iPad (video and audio).
Protocol: [UxPlay](https://github.com/FDH2/UxPlay)'s library, compiled with the NDK (with a few
fixes, see `app/src/main/cpp/VENDORED.md`); Kotlin UI.

## Usage

1. Open **FuocoAriaTv** on the TV. The receiver is only active while the app is open.
2. On iPhone or iPad: Control Center → Screen Mirroring → **FuocoAriaTv**.
3. The first time a new device connects, the TV shows a **4-digit PIN** to enter on the phone or
   tablet (can be turned off with the "PIN" button on the waiting screen). Devices that already
   paired won't be asked again.
4. While mirroring, the remote's **center button** (or Menu) cycles the video format: automatic
   (16:9 videos fill the screen) → original → 16:9 always zoomed in.
5. The **Info** button on the waiting screen shows the version, license, and credits.

## Building and installing again

You'll need JDK 21 and the Android SDK (NDK 27.3, CMake 3.31.6, platform and build-tools 36).
Android Studio isn't needed: the command line and `gradlew` are enough.

```bash
# from the cloned repository's folder
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
export ANDROID_HOME=~/Library/Android/sdk        # your Android SDK path
./native-deps/build-openssl.sh                    # first time only: downloads and builds OpenSSL
./gradlew assembleRelease

ADB=adb                                           # or the path to your platform-tools/adb
TV=192.168.1.3:5555          # the address is also shown on the waiting screen
$ADB connect $TV
$ADB -s $TV install -r app/build/outputs/apk/release/app-release.apk
$ADB -s $TV shell cmd package compile -m speed -f io.github.ylzi91.fuocoariatv   # faster startup
```

Signing the release APK needs a personal keystore, kept outside the repository: see "Release
signing" below. Without one, `assembleRelease` still produces an (unsigned) APK.

A ready-made APK is also attached to the repository's
[GitHub releases](https://github.com/ylzi91/firetv-airplay/releases).

## Release signing

The keystore path and passwords aren't in the repository: they live in
`~/.gradle/gradle.properties` (or in environment variables with the same names):

```properties
FUOCOARIA_KEYSTORE=/path/to/your/fuocoariatv-release.keystore
FUOCOARIA_KEYSTORE_PASSWORD=...
FUOCOARIA_KEY_ALIAS=fuocoariatv
FUOCOARIA_KEY_PASSWORD=...
```

To create a new one (do this once, and **keep a safe backup afterwards**: if it's lost, you won't
be able to publish updates under the same identity anymore):

```bash
keytool -genkeypair -v -storetype PKCS12 -keyalg RSA -keysize 4096 -validity 10950 \
  -alias fuocoariatv -keystore /path/to/your/fuocoariatv-release.keystore
```

## Logs

```bash
$ADB -s $TV logcat -s AirPlayRx:V AirPlayNative:V
```

For UxPlay's detailed log, install the debug build instead (`./gradlew assembleDebug`). Every 5
seconds of mirroring, video (decoder delay) and audio (dropped packets, sync) reports are printed.

## What it doesn't do

- **Audio-only** AirPlay (using the TV as a speaker from the Music app): that uses ALAC, which
  isn't supported.
- The AirPlay button inside apps, to send a single video.
- DRM-protected content (Netflix, Disney+, Prime Video…).
- An iOS update may break compatibility: if that happens, UxPlay needs to be updated.

## Privacy

The app doesn't collect or send any data anywhere: it only works over the local network. Full
policy: [docs/privacy.md](docs/privacy.md), also published at
[ylzi91.github.io/firetv-airplay/privacy.html](https://ylzi91.github.io/firetv-airplay/privacy.html).

## What's where

| File | Contents |
|---|---|
| `app/src/main/java/io/github/ylzi91/fuocoariatv/AirPlayReceiver.kt` | receiver lifecycle, reconnection |
| `…/MdnsAdvertiser.kt` | network announcement (NsdManager) |
| `…/VideoDecoder.kt`, `VideoFramer.kt` | video and on-screen format |
| `…/AudioPlayer.kt` | audio and sync |
| `…/Settings.kt` | PIN setting and already-paired devices |
| `app/src/main/cpp/jni/` | bridge to UxPlay |
| `app/src/main/cpp/uxplay/` | UxPlay sources, with one security fix for the PIN |
| `store/` | material for app store listings (descriptions, icons, screenshots) |

Third-party code versions and licenses: `app/src/main/cpp/VENDORED.md`. The whole app is under the
GPLv3: if the APK is given to someone else, the source code must be made available too.
