import { MAX_TEXT, encodeChunk, splitBlob, type FileStart, type Kind, type Text } from '@myfileshare/protocol';
import type { OutboxItem } from './db';

const MAX_BUFFERED = 1024 * 1024; // pause sending when this much is queued on the socket

/** What the sender needs from the hub connection, so this file has no React in it. */
export type Link = {
  from: Kind;
  to: Kind;
  send: (data: string | Uint8Array<ArrayBuffer>) => void;
  bufferedAmount: () => number;
  /** Resolves when the other device acks this transfer id; rejects when `signal` aborts or 30 s pass. */
  waitAck: (id: string) => Promise<void>;
  signal: AbortSignal;
};

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

/** Wait until the socket has sent most of what we queued, so a big file doesn't pile up in memory. */
async function drain(link: Link) {
  while (link.bufferedAmount() > MAX_BUFFERED) {
    link.signal.throwIfAborted();
    await sleep(20);
  }
}

export async function sendFile(file: File, link: Link, onProgress: (percent: number) => void) {
  const id = crypto.randomUUID();
  const acked = link.waitAck(id);
  acked.catch(() => undefined); // a rejection is reported where `acked` is awaited; this only stops "unhandled" noise on abort mid-send
  const parts = splitBlob(file);
  const start: FileStart = {
    type: 'file-start', id, from: link.from, to: link.to,
    name: file.name.slice(0, 255) || 'shared-file', mime: file.type.slice(0, 127), size: file.size, chunks: parts.length,
  };
  link.send(JSON.stringify(start));
  for (const [i, part] of parts.entries()) {
    await drain(link);
    link.send(encodeChunk(id, i, new Uint8Array(await part.arrayBuffer())));
    onProgress(Math.round(((i + 1) / parts.length) * 100));
  }
  link.send(JSON.stringify({ type: 'file-end', id }));
  await acked;
}

export async function sendText(text: string, link: Link) {
  const id = crypto.randomUUID();
  const acked = link.waitAck(id);
  acked.catch(() => undefined);
  link.send(JSON.stringify({ type: 'text', id, from: link.from, to: link.to, text } satisfies Text));
  await acked;
}

/** The text part of a share: the text and link fields, without repeats. Chrome puts the page title in `title` and the link in `text`. */
export function shareText(item: OutboxItem): string {
  const parts = [item.text, item.url].map((s) => s.trim()).filter(Boolean);
  const unique = parts.filter((p, i) => parts.indexOf(p) === i);
  // A title alone is only worth sending when nothing else was shared (files usually carry their name as the title).
  const text = unique.length > 0 || item.files.length > 0 ? unique.join('\n') : item.title.trim();
  return text.slice(0, MAX_TEXT); // shortcut: text over 64 KB is cut, not refused; revisit if that ever happens
}

export async function sendOutboxItem(item: OutboxItem, link: Link, onLine: (line: string) => void) {
  for (const file of item.files) await sendFile(file, link, (pct) => onLine(`Sending ${file.name} ${pct}%`));
  const text = shareText(item);
  if (text) {
    onLine('Sending text…');
    await sendText(text, link);
  }
}
