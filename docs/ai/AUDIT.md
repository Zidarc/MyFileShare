# Audit

Written in audit mode (`/audit`). Dev mode fixes items and ticks them off with the commit.

## Latest audit
- **Date:** 23 Dec 2026 · **Scope:** everything that belongs to the pair Android + Windows: relay, both engines, laptop app, phone app,
  installers, dependencies, git history. The Linux parts were only read. · **Commit audited:** `057959e`
- **How:** read all code, a second independent review, clippy and Android lint, `npm audit`, all 641 Rust and Android libraries looked up
  at osv.dev, and the real Windows app against the phone app in an emulator (Android 16).
- **Result:** nothing critical, no way in for strangers found. Three bugs that a user would run into, the rest is smaller.

## Findings
Severity: 🔴 critical · 🟠 high · 🟡 medium · ⚪ low. IDs start with F, because A1 to A10 are milestones in the plan.
**Proof:** T = a test that fails on the audited commit, S = seen in the running apps, R = by reading the code.

| Done | ID | Sev | Where | Problem | Fix | Fixed in |
|---|---|---|---|---|---|---|
| [x] | F1 | 🟠 | `engine.rs:895` (`pump`) | The laptop program ends without a word if a copied picture is still waiting, its file can't be opened any more, and something else is behind it in the list: the loop runs past the end of the shortened list. (T) | Go through ids, not positions. | `b09e0f4` |
| [x] | F2 | 🟠 | `Presence.kt:71` | The alarm that checks the connection every 4 to 15 minutes takes the same wake lock ("stay awake") as a running transfer, for 5 seconds. After that the phone may sleep in the middle of a big file. (S: lock gone 8 s after the alarm, file still moving) | A lock of its own for the alarm. | `c8e1a64`, seen on the emulator: still awake 9 s after the alarm |
| [x] | F3 | 🟠 | `main.rs:239`, `main.rs:345` | If the phone disconnects while the laptop's window is open, the window shows no code and says "No internet on this computer", also after opening it again from the tray. (S) | Ask for a code whenever a window needs one. | `c8e1a64` |
| [x] | F4 | 🟡 | `main.rs:146` | "Start with the computer" switches itself on again at every start, because only a changed setting creates the file that marks the first run. Doing it on the first run only would be wrong too: installing a newer version runs the old uninstaller, which removes the entry. (S, installer script) | Remember the wish. Put the entry back only if it is missing, so switching it off in the Task Manager counts as well. | `d9bc7da`, `8dc2efd` |
| [x] | F5 | 🟡 | `engine.rs:1089` (`complete`) | A file that is arriving while the folder for received files is changed to another drive is deleted at 100%, because it can't be renamed across drives. (T) | Finish it in the folder where it started. | `b09e0f4` |
| [x] | F6 | 🟡 | `engine.rs:895`, `Peer.kt:251` | A copied picture that got stuck is sent later over mobile data, or replaces what was copied in the meantime, even hours later. (T) | Only over Wi-Fi, for ten minutes at most, and only the newest copy. | `b09e0f4`, `2eff046` |
| [x] | F7 | 🟡 | `engine.rs:1171`, `Peer.kt:445` | Cancel a file while the sender is away, clear the list, and it arrives anyway when the sender is back. (T) | Remember it until the sender knows, as is done the other way round. | `b09e0f4`, `2eff046` |
| [x] | F8 | 🟡 | `hub.rs:130`, `Relay.kt:135` | On slow internet, a connection that works is given up in the middle of a file: the answer to "still there?" waits behind the file's pieces for longer than we wait for it. (T) | Every piece that arrives is a sign of life too. | `b09e0f4`, `2eff046` |
| [x] | F9 | 🟡 | `engine.rs:1183`, `main.rs:345` | The window can say "Connected over Wi-Fi" long after the phone's battery died. Opening it checks nothing, and a check only asks the relay. (T, S) | Opening the window asks the phone itself. | `c8e1a64` |
| [x] | F10 | 🟡 | `engine.rs:452`, `Engine.kt:244`, `main.rs:62` | The files with the pairing and the settings are replaced without waiting for the disk. After a power cut they can be empty. (R; the wait costs 1.5 ms) | Flush before replacing. | `b09e0f4`, `c8e1a64`, `2eff046` |
| [x] | F11 | 🟡 | `engine.rs:417`, `main.rs:144` | If another program (virus scanner, backup) has such a file open for a moment while the laptop starts, the pairing counts as lost and is overwritten later. (T) | Try again for a few seconds. | `b09e0f4`, `c8e1a64` |
| [x] | F12 | 🟡 | `Home.kt:195` | "Try again" on something the user cancelled does nothing on the phone. (S) | Only offer it where there is still something to send, and make it work there. | `2eff046` |
| [x] | F13 | ⚪ | `engine.rs:1160`, `Peer.kt:428` | Cancel and "Try again" while the other device is away: its half of the old file stays "Paused" there for good. (T) | Keep the old one until they know. | `b09e0f4`, `2eff046` |
| [x] | F14 | ⚪ | `engine.rs:1005`, `Peer.kt:415` | Copied pictures never show in the list but count towards its 100 places, so after 100 pictures it is empty. (T) | Take them out as soon as they are done. | `b09e0f4`, `2eff046` |
| [x] | F15 | ⚪ | `system.rs:68` | No notification for a text with a control character in it, such as the soft line break of Word. (S) | Replace those in notifications. | `d9bc7da` |
| [x] | F16 | ⚪ | `App.tsx:11`, `Screens.kt:43` | Whoever disconnects in the settings and connects again lands in the settings. (S on the phone) | Leave the settings when the pairing ends. | `d9bc7da`, `2eff046` |
| [x] | F17 | ⚪ | `Screens.kt:68` | If only the phone forgot the pairing (reinstalled, new phone), it says "your laptop shows a code", but the laptop shows none. (R) | Say what to do then. | `2eff046` |
| [x] | F18 | ⚪ | `App.tsx:12` | A message such as "… is a folder" stays in the window, on every page, until the next action. (R) | Let it go after ten seconds. | `d9bc7da` |
| [x] | F19 | ⚪ | `Parts.kt:49` | Screen readers don't say that a button is a button. (S: class `View` in the accessibility tree) | Give them the role. | `2eff046` |
| [x] | F20 | ⚪ | `Outbox.kt:41` | The phone may fall asleep while it copies a big shared file, if the screen goes off right after sharing. (R) | Stay awake while copying. | `2eff046` |
| [x] | F21 | ⚪ | `apps/hub/package.json:7` | Deploying without the phone app in `public/` would offer the start page as `MyFileShare.apk`. (R) | Refuse to deploy without it. | `dacb913` |
| [x] | F22 | ⚪ | `README.md`, `docs/PROTOCOL.md:31`, `docs/ai/PLAN.md` | The README still describes the old web app, the protocol still says 4 instead of 4 to 15 minutes. (S) | Rewrite. | `54020d7` |

## Second look, at the fixes themselves
A second independent review of everything changed since the audit (23 Dec 2026). All of these are fixed in `8dc2efd`.

| Done | ID | Sev | Where | Problem | Fix |
|---|---|---|---|---|---|
| [x] | F23 | 🟡 | `engine.rs`, `Peer.kt` | A transfer that is cancelled in the seconds after the connection silently died: the other side never hears it. It keeps waiting, or starts the file again if the list was cleared. (T) | "Stop" is followed by a question, and only its answer counts as "they know". Until then it is said again on the next connection. |
| [x] | F24 | ⚪ | `system.rs` (`in_autostart`) | Switched off in the Task Manager, then updated: it starts with Windows again. (S) | Read Windows' own note about that, which survives the update. |
| [x] | F25 | ⚪ | `CopyService.kt` (`send`) | A copied picture that takes long to read replaces a text that was copied after it. (R) | Drop it if something newer was copied. |
| [x] | F26 | ⚪ | `engine.rs` (`on_stop`, `forget`) | What both sides gave up on while apart, or what was cancelled before disconnecting, stays in the laptop's file for good, invisible. (T) | Nobody is left to tell, so forget it. |
| [x] | F27 | ⚪ | `engine.rs` (`Cmd::Retry`) | A double click on "Try again" while the phone is away sends the file twice. (T) | The old entry can only be tried again once. |

## Known and accepted
- **One pair can't use up the relay any more** (27 Dec 2026: about 5 GB a day each, 8% of the free allowance). Somebody who does it on purpose
  still can: Cloudflare counts a request before our code can refuse it, and its firewall can't be set up for a `workers.dev` address. Then the
  internet path rests until the next day, Wi-Fi goes on, and there is no bill.
- The first phone that scans a code is the one that gets paired. The laptop shows its name, a code works once and for ten minutes at most.
- On the same Wi-Fi, a device can recognise "that is the same pair as yesterday" by the id in the first message. It can't read anything.
- The phone's port is open on every network it is in. It answers only to its own computers, and is limited in size, number and time.
- Texts in the list are stored unencrypted in the user's own profile. The pairing key isn't.
- When a batch pauses in the middle, its first files are announced at the pause and once more with the whole batch.
- Copy a text while the other device is away, then something that can't travel by itself (a file, or a picture without Wi-Fi): the text still
  arrives if the device is back within ten minutes.
- **Linux, for later:** `zvariant`, `zvariant_derive` and `zbus_names` are no longer maintained (RUSTSEC-2026-0370 to 0372). They come with
  `tauri-plugin-single-instance` and are not part of the Windows app.
- Not tested, because it needs the real thing: Google's code scanner, vivo's battery rules over a day, Android 10 to 15.

## Checked and fine
- **Secrets:** none in the files or anywhere in the git history. The signing key is outside of git.
- **Encryption:** new keys for every connection, no key and counter used twice (also against a relay that replays old messages), damaged,
  repeated or foreign frames are refused, pairing codes are single use, the relay sees only sealed frames.
- **Input from outside:** file names (paths, reserved names, tricks with invisible characters), sizes that lie, pieces that don't fit, huge
  pictures, links that name another relay, shares from other apps that point into our own folder.
- **What a received file can do:** nothing by itself. Only passive types open with one click, all others are shown in their folder.
- **The laptop's window** can call only our own commands and loads nothing from the internet.
- **The phone app** asks for 9 permissions, none of them for storage, contacts, camera or location, takes no part in backups, and its
  only open doors are the start screen, the share target and the quick settings tile.
- **Dependencies:** no known weakness in 503 Rust, 138 Android and all npm packages.
- **Idle use:** laptop 6 MB of its own memory and 0% CPU with the window closed, phone 25 MB, 0% CPU and no wake lock.
- clippy and lint: only matters of style.
