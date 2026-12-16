/// <reference lib="webworker" />
import { cleanupOutdatedCaches, createHandlerBoundToURL, precacheAndRoute, type PrecacheEntry } from 'workbox-precaching';
import { NavigationRoute, registerRoute } from 'workbox-routing';
import { MAX_FILES, MAX_FILE_SIZE } from '@myfileshare/protocol';
import { putOutbox } from './db';

declare const self: ServiceWorkerGlobalScope & { __WB_MANIFEST: (string | PrecacheEntry)[] };

// Same offline behaviour as the generated worker had: cache the built files, and answer any page navigation
// (/, /pair, /send) with the cached index.html so the app opens without a network.
precacheAndRoute(self.__WB_MANIFEST);
cleanupOutdatedCaches();
registerRoute(new NavigationRoute(createHandlerBoundToURL('index.html')));

// Take over straight away instead of waiting for every tab to close (what registerType: 'autoUpdate' did before).
self.addEventListener('install', () => void self.skipWaiting());
self.addEventListener('activate', (e) => e.waitUntil(self.clients.claim()));

// Android's share sheet POSTs the shared files and text to /share-target. Keep them in the outbox and send the
// user on to /send, which delivers them to the laptop.
self.addEventListener('fetch', (e) => {
  if (e.request.method === 'POST' && new URL(e.request.url).pathname === '/share-target') e.respondWith(catchShare(e.request));
});

async function catchShare(request: Request): Promise<Response> {
  const to = (query: string) => Response.redirect(`${self.location.origin}/send?${query}`, 303);
  // A web page on another site can POST a form here too. The OS share sheet has no web referrer (Android may use an
  // android-app:// one), so refuse requests that come from a page on another origin.
  // shortcut: a hostile page can hide its referrer (Sec-Fetch-Site is not visible to a service worker), so this only
  // stops ordinary cross-site forms. The real fix is a confirm tap on /send before anything is delivered.
  if (/^https?:/.test(request.referrer) && new URL(request.referrer).origin !== self.location.origin) return to('error=blocked');
  try {
    const form = await request.formData();
    const files = form.getAll('files').filter((f): f is File => f instanceof File && f.size > 0);
    if (files.length > MAX_FILES) return to('error=too-many');
    if (files.some((f) => f.size > MAX_FILE_SIZE)) return to('error=too-big');
    const text = (name: string) => (typeof form.get(name) === 'string' ? (form.get(name) as string) : '');
    const id = crypto.randomUUID();
    await putOutbox({ id, createdAt: Date.now(), files, title: text('title'), text: text('text'), url: text('url') });
    return to(`id=${id}`);
  } catch (err) {
    console.error('Could not save the shared item', err);
    return to('error=failed');
  }
}
