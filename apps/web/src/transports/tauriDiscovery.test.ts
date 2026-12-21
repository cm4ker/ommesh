import assert from "node:assert/strict";
import { test, type TestContext } from "node:test";
import { clearMocks, mockIPC } from "@tauri-apps/api/mocks";
import { setLanguagePreference } from "../i18n/index.js";
import { tauriBleConnector } from "./tauriBle.js";

const scan = tauriBleConnector.scan!;
const turn = () => new Promise<void>((resolve) => setImmediate(resolve));

function shell(ctx: TestContext) {
  Object.defineProperty(globalThis, "window", { value: { crypto: globalThis.crypto }, configurable: true });
  ctx.after(() => {
    clearMocks();
    Reflect.deleteProperty(globalThis, "window");
  });
}

test("a plugin scan lives through the first batch and ends when the adapter stops", async (ctx) => {
  shell(ctx);
  const abort = new AbortController();
  const results: string[] = [];
  let stopped = 0;
  let publish!: (address: string) => void;
  let state!: (scanning: boolean) => void;
  let finished = false;
  let ready!: () => void;
  const started = new Promise<void>((resolve) => { ready = resolve; });
  mockIPC((op, args) => {
    if (op === "plugin:blec|check_permissions") return true;
    if (op === "plugin:blec|scanning_state") {
      const { update } = args as { update: { onmessage: (value: boolean) => void } };
      state = (value) => update.onmessage(value);
      state(false);
      return;
    }
    if (op === "plugin:blec|stop_scan") { stopped++; return; }
    assert.equal(op, "plugin:blec|scan");
    const { onDevices } = args as { onDevices: { onmessage: (value: unknown[]) => void } };
    publish = (address) => onDevices.onmessage([{ address, name: "MeshCore-A", services: [] }]);
    ready();
  });

  const listing = scan((ds) => results.push(...ds.map((d) => d.id)), abort.signal).then(() => { finished = true; });
  try {
    await started;
    await turn();
    assert.equal(finished, false);
    state(true);
    publish("A");
    assert.deepEqual(results, ["A"]);
    state(false);
    await listing;
    assert.equal(finished, true);
    publish("late");
    assert.deepEqual(results, ["A"]);
  } finally {
    abort.abort();
    await listing;
  }
  assert.equal(stopped, 0);
});

test("leaving the Bluetooth tab during the permission prompt cannot start a scan", async (ctx) => {
  shell(ctx);
  let allow!: (granted: boolean) => void;
  let prompt!: () => void;
  const asked = new Promise<void>((resolve) => { prompt = resolve; });
  const abort = new AbortController();
  let starts = 0;
  mockIPC((op) => {
    if (op === "plugin:blec|check_permissions") {
      prompt();
      return new Promise<boolean>((resolve) => { allow = resolve; });
    }
    if (op === "plugin:blec|scan") starts++;
  });
  const listing = scan(() => assert.fail(), abort.signal);
  await asked;
  abort.abort();
  allow(true);
  await listing;
  assert.equal(starts, 0);
});

test("a cancelled startup discards late results and stops after the plugin acknowledges", async (ctx) => {
  shell(ctx);
  const abort = new AbortController();
  const order: string[] = [];
  let ack!: () => void;
  let emit!: () => void;
  let ready!: () => void;
  const started = new Promise<void>((resolve) => { ready = resolve; });
  mockIPC((op, args) => {
    if (op === "plugin:blec|check_permissions") return true;
    if (op === "plugin:blec|stop_scan") { order.push("stop"); return; }
    if (op !== "plugin:blec|scan") return;
    const { onDevices } = args as { onDevices: { onmessage: (value: unknown[]) => void } };
    emit = () => onDevices.onmessage([]);
    ready();
    return new Promise<void>((resolve) => { ack = resolve; });
  });
  const listing = scan(() => order.push("result"), abort.signal);
  await started;
  abort.abort();
  emit();
  order.push("started");
  ack();
  await listing;
  assert.deepEqual(order, ["started", "stop"]);
});

test("discovery distinguishes a missing Bluetooth adapter or service from an empty search", async (ctx) => {
  shell(ctx);
  await setLanguagePreference("en");
  for (const [message, hint] of [
    ["no bluetooth adapters found", /adapter.*USB/i],
    ["Btleplug error: Failed to connect to socket /run/dbus/system_bus_socket: No such file or directory", /Bluetooth.*service.*USB/i],
    ["unexpected scan error", /unexpected scan error/],
  ] as const) {
    mockIPC((op) => {
      if (op === "plugin:blec|check_permissions") return true;
      if (op === "plugin:blec|scan") throw new Error(message);
    });
    await assert.rejects(scan(() => assert.fail(), new AbortController().signal), hint);
  }
});

test("a missing stop event times out, and a replacement waits for the old stop", async (ctx) => {
  shell(ctx);
  ctx.mock.timers.enable({ apis: ["setTimeout"] });
  const calls: string[] = [];
  let started!: () => void;
  let release!: () => void;
  const ready = new Promise<void>((resolve) => { started = resolve; });
  const stopping = new Promise<void>((resolve) => { release = resolve; });
  mockIPC((op) => {
    if (op === "plugin:blec|check_permissions") return true;
    if (op === "plugin:blec|scan") { calls.push("start"); started(); }
    if (op === "plugin:blec|stop_scan") { calls.push("stop"); return stopping; }
  });
  const next = new AbortController();
  const first = scan(() => assert.fail(), new AbortController().signal);
  await ready;
  await turn();
  ctx.mock.timers.tick(12_000);
  await turn();
  const second = scan(() => assert.fail(), next.signal);
  await turn();
  assert.deepEqual(calls, ["start", "stop"]);
  release();
  await first;
  await turn();
  next.abort();
  await second;
  assert.deepEqual(calls, ["start", "stop", "start", "stop"]);
});
