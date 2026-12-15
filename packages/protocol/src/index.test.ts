import { expect, test } from 'vitest';
import { encode, isKey, newKey, parse, roomId } from './index';

test('round-trips a ping', () => {
  expect(parse(encode({ type: 'ping', t: 42 }))).toEqual({ type: 'ping', t: 42 });
});

test('rejects bad input', () => {
  for (const bad of ['', 'nope', 'null', '[]', '{"type":"ping"}', '{"type":"other","t":1}', '{"type":"ping","t":"1"}']) {
    expect(parse(bad)).toBeNull();
  }
  expect(parse(new ArrayBuffer(4))).toBeNull();
});

test('round-trips presence and rejects a malformed one', () => {
  const msg = { type: 'presence', role: 'phone', online: true } as const;
  expect(parse(encode(msg))).toEqual(msg);
  expect(parse('{"type":"presence","role":"phone"}')).toBeNull();
});

test('newKey makes valid, unique keys; isKey rejects the rest', () => {
  const a = newKey();
  expect(isKey(a)).toBe(true);
  expect(newKey()).not.toBe(a);
  for (const bad of ['', 'short', a + 'x', a.slice(0, 21) + '!', '../' + a.slice(3)]) expect(isKey(bad)).toBe(false);
});

test('roomId is a stable sha256 hex that differs from the key', async () => {
  const key = 'A'.repeat(22);
  expect(await roomId(key)).toBe('839d010563e550c619a323d6578f3ae84a8ecd18ac82f9c4ba05de12f1c96772');
  expect(await roomId(key)).not.toBe(await roomId('B'.repeat(22)));
});
