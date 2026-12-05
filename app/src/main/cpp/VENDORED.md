# Codice di terze parti incluso in questa cartella

| Cartella | Progetto | Versione | Licenza |
|---|---|---|---|
| `uxplay/` | https://github.com/FDH2/UxPlay, solo `lib/` (senza `dns_sd/` e `mdnsd/`) | commit `dcbeb07` (2026-11-28), con una modifica (vedi sotto) | GPLv3 (vedi `uxplay/LICENSE`); parti LGPL 2.1+ e MIT (`llhttp`) |
| `libplist/` | https://github.com/libimobiledevice/libplist | 2.8.1, non modificato | LGPL 2.1+ (`libplist/COPYING.LESSER`) |
| `third_party/openssl/` | https://github.com/openssl/openssl, solo `libcrypto` | 3.5.10, compilato con `native-deps/build-openssl.sh` | Apache 2.0 |

`libplist-config/config.h` e `jni/` sono scritti per questa app.

L'app nel suo insieme ricade sotto la GPLv3: se l'APK viene distribuito ad altri, vanno forniti anche i sorgenti.
Il codice FairPlay (`uxplay/lib/playfair`) deriva da reverse engineering; il README di UxPlay ne definisce
lo stato legale "non chiaro".

## Modifica a `uxplay/lib` (dicembre 2026)

Testando la protezione con PIN di questa app abbiamo trovato alcuni modi per completare l'abbinamento, o
arrivare comunque a una sessione attiva, senza conoscere il PIN mostrato in TV; in un caso un ordine
particolare delle richieste può anche far terminare il processo. Marcati con `FuocoAriaTv:` nei file
`pairing.h`, `pairing.c`, `raop.c` e `raop_handlers.h`, abbiamo aggiunto i controlli che mancavano, senza
toccare il funzionamento normale (misurato di nuovo con un iPhone e un iPad dopo la modifica). Non pubblichiamo
qui i dettagli degli scenari; chi è interessato può contattarci tramite le Issue del repository
(https://github.com/ylzi91/firetv-airplay).
