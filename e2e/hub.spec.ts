import { expect, test } from '@playwright/test';
import { makeKey, roomIdFromKey, type Device } from '@myfileshare/protocol';

// Talks to the hub directly with plain WebSockets (no browser page needed).
const WS = 'ws://localhost:8787/ws?room=';

async function join(room: string, device: Device) {
  const ws = new WebSocket(WS + room);
  const inbox: unknown[] = [];
  const closed = new Promise<number>((resolve) => ws.addEventListener('close', (e) => resolve(e.code)));
  ws.addEventListener('message', (e) => inbox.push(JSON.parse(e.data as string)));
  await new Promise((resolve, reject) => {
    ws.addEventListener('open', resolve);
    ws.addEventListener('error', reject);
  });
  ws.send(JSON.stringify({ type: 'hello', ...device }));
  return { ws, inbox, closed };
}
const phone: Device = { deviceId: 'p1', kind: 'phone', name: 'Phone' };
const laptop: Device = { deviceId: 'l1', kind: 'laptop', name: 'Laptop' };
const ids = (inbox: unknown[]) => ((inbox.at(-1) as { devices?: Device[] } | undefined)?.devices ?? []).map((d) => d.deviceId).sort();

test('presence follows joins and leaves, and messages relay to the other device only', async () => {
  const room = await roomIdFromKey(makeKey());
  const a = await join(room, laptop);
  const b = await join(room, phone);
  await expect.poll(() => ids(b.inbox)).toEqual(['l1', 'p1']);
  await expect.poll(() => ids(a.inbox)).toEqual(['l1', 'p1']);

  b.ws.send(JSON.stringify({ type: 'text', body: 'hi' }));
  await expect.poll(() => a.inbox.at(-1)).toEqual({ type: 'text', body: 'hi' });
  expect(b.inbox.some((m) => (m as { type: string }).type === 'text')).toBe(false); // not echoed back

  b.ws.close();
  await expect.poll(() => ids(a.inbox)).toEqual(['l1']);
  a.ws.close();
});

test('rooms are separate, and the fifth socket is closed with 1008', async () => {
  const room = await roomIdFromKey(makeKey());
  const sockets = [];
  for (let i = 0; i < 4; i++) sockets.push(await join(room, { ...phone, deviceId: `d${i}` }));
  const fifth = await join(room, { ...phone, deviceId: 'd4' });
  expect(await fifth.closed).toBe(1008);

  const other = await join(await roomIdFromKey(makeKey()), laptop);
  await expect.poll(() => ids(other.inbox)).toEqual(['l1']); // does not see the other room
  for (const s of [...sockets, other]) s.ws.close();
});

test('rejects bad room names and non-WebSocket requests', async ({ request }) => {
  expect((await request.get('/ws?room=lobby', { headers: { Upgrade: 'websocket' } })).status()).toBe(400);
  expect((await request.get('/ws?room=' + 'a'.repeat(64))).status()).toBe(426);
});
