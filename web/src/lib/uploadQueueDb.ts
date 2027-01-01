/**
 * Persists lightweight upload queue metadata in IndexedDB so page reloads can
 * display interrupted uploads cleanly without storing file bytes in memory.
 */

export interface PersistedUploadMeta {
  id: string;
  fileName: string;
  size: number;
  mimeType: string;
  lastModified: number;
  parentId: string | null;
  status: 'queued' | 'uploading' | 'paused' | 'completed' | 'failed' | 'cancelled';
  progress: number;
  updatedAt: number;
}

const DB_NAME = 'nexora_transfer_queue';
const DB_VERSION = 1;
const STORE_NAME = 'tasks';

function openDb(): Promise<IDBDatabase | null> {
  if (typeof indexedDB === 'undefined') {
    return Promise.resolve(null);
  }
  return new Promise((resolve) => {
    try {
      const req = indexedDB.open(DB_NAME, DB_VERSION);
      req.onupgradeneeded = () => {
        const db = req.result;
        if (!db.objectStoreNames.contains(STORE_NAME)) {
          db.createObjectStore(STORE_NAME, { keyPath: 'id' });
        }
      };
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => resolve(null);
    } catch {
      resolve(null);
    }
  });
}

export async function savePersistedQueue(items: PersistedUploadMeta[]): Promise<void> {
  const db = await openDb();
  if (!db) return;
  try {
    const tx = db.transaction(STORE_NAME, 'readwrite');
    const store = tx.objectStore(STORE_NAME);
    store.clear();
    for (const item of items) {
      if (item.status !== 'completed' && item.status !== 'cancelled') {
        store.put(item);
      }
    }
  } catch {
    // Ignore storage quota or private-browsing IndexedDB restrictions.
  } finally {
    db.close();
  }
}

export async function loadPersistedQueue(): Promise<PersistedUploadMeta[]> {
  const db = await openDb();
  if (!db) return [];
  return new Promise((resolve) => {
    try {
      const tx = db.transaction(STORE_NAME, 'readonly');
      const req = tx.objectStore(STORE_NAME).getAll();
      req.onsuccess = () => {
        const rows = Array.isArray(req.result) ? (req.result as PersistedUploadMeta[]) : [];
        resolve(rows);
      };
      req.onerror = () => resolve([]);
      tx.oncomplete = () => db.close();
    } catch {
      db.close();
      resolve([]);
    }
  });
}

export async function clearPersistedQueue(): Promise<void> {
  const db = await openDb();
  if (!db) return;
  try {
    const tx = db.transaction(STORE_NAME, 'readwrite');
    tx.objectStore(STORE_NAME).clear();
  } catch {
    // ignore
  } finally {
    db.close();
  }
}
