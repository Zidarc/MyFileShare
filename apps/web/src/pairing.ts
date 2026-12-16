import { roomIdFromKey, type Kind } from '@myfileshare/protocol';
import { run } from './db';

/** The one pairing record each device keeps. IndexedDB (not localStorage) so the service worker can read it too. */
export type Pairing = { key: string; roomId: string; deviceId: string; kind: Kind; name: string };

export const loadPairing = () => run<Pairing | undefined>('kv', 'readonly', (s) => s.get('pairing'));
export const savePairing = (p: Pairing) => run('kv', 'readwrite', (s) => s.put(p, 'pairing'));
export const clearPairing = () => run('kv', 'readwrite', (s) => s.delete('pairing'));

export const deviceKind = (): Kind => (/Android/i.test(navigator.userAgent) ? 'phone' : 'laptop');

/** Make and save this device's record for a key (a new one from the laptop, or one scanned from a /pair link). */
export async function createPairing(key: string): Promise<Pairing> {
  const kind = deviceKind();
  const pairing = { key, roomId: await roomIdFromKey(key), deviceId: crypto.randomUUID(), kind, name: kind === 'phone' ? 'Phone' : 'Laptop' };
  await savePairing(pairing);
  return pairing;
}
