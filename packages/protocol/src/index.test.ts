import { expect, test } from 'vitest';
import { isHello, isPresence, makeKey, pairUrl, parseJson, parsePairUrl, roomIdFromKey } from './index';

const phone = { deviceId: 'd1', kind: 'phone', name: 'Phone' } as const;

test('parseJson never throws and ignores binary', () => {
  expect(parseJson('{"a":1}')).toEqual({ a: 1 });
  expect(parseJson('nope')).toBeNull();
  expect(parseJson(new ArrayBuffer(4))).toBeNull();
});

test('isHello accepts a good hello and rejects bad ones', () => {
  expect(isHello({ type: 'hello', ...phone })).toBe(true);
  for (const bad of [
    null,
    'hello',
    { type: 'hello' },
    { type: 'hello', ...phone, kind: 'tablet' },
    { type: 'hello', ...phone, deviceId: '' },
    { type: 'hello', ...phone, name: 'x'.repeat(65) },
    { type: 'presence', ...phone },
  ]) {
    expect(isHello(bad)).toBe(false);
  }
});

test('isPresence checks every device in the list', () => {
  expect(isPresence({ type: 'presence', devices: [] })).toBe(true);
  expect(isPresence({ type: 'presence', devices: [phone] })).toBe(true);
  expect(isPresence({ type: 'presence', devices: [phone, { deviceId: 'x' }] })).toBe(false);
  expect(isPresence({ type: 'presence' })).toBe(false);
});

test('makeKey makes 22-char base64url keys that differ each time', () => {
  const key = makeKey();
  expect(key).toMatch(/^[A-Za-z0-9_-]{22}$/);
  expect(makeKey()).not.toBe(key);
});

test('roomIdFromKey is a stable sha256 hex that does not contain the key', async () => {
  const key = 'A'.repeat(22);
  const room = await roomIdFromKey(key);
  expect(room).toBe('839d010563e550c619a323d6578f3ae84a8ecd18ac82f9c4ba05de12f1c96772');
  expect(room).toMatch(/^[0-9a-f]{64}$/);
  expect(await roomIdFromKey('B'.repeat(22))).not.toBe(room);
});

test('parsePairUrl reads the key from the fragment and rejects bad links', () => {
  const key = makeKey();
  expect(parsePairUrl(pairUrl('https://x.dev', key))).toBe(key);
  for (const bad of ['', 'not a url', 'https://x.dev/pair', 'https://x.dev/pair#k=short', `https://x.dev/pair?k=${key}`, `https://x.dev/pair#k=${key}!`]) {
    expect(parsePairUrl(bad)).toBeNull();
  }
});
