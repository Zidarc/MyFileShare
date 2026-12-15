// Messages sent over the hub WebSocket, plus the pairing-key helpers shared by the web app and the hub.
export type Msg =
  | { type: 'ping'; t: number }
  // Sent by the hub: a device with this role joined (online) or left (offline) the room.
  | { type: 'presence'; role: string; online: boolean };

export const encode = (msg: Msg): string => JSON.stringify(msg);

/** Parse a message from the network. Returns null for anything that is not a valid Msg. */
export function parse(data: unknown): Msg | null {
  if (typeof data !== 'string') return null;
  let m: unknown;
  try {
    m = JSON.parse(data);
  } catch {
    return null;
  }
  if (typeof m !== 'object' || m === null) return null;
  const { type, t, role, online } = m as Record<string, unknown>;
  if (type === 'ping' && typeof t === 'number') return { type, t };
  if (type === 'presence' && typeof role === 'string' && typeof online === 'boolean') return { type, role, online };
  return null;
}

// A pairing key is 16 random bytes as base64url (22 chars). It lives in the QR code's URL fragment.
const KEY_RE = /^[A-Za-z0-9_-]{22}$/;

/** Check a key that came from outside (a scanned link, localStorage). */
export const isKey = (key: string): boolean => KEY_RE.test(key);

export function newKey(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  return btoa(String.fromCharCode(...bytes)).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '');
}

/** The hub room for a key. Hashing means the room name (which the hub sees) does not reveal the key. */
export async function roomId(key: string): Promise<string> {
  const hash = await crypto.subtle.digest('SHA-256', new TextEncoder().encode('room:' + key));
  return [...new Uint8Array(hash)].map((b) => b.toString(16).padStart(2, '0')).join('');
}
