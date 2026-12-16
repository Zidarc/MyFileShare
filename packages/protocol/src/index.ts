// Messages sent over the hub WebSocket (JSON text), plus the pairing helpers shared by the web app and the hub.
// Anything that is not `hello` or `presence` is a "relay" message: the hub forwards it unchanged to the other sockets.
// File transfer (M3): `file-start` (JSON), then binary chunk frames, then `file-end` (JSON); the receiver replies `ack`.

export type Kind = 'phone' | 'laptop';
export type Device = { deviceId: string; kind: Kind; name: string };
/** Client → hub, first message after connecting. */
export type Hello = { type: 'hello' } & Device;
/** Hub → everyone in the room, whenever someone joins or leaves. A device is online if it is in the list. */
export type Presence = { type: 'presence'; devices: Device[] };

/** JSON.parse that returns null instead of throwing, and ignores binary frames. */
export function parseJson(data: unknown): unknown {
  if (typeof data !== 'string') return null;
  try {
    return JSON.parse(data);
  } catch {
    return null;
  }
}

const isRecord = (v: unknown): v is Record<string, unknown> => typeof v === 'object' && v !== null;
// Length caps: the hub stores and rebroadcasts these, so keep untrusted strings small.
const isShortString = (v: unknown): v is string => typeof v === 'string' && v.length > 0 && v.length <= 64;

function isDevice(v: unknown): v is Device {
  return isRecord(v) && isShortString(v.deviceId) && isShortString(v.name) && (v.kind === 'phone' || v.kind === 'laptop');
}

export const isHello = (m: unknown): m is Hello => isRecord(m) && m.type === 'hello' && isDevice(m);

export const isPresence = (m: unknown): m is Presence =>
  isRecord(m) && m.type === 'presence' && Array.isArray(m.devices) && m.devices.every(isDevice);

// A pairing key is 16 random bytes as base64url (22 chars). It lives in the QR code's URL fragment.
const KEY_RE = /^[A-Za-z0-9_-]{22}$/;

export function makeKey(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  return btoa(String.fromCharCode(...bytes)).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '');
}

/** The hub room for a key: 64 hex chars. Hashing means the room name (which the hub sees) does not reveal the key. */
export async function roomIdFromKey(key: string): Promise<string> {
  const hash = await crypto.subtle.digest('SHA-256', new TextEncoder().encode('room:' + key));
  return [...new Uint8Array(hash)].map((b) => b.toString(16).padStart(2, '0')).join('');
}

export const pairUrl = (origin: string, key: string): string => `${origin}/pair#k=${key}`;

/** Read the key out of a scanned `/pair#k=<key>` link. Returns null if the link has no valid key. */
export function parsePairUrl(url: string): string | null {
  let hash: string;
  try {
    hash = new URL(url).hash;
  } catch {
    return null;
  }
  const key = new URLSearchParams(hash.slice(1)).get('k');
  return key !== null && KEY_RE.test(key) ? key : null;
}

// ---- File transfer ----

export const CHUNK_SIZE = 256 * 1024;
export const MAX_FILE_SIZE = 100 * 1024 * 1024;
export const MAX_FILES = 10; // per share
export const MAX_TEXT = 64 * 1024; // characters

/** Every message below says who sent it and who should act on it, so M5 can reuse them in the other direction. */
export type FileStart = { type: 'file-start'; id: string; from: Kind; to: Kind; name: string; mime: string; size: number; chunks: number };
export type FileEnd = { type: 'file-end'; id: string };
export type Ack = { type: 'ack'; id: string };
export type Text = { type: 'text'; id: string; from: Kind; to: Kind; text: string };

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const isId = (v: unknown): v is string => typeof v === 'string' && UUID_RE.test(v);
const isKind = (v: unknown): v is Kind => v === 'phone' || v === 'laptop';

export const chunkCount = (size: number): number => Math.ceil(size / CHUNK_SIZE);

export const isFileStart = (m: unknown): m is FileStart =>
  isRecord(m) &&
  m.type === 'file-start' &&
  isId(m.id) &&
  isKind(m.from) &&
  isKind(m.to) &&
  typeof m.name === 'string' && m.name.length > 0 && m.name.length <= 255 &&
  typeof m.mime === 'string' && m.mime.length <= 127 &&
  Number.isInteger(m.size) && (m.size as number) >= 0 && (m.size as number) <= MAX_FILE_SIZE &&
  m.chunks === chunkCount(m.size as number);

export const isFileEnd = (m: unknown): m is FileEnd => isRecord(m) && m.type === 'file-end' && isId(m.id);
export const isAck = (m: unknown): m is Ack => isRecord(m) && m.type === 'ack' && isId(m.id);
export const isText = (m: unknown): m is Text =>
  isRecord(m) && m.type === 'text' && isId(m.id) && isKind(m.from) && isKind(m.to) && typeof m.text === 'string' && m.text.length <= MAX_TEXT;

/** Cut a file into pieces. Blob.slice is lazy, so nothing is read into memory until a piece is sent. */
export function splitBlob(blob: Blob, size = CHUNK_SIZE): Blob[] {
  const parts: Blob[] = [];
  for (let at = 0; at < blob.size; at += size) parts.push(blob.slice(at, at + size));
  return parts;
}

// Binary chunk frame: 16-byte transfer id (the UUID's bytes) + 4-byte chunk index (big-endian) + data.
const HEADER = 20;

export function encodeChunk(id: string, index: number, data: Uint8Array): Uint8Array<ArrayBuffer> {
  if (!isId(id)) throw new Error('bad transfer id');
  const frame = new Uint8Array(HEADER + data.length);
  const hex = id.replaceAll('-', '');
  for (let i = 0; i < 16; i++) frame[i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  new DataView(frame.buffer).setUint32(16, index);
  frame.set(data, HEADER);
  return frame;
}

/** Returns null for frames too short to hold a header. */
export function decodeChunk(buf: ArrayBuffer): { id: string; index: number; data: Uint8Array<ArrayBuffer> } | null {
  if (buf.byteLength < HEADER) return null;
  const bytes = new Uint8Array(buf);
  const hex = [...bytes.subarray(0, 16)].map((b) => b.toString(16).padStart(2, '0')).join('');
  const id = `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
  return { id, index: new DataView(buf).getUint32(16), data: bytes.subarray(HEADER) };
}
