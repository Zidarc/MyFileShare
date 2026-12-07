# MyFileShare

Send files, photos and text between your Android phone and your laptop in one tap.

On the phone: tap **Share → Desktop** from any app (Gallery, WhatsApp, Chrome...) and it shows up on the laptop, ready to paste.
On the laptop: drop a file on the browser tab, or right-click in Chrome and pick **Send to phone**.

> **Live:** https://myfileshare.myfileshare-hub.workers.dev
>
> Status: milestone 1 (skeleton): the PWA and the relay hub are deployed. See [`docs/ai/PLAN.md`](docs/ai/PLAN.md) for the architecture and milestones.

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

## Install and run

You need Node.js 24+ and Google Chrome (the end-to-end test uses your installed Chrome).

```powershell
npm install
npm run dev:hub    # terminal 1: Worker + Durable Object on http://localhost:8787
npm run dev:web    # terminal 2: PWA with hot reload on http://localhost:5173 (forwards /ws to the hub)
```

Open http://localhost:5173. It should say **Hub connected**.

| Command | What it does |
|---|---|
| `npm test` | Unit tests for the shared protocol (Vitest) |
| `npm run typecheck` | Type-checks every workspace |
| `npm run test:e2e` | Builds the PWA, starts the hub, and checks in Chrome that the page connects and is installable (Playwright) |
| `npm run build` | Builds the PWA into `apps/web/dist` |
| `npm run deploy` | Builds and deploys to Cloudflare (`npx wrangler login` the first time) |

### Repo layout

```
apps/web           PWA (phone + laptop UI, service worker)
apps/hub           Cloudflare Worker + Durable Object; also serves apps/web/dist
packages/protocol  Message types shared by web and hub
e2e                Playwright smoke test
```

The Chrome extension (`apps/extension`) arrives in milestone 6.

## License

[MIT](LICENSE) © 2026 Zidarc
