import { readSetting, settingWritten } from "./storage.js";

/** Desktop windows share localStorage. Only write the conversations edited here. */
export function draftStorage<T>(name: string, delay = 400) {
  const prefix = name + ":";
  const values = new Map<string, T | null>();
  const pending = new Set<string>();
  const listeners = new Set<() => void>();
  let timer: ReturnType<typeof setTimeout> | null = null;
  let legacy = readSetting<Record<string, T>>(name, {});
  // Keep the old map until every slot was copied. If a previous attempt ran
  // out of space, newer entries (including explicit deletions) take priority.
  if (legacy && Object.keys(legacy).length) {
    try {
      for (const [key, value] of Object.entries(legacy)) {
        if (localStorage.getItem(prefix + key) === null) localStorage.setItem(prefix + key, JSON.stringify(value));
      }
      localStorage.removeItem(name);
      legacy = {};
    } catch {
      // Read through the old map in private windows and after partial migrations.
    }
  }

  function get(key: string): T | null {
    if (!values.has(key)) values.set(key, readSetting<T | null>(prefix + key, legacy?.[key] ?? null));
    return values.get(key) ?? null;
  }

  function flush(): void {
    if (timer) clearTimeout(timer);
    timer = null;
    if (!pending.size) return;
    for (const key of pending) {
      const value = get(key);
      if (value === null && legacy?.[key] === undefined) localStorage.removeItem(prefix + key);
      else localStorage.setItem(prefix + key, JSON.stringify(value));
      pending.delete(key);
    }
    settingWritten();
  }

  function backgroundSave(): void {
    try {
      flush();
    } catch {
      // Pending writes can be retried on pagehide or surfaced before installation.
    }
  }

  function set(key: string, value: T | null): void {
    if (JSON.stringify(get(key)) === JSON.stringify(value)) return;
    values.set(key, value);
    pending.add(key);
    if (timer) clearTimeout(timer);
    if (delay) timer = setTimeout(backgroundSave, delay);
    else backgroundSave();
    for (const listener of listeners) listener();
  }

  if (typeof window !== "undefined") {
    window.addEventListener("pagehide", backgroundSave);
    window.addEventListener("storage", (event) => {
      if (event.key === name && event.newValue === null) legacy = {};
      if (event.key === null) {
        legacy = {};
        for (const key of values.keys()) if (!pending.has(key)) values.delete(key);
      } else {
        if (!event.key.startsWith(prefix)) return;
        const key = event.key.slice(prefix.length);
        if (pending.has(key) || !values.delete(key)) return;
      }
      for (const listener of listeners) listener();
    });
  }

  function subscribe(listener: () => void): () => void {
    listeners.add(listener);
    return () => listeners.delete(listener);
  }

  return { get, set, subscribe, flush };
}
