import assert from "node:assert/strict";
import { getEventListeners } from "node:events";
import { test, type TestContext } from "node:test";
import { BLE } from "@meshnet/meshcore";
import { setLanguagePreference } from "../i18n/index.js";
import { webBluetoothConnector } from "./webBluetooth.js";
import { webSerialConnector } from "./webSerial.js";

function browser(ctx: TestContext, key: "serial" | "bluetooth", api: object) {
  Object.defineProperty(navigator, key, { configurable: true, value: api });
  ctx.after(() => { Reflect.deleteProperty(navigator, key); });
}

function serial(ctx: TestContext) {
  let input!: ReadableStreamDefaultController<Uint8Array>;
  const port = {
    readable: new ReadableStream<Uint8Array>({ start(controller) { input = controller; } }),
    writable: new WritableStream<Uint8Array>(),
    getInfo: () => ({ usbVendorId: 1, usbProductId: 2 }),
    closes: 0,
    open: async () => {},
    close: async () => { port.closes++; },
  };
  browser(ctx, "serial", { requestPort: async () => port, getPorts: async () => [port] });
  return { port, input };
}

test("serial releases a partially opened port but never closes a port it failed to acquire", async (ctx) => {
  await setLanguagePreference("en");
  const { port } = serial(ctx);
  port.open = async () => { throw new Error("busy"); };
  await assert.rejects(webSerialConnector.connect(null), /busy/);
  assert.equal(port.closes, 0);
  port.open = async () => {};
  const otherReader = port.readable.getReader();
  await assert.rejects(webSerialConnector.connect(null), TypeError);
  assert.equal(port.closes, 1);
  assert.equal(port.writable.locked, false);
  assert.equal(port.readable.locked, true);
  otherReader.releaseLock();
});

test("serial EOF or a read error releases both locks and permits a fresh open", async (ctx) => {
  for (const fail of [false, true]) {
    const { port, input } = serial(ctx);
    const connection = await webSerialConnector.connect(null);
    const reasons: (Error | null)[] = [];
    connection.onClose((reason) => reasons.push(reason));
    if (fail) input.error(new Error("lost"));
    else input.close();
    await new Promise<void>((resolve) => setImmediate(resolve));
    await connection.close();
    assert.equal(port.closes, 1);
    assert.deepEqual([port.readable.locked, port.writable.locked], [false, false]);
    assert.deepEqual(reasons.map((r) => r?.message), [fail ? "lost" : "the port closed"]);
  }
});

test("a failed browser serial write retires its stream, including queued sends", async (ctx) => {
  const { port } = serial(ctx);
  let writes = 0;
  port.writable = new WritableStream({ write() { writes++; throw new Error("link lost"); } });
  const session = await webSerialConnector.connect(null);
  const closed: (Error | null)[] = [];
  session.onClose((reason) => closed.push(reason));
  const send = () => session.send(Uint8Array.of(22));
  await Promise.all([assert.rejects(send(), /link lost/), assert.rejects(send(), /link lost/)]);
  assert.equal(writes, 1);
  assert.deepEqual(closed.map((r) => r?.message), ["link lost"]);
  assert.equal(port.closes, 1);
  assert.equal(port.readable.locked || port.writable.locked, false);
});

test("closing serial twice during a pending read is a single normal close", async (ctx) => {
  const { port } = serial(ctx);
  const session = await webSerialConnector.connect(null);
  const closed: (Error | null)[] = [];
  session.onClose((reason) => closed.push(reason));
  await Promise.all([session.close(), session.close()]);
  assert.deepEqual(closed, [null]);
  assert.equal(port.closes, 1);
});

function bluetooth(ctx: TestContext) {
  const tx = Object.assign(new EventTarget(), {
    startNotifications: async () => {},
    stopNotifications: async () => {},
  });
  const rx = {
    ackWrites: 0,
    writeValueWithoutResponse: async () => {},
    writeValueWithResponse: async () => { rx.ackWrites++; },
  };
  const gatt = {
    connected: false,
    drops: 0,
    connect: async () => { gatt.connected = true; return gatt; },
    disconnect: () => { gatt.drops++; gatt.connected = false; },
    getPrimaryService: async () => ({ getCharacteristic: async (id: string) => id === BLE.tx ? tx : rx }),
  };
  const device = Object.assign(new EventTarget(), { gatt, name: "test" });
  browser(ctx, "bluetooth", { requestDevice: async () => device });
  return { device, gatt, tx, rx };
}

test("a failed subscription releases only a GATT connection opened for this attempt", async (ctx) => {
  const { gatt, tx } = bluetooth(ctx);
  tx.startNotifications = async () => { throw new Error("subscribe"); };
  await assert.rejects(webBluetoothConnector.connect(null), /subscribe/);
  assert.equal(gatt.drops, 1);
  gatt.connected = true;
  await assert.rejects(webBluetoothConnector.connect(null), /subscribe/);
  assert.equal(gatt.drops, 1);
});

test("a Bluetooth drop detaches both listeners without stopping a later connection", async (ctx) => {
  const { device, gatt, tx } = bluetooth(ctx);
  const first = await webBluetoothConnector.connect(null);
  const closed: (Error | null)[] = [];
  first.onClose((reason) => closed.push(reason));
  gatt.connected = false;
  device.dispatchEvent(new Event("gattserverdisconnected"));
  assert.deepEqual(closed.map((error) => error?.message), ["Bluetooth device disconnected"]);
  assert.equal(getEventListeners(device, "gattserverdisconnected").length, 0);
  assert.equal(getEventListeners(tx, "characteristicvaluechanged").length, 0);
  await assert.rejects(first.send(Uint8Array.of(22)), /disconnected/);
  const next = await webBluetoothConnector.connect(null);
  await first.close();
  assert.equal(gatt.connected, true);
  await Promise.all([next.close(), next.close()]);
  assert.equal(gatt.drops, 1);
});

test("after a port opens without streams, it can open again with new streams", async (ctx) => {
  await setLanguagePreference("en");
  const { port } = serial(ctx);
  const channel = port.readable;
  Object.defineProperty(port, "readable", { value: null, configurable: true });
  await assert.rejects(webSerialConnector.connect(null));
  assert.equal(port.closes, 1);
  Object.defineProperty(port, "readable", { value: channel });
  const session = await webSerialConnector.connect(null);
  await session.close();
  assert.equal(port.closes, 2);
});

test("a drop during notification setup never exposes a dead Bluetooth link", async (ctx) => {
  const { device, gatt, tx } = bluetooth(ctx);
  tx.startNotifications = async () => { gatt.connected = false; };
  await assert.rejects(webBluetoothConnector.connect(null), /disconnected/);
  assert.equal(getEventListeners(device, "gattserverdisconnected").length, 0);
  assert.equal(getEventListeners(tx, "characteristicvaluechanged").length, 0);
});

test("a console write failure frees both locks and reports the original error once", async (ctx) => {
  const { port } = serial(ctx);
  const failure = new Error("USB disconnected");
  port.writable = new WritableStream({ write() { throw failure; } });
  const [device] = await webSerialConnector.remembered();
  assert.ok(device);
  const raw = await webSerialConnector.port!.openRaw(device, 115200);
  const reasons: (Error | null)[] = [];
  raw.onClose((reason) => reasons.push(reason));
  await assert.rejects(raw.write(Uint8Array.of(10)), (error) => error === failure);
  assert.deepEqual(reasons, [failure]);
  assert.deepEqual([port.readable.locked, port.writable.locked], [false, false]);
  await raw.close();
  assert.equal(port.closes, 1);
});

test("all concurrent console close callers wait for the port to be released", async (ctx) => {
  const { port } = serial(ctx);
  let release!: () => void;
  const gate = new Promise<void>((resolve) => { release = resolve; });
  port.close = async () => { port.closes++; await gate; };
  const [device] = await webSerialConnector.remembered();
  assert.ok(device);
  const raw = await webSerialConnector.port!.openRaw(device, 115200);
  let finished = 0;
  const close = () => raw.close().then(() => { finished++; });
  const both = Promise.all([close(), close()]);
  await new Promise<void>((resolve) => setImmediate(resolve));
  const early = finished;
  release();
  await both;
  assert.equal(early, 0);
  assert.equal(finished, 2);
  assert.equal(port.closes, 1);
});

test("a late Bluetooth write-mode fallback cannot send an old command after reconnect", async (ctx) => {
  const { device, gatt, rx } = bluetooth(ctx);
  const first = await webBluetoothConnector.connect(null);
  let reject!: (error: Error) => void;
  rx.writeValueWithoutResponse = () => new Promise<void>((_, fail) => { reject = fail; });
  const pending = first.send(Uint8Array.of(22));
  gatt.connected = false;
  device.dispatchEvent(new Event("gattserverdisconnected"));
  const next = await webBluetoothConnector.connect(null);
  reject(new DOMException("old write", "NotSupportedError"));
  await assert.rejects(pending, /old write/);
  assert.equal(rx.ackWrites, 0);
  await next.close();
});

test("a live Bluetooth link switches once to acknowledged writes when required", async (ctx) => {
  const { rx } = bluetooth(ctx);
  let attempts = 0;
  rx.writeValueWithoutResponse = async () => {
    attempts++;
    throw new DOMException("unsupported write mode", "NotSupportedError");
  };
  const session = await webBluetoothConnector.connect(null);
  await session.send(Uint8Array.of(22));
  await session.send(Uint8Array.of(5));
  assert.equal(attempts, 1);
  assert.equal(rx.ackWrites, 2);
  await session.close();
});

test("the console lowers RTS first on failure and a stale handle cannot change the lines", async (ctx) => {
  const { port } = serial(ctx);
  const signals: object[] = [];
  Object.assign(port, { setSignals: async (value: object) => { signals.push(value); } });
  port.writable = new WritableStream({ write() { throw new Error("write failed"); } });
  const [device] = await webSerialConnector.remembered();
  assert.ok(device);
  const raw = await webSerialConnector.port!.openRaw(device, 115200);
  await raw.setLines({ dtr: true, rts: true });
  signals.length = 0;
  await assert.rejects(raw.write(Uint8Array.of(10)), /write failed/);
  assert.deepEqual(signals, [
    { requestToSend: false }, { dataTerminalReady: true }, { dataTerminalReady: false },
  ]);
  assert.equal(port.closes, 1);
  await assert.rejects(raw.setLines({ dtr: true, rts: true }));
  assert.equal(signals.length, 3);
});
