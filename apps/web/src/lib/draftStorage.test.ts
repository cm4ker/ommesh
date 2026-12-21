import { test, type TestContext } from "node:test";
import assert from "node:assert/strict";
import { draftStorage } from "./draftStorage.js";

function disk(t: TestContext) {
  const values = new Map<string, string>();
  let blocked = "";
  const old = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: {
    getItem: (key: string) => values.get(key) ?? null,
    setItem: (key: string, value: string) => {
      if (key === blocked) throw new Error("quota");
      values.set(key, value);
    },
    removeItem: (key: string) => values.delete(key),
  } });
  t.after(() => { if (old) Object.defineProperty(globalThis, "localStorage", old); else Reflect.deleteProperty(globalThis, "localStorage"); });
  return { values, block: (key: string) => { blocked = key; } };
}

test("two windows never rewrite other conversations or revive deleted drafts", (t) => {
  const { values } = disk(t);
  values.set("text", JSON.stringify({ "a/chat": "legacy" }));
  const a = draftStorage<string>("text");
  const b = draftStorage<string>("text");
  assert.equal(b.get("a/chat"), "legacy");
  a.set("a/chat", "first");
  b.set("b/chat", "second");
  a.flush();
  b.flush();
  const after = draftStorage<string>("text");
  assert.equal(after.get("a/chat"), "first");
  assert.equal(after.get("b/chat"), "second");
  after.set("a/chat", null);
  after.flush();
  a.flush();
  b.set("b/chat", "new");
  b.flush();
  assert.equal(draftStorage<string>("text").get("a/chat"), null);
  assert.equal(draftStorage<string>("text").get("b/chat"), "new");
  assert.equal(values.has("text"), false);
});

test("incomplete place migration preserves deletions and retries failed saves", (t) => {
  const { values, block } = disk(t);
  values.set("place", JSON.stringify({ a: { lat: 1 }, b: { lat: 2 } }));
  block("place:b");
  const draft = draftStorage<{ lat: number }>("place");
  assert.deepEqual(draft.get("b"), { lat: 2 });
  draft.set("a", null);
  draft.set("b", { lat: 3 });
  assert.throws(() => draft.flush(), /quota/);
  assert.equal(values.has("place"), true);
  block("");
  draft.flush();
  const next = draftStorage<{ lat: number }>("place");
  assert.equal(next.get("a"), null);
  assert.deepEqual(next.get("b"), { lat: 3 });
  assert.equal(values.has("place"), false);
});

test("different window preferences preserve explicit false", (t) => {
  disk(t);
  const a = draftStorage<boolean>("rough", 0);
  const b = draftStorage<boolean>("rough", 0);
  a.set("a/chat", false);
  b.set("b/chat", true);
  const next = draftStorage<boolean>("rough");
  assert.equal(next.get("a/chat"), false);
  assert.equal(next.get("b/chat"), true);
});
