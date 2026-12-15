import { roomIdFromKey, type Kind } from '@myfileshare/protocol';

/** The one pairing record each device keeps. IndexedDB (not localStorage) so the M3 service worker can read it too. */
export type Pairing = { key: string; roomId: string; deviceId: string; kind: Kind; name: string };

const open = () =>
  new Promise<IDBDatabase>((resolve, reject) => {
    const req = indexedDB.open('myfileshare', 1);
    req.onupgradeneeded = () => req.result.createObjectStore('kv');
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });

async function run<T>(mode: IDBTransactionMode, op: (store: IDBObjectStore) => IDBRequest<T>): Promise<T> {
  const db = await open();
  try {
    return await new Promise<T>((resolve, reject) => {
      const req = op(db.transaction('kv', mode).objectStore('kv'));
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => reject(req.error);
    });
  } finally {
    db.close();
  }
}

export const loadPairing = () => run<Pairing | undefined>('readonly', (s) => s.get('pairing'));
export const savePairing = (p: Pairing) => run('readwrite', (s) => s.put(p, 'pairing'));
export const clearPairing = () => run('readwrite', (s) => s.delete('pairing'));

export const deviceKind = (): Kind => (/Android/i.test(navigator.userAgent) ? 'phone' : 'laptop');

/** Make and save this device's record for a key (a new one from the laptop, or one scanned from a /pair link). */
export async function createPairing(key: string): Promise<Pairing> {
  const kind = deviceKind();
  const pairing = { key, roomId: await roomIdFromKey(key), deviceId: crypto.randomUUID(), kind, name: kind === 'phone' ? 'Phone' : 'Laptop' };
  await savePairing(pairing);
  return pairing;
}
