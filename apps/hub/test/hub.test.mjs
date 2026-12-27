// Starts the relay locally with wrangler and talks to it like the two apps do. Run: npm test -w apps/hub
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join as path } from 'node:path';
import { after, before, test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { refill } from '../src/budget.ts';

const HTTP = 'http://127.0.0.1:8799';
/** The same relay, but a pair may only send 100 messages and then pauses for 2 seconds. */
const STRICT = 'http://127.0.0.1:8798';
const root = fileURLToPath(new URL('..', import.meta.url));
const servers = [];

async function serve(address, ...more) {
  const wrangler = fileURLToPath(new URL('../../../node_modules/wrangler/bin/wrangler.js', import.meta.url));
  const state = mkdtempSync(path(tmpdir(), 'mfs-hub-'));
  const args = [wrangler, 'dev', '--port', new URL(address).port, '--inspector-port', '0', '--ip', '127.0.0.1', '--persist-to', state, ...more];
  servers.push(spawn(process.execPath, args, { cwd: root, stdio: 'ignore' }));
  for (let i = 0; i < 120; i++) {
    if (await fetch(address).then((r) => r.ok, () => false)) return;
    await new Promise((r) => setTimeout(r, 250));
  }
  throw new Error('wrangler dev did not start');
}
before(() => Promise.all([serve(HTTP), serve(STRICT, '--var', 'PAIR_MESSAGES_PER_DAY:100', '--var', 'PAIR_REST_SECONDS:2')]));
after(() => servers.forEach((server) => server.kill()));

const newRoom = () => randomBytes(32).toString('hex');

/** A device: collects what the relay sends and lets a test wait for the next message. */
async function join(room, role, relay = HTTP) {
  const ws = new WebSocket(`${relay.replace('http', 'ws')}/ws?room=${room}&role=${role}`);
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

test('a pair that sends too much has to pause, then goes on, and others are not affected', async () => {
  const room = newRoom();
  const [phone, laptop] = [await join(room, 'phone', STRICT), await join(room, 'laptop', STRICT)];
  for (const device of [phone, laptop]) while ((await device.next()) !== '{"type":"peer","online":true}');
  for (let i = 0; i < 110; i++) phone.ws.send(new Uint8Array([i]));
  for (let i = 0; i < 100; i++) assert.equal(await laptop.next(), i.toString(16).padStart(2, '0'));
  assert.equal(await laptop.next(), '{"type":"peer","online":false}'); // instead of message 101
  assert.equal(await phone.next(), '{"type":"peer","online":false}');

  // Coming back doesn't help, and everybody else goes on.
  const again = await join(room, 'laptop', STRICT);
  assert.equal(await again.next(), '{"type":"peer","online":false}');
  const other = newRoom();
  const [phone2, laptop2] = [await join(other, 'phone', STRICT), await join(other, 'laptop', STRICT)];
  assert.equal(await laptop2.next(), '{"type":"peer","online":true}');
  phone2.ws.send(new Uint8Array([7]));
  assert.equal(await laptop2.next(), '07');

  assert.equal(await again.next(), '{"type":"peer","online":true}'); // after the pause
  assert.equal(await phone.next(), '{"type":"peer","online":true}');

  // Whoever doesn't stop is thrown out.
  const closed = new Promise((resolve) => (phone.ws.onclose = (event) => resolve(event.code)));
  for (let i = 0; i < 400; i++) phone.ws.send('x');
  assert.equal(await closed, 1008);
  for (const { ws } of [again, phone2, laptop2]) ws.close();
});

test('what was used comes back over a day, and a frame no app would send ends the connection', async () => {
  const hour = 60 * 60 * 1000;
  assert.deepEqual(refill({ left: 0, at: 0 }, 2400, hour), { left: 100, at: hour });
  assert.deepEqual(refill({ left: 2350, at: 0 }, 2400, hour), { left: 2400, at: hour });
  assert.deepEqual(refill({ left: 5, at: hour }, 2400, 0), { left: 5, at: 0 }); // a clock that jumps back
  const { ws } = await join(newRoom(), 'phone');
  const closed = new Promise((resolve) => (ws.onclose = (event) => resolve(event.code)));
  ws.send(new Uint8Array(1024 * 1024 + 1));
  assert.equal(await closed, 1009);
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
