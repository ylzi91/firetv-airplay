# FuocoAriaTv

App per Fire TV compatibile con la Duplicazione schermo di iPhone e iPad (video e audio).
Protocollo: libreria di [UxPlay](https://github.com/FDH2/UxPlay) compilata con l'NDK; interfaccia in Kotlin.

## Uso

1. Apri **FuocoAriaTv** sulla TV. Il ricevitore è attivo solo mentre l'app è aperta.
2. Su iPhone o iPad: Centro di Controllo → Duplicazione schermo → **FuocoAriaTv**.
3. Durante la duplicazione, il **tasto centrale** (o Menu) del telecomando cambia formato:
   automatico (i video 16:9 riempiono lo schermo) → originale → 16:9 sempre ingrandito.

## Ricompilare e reinstallare dal Mac

Servono il JDK 21 e l'SDK Android in `~/Library/Android/sdk` (NDK 27.3, CMake 3.31.6, piattaforma e
build-tools 35). Android Studio non serve.

```bash
cd ~/Claude/firetv/airplay-receiver
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
export ANDROID_HOME=~/Library/Android/sdk
./native-deps/build-openssl.sh   # solo la prima volta: scarica e compila OpenSSL
./gradlew assembleRelease

ADB=~/Claude/firetv/tools/platform-tools/adb
TV=192.168.1.3:5555          # l'indirizzo è scritto anche sulla schermata di attesa
$ADB connect $TV
$ADB -s $TV install -r app/build/outputs/apk/release/app-release.apk
$ADB -s $TV shell cmd package compile -m speed -f io.github.ylzi91.fuocoariatv   # avvio più rapido
```

L'APK già pronto è anche nelle release del repository su GitHub.

## Log

```bash
$ADB -s $TV logcat -s AirPlayRx:V AirPlayNative:V
```

Per il log dettagliato di UxPlay installa la versione di sviluppo (`./gradlew assembleDebug`).
Ogni 5 secondi di duplicazione compaiono i resoconti di video (ritardo del decoder) e audio
(pacchetti saltati, sincronizzazione).

## Cosa non fa

- AirPlay **solo audio** (la TV come altoparlante dall'app Musica): usa ALAC, non supportato.
- Il pulsante AirPlay dentro le app per inviare un video.
- Contenuti protetti (Netflix, Disney+, Prime Video…).
- Non chiede un PIN: mentre l'app è aperta può collegarsi chiunque sia sulla stessa rete.
- Un aggiornamento di iOS può rompere la compatibilità: in quel caso va aggiornato UxPlay.

## Dove sta cosa

| File | Contenuto |
|---|---|
| `app/src/main/java/io/github/ylzi91/fuocoariatv/AirPlayReceiver.kt` | ciclo di vita del ricevitore, riconnessione |
| `…/MdnsAdvertiser.kt` | annuncio sulla rete (NsdManager) |
| `…/VideoDecoder.kt`, `VideoFramer.kt` | video e formato a schermo |
| `…/AudioPlayer.kt` | audio e sincronizzazione |
| `app/src/main/cpp/jni/` | ponte verso UxPlay |
| `app/src/main/cpp/uxplay/` | sorgenti di UxPlay, non modificati |

Versioni e licenze del codice di terze parti: `app/src/main/cpp/VENDORED.md`. L'insieme è GPLv3:
se l'APK viene dato ad altri, vanno forniti anche i sorgenti.
