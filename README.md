# MyFileShare

Send files, photos and text between your Android phone and your laptop in one tap.

On the phone: tap **Share → Desktop** from any app (Gallery, WhatsApp, Chrome...) and it shows up on the laptop, ready to paste.
On the laptop: drop a file on the browser tab, or right-click in Chrome and pick **Send to phone**.

> **Live:** https://myfileshare.myfileshare-hub.workers.dev
>
> Status: milestone 2 (pairing): pair a phone and a laptop with a QR code and see each other online. See [`docs/ai/PLAN.md`](docs/ai/PLAN.md) for the architecture and milestones.

## Features (planned)

- Android share-sheet target: no hunting through a file picker
- Pair once with a QR code, no room codes
- Phone → laptop and laptop → phone
- Received images and text land in the laptop clipboard, ready for Ctrl+V
- Chrome extension: right-click "Send to phone" and a notification when something arrives

## Tech stack

- **Phone + laptop app:** one installable web app (PWA) built with Vite, React, TypeScript and Tailwind. On Android it registers as a share target, so it appears in the share sheet.
- **Relay hub:** Cloudflare Workers + a Durable Object that holds both devices' WebSockets and forwards files in chunks. Files are streamed, not stored.
- **Chrome extension:** Manifest V3, for the right-click menu, notifications and clipboard.

Architecture diagrams and milestones are in [`docs/ai/PLAN.md`](docs/ai/PLAN.md).

## Pairing

1. Open the site on your laptop. It makes a pairing and shows a QR code (and a link you can copy).
2. Scan the QR code with your phone's camera. The link opens in Chrome and saves the pairing; then open **MyFileShare** from your home screen.
3. Each side shows **Paired with Laptop/Phone** with a green dot while the other is online. **Unpair** forgets it; pairing again makes a fresh code.

The QR code holds a random 128-bit key in the part of the link after `#`, which browsers never send to a server. The hub only sees a SHA-256 hash of it (the room name). Messages are not yet end-to-end encrypted (planned for milestone 7), so treat the pairing link like a password. To try pairing locally, use the deployed site on your phone, since a phone can't reach `localhost`.

## Install and run

You need Node.js 24+ and Google Chrome (the end-to-end test uses your installed Chrome).

```powershell
npm install
npm run dev:hub    # terminal 1: Worker + Durable Object on http://localhost:8787
npm run dev:web    # terminal 2: PWA with hot reload on http://localhost:5173 (forwards /ws to the hub)
```

Open http://localhost:5173. It should say **Hub connected** and show a pairing QR code.

| Command | What it does |
|---|---|
| `npm test` | Unit tests for the shared protocol (Vitest) |
| `npm run typecheck` | Type-checks every workspace |
| `npm run test:e2e` | Builds the PWA, starts the hub, and runs the hub tests and a two-browser (laptop + phone) pairing test in Chrome (Playwright) |
| `npm run build` | Builds the PWA into `apps/web/dist` |
| `npm run deploy` | Builds and deploys to Cloudflare (`npx wrangler login` the first time) |

### Repo layout

```
apps/web           PWA (phone + laptop UI, service worker)
apps/hub           Cloudflare Worker + Durable Object; also serves apps/web/dist
packages/protocol  Message types shared by web and hub
e2e                Playwright tests (hub, pairing)
```

The Chrome extension (`apps/extension`) arrives in milestone 6.

## License

[MIT](LICENSE) © 2026 Zidarc
