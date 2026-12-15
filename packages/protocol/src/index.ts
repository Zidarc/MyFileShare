// Messages sent over the hub WebSocket (JSON text), plus the pairing helpers shared by the web app and the hub.
// Anything that is not `hello` or `presence` is a "relay" message: the hub forwards it unchanged to the other sockets.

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
