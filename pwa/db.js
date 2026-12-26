/* Offline IndexedDB storage for review history, drafts, channel profiles & settings */
(function (global) {
  'use strict';

  const DB_NAME = 'VideoQAReviewerDB';
  const DB_VERSION = 1;
  let dbPromise = null;

  function openDB() {
    if (dbPromise) return dbPromise;
    dbPromise = new Promise((resolve, reject) => {
      if (!('indexedDB' in global)) {
        reject(new Error('IndexedDB غير مدعوم في هذا المتصفح'));
        return;
      }
      const req = indexedDB.open(DB_NAME, DB_VERSION);
      req.onupgradeneeded = (e) => {
        const db = e.target.result;
        if (!db.objectStoreNames.contains('reviews')) {
          const store = db.createObjectStore('reviews', { keyPath: 'id' });
          store.createIndex('hash', 'hash', { unique: false });
          store.createIndex('fileName', 'fileName', { unique: false });
          store.createIndex('createdAt', 'createdAt', { unique: false });
        }
        if (!db.objectStoreNames.contains('drafts')) {
          db.createObjectStore('drafts', { keyPath: 'hash' });
        }
        if (!db.objectStoreNames.contains('channels')) {
          db.createObjectStore('channels', { keyPath: 'id' });
        }
        if (!db.objectStoreNames.contains('settings')) {
          db.createObjectStore('settings', { keyPath: 'key' });
        }
      };
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => reject(req.error);
    });
    return dbPromise;
  }

  function txPromise(storeName, mode, fn) {
    return openDB().then((db) => new Promise((resolve, reject) => {
      const tx = db.transaction(storeName, mode);
      const store = tx.objectStore(storeName);
      let result;
      try {
        result = fn(store);
      } catch (err) {
        reject(err);
        return;
      }
      if (result && typeof result.onsuccess === 'object') {
        result.onsuccess = () => resolve(result.result);
        result.onerror = () => reject(result.error);
      } else {
        tx.oncomplete = () => resolve(result);
        tx.onerror = () => reject(tx.error);
      }
    }));
  }

  async function getAll(storeName) {
    return openDB().then((db) => new Promise((resolve, reject) => {
      const tx = db.transaction(storeName, 'readonly');
      const req = tx.objectStore(storeName).getAll();
      req.onsuccess = () => resolve(req.result || []);
      req.onerror = () => reject(req.error);
    }));
  }

  async function getByKey(storeName, key) {
    return openDB().then((db) => new Promise((resolve, reject) => {
      const tx = db.transaction(storeName, 'readonly');
      const req = tx.objectStore(storeName).get(key);
      req.onsuccess = () => resolve(req.result || null);
      req.onerror = () => reject(req.error);
    }));
  }

  async function put(storeName, value) {
    return openDB().then((db) => new Promise((resolve, reject) => {
      const tx = db.transaction(storeName, 'readwrite');
      const req = tx.objectStore(storeName).put(value);
      req.onsuccess = () => resolve(value);
      req.onerror = () => reject(req.error);
    }));
  }

  async function del(storeName, key) {
    return openDB().then((db) => new Promise((resolve, reject) => {
      const tx = db.transaction(storeName, 'readwrite');
      const req = tx.objectStore(storeName).delete(key);
      req.onsuccess = () => resolve(true);
      req.onerror = () => reject(req.error);
    }));
  }

  async function clear(storeName) {
    return txPromise(storeName, 'readwrite', (store) => store.clear());
  }

  async function initChannels(defaultChannels) {
    const existing = await getAll('channels');
    if (existing.length === 0) {
      for (const ch of defaultChannels) {
        await put('channels', ch);
      }
      return defaultChannels.slice();
    }
    return existing;
  }

  async function findReviewsByHash(hash) {
    if (!hash) return [];
    const all = await getAll('reviews');
    return all.filter((r) => r.hash === hash).sort((a, b) => b.createdAt - a.createdAt);
  }

  async function findSimilarReviews(fileName, hash) {
    if (!fileName) return [];
    const base = normalizeName(fileName);
    const all = await getAll('reviews');
    return all.filter((r) => r.hash !== hash && normalizeName(r.fileName) === base)
      .sort((a, b) => b.createdAt - a.createdAt);
  }

  function normalizeName(name) {
    return String(name || '')
      .toLowerCase()
      .replace(/\.[^.]+$/, '')
      .replace(/[\s_-]*(final|v\d+|new|edit|copy|نهائي|معدل|نسخة)[\s_-]*/gi, ' ')
      .replace(/[^a-z0-9\u0600-\u06ff]+/gi, '')
      .trim();
  }

  async function getSetting(key, fallback = null) {
    const row = await getByKey('settings', key);
    return row ? row.value : fallback;
  }

  async function setSetting(key, value) {
    return put('settings', { key, value });
  }

  global.VideoQADB = {
    openDB,
    getAll,
    getByKey,
    put,
    del,
    clear,
    initChannels,
    findReviewsByHash,
    findSimilarReviews,
    getSetting,
    setSetting
  };
})(window);
