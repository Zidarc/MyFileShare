import { expect, test } from 'vitest';
import {
  CHUNK_SIZE,
  MAX_FILE_SIZE,
  chunkCount,
  decodeChunk,
  encodeChunk,
  isAck,
  isFileEnd,
  isFileStart,
  isHello,
  isPresence,
  isText,
  makeKey,
  pairUrl,
  parseJson,
  parsePairUrl,
  roomIdFromKey,
  splitBlob,
} from './index';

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

const id = crypto.randomUUID();
const start = { type: 'file-start', id, from: 'phone', to: 'laptop', name: 'a.png', mime: 'image/png', size: 1000, chunks: 1 };

test('isFileStart checks every field, including that chunks matches size', () => {
  expect(isFileStart(start)).toBe(true);
  expect(isFileStart({ ...start, size: 0, chunks: 0 })).toBe(true); // empty file
  expect(isFileStart({ ...start, size: CHUNK_SIZE + 1, chunks: 2 })).toBe(true);
  for (const bad of [
    { ...start, id: 'nope' },
    { ...start, from: 'tablet' },
    { ...start, name: '' },
    { ...start, name: 'x'.repeat(256) },
    { ...start, size: -1, chunks: 0 },
    { ...start, size: 1.5 },
    { ...start, size: MAX_FILE_SIZE + 1, chunks: chunkCount(MAX_FILE_SIZE + 1) },
    { ...start, chunks: 2 },
    { ...start, type: 'file-end' },
    null,
  ]) {
    expect(isFileStart(bad)).toBe(false);
  }
});

test('isFileEnd, isAck and isText accept good input and reject bad', () => {
  expect(isFileEnd({ type: 'file-end', id })).toBe(true);
  expect(isFileEnd({ type: 'file-end', id: 'x' })).toBe(false);
  expect(isAck({ type: 'ack', id })).toBe(true);
  expect(isAck({ type: 'file-end', id })).toBe(false);
  const text = { type: 'text', id, from: 'phone', to: 'laptop', text: 'hello' };
  expect(isText(text)).toBe(true);
  expect(isText({ ...text, text: 'x'.repeat(64 * 1024 + 1) })).toBe(false);
  expect(isText({ ...text, to: 5 })).toBe(false);
});

test('a file survives split, encode, decode and join byte for byte', async () => {
  const bytes = Uint8Array.from({ length: CHUNK_SIZE * 2 + 123 }, (_, i) => (i * 31 + 7) & 255); // 3 chunks, last one short
  const parts = splitBlob(new Blob([bytes]));
  expect(parts.length).toBe(chunkCount(bytes.length));

  const received: Blob[] = [];
  for (const [i, part] of parts.entries()) {
    const frame = encodeChunk(id, i, new Uint8Array(await part.arrayBuffer()));
    const chunk = decodeChunk(frame.buffer)!;
    expect(chunk.id).toBe(id);
    expect(chunk.index).toBe(i);
    received[chunk.index] = new Blob([chunk.data]);
  }
  expect(new Uint8Array(await new Blob(received).arrayBuffer())).toEqual(bytes);
});

test('decodeChunk rejects a frame shorter than its header; splitBlob handles an empty file', () => {
  expect(decodeChunk(new ArrayBuffer(19))).toBeNull();
  expect(decodeChunk(new ArrayBuffer(20))!.data.length).toBe(0);
  expect(splitBlob(new Blob([]))).toEqual([]);
  expect(() => encodeChunk('bad', 0, new Uint8Array())).toThrow();
});
