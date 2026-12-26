#!/usr/bin/env bash
# Prepara un PC Linux per DeskPlus. Da lanciare nel terminale del desktop, senza sudo:
#   bash prepara-pc.sh
set -euo pipefail

if [ "$(id -u)" = 0 ]; then echo "Lancialo senza sudo: la password la chiede lui quando serve."; exit 1; fi
sessione="${XDG_SESSION_TYPE:-sconosciuta}"; ambiente="${XDG_CURRENT_DESKTOP:-sconosciuto}"
pw="$HOME/.vnc/passwd"
echo "Sessione: $sessione · ambiente: $ambiente"

avvio() { # comando da avviare a ogni accesso
  mkdir -p "$HOME/.config/autostart"
  printf '[Desktop Entry]\nType=Application\nName=DeskPlus (condivisione schermo)\nExec=%s\nX-GNOME-Autostart-enabled=true\n' "$1" \
    > "$HOME/.config/autostart/deskplus-vnc.desktop"
}

case "$sessione" in
  x11)
    if ! command -v x11vnc >/dev/null; then
      if command -v apt-get >/dev/null; then sudo apt-get install -y x11vnc
      elif command -v dnf >/dev/null; then sudo dnf install -y x11vnc
      elif command -v pacman >/dev/null; then sudo pacman -S --needed --noconfirm x11vnc
      else echo "Installa x11vnc e rilancia lo script."; exit 1; fi
    fi
    mkdir -p "$HOME/.vnc"
    if [ ! -s "$pw" ]; then echo "Scegli la password VNC (contano i primi 8 caratteri):"; x11vnc -storepasswd "$pw"; fi
    chmod 600 "$pw"
    avvio "x11vnc -forever -shared -noxdamage -rfbauth $pw -rfbport 5900"
    if ! pgrep -u "$(id -u)" -x x11vnc >/dev/null; then
      nohup x11vnc -forever -shared -noxdamage -rfbauth "$pw" -rfbport 5900 >"$HOME/.vnc/x11vnc.log" 2>&1 &
      sleep 2
    fi
    if pgrep -u "$(id -u)" -x x11vnc >/dev/null; then echo "Condivisione avviata (e partirà da sola a ogni accesso)."
    else echo "x11vnc non è partito. Dettagli in ~/.vnc/x11vnc.log"; exit 1; fi ;;
  wayland)
    if command -v w0vncserver >/dev/null; then
      mkdir -p "$HOME/.vnc"
      if [ ! -s "$pw" ]; then echo "Scegli la password VNC (contano i primi 8 caratteri):"; vncpasswd "$pw"; fi
      chmod 600 "$pw"
      avvio "w0vncserver -SecurityTypes VncAuth -PasswordFile $pw -RememberDisplayChoice Always"
      nohup w0vncserver -SecurityTypes VncAuth -PasswordFile "$pw" -RememberDisplayChoice Always >"$HOME/.vnc/w0vncserver.log" 2>&1 &
      echo "Condivisione avviata: al primo collegamento conferma sul PC quale schermo condividere."
    elif [[ "$ambiente" == *KDE* ]]; then
      echo "Installa «krfb», aprilo, attiva la condivisione e l'accesso non sorvegliato con una password."
    else
      echo "Serve TigerVNC 1.16 o più recente (comando w0vncserver): installalo e rilancia lo script."
    fi ;;
  *) echo "Apri il terminale dentro il desktop del PC (non via SSH) e rilancia." ; exit 1 ;;
esac

echo; echo "Da scrivere in DeskPlus:"
for s in /sys/class/net/*; do
  n=$(basename "$s")
  [ -e "$s/device" ] || continue
  ip4=$(ip -4 -br addr show "$n" | awk '{print $3}' | cut -d/ -f1)
  tipo="cavo"; [ -d "$s/wireless" ] && tipo="Wi-Fi"
  echo "  $n ($tipo)  indirizzo: ${ip4:--}  MAC: $(tr a-f A-F < "$s/address")"
done
echo
echo "Per accenderlo dal telefono: attiva Wake-on-LAN nel BIOS e, con il PC via cavo e NetworkManager:"
echo "  nmcli -t -f NAME,TYPE connection show --active"
echo "  sudo nmcli connection modify \"NOME\" 802-3-ethernet.wake-on-lan magic"
