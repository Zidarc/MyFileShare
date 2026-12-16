import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { CHUNK_SIZE, encodeChunk, type FileStart } from '@myfileshare/protocol';
import { Receiver, type ReceivedItem } from './receive';

const id = crypto.randomUUID();
const bytes = Uint8Array.from({ length: CHUNK_SIZE + 10 }, (_, i) => i & 255); // 2 chunks
const start: FileStart = { type: 'file-start', id, from: 'phone', to: 'laptop', name: 'a.bin', mime: 'application/octet-stream', size: bytes.length, chunks: 2 };
const json = (m: object) => JSON.stringify(m);
const chunk = (i: number) => encodeChunk(id, i, bytes.subarray(i * CHUNK_SIZE, (i + 1) * CHUNK_SIZE)).buffer;

let items: ReceivedItem[];
let acks: string[];
let rx: Receiver;
beforeEach(() => {
  vi.useFakeTimers();
  items = [];
  acks = [];
  rx = new Receiver('laptop', (i) => items.push(i), (a) => acks.push(a));
});
afterEach(() => vi.useRealTimers());

test('puts a file back together, even if chunks arrive out of order, and acks it', async () => {
  rx.handle(json(start));
  rx.handle(chunk(1));
  rx.handle(chunk(0));
  rx.handle(json({ type: 'file-end', id }));
  expect(acks).toEqual([id]);
  const item = items[0] as Extract<ReceivedItem, { kind: 'file' }>;
  expect(item.name).toBe('a.bin');
  expect(new Uint8Array(await item.blob.arrayBuffer())).toEqual(bytes);
});

test('the downloadable blob ignores the sender-chosen MIME type', () => {
  rx.handle(json({ ...start, mime: 'text/html' }));
  rx.handle(chunk(0));
  rx.handle(chunk(1));
  rx.handle(json({ type: 'file-end', id }));
  const item = items[0] as Extract<ReceivedItem, { kind: 'file' }>;
  expect(item.mime).toBe('text/html'); // still shown to the user
  expect(item.blob.type).toBe('application/octet-stream');
});

test('an incomplete file is dropped without an ack', () => {
  rx.handle(json(start));
  rx.handle(chunk(0));
  rx.handle(json({ type: 'file-end', id }));
  expect(items).toEqual([]);
  expect(acks).toEqual([]);
});

test('a transfer that goes quiet for 30 s is thrown away', () => {
  rx.handle(json(start));
  rx.handle(chunk(0));
  vi.advanceTimersByTime(30_001);
  rx.handle(chunk(1));
  rx.handle(json({ type: 'file-end', id }));
  expect(items).toEqual([]);
});

test('ignores transfers for the other device, and chunks with a bad index or no start', () => {
  rx.handle(json({ ...start, to: 'phone' }));
  rx.handle(chunk(0));
  rx.handle(json({ type: 'file-end', id }));
  rx.handle(json(start));
  rx.handle(encodeChunk(id, 5, new Uint8Array(3)).buffer); // index past the end: drops the transfer
  rx.handle(chunk(0));
  rx.handle(json({ type: 'file-end', id }));
  expect(items).toEqual([]);
  expect(acks).toEqual([]);
});

test('text arrives as an item and is acked; text for the other device is ignored', () => {
  const tid = crypto.randomUUID();
  rx.handle(json({ type: 'text', id: tid, from: 'phone', to: 'phone', text: 'not for me' }));
  rx.handle(json({ type: 'text', id: tid, from: 'phone', to: 'laptop', text: 'hello' }));
  expect(items.map((i) => i.kind === 'text' && i.text)).toEqual(['hello']);
  expect(acks).toEqual([tid]);
});
