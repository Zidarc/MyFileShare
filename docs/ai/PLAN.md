# MyFileShare: plan

Repo: https://github.com/Zidarc/MyFileShare (public since 27 Dec 2026).
**Platform: native apps.** Android (Kotlin) + Windows and Linux (Tauri), joined by a small Cloudflare relay.

> **Changed on 23 Dec 2026.** Milestones M0 to M3 built a web app (PWA) and proved pairing, the relay and phone → laptop
> sharing. It is now replaced by real apps, because a web page can't stay connected in the background, can't start with the
> computer and can't touch the clipboard unless it is on screen. The old plan is in git: `git show 7a8d693:docs/ai/PLAN.md`.

## 1. Problem and users

- **Problem:** moving a file, a photo or some copied text between an Android phone and a laptop takes too many steps. Apple devices do it by themselves (AirDrop, Universal Clipboard).
- **Primary user:** me. A Vivo V2434 (Android 16), a Windows 11 laptop that also boots Fedora. No accounts.
- **The failing moment we fix:** "I copied it here, I need it there, now."
- **Two rules that decide everything else:**
  1. **It is always connected.** Pair once. After a reboot, a dead battery, a closed lid or a new Wi-Fi network, both sides find each other again without a tap.
  2. **It is light.** You should not be able to tell it is running. Budgets are in section 6.

## 2. Scope

| Must (v1) | Should | Won't (for now) |
|---|---|---|
| Copy on the laptop → paste on the phone, automatic | Copy on the phone → paste on the laptop, automatic (opt-in, see 3.3) | iPhone / Mac apps |
| Phone → laptop: share sheet, selected text, one-tap "send clipboard" | Right-click → Send to → Phone in Explorer and Nautilus | More than one phone per computer |
| Laptop → phone: drop, paste or pick files | Works with no internet when both are on the same Wi-Fi or hotspot | Notification mirroring, SMS, remote control |
| What arrives is on the clipboard, ready to paste, and saved in a folder | Mobile-data guard for big files | Folders (zip them first) |
| Items sent while the other side is off are delivered later | Pair the phone with several computers (Windows and Fedora on the same laptop count as two) | Accounts, cloud storage, auto-update |
| Any file size, resumes after a dropped connection | | |
| End-to-end encryption | | |

### How each action works (this is also the acceptance checklist)

| # | I do this | This happens |
|---|---|---|
| 1 | Copy text on the laptop | It is on the phone's clipboard within a second |
| 2 | Take a screenshot on the laptop (same Wi-Fi) | The phone can paste the image |
| 3 | Select text on the phone → **Send to laptop** in the text menu | It is on the laptop's clipboard |
| 4 | Copy anything on the phone → tap the tile or the notification button | It is on the laptop's clipboard |
| 5 | Share photos, files or a link from any phone app | They are in Downloads/MyFileShare on the laptop and on its clipboard: Ctrl+V pastes them |
| 6 | Drop files on the laptop window, paste them there, or right-click → Send to → Phone | They are in Downloads/MyFileShare on the phone, with a notification |
| 7 | Restart the phone or the laptop | They reconnect on their own |
| 8 | Send while the other device is off | It waits, and arrives when the device is back |
| 9 | Walk out of Wi-Fi in the middle of a transfer | It carries on over the internet from where it was |
| 10 | Turn the internet off, stay on the same Wi-Fi | Everything still works |

## 3. Big choices

### 3.1 The three that matter

| Choice | Option A | Option B | Pick and why |
|---|---|---|---|
| Laptop app | **Tauri**: a small Rust program; its window is a web page (React) that only exists while it is open | Electron: all TypeScript, but ships a whole browser: about 100 MB installed, 100+ MB of RAM all day | **A.** Rule 2. The cost is Rust, which is new to me; the UI stays React, and the Rust part is kept small and tested. |
| Phone app | **Native Kotlin + Compose** | Expo / React Native | **A.** An always-on service, share sheet, tile, text menu and boot start are all native Android features; in Expo each one needs Kotlin anyway. Same stack as Ishara. |
| How bytes travel | **Direct on the same Wi-Fi, relay otherwise.** Both sides hold a line to the relay, use it to swap addresses, then connect directly when they can | Relay only (what the PWA did), or Wi-Fi only (LocalSend, KDE Connect) | **A.** Direct is fast (Wi-Fi speed, not upload speed) and works in an internet outage. The relay covers mobile data and campus Wi-Fi that blocks device-to-device traffic. |

### 3.2 Smaller ones

| Choice | Pick | Why |
|---|---|---|
| Who listens on the Wi-Fi | **The phone listens, the laptop dials** | Windows Firewall blocks incoming connections on "Public" networks (this laptop's Wi-Fi is one) and opening it needs admin rights. Android has no such wall. |
| Relay | Keep Cloudflare Worker + Durable Object | Already deployed, free, sleeps when idle. It now forwards sealed frames and knows nothing about files. |
| Engines | One in Rust, one in Kotlin, one spec: [`docs/PROTOCOL.md`](../PROTOCOL.md) | A single Rust engine on both would need the Android NDK and hand-written bindings. Shared test vectors keep the two in step. |
| Where unsent items wait | On the sending device | No storage on the relay, nothing to clean up. The phone is practically always on. |
| Encryption | AES-256-GCM, keys derived from the pairing key | The relay only ever sees ciphertext. |

### 3.3 Automatic copy from the phone

Android 10+ lets an app *write* the clipboard from the background but only lets the app on screen *read* it. So:
- laptop → phone is fully automatic;
- phone → laptop is **one tap** by default (text menu, tile, notification button, share sheet);
- it can be made automatic by turning on an **accessibility service**, which is opt-in, off by default, and only looks for "something was copied".

## 4. Architecture

```mermaid
flowchart LR
  subgraph Phone["Android phone"]
    IN["Share sheet, text menu,<br/>tile, notification"] --> SVC["Foreground service<br/>(Kotlin engine)"]
    SVC --> CLIPP[("Clipboard")]
    SVC --> DLP[("Downloads/MyFileShare")]
  end
  subgraph Laptop["Windows or Linux laptop"]
    WATCH["Clipboard watcher"] --> BG["Tray program<br/>(Rust engine)"]
    WIN["Window (React)<br/>only while open"] <--> BG
    BG --> CLIPL[("Clipboard")]
    BG --> DLL[("Downloads/MyFileShare")]
  end
  subgraph CF["Cloudflare (free)"]
    HUB["Worker + Durable Object<br/>one room per pairing"]
  end
  SVC <==>|"same Wi-Fi: direct TCP, laptop dials phone"| BG
  SVC <-->|"anywhere: WebSocket"| HUB
  HUB <-->|WebSocket| BG
```

**Sending a photo from the phone**

```mermaid
sequenceDiagram
  actor Me
  participant App as Phone service
  participant PC as Laptop service
  participant Clip as Laptop clipboard
  Me->>App: Share → MyFileShare
  App->>App: copy into the outbox (survives a restart)
  App->>PC: file {name, size}, then sealed 256 KB chunks
  PC-->>App: ack every chunk (at most 4 MB in flight)
  PC->>PC: write to a .part file, then rename into Downloads
  PC->>Clip: put the image and the file there
  PC-->>App: done → the outbox copy is deleted
  PC->>Me: "Photo from vivo. Press Ctrl+V to paste."
```

**Repo layout**

```
apps/hub       Worker + Durable Object (relay); public/ is the small website (/, /pair, downloads)
apps/desktop   Tauri app: src/ is the React window, src-tauri/ the Rust program, src-tauri/engine the protocol engine
apps/android   Kotlin app: core/ is the protocol engine (plain Kotlin, tested on the PC), app/ the Android parts
docs           PROTOCOL.md (the contract), protocol-vectors.json (shared test data), ai/ (plan, handoff, audit)
```

## 5. Data model

No database. Each device keeps one small file.

| What | Fields | Where |
|---|---|---|
| Pairing | key, hub address, other device's name, its last Wi-Fi addresses | Laptop: one. Phone: a list. |
| Item (history and outbox in one list, newest 100) | id, direction, kind (text / file), name, type, size, path, state (waiting, moving, done, failed, stopped), time | Both |
| Settings | clipboard sync on/off, start with the computer, save folder | Laptop (phone: clipboard sync) |

Automatic clipboard copies are never written to disk and never appear in the history.

## 6. Budgets (measured before release, results go in the README)

| | Budget |
|---|---|
| Laptop, window closed | ≤ 40 MB RAM, 0% CPU, no polling timers on Windows |
| Laptop installer | ≤ 10 MB |
| Phone, idle | no wake locks, no polling, one tiny keepalive every few minutes |
| Phone app | ≤ 5 MB |
| Clipboard text | ≤ 1 s end to end |
| Files on the same Wi-Fi | limited by the Wi-Fi, not by the app |

## 7. Milestones

- [x] **M0 to M3: web prototype.** Pairing, relay, phone → laptop sharing. Replaced by the apps below.
- [x] **A1: Protocol.** `docs/PROTOCOL.md` and test vectors. `89f287b`
- [x] **A2: Relay.** One socket per role, forwards sealed frames; small website; retires the PWA (including its service worker). `62226a7`. Online since 23 Dec 2026.
- [x] **A3: Rust engine.** Session, hub link, Wi-Fi link, transfers with resume. 11 unit and 10 two-device tests. `f4c056d` to `ddefdd0`
- [x] **A4: Laptop app** for Windows: tray, window, clipboard, notifications, "Send to", start with the computer. Linux is built but not finished (section 13).
- [x] **A5: Kotlin engine.** Same protocol, same vectors, tested against a misbehaving computer and against the Rust engine through the real relay code.
- [x] **A6: Phone app.** Service, start after a restart, share sheet, text menu, tile, notifications, setup checklist, screens.
- [x] **A7: Automatic copy from the phone** (opt-in accessibility service, only in the `full` version).
- [x] **A8: Whole system** on an Android 16 emulator + the real laptop app: the checklist in section 2, and the budgets (section 14).
- [ ] **A9: Packages.** Windows installer and signed phone apps are done (`release/`). The relay and the website are online. Left: Linux packages.
- [x] **A10: Audit** ([`AUDIT.md`](AUDIT.md)), fixes, README.

## 8. Risks

1. **Vivo closes background apps.** Funtouch OS has its own "Autostart" and "Background power" switches on top of Android's battery setting, and an app can't read or flip them. The phone app shows a setup checklist with buttons that open the right screens. Needs a check on the real phone.
2. **A sleeping phone** may drop its line to the relay. It reconnects when the network or the screen comes back, and the laptop can wake it over Wi-Fi by dialling. If that isn't enough, the next step is Firebase push (needs a Google project; left out for now).
3. **Linux on Wayland** hides the clipboard from background apps. KDE has a protocol for it (data-control); GNOME doesn't, but lets X11 programs through its X11 bridge. Both paths are built in; only real Fedora can confirm.
4. **Android developer verification.** From 2027 Google plans to require apps installed outside the Play Store to come from a registered developer worldwide (four countries since 30 Sep 2026). A free "limited distribution" account covers up to 20 devices; installing over USB stays possible.
5. **Local network permission.** Apps that target Android 17 must ask before using the local network. We target 36, where it is granted. Raising the target later means adding that prompt.
6. **Free relay limits:** 100,000 requests a day, incoming messages counted 20 to 1. A 1 GB file over the relay is about 1,600 requests (64 KiB pieces, each with an answer), so about 60 GB a day for everybody together. The account has no paid plan (checked 27 Dec 2026): over the limit, the relay rests until midnight UTC and there is no bill.

### Thinking like an attacker

| Attack | Answer |
|---|---|
| Photograph the QR code | It is single use: while pairing, both sides compute a new 256-bit key (ECDH) that is never shown or sent. Before that, whoever scans it first shows up by name on the laptop. |
| Send me a pairing link of theirs | The phone always asks, and shows the computer's name. |
| Read or change traffic (relay, Wi-Fi) | Sealed frames with a fresh key per connection and a counter: reading, editing, replaying and reordering all fail. |
| Send a file named `..\..\Startup\x.exe` | Names are reduced to a safe file name; nothing is ever overwritten or opened by itself. |
| Hit the phone's open port | It answers only someone who knows the pairing's id, limits size and time, and gives nothing away. |
| Steal the laptop's disk | On Windows the key is encrypted with the Windows account (DPAPI). |
| Copy a password on the laptop | Password managers mark such copies; marked copies are not sent. There is also an off switch. |

## 9. Deliberately left out

- **Forward secrecy** (a key exchange on top of the pairing key): only matters if someone records the traffic *and* later steals a device. Can be added as protocol version 2.
- **Storage on the relay, push notifications, auto-update, crash reporting, CI for Android signing.**
- **The web app.** Keeping it would mean a third client speaking the protocol.
- Parked idea: WhatsApp voice note → text.

## 10. Assumptions

- One phone; one or more computers. Files go to the computer that is online; the phone asks only if several are.
- The `*.workers.dev` address is fine. A pairing remembers its own relay address, so moving later is possible.
- Unsigned Windows installer (SmartScreen may warn once). A certificate costs money every year.
- Apps are installed by hand from the website or a cable.

## 11. Decisions log

| Date | Decision | Reason |
|---|---|---|
| 7 to 16 Dec | Prototype decisions (PWA, relay, IndexedDB, chunk format) | See `git show 7a8d693:docs/ai/PLAN.md`, section 10 |
| 23 Dec (plan) | Apps instead of a PWA | I want this long term, always connected, and light |
| 23 Dec (plan) | Tauri, not Electron | "Minimum use": Electron keeps a browser running all day |
| 23 Dec (plan) | Phone listens, laptop dials | No firewall rule, no admin prompt |
| 23 Dec (plan) | The QR key is single use; the permanent key comes from a key exchange (ECDH P-256) | A photo, the browser history or a recording of the pairing can't be used later |
| 23 Dec (plan) | Target Android API 36, not 37 | Keeps local network access without a prompt |
| 23 Dec (plan) | No confirmation prompts on the receiving side | Both devices are mine; a prompt would defeat the point |
| 23 Dec (plan) | Phone keepalive every 4 minutes | Measured: the relay doesn't drop a silent connection (7 minutes tested) |
| 23 Dec (dev) | Read the clipboard only after 100 ms of quiet, and not at all when sharing is off or no phone is paired | Reading at once made the *copying* program fail ("Requested Clipboard operation did not succeed") |
| 23 Dec (dev) | One click opens only passive file types; all others are shown in their folder | A list of dangerous types can never be complete (security review) |
| 23 Dec (dev) | No "downloaded from the internet" mark on received files | They come from my own phone, like over a cable; the list above covers the risk |
| 23 Dec (dev) | Pictures over 100 megapixels are not put on the clipboard as a picture (the file still is) | A tiny file can claim to be gigantic and fill the memory (security review) |
| 23 Dec (dev) | Linux clipboard: `wl-clipboard-rs` where "data control" exists (KDE, Sway), else our own small X11 client (`clipboard/x11.rs`) | GNOME mirrors its clipboard to X11 only. The usual library picks the wrong route there. |
| 23 Dec (dev) | A Quit button in the settings too | GNOME (Fedora's default) hides tray icons |
| 23 Dec (dev) | Silence while receiving → `ping` → no answer → drop the link | The receiver is owed nothing, so a sender that vanished looked "moving" forever, and would keep a phone awake |
| 23 Dec (dev) | Linux packages are built and tried in GitHub Actions, started by hand | This laptop has no Linux; free minutes are enough |
| 23 Dec (dev) | On the phone every computer has its own list of items | One `Peer` in Kotlin is then the same thing as the whole Rust engine |
| 23 Dec (dev) | Pairing again with a computer of the same name and system replaces the old pairing | It forgot us, so the old one is dead |
| 23 Dec (dev) | Two versions of the phone app from the same code: `web` (on the website, one tap to send a copy) and `full` (installed from the laptop with a cable, can send copies by itself) | Google Play Protect [blocks downloaded apps](https://support.google.com/android/answer/2812853) that contain an accessibility service, and automatic copying needs one. Apps installed over USB are not blocked. |
| 23 Dec (dev) | Phone keepalive starts at 4 minutes and grows to 15 | Measured: a silent connection was still alive after 10, 16 and 25 minutes. Fewer wake-ups, same result. |
| 23 Dec (dev) | The laptop never opens a received link by itself | Clicking the notification does. A phone that shares something by accident shouldn't open pages. |
| 23 Dec (dev) | "Send what I copied" with nobody there waits like any other item, except passwords | A password should not lie around in a queue |
| 23 Dec (dev) | What we put on the phone's clipboard is labelled and never sent back; copies that travel by themselves give no notification | No echo between the devices, no noise |
| 23 Dec (dev) | A pairing link from outside can't choose the relay | Any website can make such a link |
| 23 Dec (dev) | The copy service only learns that *something* was copied; it can't read the screen | It works without that right, so it doesn't ask for it |
| 23 Dec (dev) | On Vivo the sign for a copy is the system's own short message | Tested on the V2434: no other sign arrives there |
| 23 Dec (dev) | New message `want`: the receiving side can say "get it now" for a file that waits because of mobile data | Before, only the sender could, and the sender is usually the device that isn't in your hand |
| 23 Dec (dev) | Received files get a free name chosen by us ("name (2)") | Android's own way fails when a file manager deleted an older file without telling the media list |
| 23 Dec (dev) | Photos from the picker are named by the moment they were taken | Android gives only a number instead of the name |
| 23 Dec (dev) | Without the relay the laptop looks for the phone every 20 seconds, with it 4 times and then waits for word from the phone | Without internet nothing else can tell it. It was 60 seconds, and 36 seconds passed in a test. |
| 23 Dec (dev) | The Windows installer is not on the website | Nothing needs it there; the phone app is, because the pairing page offers it |
| 27 Dec (dev) | A pair may send about 5 GB a day over the relay, then in portions | One heavy user or a broken app must not take the day from everybody. The relay only says "the other one is away", so the apps needed no change |
| 27 Dec (dev) | No limit by IP address | It would not help: Cloudflare counts the request before our code runs. And many phones share one address on mobile data |
| 27 Dec (dev) | The start page links to the Windows installer on the GitHub release | The repo is public now, and a visitor needs both. The file itself stays on GitHub, so there is one copy to update |

## 12. The Android app in detail

Package `com.zidarc.myfileshare`, minSdk 29, targetSdk 36. Two versions from the same code: `web` (downloaded from the website) and `full`
(installed with a cable, has the copy service). Release builds are shrunk by R8 and signed with the key named in the gitignored `keystore.properties`.

**The engine is `core/Engine.kt`.** The app gives it a name, a state file, an `Inbox` (where files go) and a function that gets the
events. It calls `start`, `send`, `copied`, `network`, `check`, `invited` / `accept` / `dismiss`, `cancel` / `retry` / `force` / `clear`,
`unpair`. It draws `Event.Changed(snapshot)`; `snapshot.computers` is sorted so the first one is the one to send to.

| Part | How |
|---|---|
| Service | Foreground service of type `connectedDevice`, `START_STICKY`; also started by `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED` |
| Staying connected | Default-network callback → `engine.network(available, metered, moved)`; screen on or app opened → `engine.check()`; `AlarmManager.setAndAllowWhileIdle` every 4 to 15 minutes → `engine.check()` |
| Battery | `Event.Busy(true)` → a partial wake lock with a time limit, `Busy(false)` → release. Multicast lock only on Wi-Fi *without* a relay connection. Nothing else keeps the phone awake. |
| Received text | `setPrimaryClip` + notification (Open if it is a link) |
| Received files | MediaStore `Downloads/MyFileShare` with `IS_PENDING` until finished, so they can be resumed; throw `NoSpace` when they can't fit |
| `Event.ClipImage` | Cache file + `FileProvider` address on the clipboard. Never in the list. |
| Sending | Share sheet (one or many) with a Direct Share shortcut per computer; `ACTION_PROCESS_TEXT` "Send to laptop"; Quick Settings tile and a notification button that open an invisible activity to read the clipboard (only an app on screen may); pickers in the app |
| Shared files | Copied into private storage first (`files/outbox/<id>/<name>`), because the permission to read them ends with the share. Accept only `content://`. Add a missing extension from the type. The engine deletes the copy when the laptop has it. |
| Pairing | `https://<hub>/pair#k=` (App Link, needs `assetlinks.json`), `myfileshare://pair?hub=&k=` (from the website's button), and scanning inside the app. **Always** ask first, with the computer's name. |
| Setup checklist | Notifications, battery "unrestricted", Vivo's Autostart and background power pages (known vivo/iqoo activities, else the app info page) |
| Automatic copy (A7) | Opt-in accessibility service: on a "copied" sign (ClipboardOverlay window, or a click on copy/cut) it shows a 1×1 focusable `TYPE_ACCESSIBILITY_OVERLAY`, reads the clipboard and removes it. Text only; skip `EXTRA_IS_SENSITIVE`. |
| Privacy | `allowBackup=false`. Diagnostics go to a file (Vivo drops app logs) and never contain what was sent. |
| Look | `DESIGN.md`: Material 3, 48 dp targets, edge to edge, dark theme, large fonts |

## 13. What is left, in order

1. **On the real phone** (Vivo V2434), what an emulator can't show: scanning the code, whether the copy service stays on, Vivo's Autostart
   page, a restart, a night without touching it, finding the phone on the home Wi-Fi without internet.
2. **Linux** (the user's order, 23 Dec: Windows and phone first). The cloud build makes the packages and passes the unit tests; only the
   try-out on X11 and Wayland fails (`gh run view 51249023676 --log-failed`). Start another with `gh workflow run linux.yml`.

**Online since 23 Dec 2026:** relay and website, version `9a606d88-b892-402f-a9b6-08cb6ef3417f` since 27 Dec 2026 (limit for each pair), before that
`a0bc3440-d238-4443-82a9-cff50ef6ae06` (new start page) and `e3f5216f-4943-4faf-96f2-b04c186b1724`. Checked with the signed phone app (emulator) and the
final Windows program: connecting through the link in the code, text and files both ways, copying by itself, laptop closed, phone restarted. To
put a new version online: fresh `web` app into `apps/hub/public/MyFileShare.apk`, then `npm run deploy` in `apps/hub`. To go back:
`npx wrangler rollback <version>`; the old web app was `84477d23-9ab7-4d86-9fa6-a45f9e685671`.

## 14. Building and testing on this laptop

- **Rust** 1.100.1 lives in `E:\DevCache` (user variables `RUSTUP_HOME`, `CARGO_HOME`, cargo on the PATH; set on 23 Dec). With
  clippy, without rustfmt. The server cut off the download of the Linux target once, so Linux code is checked in GitHub Actions only.
- **Android:** `JAVA_HOME=C:\Program Files\Android\Android Studio\jbr`, `ANDROID_HOME=D:\Android\Sdk`, `GRADLE_USER_HOME=D:\Android\gradle-home`,
  `ANDROID_AVD_HOME=D:\Android\avd`. The Android 16 image is installed (23 Dec). The emulator `mfs` is ours, `ishara` belongs to another project;
  it needs `-gpu swiftshader_indirect`. The user's own phone may be plugged in: always name the emulator (`adb -s emulator-5554`).
- **Tests:** `npm test -w apps/hub` · `cargo test -p engine --features phone` and `cargo test -p myfileshare` in `apps/desktop/src-tauri` ·
  `npm test -w apps/desktop` · `gradlew :core:test` in `apps/android`.
- **Builds:** `npx tauri build --debug --no-bundle` takes 40 s, the installer (`npx tauri build --bundles nsis`) about 5 minutes, both phone apps
  (`gradlew :app:assembleFullRelease :app:assembleWebRelease`) about 6.
- **Trying the laptop app without a phone:** `apps/desktop/test/README.md`.

**Measured on 23 Dec 2026** with the release builds, connected over Wi-Fi, one minute at rest: laptop 6.4 MB private memory and 16 ms of processor
time (window open: 118 MB in 7 processes, 6 of them WebView2); phone (emulator, screen off) 29 MB, 0 ms, no wake lock. Installer 2.2 MB, phone app 3.1 MB. A text over the live relay is confirmed after
0.35 to 0.41 s.
