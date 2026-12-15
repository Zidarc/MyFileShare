# Handoff log (newest on top)

## 2026-12-16 · plan · M2 spec written
- **Done:** PLAN section 11 now has the full M2 (pairing) spec: flow, IndexedDB record, `hello`/`presence`/`relay` messages, hub rules (max 4 sockets, hibernation-safe attachments, auto ping/pong), tests and "done when". Commit `6b1f854`.
- **Decisions:** the room id (sha256 of the key) is the only proof, with no extra handshake; key stored in IndexedDB; presence tracked per `deviceId`.
- **Next (dev):** first test on the real phone whether a key saved from the QR link in Chrome is visible in the installed PWA (fallback: in-app `BarcodeDetector` scanner). Then build M2 per section 11.
- **Resolved with the user:** QR library = `uqr` (approved to install). GitHub About website link set to https://myfileshare.myfileshare-hub.workers.dev.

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
