# Handoff log (newest on top)

## 2026-12-27 · dev · Version 1.0.0 is released and the repo is public
- **Done:** the user tested both apps on their own phone and laptop. README has download links and step-by-step install for laptop and phone. `install-on-phone.ps1` also finds `adb` in a `platform-tools` folder next to it. Release `v1.0.0` with `MyFileShare-Setup.exe`, `MyFileShare.apk` (`web`), `MyFileShare-full.apk`, `install-on-phone.ps1`; the apps are the builds from `8dc2efd`.
- **Decisions:** the README links to `releases/latest/download/<name>`, so keep these four file names in every release. Raise the version in `tauri.conf.json`, `Cargo.toml` and `build.gradle.kts` (also `versionCode`) first.
- **Online:** the start page offers the Windows program too (links to the GitHub release). Version `a0bc3440`; the relay code is the same as in `e3f5216f`.
- **Limit for each pair** (`6671c6c`, about 5 GB a day over the relay, then in portions): tested with both engines through a relay with a tiny limit. It works once `npm run deploy` in `apps/hub` has run after that commit; compare `npx wrangler deployments list`. Going back: `npx wrangler rollback a0bc3440-d238-4443-82a9-cff50ef6ae06`.
- **Cost:** checked, there is no way to a bill: no paid Cloudflare plan, one Worker, GitHub is free for public repos. Never upgrade to Workers Paid without a spending limit.
- **Next:** dev should do Linux when the user asks (`gh run view 51249023676 --log-failed`).

## 2026-12-23 · dev + audit · Windows and Android apps are finished and online
- **Done:** every finding of the audit (F1 to F22) and of a second review of the fixes (F23 to F27), each checked. Final builds from `8dc2efd`: `release/MyFileShare-Setup.exe`, `release/MyFileShare-full.apk`, `release/install-on-phone.ps1`, and the `web` app in `apps/hub/public/`. README rewritten, with screenshots and measured numbers. Tests: phone 39, laptop engine 32, laptop app 6, window 3, relay 4, all pass.
- **Decisions:** every `stop` is followed by a `ping`, and only the `pong` proves that the other side heard it (`docs/PROTOCOL.md`). The laptop app respects "off" in the Task Manager, also after an update. `npm run deploy` refuses without the phone app in `public/`. The rest is in PLAN section 11.
- **Online:** relay and website (version `e3f5216f`). The signed phone app (emulator) and the final Windows program were connected over them: text and files both ways, copying by itself, laptop closed, phone restarted. Going back: PLAN section 13.
- **Open:** what only the user's real phone can show: scanning the code, the copy service and Autostart on the vivo, a restart, a night at rest, finding it on the home Wi-Fi without internet. GitHub About is up to date (changed 2026-12-24).
- **Rules:** commit messages are a plain description: no co-author, no session link. The user's phone may be plugged in, so always `adb -s emulator-5554`. The signing key is in `apps/android` (gitignored), with a copy in the user's private backup folder; without it no update installs over the app.
- **Next:** dev should fix what the user finds on the phone, then do Linux (`gh run view 51249023676 --log-failed`).

## 2026-12-23 · audit + dev · Windows and Android pair is built and audited, about half of the audit is fixed (stopped at the usage limit)
- **Done:** laptop app with installer, phone app (flavours `full` = with copy service, `web` = without), relay, website, install script. `docs/ai/AUDIT.md` has 22 findings (F1 to F22). Fixed and checked: F1, F3, F5, F9, F11, and the laptop's half of F6, F7, F8, F10, F13, F14 (30 engine tests pass).
- **How the phone's half goes** (same as `engine.rs` in `b09e0f4`): `Item.gone` hides an item and removes it at the end of a step unless `untold`; `untold` without `sent`, but the pump tells only about `sent` ones, received ones are answered when they are offered again; clips only over Wi-Fi, 10 minutes, newest only, `lastClip` also for pictures; `Relay.onFrame` extends the wait for the pong; `fd.sync()` before the rename in `Engine.save`.
- **Decisions:** F4: keep `autostart` in `settings.json` (default true) and put the start entry back only if the `Run` value is missing (`windows-registry`, already in the tree), because an update runs the old uninstaller, which deletes it. More in PLAN section 11.
- **Open:** F2 needs a check on the emulator, then F4, F12, F15 to F22. **The live relay is still the old one, so the new apps can't pair yet.** Deploying (`npm run deploy` in `apps/hub`) was refused by the permission check and needs the user's word. All built APKs and the installer are older than the fixes: rebuild first, copy the `web` APK to `apps/hub/public/MyFileShare.apk`. PLAN section 7 ticks and sections 12 to 14 are out of date.
- **Rules:** commit messages are a plain description, no co-author, no session link. The user's phone (vivo) may be plugged in: always `adb -s emulator-5554`. The signing key is in `apps/android` (gitignored), with a copy in the user's private backup folder.
- **Next:** dev should do the phone's half of F6, F7, F8, F10, F13, F14 with F12 first, then the rest of the audit, README, final builds, deployment.

## 2026-12-23 · dev · Rebuilding as real apps: laptop app works on Windows, phone engine written, Android app not started (paused)
- **Done:** PWA replaced by a plan for native apps. A1 to A3 finished: `docs/PROTOCOL.md`, relay (`apps/hub`), Rust engine (`apps/desktop/src-tauri/engine`, 21 tests pass). A4: the Windows app works with a stand-in phone (text, files, pictures, reconnect; 5 to 7 MB private memory, 0% CPU when closed). A5: Kotlin engine (`apps/android/core`) compiles, only its protocol part is tested. All pushed.
- **Decisions:** PLAN section 11. What the user asked for (23 Dec): Android + Windows, then Linux; apps, not a website; the connection must survive either device being off; light on resources; don't ask, take the best decision, the user tests the final product; small commits, pushed, **no co-author**; audit at the very end.
- **Open:** cloud Linux build 51249023676 was still running (started 04:40 UTC, stops by itself after 45 min). 4 security findings in the Kotlin engine are not fixed (PLAN section 13, step 3). The live site still runs the old web app; nothing is deployed. README still describes the web app.
- **Next:** dev should follow PLAN section 13 from step 1: `gh run view 51249023676` (add `--log-failed` if it failed). Android design is in section 12, build and test commands in section 14, trying the laptop app without a phone in `apps/desktop/test/README.md`.

## 2026-12-16 · plan · M3 (phone → laptop) fully specced, ready for dev
- **Done:** PLAN section 11 "M3" has the spec: sequence diagram, `injectManifest` + `apps/web/src/sw.ts`, manifest `share_target`, IndexedDB v2 with an `outbox` store (shared `db.ts`), Worker fallback for `POST /share-target`, protocol (`file-start`/binary chunks/`file-end`/`ack`/`text`), `/send` page, laptop receive view, limits, a 7-step dev order and "done when". Also moved the M2 dev decisions into section 10. Commits `4d6d0a4`, `71c1903`.
- **Decisions:** binary chunk frames (16-byte id + 4-byte index + ≤256 KB), not base64; the phone outbox holds items while the laptop is offline (no hub storage until M5); messages carry `to: Kind` so M5 reuses them; 100 MB/file, 10 files/share; items on the laptop are in memory only (history = M4).
- **Open:** share-sheet label: default **MyFileShare**; the user may want `short_name` renamed (e.g. "Desktop"). WhatsApp/odd MIME types still untested on the real phone.
- **Next:** dev should follow the M3 dev order in PLAN section 11, starting with the protocol messages + chunk codec + tests, and switch the service worker to `injectManifest` in its own commit with the M1/M2 e2e tests still passing.

## 2026-12-16 · dev · M2 (pairing) done, deployed and checked on the real phone
- **Done:** QR pairing per PLAN section 11. `packages/protocol` (hello/presence, makeKey, roomIdFromKey, parsePairUrl + Vitest, 6 tests); `apps/hub` Room relays between sockets, per-device presence via `serializeAttachment`, max 4 sockets (1008), auto ping/pong, rooms must be 64-hex; `apps/web` laptop QR (`uqr`) + copy-link, `/pair` page, IndexedDB record (`pairing.ts`), `useHub.ts`, online dots, Unpair. Playwright: `e2e/hub.spec.ts` + `e2e/pairing.spec.ts` (5 pass; phone = `devices['Pixel 7']`). Live: https://myfileshare.myfileshare-hub.workers.dev. Last commit `f6af713`, all pushed.
- **Decisions:** logged in PLAN section 10 (end). Chrome and the installed PWA share IndexedDB (checked on the phone), so no "Scan QR" fallback. Two security-review fixes: `/pair` asks before replacing a different key, and removes `#k=` from the URL on every path. Single-use links skipped (revisit with M7).
- **Open:** how WebSocket messages count toward the free daily request limit is unverified (check before M5). Placeholder icon. Dev-only: React StrictMode can make two keys on a first laptop visit. M2 spec's "README Pairing section" is done.
- **Working style:** small commits, pushed as I go; deploy with `npm run deploy` (logged in as the user's personal Cloudflare account).
- **Next:** dev should start M3 (phone to laptop): manifest `share_target` (POST, files), service worker route saving shared files to IndexedDB, `offer`/`chunk` messages + chunk split/join helper with tests, phone `/send` page, laptop item list with Download, two-browser test, deploy. After deploying, the phone may need the home-screen app removed and re-added to list "MyFileShare" in the share sheet.

## 2026-12-16 · plan · M2 (pairing) fully specced, ready for dev
- **Done:** `docs/ai/PLAN.md` section 11 has the M2 spec: flow, IndexedDB record `{key, roomId, deviceId, kind, name}`, `hello`/`presence`/`relay` messages, hub rules (max 4 sockets, close the 5th with 1008; `serializeAttachment` so it survives hibernation; `setWebSocketAutoResponse('ping','pong')`), tests and "done when". GitHub About website link set to https://myfileshare.myfileshare-hub.workers.dev. Commits `6b1f854`, `76c27c4`, `939125d`.
- **Decisions:** the room id (sha256 hex of a 128-bit key) is the only proof, with no extra handshake; real secrecy comes from E2E encryption in M7. The key lives in IndexedDB because the M3 service worker can't read localStorage. Presence is per `deviceId`, so the M6 extension can sit next to the laptop tab. QR library = `uqr` (approved; `npm install uqr` in `apps/web`).
- **Open:** not yet checked whether a key saved by Chrome (from the QR scan) is visible in the installed PWA. Fallback: an in-app "Scan QR" using `BarcodeDetector`, plus "paste link". How WebSocket messages count toward the free daily request limit is still unverified (needed before M5).
- **Next:** dev should first test the shared-storage question on the real phone, then build M2 per PLAN section 11 (protocol helpers + Vitest → hub → laptop QR / phone `/pair` → Playwright two-context test → deploy → README "Pairing" section).

## 2026-12-16 · dev · M1 done: skeleton deployed and installed on the phone
- **Done:** monorepo (`apps/web`, `apps/hub`, `packages/protocol`); Worker + SQLite Durable Object echo hub on `/ws?room=<id>`; PWA shows "Hub connected"; Vitest (protocol), typecheck, Playwright smoke test (installed Chrome). Live: https://myfileshare.myfileshare-hub.workers.dev (checked 200 + WS echo 115 ms; installed on the phone). Commits `335365d`, `5bf56fe`, `ca470fa`, all pushed.
- **Decisions:** logged in PLAN section 10 (extension deferred to M6, one `lobby` room until M2, placeholder icon, `minimatch` audit warnings ignored). Cloudflare free limits are in PLAN section 7.
- **Open:** GitHub About website link not set (waiting for a yes to `gh repo edit --homepage`). How WebSocket messages count toward the free daily request limit is unverified; check before M5's offline queue. Icon is a placeholder.
- **Working style:** small commits, pushed as I go (saved in memory).
- **Next:** dev should start M2 (pairing): protocol key helper + tests, hub relays between the two sockets and announces join/leave, laptop QR (needs the `qrcode` npm package, user asked to approve), phone saves the key, Playwright pairing test, deploy. Commands: `npm run dev:hub`, `npm run dev:web`, `npm test`, `npm run test:e2e`, `npm run deploy`.

## 2026-12-07 · plan · M0 done, ready for M1

**Done**
- Private repo https://github.com/Zidarc/MyFileShare: MIT LICENSE, README, .gitignore, About description + 11 topics.
- `docs/ai/PLAN.md`: PWA (phone + laptop) + Cloudflare Worker/Durable Object relay + Chrome extension; Mermaid architecture + share flow; milestones M0–M7.

**Decisions**
- Platform: Web (PWA), not Expo. Android only.
- Transport: WebSocket relay through one Durable Object per pairing; WebRTC deferred to M7.
- Pairing: QR with a 128-bit secret in the URL fragment; no accounts.

**Next (dev): M1 skeleton**
- npm workspaces: `apps/web`, `apps/hub`, `apps/extension`, `packages/protocol`.
- PWA installable on the phone; echo WebSocket via Durable Object; deploy to `*.workers.dev`; README install/run.
- Check Cloudflare free-plan limits (WebSocket message size, DO storage) and note them in PLAN section 7.

**Open questions**
- Needs a Cloudflare account (free) before deploying.
