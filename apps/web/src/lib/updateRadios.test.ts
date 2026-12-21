import assert from "node:assert/strict";
import { test } from "node:test";
import { demoConnector } from "../transports/demo.js";
import { connectWith } from "./link.js";
import { disconnectAllRadios, getActiveSlot, getSlots, openAddRadio } from "./radios.js";
import { storage } from "./session.js";
import { prepareInstallation } from "./updateRadios.js";

test("the updater waits for every radio, saves both, and retains the startup list", async (t) => {
  const values = new Map<string, string>();
  const original = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  Object.defineProperty(globalThis, "localStorage", {
    configurable: true,
    value: {
      getItem: (k: string) => values.get(k) ?? null,
      setItem: (k: string, v: string) => { values.set(k, v); },
      removeItem: (k: string) => { values.delete(k); },
    },
  });
  t.after(async () => {
    await disconnectAllRadios();
    if (original) Object.defineProperty(globalThis, "localStorage", original);
    else Reflect.deleteProperty(globalThis, "localStorage");
  });
  t.mock.method(storage, "save", async () => {});
  t.mock.method(storage, "load", async () => null);
  const connect = (id: string) => connectWith({ ...demoConnector, id }, { id, name: id, detail: null, rssi: null });
  await connect("one");
  const a = getActiveSlot();
  // Both demo connectors have the same key. Model a distinct background radio.
  const get = a.session.getState.bind(a.session);
  a.session.getState = () => {
    const state = get();
    return state.self ? { ...state, self: { ...state.self, key: "ab".repeat(32) } } : state;
  };
  openAddRadio();
  await connect("two");
  const b = getActiveSlot();
  assert.equal(getSlots().length, 2);
  const list = () => JSON.parse(values.get("meshnet.link.active") ?? "[]").map((link: { connectorId: string }) => link.connectorId);
  assert.deepEqual(list(), ["two", "one"]);

  let busy = true;
  Object.defineProperty(a.session, "hasPendingCommands", { get: () => busy });
  Object.defineProperty(b.session, "hasPendingCommands", { value: false });
  const flushA = t.mock.method(a.session, "flush");
  const flushB = t.mock.method(b.session, "flush");
  const waiting = prepareInstallation();
  await new Promise((resolve) => setTimeout(resolve, 25));
  assert.equal(flushB.mock.callCount(), 0);
  assert.ok(a.session.isReady && b.session.isReady);
  busy = false;
  const resume = await waiting;
  assert.equal(flushA.mock.callCount(), 2);
  assert.equal(flushB.mock.callCount(), 2);
  assert.equal(a.session.isReady || b.session.isReady, false);
  assert.deepEqual(list(), ["two", "one"]);

  await resume();
  assert.ok(a.session.isReady && b.session.isReady);
  assert.deepEqual(list(), ["two", "one"]);
  flushA.mock.mockImplementation(async () => {
    if (!a.session.isReady) throw new Error("final write failed");
  });
  await assert.rejects(prepareInstallation(), /final write failed/);
  assert.ok(a.session.isReady && b.session.isReady);
  assert.deepEqual(list(), ["two", "one"]);

  flushA.mock.mockImplementation(async () => { throw new Error("storage offline"); });
  await assert.rejects(prepareInstallation(), /storage offline/);
  assert.ok(a.session.isReady && b.session.isReady);
  assert.deepEqual(list(), ["two", "one"]);
});
