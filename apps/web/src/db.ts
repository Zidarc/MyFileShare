// IndexedDB shared by the page and the service worker. `kv` holds the pairing; `outbox` holds shares waiting to be sent.
// Version history: 1 = kv, 2 = adds outbox. Upgrades only add stores, so an existing pairing survives.

/** A share caught by the service worker (files, text or a link) that the /send page has not delivered yet. */
export type OutboxItem = { id: string; createdAt: number; files: File[]; title: string; text: string; url: string };

const open = () =>
  new Promise<IDBDatabase>((resolve, reject) => {
    const req = indexedDB.open('myfileshare', 2);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains('kv')) db.createObjectStore('kv');
      if (!db.objectStoreNames.contains('outbox')) db.createObjectStore('outbox', { keyPath: 'id' });
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });

/** Run one request in its own transaction. Resolves when the transaction is committed, so a write is durable. */
export async function run<T>(store: 'kv' | 'outbox', mode: IDBTransactionMode, op: (store: IDBObjectStore) => IDBRequest<T>): Promise<T> {
  const db = await open();
  try {
    return await new Promise<T>((resolve, reject) => {
      const tx = db.transaction(store, mode);
      const req = op(tx.objectStore(store));
      tx.oncomplete = () => resolve(req.result);
      tx.onerror = tx.onabort = () => reject(tx.error);
    });
  } finally {
    db.close();
  }
}

export const putOutbox = (item: OutboxItem) => run('outbox', 'readwrite', (s) => s.put(item));
export const deleteOutbox = (id: string) => run('outbox', 'readwrite', (s) => s.delete(id));
export const countOutbox = () => run('outbox', 'readonly', (s) => s.count());
/** Waiting shares, oldest first. */
export const listOutbox = async () => (await run<OutboxItem[]>('outbox', 'readonly', (s) => s.getAll())).sort((a, b) => a.createdAt - b.createdAt);
