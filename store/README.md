# Materiale per la scheda su Amazon Appstore

- `descriptions/` — descrizione breve e lunga, in italiano e inglese, più qualche parola chiave.
  Testo semplice, da incollare così com'è nei campi della Developer Console.
- `art/icon-512.png` e `art/icon-114.png` — icone per lo slot "icone tablet/telefono" (se la
  Developer Console le mostra), sfondo trasparente.
- `art/banner-1280x720.png` — immagine 1280×720, senza trasparenza, marchio entro l'area sicura
  882×448 indicata da Amazon per l'icona Fire TV.
- `art/background-1920x1080.png` — immagine di sfondo 1920×1080 per la scheda Fire TV, senza
  trasparenza, marchio discreto entro l'area sicura 1214×830 (Amazon vi sovrappone testo).
- `screenshots/` — tre screenshot 1920×1080 (JPEG, senza trasparenza) presi davvero dall'app:
  la schermata di attesa, il PIN mostrato a un primo collegamento, la schermata Informazioni.

Manca ancora almeno uno screenshot della duplicazione vera e propria (video in arrivo da un
iPhone o iPad): va preso mentre un dispositivo sta davvero duplicando lo schermo, cosa che non
si può simulare da qui. Appena lo fai, basta uno screenshot da Fire TV (`adb shell screencap`)
nelle stesse dimensioni 1920×1080.

Generato il 5 dicembre 2026 con `tools/art/MakeArt.java` (icona e banner) e screenshot reali
dall'app in esecuzione sul Fire TV di prova.
