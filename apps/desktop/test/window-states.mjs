// Takes a picture of the window in many states, with made-up data, in light and dark: test/output/states/<state>-<theme>.png
// Run `npm run build` first, then: node test/window-states.mjs   (needs Chrome; set CHROME if it isn't in the usual place)
import { spawn } from 'node:child_process';
import { mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { fileURLToPath } from 'node:url';
const root = fileURLToPath(new URL('..', import.meta.url));
const out = `${root}/test/output/states`; mkdirSync(out, { recursive: true });
const browser = process.env.CHROME ?? `${process.env.LOCALAPPDATA}/Google/Chrome/Application/chrome.exe`;
const vite = spawn(process.execPath, [`${root}/../../node_modules/vite/bin/vite.js`, 'preview', '--port', '4179', '--strictPort'], { cwd: root, stdio: 'ignore' });
const chrome = spawn(browser, ['--headless=new', '--remote-debugging-port=9444', `--user-data-dir=${mkdtempSync(`${tmpdir()}/mfs-chrome-`)}`, '--no-first-run', '--hide-scrollbars=false', 'about:blank'], { stdio: 'ignore' });
const until = async (f) => { for (let i = 0; i < 100; i++) { const r = await f().catch(() => null); if (r) return r; await new Promise((r) => setTimeout(r, 100)); } throw new Error('timeout'); };
await until(async () => (await fetch('http://localhost:4179')).ok);
const page = await until(async () => (await (await fetch('http://127.0.0.1:9444/json')).json()).find((t) => t.type === 'page'));
const ws = new WebSocket(page.webSocketDebuggerUrl); await new Promise((ok) => (ws.onopen = ok));
let id = 0; const waiting = new Map();
ws.onmessage = ({ data }) => { const m = JSON.parse(data); if (m.method === 'Runtime.exceptionThrown') console.log('PAGE ERROR', m.params.exceptionDetails.exception?.description); waiting.get(m.id)?.(m.result ?? m.error); };
const call = (method, params = {}) => new Promise((ok) => { waiting.set(++id, ok); ws.send(JSON.stringify({ id, method, params })); });
await call('Page.enable'); await call('Runtime.enable');
const now = Date.now(); let n = 0;
const item = (c) => ({ id: `00000000-0000-4000-8000-${String(++n).padStart(12, '0')}`, sent: true, text: null, name: 'photo.jpg', size: 4_200_000, batch: null, count: null, state: 'done', why: null, moved: 4_200_000, time: now, force: false, ...c });
const base = { phone: 'V2434', link: 'wifi', code: null, code_ready: false, joining: null, metered: false, outdated: false, items: [], computer: 'HPELITEBOOK', clipboard: true, autostart: true, folder: 'C:\\Users\\me\\Downloads\\MyFileShare', version: '1.0.0' };
const code = 'https://myfileshare.myfileshare-hub.workers.dev/pair#k=AAAAAAAAAAAAAAAAAAAAAA';
const states = {
  moving: { ...base, items: [item({ name: 'VID_20261223_101112.mp4', size: 830_000_000, moved: 311_000_000, state: 'moving' }), item({ text: 'The meeting moved to 4, room 12', name: '', sent: false }), item({ batch: 'b', count: 3 }), item({ batch: 'b', count: 3 }), item({ batch: 'b', count: 3 })] },
  receiving: { ...base, link: 'internet', items: [item({ sent: false, batch: 'c', count: 12, state: 'moving', moved: 2_000_000 }), ...Array.from({ length: 7 }, () => item({ sent: false, batch: 'c', count: 12 })), item({ sent: false, name: 'A very long file name that someone made while tired, final version (2) really final.docx', size: 91_000 })] },
  away: { ...base, link: 'away', items: [item({ state: 'waiting', moved: 0 }), item({ state: 'waiting', text: 'https://example.com/some/long/path?with=things', name: '', moved: 0 }), item({ sent: false, state: 'waiting', moved: 1_000_000, name: 'holiday.zip' })] },
  offline: { ...base, link: 'offline', items: [item({ state: 'failed', why: 'no space', name: 'backup.tar' }), item({ state: 'failed', why: 'gone' }), item({ state: 'stopped', moved: 100 }), item({ sent: false, state: 'failed', why: 'no space', name: 'movie.mkv' })] },
  metered: { ...base, link: 'internet', metered: true, items: [item({ state: 'waiting', size: 90_000_000, moved: 0, name: 'lecture.mp4' }), item({ name: 'notes.pdf', size: 90_000 })] },
  outdated: { ...base, link: 'away', outdated: true },
  joining: { ...base, phone: null, link: 'offline', code, code_ready: true, joining: 'V2434' },
  nointernet: { ...base, phone: null, link: 'offline', code, code_ready: false },
  settings: { ...base, click: '[aria-label=Settings]' },
  forget: { ...base, clipboard: false, click: '[aria-label=Settings]', then: "[...document.querySelectorAll('button')].find(b=>b.textContent==='Disconnect').click()" },
  typing: { ...base, then: "(() => { const t = document.querySelector('textarea'); const set = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value').set; set.call(t,'See you at 7?\\nBring the charger'); t.dispatchEvent(new Event('input',{bubbles:true})); t.focus(); })()" },
  error: { ...base, items: [item({ sent: false })], then: "[...document.querySelectorAll('button')].find(b=>b.textContent==='Open').click()" },
  narrow: { ...base, phone: 'Zainab\'s Galaxy S25 Ultra', computer: 'DESKTOP-8H2K9QLONG', width: 360, items: [item({ sent: false }), item({ sent: false, text: 'https://example.com', name: '' })] },
};
let script;
for (const [name, state] of Object.entries(states)) for (const scheme of ['light', 'dark']) {
  const { click, then, width = 420, ...view } = state;
  if (script) await call('Page.removeScriptToEvaluateOnNewDocument', { identifier: script });
  ({ identifier: script } = await call('Page.addScriptToEvaluateOnNewDocument', { source: `window.__TAURI_INTERNALS__ = { transformCallback: () => 1, unregisterCallback() {}, invoke: async (c) => { if (c === 'view') return ${JSON.stringify(view)}; if (c === 'open_item') throw 'The file was moved or deleted.'; return null; } }; window.__TAURI_EVENT_PLUGIN_INTERNALS__ = { unregisterListener() {} };` }));
  await call('Emulation.setDeviceMetricsOverride', { width, height: 660, deviceScaleFactor: 1, mobile: false });
  await call('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: scheme }] });
  await call('Page.navigate', { url: 'http://localhost:4179/' });
  await until(async () => (await call('Runtime.evaluate', { expression: "!!document.querySelector('main')" })).result.value);
  for (const e of [click && `document.querySelector('${click}').click()`, then].filter(Boolean)) { await call('Runtime.evaluate', { expression: e }); await new Promise((r) => setTimeout(r, 80)); }
  await new Promise((r) => setTimeout(r, 250));
  const { data } = await call('Page.captureScreenshot', { format: 'png' });
  writeFileSync(`${out}/${name}-${scheme}.png`, Buffer.from(data, 'base64'));
  if (scheme === 'light') {
    const r = await call('Runtime.evaluate', { returnByValue: true, expression: `JSON.stringify({ sideways: document.documentElement.scrollWidth > innerWidth, small: [...document.querySelectorAll('button,input,label')].filter(b => { const r = b.getBoundingClientRect(); return r.width && r.height && r.height < 44 && !b.classList.contains('sr-only') }).map(b => b.textContent.slice(0,20) + ' ' + Math.round(b.getBoundingClientRect().height)) })` });
    if (r.result.value !== '{"sideways":false,"small":[]}') console.log(name, r.result.value);
  }
}
chrome.kill(); vite.kill(); process.exit();
