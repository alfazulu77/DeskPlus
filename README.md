# DeskPlus — v1.1 (2)

Desktop remoto per Android: vedi e comandi i tuoi PC **Linux** nella rete di casa, tramite **RDP** (xrdp) o **VNC**.
Nessuna libreria esterna, nessuna pubblicità, nessun server di mezzo.

## Funzioni
- **Più computer salvati**, con indicazione se sono accesi (controllo ogni 5 s).
- **Accensione da remoto** (Wake-on-LAN) e avviso quando il PC risponde.
- **Schermo, mouse e tastiera**: modo Touchpad (il dito sposta il puntatore) o Dito (tocchi il punto), zoom, rotella,
  trascinamento, lettere accentate, barra con Ctrl, Alt, Shift, Super, Esc, frecce, F1–F12.
- **Forma del desktop** (RDP): come il telefono, in orizzontale o verticale, 1280×720 o 1920×1080.
- **Collegamento lento**: meno dati, utile fuori casa attraverso la VPN.

## RDP
Se da Windows ti colleghi già con «Connessione Desktop remoto» e vedi la finestra di xrdp, sul PC non serve altro:
scegli **RDP** e scrivi indirizzo, utente e password. Altrimenti: `sudo apt install xrdp`.
Provato con xrdp 0.9.24 e 0.10.8. L'accesso NLA (Windows, desktop remoto di GNOME) non è gestito.

## Preparare il PC per VNC
Copia sul PC [`pc-linux/prepara-pc.sh`](pc-linux/prepara-pc.sh) e lancialo nel terminale del desktop, senza sudo:

```
bash prepara-pc.sh
```

Sulle sessioni X11 installa e avvia `x11vnc`; su Wayland usa `w0vncserver` (TigerVNC 1.16+) o indica cosa fare con KDE.
Alla fine mostra indirizzo e MAC da scrivere nell'app. Gli stessi passi, a mano, sono in **Guida** nell'app.

Accessi gestiti: password VNC («VncAuth») o nessuna password.

**Wake-on-LAN** va attivato nel BIOS e sulla scheda di rete; funziona in genere solo con il PC via cavo e il telefono sulla rete di casa.

## Sicurezza
- Le password sono cifrate con una chiave del Keystore di Android e restano sul telefono (escluse dal backup).
- RDP è cifrato; l'app ricorda il certificato del PC e avvisa se cambia.
- VNC **non cifra** il traffico e usa solo i primi 8 caratteri della password.
- Usali in casa o in VPN: non aprire le porte 3389 e 5900 sul router.

## Installazione
Scarica l'APK da **Actions → Compila APK → ultima esecuzione → artefatto DeskPlus-apk**. Serve Android 8.0 o successivo.

## Firma fissa
4 Secrets (Settings → Secrets and variables → Actions): `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
I primi due bastano: senza `KEY_ALIAS` vale `deskplus`, senza `KEY_PASSWORD` vale la password del keystore.
Senza chiave l'APK si firma con la chiave di debug e la versione non ha la **k** finale. Non caricare mai la chiave nel repository.

## Versione
In `app/build.gradle.kts` aumenta `appVersion` e `appCode` a ogni aggiornamento; la data si mette da sola.

- **v1.1 (2)**: collegamento RDP a xrdp, con ingresso automatico e forma del desktop.
- **v1.0 (1)**: prima versione.

## Licenza
[MIT](LICENSE) — © 2026 alfazulu77
