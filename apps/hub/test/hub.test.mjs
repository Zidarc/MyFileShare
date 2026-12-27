// Starts the relay locally with wrangler and talks to it like the two apps do. Run: npm test -w apps/hub
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { after, before, test } from 'node:test';
import { fileURLToPath } from 'node:url';

const PORT = 8799;
const HTTP = `http://127.0.0.1:${PORT}`;
const root = fileURLToPath(new URL('..', import.meta.url));
let server;

before(async () => {
  const wrangler = fileURLToPath(new URL('../../../node_modules/wrangler/bin/wrangler.js', import.meta.url));
  server = spawn(process.execPath, [wrangler, 'dev', '--port', String(PORT), '--ip', '127.0.0.1'], { cwd: root, stdio: 'ignore' });
  for (let i = 0; i < 120; i++) {
    if (await fetch(HTTP).then((r) => r.ok, () => false)) return;
    await new Promise((r) => setTimeout(r, 250));
  }
  throw new Error('wrangler dev did not start');
});
after(() => server.kill());

const newRoom = () => randomBytes(32).toString('hex');

/** A device: collects what the relay sends and lets a test wait for the next message. */
async function join(room, role) {
  const ws = new WebSocket(`${HTTP.replace('http', 'ws')}/ws?room=${room}&role=${role}`);
  ws.binaryType = 'arraybuffer';
  const inbox = [];
  const waiting = [];
  const push = (value) => (waiting.length ? waiting.shift()(value) : inbox.push(value));
  ws.onmessage = ({ data }) => push(typeof data === 'string' ? data : Buffer.from(data).toString('hex'));
  await new Promise((resolve, reject) => ((ws.onopen = resolve), (ws.onerror = () => reject(new Error('refused')))));
  const next = () =>
    inbox.length
      ? Promise.resolve(inbox.shift())
      : Promise.race([new Promise((r) => waiting.push(r)), new Promise((_, no) => setTimeout(no, 3000, new Error('nothing came')))]);
  return { ws, next, inbox };
}
const ONLINE = '{"type":"peer","online":true}';
const OFFLINE = '{"type":"peer","online":false}';

test('tells both sides when the other is there and passes frames unchanged', async () => {
  const room = newRoom();
  const laptop = await join(room, 'laptop');
  assert.equal(await laptop.next(), OFFLINE);
  const phone = await join(room, 'phone');
  assert.equal(await phone.next(), ONLINE);
  assert.equal(await laptop.next(), ONLINE);

  const frame = randomBytes(300 * 1024);
  phone.ws.send(frame);
  assert.equal(await laptop.next(), frame.toString('hex'));
  laptop.ws.send(Buffer.from('ff00', 'hex'));
  assert.equal(await phone.next(), 'ff00');

  phone.ws.close();
  assert.equal(await laptop.next(), OFFLINE);
  laptop.ws.close();
});

test('a newer socket replaces the old one without an offline blip', async () => {
  const room = newRoom();
  const laptop = await join(room, 'laptop');
  await laptop.next();
  const old = await join(room, 'phone');
  assert.equal(await laptop.next(), ONLINE);
  await old.next();

  const fresh = await join(room, 'phone');
  assert.equal(await fresh.next(), ONLINE);
  assert.equal(await laptop.next(), ONLINE); // a new session must start
  laptop.ws.send(Buffer.from('01', 'hex'));
  assert.equal(await fresh.next(), '01');
  await new Promise((r) => setTimeout(r, 300));
  assert.notEqual(old.ws.readyState, WebSocket.OPEN); // Node only fires "close" once TCP ends, so look at the state
  assert.deepEqual(laptop.inbox, []); // the old socket closing must not look like the phone leaving
  laptop.ws.close();
  fresh.ws.close();
});

test('answers ping, keeps rooms apart and refuses nonsense', async () => {
  const one = await join(newRoom(), 'phone');
  await one.next();
  const two = await join(newRoom(), 'laptop');
  await two.next();
  one.ws.send(Buffer.from('aa', 'hex'));
  one.ws.send('ping');
  assert.equal(await one.next(), 'pong');
  assert.deepEqual(two.inbox, []);
  one.ws.close();
  two.ws.close();

  await assert.rejects(join('nope', 'phone'));
  await assert.rejects(join(newRoom(), 'fridge'));
  assert.equal((await fetch(`${HTTP}/ws`)).status, 426);
});

test('serves the website and the script that removes the old web app', async () => {
  assert.match(await (await fetch(`${HTTP}/pair`)).text(), /Get the app/);
  assert.match(await (await fetch(`${HTTP}/send`)).text(), /MyFileShare/);
  const start = await (await fetch(HTTP)).text();
  for (const file of ['MyFileShare-Setup.exe', 'MyFileShare.apk']) assert.match(start, new RegExp(`href="[^"]*/${file}"`));
  const sw = await fetch(`${HTTP}/sw.js`);
  assert.match(sw.headers.get('content-type'), /javascript/);
  assert.match(await sw.text(), /unregister/);
});
