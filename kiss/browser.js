// The background handlers and each UI share one document; storage is shared
// between WebViews through their common local origin.
export const event = () => {
  const listeners = new Set();
  return {
    addListener: (listener) => listeners.add(listener),
    removeListener: (listener) => listeners.delete(listener),
    hasListener: (listener) => listeners.has(listener),
    emit: (...args) => [...listeners].map((listener) => listener(...args)),
  };
};

let backgroundLoader;
let backgroundPromise;
export function setBackgroundLoader(loader) {
  backgroundLoader = loader;
}

async function ensureBackground() {
  if (!backgroundLoader) return;
  if (!backgroundPromise) {
    backgroundPromise = (async () => {
      const previousContext = globalThis.__KISS_CONTEXT__;
      await backgroundLoader();
      if (previousContext !== undefined) {
        globalThis.__KISS_CONTEXT__ = previousContext;
      }
    })().catch((error) => {
      backgroundPromise = undefined;
      throw error;
    });
  }
  return backgroundPromise;
}

const storageChanged = event();
const prefix = "webextension:";
const readRaw = (key) => localStorage.getItem(prefix + key);
const read = (key) => JSON.parse(readRaw(key) ?? "null");
const notifyOptionsDirty = () => {
  if (globalThis.__KISS_CONTEXT__ === "options") {
    globalThis.KissAndroid?.postMessage(JSON.stringify({ type: "optionsDirty" }));
  }
};
const write = (key, newValue) => {
  const oldRaw = readRaw(key);
  const oldValue = JSON.parse(oldRaw ?? "null");
  const nextRaw = newValue === undefined ? null : JSON.stringify(newValue);
  if (nextRaw === null) localStorage.removeItem(prefix + key);
  else localStorage.setItem(prefix + key, nextRaw);
  if (oldRaw !== nextRaw) notifyOptionsDirty();
  storageChanged.emit({ [key]: { oldValue, newValue } }, "local");
};
window.addEventListener("storage", ({ key, oldValue, newValue }) => {
  if (key?.startsWith(prefix)) storageChanged.emit({
    [key.slice(prefix.length)]: { oldValue: JSON.parse(oldValue), newValue: JSON.parse(newValue) },
  }, "local");
});

const onMessage = event();
const onConnect = event();
const id = "kiss-translator-android";
const getURL = (path) => new URL(path, location.origin).href;
const open = async ({ url }) => globalThis.KissAndroid?.postMessage(JSON.stringify({ type: "open", url }));

function connect({ name }) {
  let connected = true;
  let ready = !backgroundLoader;
  const pending = [];
  const port = () => ({ name, onMessage: event(), onDisconnect: event() });
  const client = port(), background = port();
  const disconnect = () => {
    if (!connected) return;
    connected = false;
    pending.length = 0;
    queueMicrotask(() => {
      client.onDisconnect.emit(client);
      background.onDisconnect.emit(background);
    });
  };
  client.postMessage = (message) => {
    if (!connected) throw new Error("Port disconnected");
    if (!ready) {
      pending.push(message);
      return;
    }
    queueMicrotask(() => { if (connected) background.onMessage.emit(message); });
  };
  background.postMessage = (message) => {
    if (!connected) throw new Error("Port disconnected");
    queueMicrotask(() => { if (connected) client.onMessage.emit(message); });
  };
  client.disconnect = disconnect;
  background.disconnect = disconnect;

  if (ready) {
    onConnect.emit(background);
  } else {
    void ensureBackground().then(() => {
      if (!connected) return;
      ready = true;
      onConnect.emit(background);
      for (const message of pending.splice(0)) {
        queueMicrotask(() => { if (connected) background.onMessage.emit(message); });
      }
    }, () => disconnect());
  }
  return client;
}

let offscreen;
const browser = {
  runtime: {
    id, getURL, getManifest: () => ({ name: "KISS Translator", version: process.env.REACT_APP_VERSION }),
    onInstalled: event(), onStartup: event(), onMessage, onConnect, connect,
    async sendMessage(message) {
      if (message?.action === "clear_caches" || message?.args?.action === "clear") {
        notifyOptionsDirty();
      }
      await ensureBackground();
      for (const response of onMessage.emit(message, { id, url: location.href, frameId: 0 })) {
        const value = await response;
        if (value !== undefined) return value;
      }
    },
    openOptionsPage: () => open({ url: getURL("options.html") }),
  },
  storage: {
    onChanged: storageChanged,
    local: {
      async get(keys) {
        if (keys == null) keys = Object.keys(localStorage).filter((key) => key.startsWith(prefix)).map((key) => key.slice(prefix.length));
        const names = typeof keys === "string" ? [keys] : Array.isArray(keys) ? keys : Object.keys(keys);
        return Object.fromEntries(names.flatMap((key) => {
          const result = read(key) ?? keys?.[key];
          return result === undefined ? [] : [[key, result]];
        }));
      },
      async set(values) { Object.entries(values).forEach(([key, value]) => write(key, value)); },
      async remove(keys) { [keys].flat().forEach((key) => write(key, undefined)); },
    },
  },
  tabs: { create: open, query: async () => [{ id: 0, url: location.href, active: true }] },
  commands: { getAll: async () => [] },
  i18n: { getUILanguage: () => navigator.language },
  permissions: { contains: async () => false },
  offscreen: {
    Reason: { WORKERS: "WORKERS" },
    hasDocument: async () => !!offscreen,
    createDocument: async ({ url }) => {
      if (offscreen) return;
      offscreen = document.createElement("iframe");
      offscreen.hidden = true;
      offscreen.src = getURL(url);
      document.body.append(offscreen);
    },
    closeDocument: async () => { offscreen?.remove(); offscreen = undefined; },
  },
};
export const { runtime, storage, tabs, commands, i18n, permissions, offscreen: offscreenApi } = browser;
export default browser;
