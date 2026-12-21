import { test } from "node:test";
import assert from "node:assert/strict";
import { flushDrafts, getDraft, setDraft } from "./drafts.js";

test("installation flushes a pending draft synchronously and surfaces storage failure", (t) => {
  const old = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  let fail = false;
  const saved = new Map<string, string>();
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: {
    getItem: (key: string) => saved.get(key) ?? null,
    setItem: (key: string, value: string) => { if (fail) throw new Error("disk full"); saved.set(key, value); },
    removeItem: (key: string) => saved.delete(key),
  } });
  t.after(() => { if (old) Object.defineProperty(globalThis, "localStorage", old); else Reflect.deleteProperty(globalThis, "localStorage"); });
  setDraft("radio", "chat", "Unsent text");
  flushDrafts();
  assert.equal(JSON.parse(saved.get("meshnet.drafts:radio/chat")!), "Unsent text");
  fail = true;
  setDraft("radio", "chat", "Updated text");
  assert.throws(flushDrafts, /disk full/);
  assert.equal(getDraft("radio", "chat"), "Updated text");
  fail = false;
  flushDrafts();
  assert.equal(JSON.parse(saved.get("meshnet.drafts:radio/chat")!), "Updated text");
  setDraft("radio", "chat", "");
  flushDrafts();
  assert.equal(saved.size, 0);
});
