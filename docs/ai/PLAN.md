# MyFileShare: plan

Source idea: `E:/GitProjects/Ideas/ideas/share-to-desktop.md` (2026-12-07).
Repo: https://github.com/Zidarc/MyFileShare (private).
**Platform: Web** (an installable PWA for both phone and laptop, plus a Chrome extension). No Expo/APK.

## 1. Problem and user

- **User:** just me. One Android phone, one Windows laptop with Chrome. No iOS, no accounts, no sign-up.
- **Pain:** with AirForShare I have to open the app and then hunt through a file picker for the photo I was already looking at.
- **Fix:** wherever I am on the phone (Gallery, WhatsApp, Chrome...), tap **Share → Desktop** and it appears on the laptop, ready to paste.
- **Smallest version:** Android share sheet → "Desktop" → the image appears in a laptop browser tab that's already open. One paired laptop.

## 2. Scope

**In (v1)**
1. Android share-sheet target for images, files, text and links.
2. Pair once with a QR code; the devices remember each other.
3. Phone → laptop, and laptop → phone (drag/drop or paste onto the laptop tab).
4. Paste-ready on the laptop: received images and text go to the clipboard.
5. Chrome extension: right-click "Send to phone" (image, link, selected text), a notification when something arrives.
6. A short history of recent items on both sides.

**Out for now (parked, see section 8)**
WhatsApp voice note → text, Windows Explorer right-click "Send to phone", native tray app, more than two devices, iOS, background clipboard sync on the phone.

## 3. Big choices

| Choice | Option A | Option B | Pick |
|---|---|---|---|
| Phone app | **PWA** (installable website). Chrome on Android lets an installed PWA register as a share target (Web Share Target API), so it appears in the share sheet. Same code as the laptop site. | **Expo (React Native) APK.** Real native app, can receive in the background, but a second codebase and EAS builds. | **A.** One codebase, nothing to sideload. Weak spot: the phone only receives while the app is open (fixed later with Web Push). |
| How bytes travel | **Relay through a small server.** Both devices hold a WebSocket (an always-open two-way connection) to a hub; the hub forwards chunks. Works on any network. | **WebRTC peer-to-peer.** Direct phone ↔ laptop, server only introduces them. Fastest on the same Wi-Fi, but often fails across mobile data without a paid TURN relay. | **A first**, add B in M7 as a fast path for big files on the same Wi-Fi. |
| Server / hosting | **Cloudflare Workers + one Durable Object** (a tiny stateful server instance per pairing that holds both WebSockets). Free tier, supports WebSockets, also serves the PWA's static files: one deploy, one URL. | **Netlify** (what the Portfolio uses). Familiar, but Netlify Functions can't hold WebSockets, so it would need polling or a third-party realtime service. | **A.** New to me, but it's the simplest thing that does realtime for free. |
| Frontend | Vite + React + TypeScript + Tailwind + `vite-plugin-pwa` | Plain TS, no framework | **A.** Same stack as Portfolio. |
| Auth | **Pairing secret.** Laptop makes a random 128-bit key, shows it as a QR; whoever has the key is in the pairing. | Accounts (email/Google login) | **A.** It's just me; accounts are overkill. |

Versions checked on npm (2026-12-07): vite 8.4.1, react 19.3.1, tailwindcss 4.3.5, vite-plugin-pwa 2.0.0, wrangler 4.171.0. (context7 wasn't authenticated, so these come from `npm view`, not the docs.)

## 4. Architecture

```mermaid
flowchart LR
  subgraph Phone["Android phone"]
    SS["Share sheet<br/>(Gallery, WhatsApp, Chrome...)"] -->|"Share → Desktop"| PWA_P["MyFileShare PWA<br/>(installed)"]
  end

  subgraph Laptop["Windows laptop (Chrome)"]
    TAB["MyFileShare tab<br/>(same PWA)"]
    EXT["Chrome extension<br/>context menu + notifications"]
    CLIP[("Clipboard")]
    TAB --> CLIP
    EXT --> CLIP
  end

  subgraph CF["Cloudflare (free tier)"]
    W["Worker<br/>serves PWA files + /ws"]
    DO["Durable Object<br/>one per pairing:<br/>holds sockets, relays chunks,<br/>small offline queue"]
    W --> DO
  end

  PWA_P <-->|WebSocket| W
  TAB <-->|WebSocket| W
  EXT <-->|WebSocket| W
```

**Repo layout** (npm workspaces, a monorepo: several packages in one repo)

```
apps/web        PWA: phone + laptop UI, service worker, share target
apps/hub        Cloudflare Worker + Durable Object
apps/extension  Chrome extension (Manifest V3)
packages/protocol  shared message types + chunking helpers (+ unit tests)
```

## 5. Main flow: share a photo from the phone

```mermaid
sequenceDiagram
  actor Me
  participant Share as Android share sheet
  participant SW as PWA service worker (phone)
  participant App as PWA page (phone)
  participant Hub as Durable Object
  participant Tab as Laptop tab / extension

  Me->>Share: Share → "Desktop"
  Share->>SW: POST /share-target (multipart files)
  SW->>SW: save files to IndexedDB
  SW-->>App: open /send?pending
  App->>Hub: WebSocket: offer {name, type, size}
  Hub->>Tab: offer
  App->>Hub: chunks (256 KB each)
  Hub->>Tab: chunks
  Tab->>Tab: rebuild Blob, add to history
  Tab->>Tab: copy to clipboard (if focused) or show "Copy"
  Tab-->>Hub: ack
  Hub-->>App: ack → "Sent ✓", close
```

**Pairing:** laptop opens the site → makes a key → shows a QR of `https://<site>/pair#k=<key>` (after `#` so it never reaches the server logs). Phone scans it with the camera, opens the PWA, saves the key. Both connect to `/ws?room=<sha256(key)>`; the room id itself is the proof (see the M2 spec in section 11). Re-pair = new key.

## 6. Milestones (each one demoable and testable)

- [x] **M0: Repo.** Private repo, MIT LICENSE, README, GitHub About + topics, this plan.
- [x] **M1: Skeleton, deployed.** Monorepo; PWA installs on the phone (manifest + service worker); Worker + Durable Object echo WebSocket; deployed to `*.workers.dev`; README install/run section.
  *Demo:* "Add to Home screen" works; a page shows "hub connected". *Test:* Vitest on `protocol`, one Playwright smoke test.
- [x] **M2: Pairing.** QR on the laptop, scan on the phone, both show "Paired with Laptop/Phone" and online/offline dots.
  *Demo:* pair, close and reopen both, still paired. **Full spec: section 11.**
- [ ] **M3: Phone → laptop (the smallest version).** Share target in the manifest; service worker accepts the POST; chunked relay; laptop shows the item with Download.
  *Demo:* Gallery → Share → MyFileShare → photo on the laptop in under 3 s on Wi-Fi. Text and links too. **Full spec: section 11.**
- [ ] **M4: Paste-ready + history.** Auto-copy to clipboard when the laptop tab is focused (images converted to PNG, the only image type the clipboard API accepts), otherwise a big "Copy" button. History of the last 50 items in IndexedDB on both sides.
- [ ] **M5: Laptop → phone.** Drag/drop, paste (Ctrl+V) or pick a file on the laptop tab; phone receives while the app is open, items queue in the Durable Object until it opens (text and files up to a few MB). Phone can save or re-share (Web Share API).
- [ ] **M6: Chrome extension.** Holds its own WebSocket (pinging every 20 s so Chrome doesn't put it to sleep); notification on arrival; right-click "Send to phone" for images, links and selected text; copies to the clipboard through an offscreen document.
- [ ] **M7: Polish.** Progress bars, retries, bigger files, end-to-end encryption with a key derived from the pairing secret (so the hub only sees ciphertext), optional WebRTC fast path on the same Wi-Fi.

## 7. Risks to check early (spike in `spikes/` before building on them)

1. **Share target with files** needs the PWA *installed* from Chrome on Android, and shared files from some apps (WhatsApp) may arrive with odd MIME types. Check in M1/M3 on my phone.
2. **Clipboard on the laptop:** `navigator.clipboard.write` only works when the page is focused, and only for PNG/text. Background tab → "Copy" button or the extension. Unsure whether an extension's offscreen document can write *images* to the clipboard; test in M6.
3. **Extension staying awake:** Chrome 116+ keeps an extension service worker alive while its WebSocket is active, if messages flow at least every 30 s. Needs a real test with the tab closed.
4. **Cloudflare limits** (checked 2026-12-07 on the Workers and Durable Objects limits pages): a Durable Object can *receive* WebSocket messages up to 32 MiB; the free plan allows only SQLite-backed Durable Objects, 5 GB of Durable Object storage per account, 8 MB max per stored value/row, 100,000 Worker requests a day (resets at midnight UTC) and 10 ms CPU per request. So 256 KB chunks are well inside the limits, and the offline queue must store items as rows under 8 MB. Not found on those pages: how WebSocket messages count toward the daily request limit. Check the Durable Objects pricing page before M5's queue.

## 8. Deliberately left out

- **Accounts, database, user management:** one user, one pairing.
- **TURN server / WebRTC in v1:** relay is simpler and works on mobile data; WebRTC is an M7 optimisation.
- **File storage (R2/S3):** files are streamed, not stored. Only a small offline queue lives in the Durable Object.
- **Parked ideas:** Web Push so the phone gets laptop → phone items when the app is closed; WhatsApp voice note → text (Urdu/English, ties to the voice-note bot idea); Windows "Send to phone" in Explorer (an installed desktop PWA can register as a file handler, a cheap route to this); native Windows tray app; background clipboard sync (Android 10+ blocks background clipboard reads).

## 9. Assumptions (change any and the plan changes)

- Laptop browser is Chrome (the extension is Chrome-only; Edge would also work).
- Files are mostly photos, screenshots and documents under ~100 MB; long videos are not a v1 target.
- Fine to use a `*.workers.dev` URL; a custom domain is optional later.
- New Cloudflare account on the free plan (no card needed for Workers + Durable Objects).

## 10. Decisions log

- **2026-12-07 (dev, M1):** `apps/extension` is not created until M6; an empty folder adds nothing.
- **2026-12-07 (dev, M1):** `packages/protocol` ships TypeScript source with no build step; Vite and Wrangler compile it directly.
- **2026-12-07 (dev, M1):** M1 uses one shared room called `lobby`; the hub accepts only `[A-Za-z0-9_-]{1,64}` room names, ready for M2's sha256 hex.
- **2026-12-07 (dev, M1):** Playwright runs on the installed Chrome (`channel: 'chrome'`), so there's no Chromium download. CI would need `npx playwright install chromium` and that line removed.
- **2026-12-07 (dev, M1):** TypeScript 7.0 (the native Go compiler) is used, since that's the current npm version.
- **2026-12-07 (dev, M1):** The app icon is a placeholder (⇅ on slate) until design mode makes a real one.
- **2026-12-07 (dev, M1):** `npm audit` shows 4 moderate warnings in `minimatch`, pulled in by `vite-plugin-pwa` → `workbox-build`. It only runs at build time and never ships to the browser. The only fix is downgrading the plugin to 1.x, so it's not taken.
- **2026-12-16 (plan, M2):** No separate "prove the key" handshake. The room id is a SHA-256 of a 128-bit random key, so it can't be guessed; only Cloudflare ever sees it. Real secrecy comes from end-to-end encryption in M7.
- **2026-12-16 (plan, M2):** The pairing key is stored in IndexedDB, not localStorage, because the M3 service worker must read it.
- **2026-12-16 (plan, M2):** Presence is per device (random `deviceId`), not per role, so the M6 extension can sit next to the laptop tab.
- **2026-12-16 (dev, M2):** Checked on the real phone: a key saved by the Chrome tab from the QR link is visible in the installed PWA, so the in-app "Scan QR" fallback is not needed.
- **2026-12-16 (dev, M2):** A `/pair` link with a different key than the saved one asks "Replace pairing / Keep current" instead of overwriting silently (a link could otherwise redirect a device to someone else's room). Single-use links and a compare-codes step were skipped; revisit with M7 encryption.
- **2026-12-16 (dev, M2):** `/pair` removes `#k=...` from the address bar on every path (saved, confirm, invalid), not only after saving.
- **2026-12-16 (dev, M2):** The hub only sends to sockets that are still open (a closing socket throws on `send`), and only relays for sockets that said `hello`.
- **2026-12-16 (dev, M2):** The laptop shows the QR whenever the phone is offline, so there is no stored "has paired before" flag. Unpair on a laptop makes a new key straight away; on a phone it returns to "Not paired yet".
- **2026-12-16 (plan, M3):** Hand-written service worker (`injectManifest` + `sw.ts`) instead of the generated one, because only custom code can catch the share POST.
- **2026-12-16 (plan, M3):** Files go as binary WebSocket frames with a 20-byte header (transfer id + chunk index), not base64 in JSON: about 33% smaller and no encode/decode cost. The hub already forwards binary frames unchanged.
- **2026-12-16 (plan, M3):** If the laptop is offline, items wait in the phone's IndexedDB outbox, not on the hub. Hub-side queueing stays in M5.
- **2026-12-16 (plan, M3):** Messages carry `to: Kind`, so M5 (laptop → phone) reuses the same protocol.

## 11. Milestone specs

### M2: Pairing

**Goal:** pair once with a QR code; both sides show "Paired" plus an online/offline dot for the other device, and stay paired after closing and reopening.

**Flow**
1. Laptop opens the site with no stored pairing → generates a 128-bit key (`crypto.getRandomValues`, base64url, 22 chars) → shows a QR of `https://<site>/pair#k=<key>` plus a "Copy link" button (fallback and test hook).
2. Phone scans the QR with the camera → the link opens in Chrome → `/pair` reads the key from the `#` fragment, saves it, removes the fragment from the address bar (`history.replaceState`), and shows "Paired ✓, open MyFileShare from your home screen".
3. Both devices connect to `/ws?room=<sha256hex(key)>` and send `hello`. The hub replies to everyone in the room with `presence`.
4. Laptop: QR screen → "Paired with Phone ●". Phone: "Paired with Laptop ●". The dot goes grey when the other device drops.
5. **Unpair** button on each device deletes its stored pairing. Pairing again makes a new key (and so a new room); the old room is simply never used again.

**Stored on each device** (IndexedDB, one record): `{ key, roomId, deviceId, kind: 'phone' | 'laptop', name }`. `kind` comes from the user agent (contains "Android" → phone). `name` is the default "Phone" or "Laptop" for now.

**Protocol** (`packages/protocol`, JSON text messages)
- `hello { deviceId, kind, name }`: client → hub, first message after connecting.
- `presence { devices: [{ deviceId, kind, name }] }`: hub → all, sent whenever someone joins or leaves. Online = in the list.
- `relay { ... }`: anything else is forwarded unchanged to every *other* socket in the room. M2 doesn't use it yet; M3 builds on it.
- Helpers + unit tests: `makeKey()`, `roomIdFromKey()` (deterministic, 64 hex chars), `parsePairUrl()`, `isHello()` / `isPresence()` validators.

**Hub** (Durable Object)
- Keep each socket's `hello` info with `ws.serializeAttachment()` so it survives hibernation (when Cloudflare puts an idle object to sleep).
- At most 4 sockets per room (phone, laptop tab, extension, a spare); close the 5th with code 1008.
- Keepalive: the client sends `ping` every 20 s; the hub answers with `setWebSocketAutoResponse('ping','pong')`, which replies without waking the object, so it costs no CPU.
- Drop the M1 `lobby` echo.

**QR library:** `uqr` (0.1.3, zero dependencies, outputs SVG straight into the page). Approved 2026-12-16; dev can `npm install uqr` in `apps/web`.

**Risk to check first, on the real phone:** does a key saved by the Chrome tab (from the QR scan) show up in the installed PWA? Chrome on Android normally shares storage between a site and its installed app, but check before building the rest. **Fallback if not:** a "Scan QR" button inside the PWA using the built-in `BarcodeDetector` API (Chrome Android supports it, no library needed), plus "paste link" as a last resort.

**Done when**
- Playwright: two browser contexts (laptop + phone). The laptop copies the link, the phone opens it, both show the other device online; close the phone context → laptop dot goes grey; reload both → still paired.
- Vitest: protocol helpers above.
- Manual demo on the real phone + laptop against the deployed site.
- README gets a short "Pairing" section.

**Not in M2:** renaming devices, a device list or settings page, more than one phone, encryption (M7).

### M3: Phone → laptop (the smallest version)

**Goal:** in any Android app, Share → **MyFileShare** → the photo, file, text or link shows up in the open laptop tab with a Download button, in under 3 s on Wi-Fi.

```mermaid
sequenceDiagram
  participant Share as Android share sheet
  participant SW as sw.ts (phone)
  participant DB as IndexedDB outbox
  participant Send as /send page (phone)
  participant Hub as Room (Durable Object)
  participant Tab as Laptop tab

  Share->>SW: POST /share-target (multipart: files, title, text, url)
  SW->>DB: put {id, files, text, url}
  SW-->>Send: 303 → /send?id=<id>
  Send->>Hub: connect + hello, wait for a laptop in presence
  loop each item
    Send->>Hub: file-start {id, name, mime, size, chunks} (JSON)
    Send->>Hub: binary chunks (256 KB, header = id + index)
    Send->>Hub: file-end {id}
    Hub->>Tab: (forwards everything unchanged)
    Tab->>Tab: join chunks → Blob, show with Download
    Tab-->>Send: ack {id}
  end
  Send->>DB: delete outbox item → "Sent ✓"
```

**1. Service worker: switch to a hand-written one.** Today `vite-plugin-pwa` *generates* the service worker (`generateSW`), which can't handle a POST. Switch to `strategies: 'injectManifest'` with `apps/web/src/sw.ts`: Workbox `precacheAndRoute(self.__WB_MANIFEST)` (same offline behaviour as now) plus a `fetch` listener for `POST /share-target`. Do this as its own commit and check the M1/M2 e2e tests still pass before adding anything else.

**2. Manifest `share_target`** (in `vite.config.ts`):
```ts
share_target: {
  action: '/share-target', method: 'POST', enctype: 'multipart/form-data',
  params: { title: 'title', text: 'text', url: 'url',
            files: [{ name: 'files', accept: ['image/*', 'video/*', 'audio/*', 'application/pdf', 'text/*', '*/*'] }] },
}
```
The share sheet shows the app's name (**MyFileShare**); the Web Share Target API has no separate label, so "Desktop" would mean renaming the app (see Open questions).

**3. Share POST → outbox.** `sw.ts` reads `request.formData()`, stores `{ id, createdAt, files: File[], title, text, url }` in a new IndexedDB store `outbox` (IndexedDB can store `File` objects directly), then returns `Response.redirect('/send?id=<id>', 303)`.
- Move the IndexedDB code from `pairing.ts` into a shared `apps/web/src/db.ts` used by both the page and `sw.ts`. Bump the DB to **version 2**, adding `outbox` and keeping `kv` (the pairing), so an existing pairing survives the upgrade.
- **Worker fallback:** add `/share-target` to `run_worker_first` in `wrangler.jsonc`. If the service worker isn't running yet (first launch right after install), the POST reaches the Worker, which answers `303 → /send?error=retry` ("Couldn't catch that share, please share again") instead of an error page.

**4. Protocol** (`packages/protocol`, + Vitest)
- `file-start { type, id, from, to: Kind, name, mime, size, chunks }`, sent before the chunks. `to: 'laptop'` lets M5 reuse the same messages in the other direction; a device ignores messages not addressed to its `kind`.
- **Binary chunk frame:** 16-byte transfer id (UUID bytes) + 4-byte chunk index (big-endian) + up to 256 KB of data. Helpers: `encodeChunk(id, index, bytes)`, `decodeChunk(buf)`, `splitBlob(blob, size)`. The id in every chunk means two senders (e.g. the M6 extension) can't mix their chunks up.
- `file-end { type, id }`, then the receiver replies `ack { type, id }` once the Blob is complete and matches `size`.
- `text { type, id, from, to, text }` for shared text/links (one JSON message, capped at 64 KB), also acked.
- Validators for each (`isFileStart`, `isText`, ...), like `isHello`. Tests: chunk encode/decode round trip, split → join gives back identical bytes, and validators reject bad input.

**5. Phone `/send` page**
- Loads the outbox item(s), connects with `useHub`, shows "Waiting for Laptop…" until a laptop is in `presence`, then sends items one at a time, with a progress line per file.
- **Backpressure** (not flooding the connection): before each chunk, wait until `ws.bufferedAmount` < 1 MB.
- On `ack`: delete the item from the outbox. When all are done: "Sent ✓". The Android back button returns to the app you shared from (a PWA can't reliably close itself).
- Laptop drops mid-send → stop, keep the item, resend it from the start when the laptop is back (no resume until M7). If the page is closed, items stay in the outbox; opening the app later shows "N waiting to send" and sends them.
- Not paired yet → "Pair first", with the item kept in the outbox.
- `useHub` needs to expose `send()` and an `onMessage` callback; keep it one hook rather than adding a second socket.

**6. Laptop receive view**
- Collects chunks per transfer id; after `file-end`, builds a `Blob`, checks the size, sends `ack`.
- Throws away a half-received transfer if no chunk arrives for 30 s.
- Shows items newest first: an image preview (object URL), name, size, **Download** (`<a download>`). Text is shown as plain text; links are clickable **only** if they start with `http://` or `https://` (never `javascript:`).
- Tab title becomes `(1) MyFileShare` while there are unseen items, so a background tab shows something arrived.
- Items live in memory only (lost on reload). Saved history and clipboard copy are **M4**.

**Limits:** 100 MB per file, up to 10 files per share (refuse more with a clear message). At 256 KB chunks that's at most 400 chunk messages per 100 MB, so the free-plan request limit isn't a worry for M3 even if every WebSocket message counts as a request.

**Dev order (one small commit each)**
1. protocol messages + chunk codec + tests
2. shared `db.ts` (v2 with `outbox`), `pairing.ts` uses it
3. `injectManifest` + `sw.ts` with precache only; M1/M2 e2e still green
4. `share_target` + share POST handler + Worker fallback
5. `/send` page + sender
6. laptop receive view
7. e2e test, then deploy + real-phone check, then README "Sharing" section

**Done when**
- **Playwright** (two contexts, paired as in `pairing.spec.ts`): the phone context waits for the service worker to control the page, then submits a real `multipart/form-data` form to `/share-target` with an image file (`setInputFiles`) and some text. The phone lands on `/send` and shows "Sent ✓"; the laptop shows the image (same byte size) and the text. A second test: laptop offline → phone says "Waiting for Laptop…" → laptop opens → item arrives.
- **Vitest:** the protocol tests above.
- **Real phone** (after a deploy; remove and re-add the home-screen app so Android picks up the new manifest): Gallery photo, a WhatsApp image, a WhatsApp PDF, a link from Chrome and text from a notes app all arrive. Note in section 7 any app that sends an odd MIME type.

**Not in M3:** clipboard and saved history (M4), laptop → phone (M5), the hub storing anything (offline queue is M5), resuming half-sent files, encryption (M7).

**Open questions (defaults used until answered)**
- Share-sheet label: keep **MyFileShare** (default), or rename the app's `short_name` to something like "Desktop" (this also renames the home-screen icon)?
