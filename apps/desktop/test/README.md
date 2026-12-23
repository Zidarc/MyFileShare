# Trying the laptop app without a phone

`linux.sh` runs by itself in `.github/workflows/linux.yml`. The rest is for trying the real program by hand on Windows, next to
an installed one (it uses its own folder). Four Git Bash windows, all in the repo's root:

```bash
# 1. a local relay
npx wrangler dev --port 8787 --ip 127.0.0.1 --cwd apps/hub

# 2. the program (build it first: cd apps/desktop && npx tauri build --debug --no-bundle)
MYFILESHARE_HOME='C:\somewhere\laptop' MYFILESHARE_HUB=http://127.0.0.1:8787 \
  WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS=--remote-debugging-port=9333 apps/desktop/src-tauri/target/debug/myfileshare.exe

# 3. a stand-in phone. It reads commands: text hi | clip hi | file C:\a.jpg|C:\b.jpg | bye
CODE=$(node apps/desktop/test/cdp.mjs 9333 eval "window.__TAURI_INTERNALS__.invoke('view').then(v => v.code)" | tr -d '"')
cargo run --manifest-path apps/desktop/src-tauri/Cargo.toml -p engine --features phone --example device -- phone /c/somewhere/phone "$CODE"

# 4. look at it
node apps/desktop/test/cdp.mjs 9333 shot window.png dark
PS="powershell -NoProfile -STA -ExecutionPolicy Bypass -File apps/desktop/test"
$PS/clip.ps1 formats            # what is on the clipboard: formats, text, files, image <save as>
$PS/clip.ps1 set "hello"        # copy like another program: set, secret, nocloud, setimage, setfiles
$PS/mem.ps1 myfileshare         # memory and CPU, with everything it started
```

- `--hidden` starts it like at login, `--send <files>` is what "Send to" does.
- These tests overwrite your clipboard.
- `node test/window-states.mjs` (in `apps/desktop`) takes a picture of the window in every state.
