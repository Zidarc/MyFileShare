# MyFileShare

Copy on the laptop, paste on the phone. Copy on the phone, paste on the laptop. Photos and files go both ways, without a cable, an account
or a cloud drive in between.

Two small apps, one for **Android** and one for **Windows**. You connect them once by scanning a code. After that they find each other by
themselves: after a restart, on another Wi-Fi, or over mobile data.

<p>
  <img src="docs/screenshots/laptop.png" height="420" alt="The window on the laptop: connected over Wi-Fi, a field for text, and a list of what was sent and received">
  <img src="docs/screenshots/phone.png" height="420" alt="The app on the phone, showing the same list from the other side">
</p>

**[Download](https://github.com/Zidarc/MyFileShare/releases/latest)** · [How to install](#install) · **Live:** https://myfileshare.myfileshare-hub.workers.dev (start page with
both downloads, and the relay both apps meet on)

## What it does

| I do this | This happens |
|---|---|
| Copy text on the laptop, or take a screenshot | It can be pasted on the phone within a second |
| Copy text or a picture on the phone | It can be pasted on the laptop: by itself, or with one tap (see [below](#copying-from-the-phone)) |
| Share photos, files or a link from any app on the phone | They are in `Downloads\MyFileShare` on the laptop, and Ctrl+V pastes them |
| Drop files on the window, paste them there, or right-click → Send to → Phone | They are in `Downloads/MyFileShare` on the phone, with a notification |
| Send something while the other device is off | It waits, and arrives when that device is back |
| Leave the Wi-Fi in the middle of a file | It goes on over the internet, from where it was |
| Lose the internet, but stay on the same Wi-Fi | Everything still works |

- **Any file size.** An interrupted transfer continues instead of starting over.
- **Encrypted from end to end.** The relay on the internet only passes on sealed data and stores nothing.
- **Hard to notice.** Measured with the released apps:

  | | Laptop | Phone |
  |---|---|---|
  | Size of the download | 2.2 MB | 3.1 MB |
  | Memory while it waits in the background | 6 MB | 29 MB |
  | Processor time per minute while it waits | 0.02 s | none |
  | Keeps the phone awake | | only while a file moves |

  The window on the laptop needs another 110 MB, but only exists while it is open.

## Install

Everything is on the [releases page](https://github.com/Zidarc/MyFileShare/releases/latest). You need both: the program on the laptop and the
app on the phone.

| For | Download |
|---|---|
| Laptop | [`MyFileShare-Setup.exe`](https://github.com/Zidarc/MyFileShare/releases/latest/download/MyFileShare-Setup.exe) |
| Phone, the easy way | [`MyFileShare.apk`](https://github.com/Zidarc/MyFileShare/releases/latest/download/MyFileShare.apk) |
| Phone, with a cable | [`MyFileShare-full.apk`](https://github.com/Zidarc/MyFileShare/releases/latest/download/MyFileShare-full.apk) and [`install-on-phone.ps1`](https://github.com/Zidarc/MyFileShare/releases/latest/download/install-on-phone.ps1) |

### 1. Laptop (Windows 10 or 11)

1. Download [`MyFileShare-Setup.exe`](https://github.com/Zidarc/MyFileShare/releases/latest/download/MyFileShare-Setup.exe) and run it. It
   needs no administrator rights.
2. The browser or Windows may say that it doesn't know the program, because it isn't signed with a paid certificate. In the browser, choose
   to keep the file. In the blue Windows message, click **More info**, then **Run anyway**.
3. The window shows a code for the phone. Leave it open.

The program then stays next to the clock and starts with Windows. Closing the window doesn't end it, **Quit** does.

### 2. Phone (Android 10 or newer)

There are two versions of the app. They differ in one thing:

| | How to install | Copying on the phone |
|---|---|---|
| **Easy** (`MyFileShare.apk`) | Download it on the phone | Needs one tap to reach the laptop |
| **Full** (`MyFileShare-full.apk`) | From the laptop, with a cable | Arrives on the laptop by itself |

Why two: Android only lets an app notice a copy if it has an accessibility service, and Google Play Protect
[blocks downloaded apps](https://support.google.com/android/answer/2812853) that contain one. Apps installed with a cable are not blocked.
You can start with the easy one and install the full one over it later; the phone stays connected.

**The easy version**

1. On the phone, download [`MyFileShare.apk`](https://github.com/Zidarc/MyFileShare/releases/latest/download/MyFileShare.apk) and open it.
2. Android asks whether your browser may install apps. Allow it, go back, and tap **Install**.

**The full version**

1. On the phone, switch on USB debugging: in Settings → About phone, tap the build number seven times. Then go to Settings → System →
   Developer options and switch on **USB debugging**. (Some phones put these pages elsewhere; search the settings for "build number".)
2. On the laptop, make a new folder and put `MyFileShare-full.apk` and `install-on-phone.ps1` in it.
3. Download Google's [platform tools](https://developer.android.com/tools/releases/platform-tools) for Windows and unzip them into the same
   folder, so that it contains a folder `platform-tools`. Skip this if you have Android Studio.
4. Connect the phone with a cable and tap **Allow** when it asks about USB debugging.
5. Right-click an empty spot in the folder, choose **Open in Terminal**, and run:

   ```powershell
   powershell -ExecutionPolicy Bypass -File .\install-on-phone.ps1
   ```

The app opens on the phone when it is done. You can unplug the cable and switch USB debugging off again.

### 3. Connect them

Both need internet for this step, and you do it only once.

1. Open the app on the phone, tap **Scan the code**, and point it at the code on the laptop. If the scanner doesn't start, use the phone's
   normal camera and tap the link.
2. The laptop now shows your phone's name. Tap **Connect** on the phone.
3. Try it: copy some text on the laptop and paste it on the phone.

### 4. Let it run in the background

The app on the phone asks for these one after the other, and its settings show which ones are done:

- **Show what arrives:** notifications.
- **Stay connected while the screen is off:** takes the app out of Android's battery saving. It needs almost nothing.
- **Start again after a restart:** only on phones that block this (Vivo, Xiaomi, Oppo, Huawei and their sister brands). Look for *Autostart*.
- **Copy here, paste on your laptop:** only in the full version, see [below](#copying-from-the-phone).
- **One tap to send what you copied:** a button next to Wi-Fi and Bluetooth.

## Copying from the phone

Android doesn't let apps look at the clipboard in the background. So there are several ways, from least to most effort:

1. **By itself** (full version): switch on MyFileShare in Android's accessibility settings. It learns only *that* something was copied. It can't
   read the screen. Works for text, and for a picture while both are on the same Wi-Fi.
2. **One tap:** the **Send copied** button next to Wi-Fi and Bluetooth, or **Send what I copied** in the notification and in the app.
3. **Select text → Send to laptop** in the menu that appears.

## Good to know

- After each copy, Android shows "MyFileShare pasted from your clipboard". You can switch that off in the phone's settings under Privacy.
- Some banking apps don't start while any accessibility service is on. Use the one-tap way then.
- After a restart, the phone connects as soon as you have unlocked it once.
- On mobile data, files over 25 MB wait for Wi-Fi, unless you tap **Send now** or **Get it now**.
- Copied pictures travel only over the same Wi-Fi, copied text also over the internet.
- Passwords copied from a password manager are never sent from the laptop.
- Folders can't be sent. Zip them first.
- Speed is what your Wi-Fi gives. The 5 GHz network is usually several times faster than the 2.4 GHz one.
- In Windows 11, *Send to* is under **Show more options**.
- There are no automatic updates. Install a new version over the old one; the two stay connected.
- One phone per laptop. A phone can be connected to several laptops.
- Over the internet a pair can move about 5 GB a day at full speed. After that it goes on in small portions with pauses in between, because
  everybody shares one relay on a free plan. On the same Wi-Fi there is no limit.
- If that relay is ever used up for the day, only the same Wi-Fi works until the next day. You can [run your own](#building-it-yourself).

**Tested on** Windows 11 and Android 16. Older Android versions down to 10 should work, but nobody has tried them. The Linux version is not
finished.

## How it works

```mermaid
flowchart LR
  P["Phone<br/>(Kotlin)"] <==>|"same Wi-Fi: direct"| L["Laptop<br/>(Rust)"]
  P <-->|"anywhere else"| R["Relay<br/>(Cloudflare Worker)"]
  R <--> L
```

Both apps hold one quiet connection to a small relay. Over it they tell each other their addresses on the home network, and if they can, they
connect directly, so files travel at Wi-Fi speed. If they can't, everything goes through the relay. Without internet, the laptop finds the
phone by asking on the Wi-Fi.

- **Connecting:** the code on the laptop is a one-time key. While connecting, both sides agree on a new permanent key that is never shown or
  sent, so a photo of the code is worthless afterwards.
- **Every connection** gets fresh AES-256-GCM keys. The relay can't read, change or repeat anything.
- **What arrives** is never opened by itself, never overwrites a file, and can't choose its own folder.

More: [the protocol](docs/PROTOCOL.md) · [plan and decisions](docs/ai/PLAN.md) · [audit](docs/ai/AUDIT.md) · [design](DESIGN.md)

## Tech stack

| Part | Made with |
|---|---|
| Phone | Kotlin, Jetpack Compose, OkHttp, Google's code scanner |
| Laptop | Rust with [Tauri 2](https://tauri.app); the window is React 19, TypeScript and Tailwind 4, and exists only while it is open |
| Relay and website | TypeScript on Cloudflare Workers with a Durable Object, on the free plan |

```
apps/android   core/ is the protocol engine (plain Kotlin), app/ the Android parts
apps/desktop   src/ is the window, src-tauri/ the program, src-tauri/engine the protocol engine
apps/hub       the relay, and the small website in public/
docs           the protocol with shared test data, plan, audit
```

## Building it yourself

You need Node 24, Rust 1.88 or newer with the
[Visual Studio C++ build tools](https://tauri.app/start/prerequisites/), and Android Studio with SDK 37.

```powershell
git clone https://github.com/Zidarc/MyFileShare
cd MyFileShare
npm install
```

| | Command | Result |
|---|---|---|
| Laptop | `cd apps\desktop; npx tauri build --bundles nsis` | `src-tauri\target\release\bundle\nsis\` |
| Phone | `cd apps\android; .\gradlew :app:assembleFullRelease :app:assembleWebRelease` | `app\build\outputs\apk\` |
| Relay | `cd apps\hub; npx wrangler dev` | runs on this computer |

To sign the phone app with your own key, put a `keystore.properties` next to `gradlew` (`storeFile`, `storePassword`, `keyAlias`,
`keyPassword`). Without it, the debug key is used. A newer version only installs over an older one with the same key.

**Your own relay:** copy the easy version (`web` in the code) to `apps/hub/public/MyFileShare.apk`, run `npm run deploy`, and put the address you get into
`HUB` in `apps/desktop/src-tauri/src/main.rs` and `apps/android/app/src/main/kotlin/com/zidarc/myfileshare/App.kt`, and into the phone app's
`AndroidManifest.xml`. How much one pair may send is in `apps/hub/wrangler.jsonc`.

### Tests

```powershell
npm test                                                        # relay and window
cd apps\desktop\src-tauri; cargo test -p engine --features phone; cargo test -p myfileshare
cd apps\android; .\gradlew :core:test :app:testFullDebugUnitTest
```

The two engines can also be tested against each other: see the top of
[`InteropTest.kt`](apps/android/core/src/test/kotlin/com/zidarc/myfileshare/core/InteropTest.kt). Trying the laptop app without a phone is
described in [`apps/desktop/test/README.md`](apps/desktop/test/README.md).

## Credits

Made by [Zidarc](https://github.com/Zidarc). The idea comes from Apple's AirDrop and Universal Clipboard.

## License

[MIT](LICENSE)
