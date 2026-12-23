#!/usr/bin/env bash
# Tries the built Linux program with a stand-in phone on two virtual desktops: X11 (the way GNOME is reached) and Sway, which
# has the "data control" protocol like KDE. Run by .github/workflows/linux.yml.
set -euo pipefail
cd "$(dirname "$0")/.."
root=$PWD
target=$root/src-tauri/target
app=$target/release/myfileshare
phone=$(find "$target/debug" -name device -path '*examples*' -type f -perm -u+x | head -1)
hub=http://127.0.0.1:8788

fail() {
  echo "FAILED on $desktop: $1"
  echo "--- phone"; tail -20 "$work/phone.txt"
  echo "--- laptop"; cat "$work/laptop/log.txt"
  exit 1
}
# Waits up to 10 s until the command works.
soon() { for _ in $(seq 100); do "$@" >/dev/null 2>&1 && return; sleep 0.1; done; return 1; }
got() { grep -aqF "$1" "$work/phone.txt"; }

try() {
  desktop=$1
  work=$(mktemp -d)
  mkdir -p "$work/laptop" "$work/phone"
  if [ "$desktop" = x11 ]; then
    copy() { xclip -selection clipboard -t "${1:-UTF8_STRING}" -i; }
    paste() { xclip -selection clipboard -t "${1:-UTF8_STRING}" -o; }
  else
    copy() { wl-copy --type "${1:-text/plain;charset=utf-8}"; }
    paste() { wl-paste --no-newline --type "${1:-text/plain;charset=utf-8}"; }
  fi
  pasted() { [ "$(paste "${2:-}" 2>/dev/null | sha256sum)" = "$(printf %s "$1" | sha256sum)" ]; }
  images() { cmp -s <(paste image/png | head -c 8) <(printf '\x89PNG\r\n\x1a\n'); }

  # Both already know the same key, as if they had been paired.
  key=$(head -c 32 /dev/urandom | base64 | tr '+/' '-_' | tr -d '=')
  bytes=$(printf %s "$key" | od -An -v -tu1 | xargs | tr ' ' ,)
  for side in laptop phone; do
    echo "{\"pairing\":[[$bytes],{\"hub\":\"$hub\",\"name\":\"the other\",\"addresses\":[]}],\"items\":[]}" >"$work/$side/state.json"
  done
  mkfifo "$work/say"
  "$phone" phone "$work/phone" <"$work/say" >"$work/phone.txt" 2>&1 &
  exec 3>"$work/say"
  MYFILESHARE_HOME=$work/laptop MYFILESHARE_HUB=$hub "$app" --hidden &
  soon got 'link: "wifi"' || fail "they did not connect"

  printf 'copied on Linux سلام' | copy
  soon got 'Clip("copied on Linux سلام")' || fail "a copied text did not reach the phone"
  echo 'clip copied on the phone' >&3
  soon pasted 'copied on the phone' || fail "a text from the phone was not on the clipboard"

  # Big enough that X11 sends it in pieces.
  big=$(head -c 120000 /dev/urandom | base64 -w0 | head -c 150000 | tr 'a-m' 'é')
  printf %s "$big" | copy
  soon got "$(printf %s "$big" | tail -c 200)" || fail "a long text did not reach the phone"
  echo "clip start$big" >&3
  soon pasted "start$big" || fail "a long text from the phone was not on the clipboard"

  echo "file $root/src-tauri/icons/128x128.png" >&3
  soon pasted "file://$work/laptop/MyFileShare/128x128.png"$'\r\n' text/uri-list || fail "a received file was not on the clipboard"
  soon images || fail "a received picture was not on the clipboard as a picture"
  copy image/png <"$root/src-tauri/icons/icon.png"
  soon got 'Copied image' || fail "a copied picture did not reach the phone"
  (cd "$root" && MYFILESHARE_HOME=$work/laptop "$app" --send package.json)
  soon got '"package.json"' || fail "--send did not send"

  pid=$(pgrep -f "$app --hidden" | head -1)
  echo "$desktop works. Hidden it uses $(awk '/^Pss:/ {print $2}' "/proc/$pid/smaps_rollup") kB, $(ls "/proc/$pid/task" | wc -l) threads"
  cp "$work/laptop/log.txt" "$root/test/output/$desktop.txt"
  kill "$pid"
  exec 3>&-
}

case ${1:-} in
  x11 | wayland) try "$1" ;;
  *)
    mkdir -p test/output
    (cd ../hub && exec npx wrangler dev --port 8788 --ip 127.0.0.1) >test/output/hub.txt 2>&1 &
    trap 'kill $(jobs -p) 2>/dev/null || true' EXIT
    soon curl -sf $hub || soon curl -sf $hub || { cat test/output/hub.txt; exit 1; }
    HOME=$(mktemp -d) timeout 120 xvfb-run -a dbus-run-session -- "$0" x11
    # Sway starts the try-out itself and ends with it.
    export XDG_RUNTIME_DIR=$(mktemp -d) WLR_BACKENDS=headless WLR_LIBINPUT_NO_DEVICES=1 WLR_RENDERER=pixman
    chmod 700 "$XDG_RUNTIME_DIR"
    echo "exec sh -c '\"$root/test/linux.sh\" wayland >\"$root/test/output/sway.txt\" 2>&1; swaymsg exit'" >"$XDG_RUNTIME_DIR/config"
    HOME=$(mktemp -d) timeout 120 dbus-run-session -- sway -c "$XDG_RUNTIME_DIR/config" >test/output/sway-itself.txt 2>&1 || true
    cat test/output/sway.txt
    grep -q 'wayland works' test/output/sway.txt
    ;;
esac
