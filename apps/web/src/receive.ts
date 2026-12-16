import { CHUNK_SIZE, decodeChunk, isFileEnd, isFileStart, isText, parseJson, type FileStart, type Kind } from '@myfileshare/protocol';

export type ReceivedItem =
  | { id: string; kind: 'file'; name: string; mime: string; size: number; blob: Blob; at: number }
  | { id: string; kind: 'text'; text: string; at: number };

const IDLE_MS = 30_000; // a transfer that sends nothing for this long is thrown away
const MAX_INCOMING = 20; // transfers in flight at once; more are ignored

type Incoming = { start: FileStart; parts: Uint8Array<ArrayBuffer>[]; got: number; bytes: number; timer: ReturnType<typeof setTimeout> };

/** Puts files back together from `file-start`, binary chunks and `file-end`, and acks what arrived complete. */
export class Receiver {
  private incoming = new Map<string, Incoming>();

  constructor(
    private me: Kind,
    private onItem: (item: ReceivedItem) => void,
    private ack: (id: string) => void,
  ) {}

  handle(data: string | ArrayBuffer) {
    if (typeof data !== 'string') return this.chunk(data);
    const msg = parseJson(data);
    if (isFileStart(msg) && msg.to === this.me) this.begin(msg);
    else if (isFileEnd(msg)) this.finish(msg.id);
    else if (isText(msg) && msg.to === this.me) {
      this.onItem({ id: msg.id, kind: 'text', text: msg.text, at: Date.now() });
      this.ack(msg.id);
    }
  }

  private begin(start: FileStart) {
    if (this.incoming.has(start.id) || this.incoming.size >= MAX_INCOMING) return;
    this.incoming.set(start.id, { start, parts: [], got: 0, bytes: 0, timer: this.timeout(start.id) });
  }

  private chunk(buf: ArrayBuffer) {
    const c = decodeChunk(buf);
    const t = c && this.incoming.get(c.id);
    if (!c || !t) return; // not for us, or a transfer we dropped
    if (c.index >= t.start.chunks || t.parts[c.index] || c.data.length > CHUNK_SIZE || t.bytes + c.data.length > t.start.size) return this.drop(c.id);
    t.parts[c.index] = c.data;
    t.got++;
    t.bytes += c.data.length;
    clearTimeout(t.timer);
    t.timer = this.timeout(c.id);
  }

  private finish(id: string) {
    const t = this.incoming.get(id);
    if (!t) return;
    this.drop(id);
    // No ack for an incomplete file: the sender reports that the transfer was not confirmed.
    if (t.got !== t.start.chunks || t.bytes !== t.start.size) return;
    const { name, mime, size } = t.start;
    // The sender chooses `mime`, so the blob that gets a Download link is never typed with it: a text/html blob opened
    // in a tab would run on this origin. Items.tsx types a separate preview blob, for allow-listed images only.
    this.onItem({ id, kind: 'file', name, mime, size, blob: new Blob(t.parts, { type: 'application/octet-stream' }), at: Date.now() });
    this.ack(id);
  }

  private drop(id: string) {
    clearTimeout(this.incoming.get(id)?.timer);
    this.incoming.delete(id);
  }

  private timeout(id: string) {
    return setTimeout(() => this.drop(id), IDLE_MS);
  }
}
