# MyFileShare

Send files, photos and text between your Android phone and your laptop in one tap.

On the phone: tap **Share → Desktop** from any app (Gallery, WhatsApp, Chrome...) and it shows up on the laptop, ready to paste.
On the laptop: drop a file on the browser tab, or right-click in Chrome and pick **Send to phone**.

> Status: planning. See [`docs/ai/PLAN.md`](docs/ai/PLAN.md) for the architecture and milestones.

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

Coming in milestone 1.

## License

[MIT](LICENSE) © 2026 Zidarc
