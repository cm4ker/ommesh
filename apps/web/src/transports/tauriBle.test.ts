import assert from "node:assert/strict";
import { test } from "node:test";
import { openPluginRadio } from "./tauriBle.js";

const device = (id: string) => ({ id, name: id, detail: null, rssi: null });

test("the single-link plugin cannot switch owners during open, use or shutdown", async () => {
  const calls: string[] = [];
  const dropped: (() => void)[] = [];
  let release!: () => void;
  const wait = new Promise<void>((resolve) => { release = resolve; });
  let fail = false;
  const api = {
    startScan: async () => {},
    stopScan: async () => {},
    connect: async (id: string, close: () => void) => { calls.push(id); dropped.push(close); },
    subscribe: async () => { if (fail) throw new Error("subscribe"); },
    unsubscribe: async () => {},
    disconnect: async () => { calls.push("close"); await wait; },
    send: async () => { calls.push("send"); },
  } as unknown as Parameters<typeof openPluginRadio>[0];
  const open = (id: string) => openPluginRadio(api, device(id));
  const opening = open("A");
  await assert.rejects(open("B"));
  const a = await opening;
  await assert.rejects(open("B"));
  await a.send(Uint8Array.of(5));
  const closing = a.close();
  await assert.rejects(open("B"));
  release();
  await closing;
  fail = true;
  await assert.rejects(open("B"), /subscribe/);
  fail = false;
  const b = await open("B");
  dropped[0]!();
  assert.equal(b.isClosed, false);
  await assert.rejects(a.send(Uint8Array.of(5)));
  await b.send(Uint8Array.of(20));
  await b.close();
  assert.deepEqual(calls, ["A", "send", "close", "B", "close", "B", "send", "close"]);
});

test("opening a remembered radio leaves discovery to the native connect operation", async () => {
  const calls: string[] = [];
  const api = {
    startScan: async () => { calls.push("start scan"); },
    stopScan: async () => { calls.push("stop scan"); },
    connect: async (id: string) => { calls.push("resolve " + id); },
    subscribe: async () => { calls.push("subscribe"); },
    unsubscribe: async () => { calls.push("unsubscribe"); },
    disconnect: async () => { calls.push("disconnect"); },
  } as unknown as Parameters<typeof openPluginRadio>[0];
  const abort = new AbortController();
  abort.abort();
  await assert.rejects(openPluginRadio(api, device("cancelled"), abort.signal), { name: "AbortError" });
  assert.deepEqual(calls, []);

  const transport = await openPluginRadio(api, device("A"));
  await transport.close();
  assert.deepEqual(calls, ["resolve A", "subscribe", "unsubscribe", "disconnect"]);
});
