// Looks into the window of the running app: node cdp.mjs <port> shot <file> [dark|light] | eval <js> | targets
import { writeFileSync } from 'node:fs';
const [port, what, arg, scheme] = process.argv.slice(2);
const targets = await (await fetch(`http://127.0.0.1:${port}/json`)).json();
if (what === 'targets') { console.log(targets.map((t) => `${t.type} ${t.title} ${t.url}`).join('\n')); process.exit(); }
const page = targets.find((t) => t.type === 'page');
if (!page) { console.log('no page'); process.exit(1); }
const ws = new WebSocket(page.webSocketDebuggerUrl);
await new Promise((ok) => (ws.onopen = ok));
let id = 0; const waiting = new Map();
ws.onmessage = ({ data }) => { const m = JSON.parse(data); waiting.get(m.id)?.(m.result ?? m.error); };
const call = (method, params = {}) => new Promise((ok) => { waiting.set(++id, ok); ws.send(JSON.stringify({ id, method, params })); });
if (what === 'shot') {
  if (scheme) await call('Emulation.setEmulatedMedia', { features: [{ name: 'prefers-color-scheme', value: scheme }] });
  await new Promise((ok) => setTimeout(ok, 300));
  const { data } = await call('Page.captureScreenshot', { format: 'png' });
  writeFileSync(arg, Buffer.from(data, 'base64'));
} else {
  const r = await call('Runtime.evaluate', { expression: arg, awaitPromise: true, returnByValue: true, userGesture: true });
  console.log(JSON.stringify(r.result?.value ?? r.exceptionDetails ?? r));
}
process.exit();
