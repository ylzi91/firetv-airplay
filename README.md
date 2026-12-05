# FuocoAriaTv

*[Read this in English](README.en.md)*

App per Fire TV compatibile con la Duplicazione schermo di iPhone e iPad (video e audio).
Protocollo: libreria di [UxPlay](https://github.com/FDH2/UxPlay) compilata con l'NDK (con alcune
correzioni, vedi `app/src/main/cpp/VENDORED.md`); interfaccia in Kotlin.

## Uso

1. Apri **FuocoAriaTv** sulla TV. Il ricevitore è attivo solo mentre l'app è aperta.
2. Su iPhone o iPad: Centro di Controllo → Duplicazione schermo → **FuocoAriaTv**.
3. Al primo collegamento da un dispositivo nuovo, sulla TV appare un **PIN di 4 cifre** da
   inserire sul telefono o sul tablet (si può disattivare dal pulsante "PIN" nella schermata di
   attesa). I dispositivi già abbinati non lo richiedono più.
4. Durante la duplicazione, il **tasto centrale** (o Menu) del telecomando cambia formato:
   automatico (i video 16:9 riempiono lo schermo) → originale → 16:9 sempre ingrandito.
5. Il pulsante **Informazioni** nella schermata di attesa mostra versione, licenza e crediti.

## Ricompilare e reinstallare

Servono il JDK 21 e l'SDK Android (NDK 27.3, CMake 3.31.6, piattaforma e build-tools 36). Android
Studio non serve: bastano riga di comando e `gradlew`.

```bash
# dalla cartella del repository clonato
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
export ANDROID_HOME=~/Library/Android/sdk        # percorso del tuo SDK Android
./native-deps/build-openssl.sh                    # solo la prima volta: scarica e compila OpenSSL
./gradlew assembleRelease

ADB=adb                                           # o il percorso del tuo platform-tools/adb
TV=192.168.1.3:5555          # l'indirizzo è scritto anche sulla schermata di attesa
$ADB connect $TV
$ADB -s $TV install -r app/build/outputs/apk/release/app-release.apk
$ADB -s $TV shell cmd package compile -m speed -f io.github.ylzi91.fuocoariatv   # avvio più rapido
```

Per firmare l'APK di release serve una keystore personale, fuori dal repository: vedi
"Firma di release" più sotto. Senza, `assembleRelease` produce comunque un APK (non firmato).

L'APK già pronto è anche nelle [release del repository su GitHub](https://github.com/ylzi91/firetv-airplay/releases).

## Firma di release

Il percorso della keystore e le password non stanno nel repository, ma in
`~/.gradle/gradle.properties` (o in variabili d'ambiente con lo stesso nome):

```properties
FUOCOARIA_KEYSTORE=/percorso/alla/tua/fuocoariatv-release.keystore
FUOCOARIA_KEYSTORE_PASSWORD=...
FUOCOARIA_KEY_ALIAS=fuocoariatv
FUOCOARIA_KEY_PASSWORD=...
```

Per crearne una nuova (da fare una sola volta, **conservandone poi una copia al sicuro**: se si
perde non si potranno più pubblicare aggiornamenti con la stessa identità):

```bash
keytool -genkeypair -v -storetype PKCS12 -keyalg RSA -keysize 4096 -validity 10950 \
  -alias fuocoariatv -keystore /percorso/alla/tua/fuocoariatv-release.keystore
```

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
- Un aggiornamento di iOS può rompere la compatibilità: in quel caso va aggiornato UxPlay.

## Privacy

L'app non raccoglie né invia dati a nessuno: funziona solo sulla rete locale. Informativa
completa: [docs/privacy.md](docs/privacy.md), pubblicata anche su
[ylzi91.github.io/firetv-airplay/privacy.html](https://ylzi91.github.io/firetv-airplay/privacy.html).

## Dove sta cosa

| File | Contenuto |
|---|---|
| `app/src/main/java/io/github/ylzi91/fuocoariatv/AirPlayReceiver.kt` | ciclo di vita del ricevitore, riconnessione |
| `…/MdnsAdvertiser.kt` | annuncio sulla rete (NsdManager) |
| `…/VideoDecoder.kt`, `VideoFramer.kt` | video e formato a schermo |
| `…/AudioPlayer.kt` | audio e sincronizzazione |
| `…/Settings.kt` | opzione PIN e dispositivi già abbinati |
| `app/src/main/cpp/jni/` | ponte verso UxPlay |
| `app/src/main/cpp/uxplay/` | sorgenti di UxPlay, con una correzione di sicurezza sul PIN |
| `store/` | materiale per la scheda sugli store (descrizioni, icone, screenshot) |

Versioni e licenze del codice di terze parti: `app/src/main/cpp/VENDORED.md`. L'insieme è GPLv3:
se l'APK viene dato ad altri, vanno forniti anche i sorgenti.
