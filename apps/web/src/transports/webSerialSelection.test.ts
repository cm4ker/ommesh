import assert from "node:assert/strict";
import { test, type TestContext } from "node:test";
import { setLanguagePreference } from "../i18n/index.js";
import { webSerialConnector as connector } from "./webSerial.js";

function adapter(product?: number) {
  const mock = {
    readable: new ReadableStream<Uint8Array>(),
    writable: new WritableStream<Uint8Array>(),
    getInfo: () => product === undefined ? {} : { usbVendorId: 0x239a, usbProductId: product },
    opens: 0,
    open: async () => { mock.opens++; },
    close: async () => {},
  };
  return mock;
}

function ports(ctx: TestContext, ...initial: ReturnType<typeof adapter>[]) {
  const api = {
    list: initial,
    getPorts: async () => api.list,
    requestPort: async () => { throw new Error("unexpected chooser"); },
  };
  Object.defineProperty(navigator, "serial", { configurable: true, value: api });
  ctx.after(() => { Reflect.deleteProperty(navigator, "serial"); });
  return api;
}

test("a removed neighbouring port never redirects the selected radio", async (ctx) => {
  const [a, b, c] = [adapter(1), adapter(2), adapter(3)];
  const api = ports(ctx, a, b, c);
  const selected = (await connector.remembered())[1]!;
  api.list = [b, c];
  const session = await connector.connect({ ...selected });
  await session.close();
  assert.deepEqual([a.opens, b.opens, c.opens], [0, 1, 0]);
  assert.equal((await connector.remembered())[0]?.id, selected.id);
});

test("identical adapters keep separate identities when the raw console reopens them", async (ctx) => {
  const a = adapter(4);
  const b = adapter(4);
  const api = ports(ctx, a, b);
  const [first, second] = await connector.remembered();
  assert.notEqual(first!.id, second!.id);
  api.list.reverse();
  const raw = await connector.port!.openRaw({ ...second! }, 115200);
  await raw.close();
  assert.deepEqual([a.opens, b.opens], [0, 1]);
  assert.deepEqual((await connector.remembered()).map((d) => d.id), [second!.id, first!.id]);
});

test("a rebooted or replugged single radio keeps its USB model identity and reconnects", async (ctx) => {
  const original = adapter(5);
  const api = ports(ctx, original);
  const selected = (await connector.remembered())[0]!;
  // Chromium yields a fresh SerialPort handle after a native USB CDC reboot or replug.
  const rebooted = adapter(5);
  api.list = [rebooted];
  const session = await connector.connect(selected);
  await session.close();
  assert.equal((await connector.remembered())[0]?.id, selected.id);
  assert.equal(original.opens, 0);
  assert.equal(rebooted.opens, 1);
});

test("a stale numeric slot falls back to the browser picker on user click, but never in background retries or openRaw", async (ctx) => {
  await setLanguagePreference("en");
  const serial = adapter();
  const api = ports(ctx, serial);
  const current = (await connector.remembered())[0]!;
  let prompts = 0;
  Object.assign(api, { requestPort: async () => { prompts++; return serial; } });
  await assert.rejects(connector.connect({ ...current, id: "0" }, { mayAsk: false }), /pick a port/);
  await assert.rejects(connector.port!.openRaw({ ...current, id: "0" }, 115200), /pick a port/);
  assert.equal(prompts, 0);
  assert.equal(serial.opens, 0);
  const picked = await connector.connect({ ...current, id: "0" });
  await picked.close();
  assert.equal(prompts, 1);
  assert.equal(serial.opens, 1);
});

test("a missing grant opens the browser picker on user click, but never during background retries", async (ctx) => {
  await setLanguagePreference("en");
  const a = adapter(6);
  const api = ports(ctx, a);
  const wanted = (await connector.remembered())[0]!;
  assert.equal((await connector.remembered())[0]!.id, wanted.id);
  let prompts = 0;
  Object.assign(api, { requestPort: async () => { prompts++; return a; } });
  api.list = [];
  await assert.rejects(connector.connect(wanted, { mayAsk: false }), /pick a port/);
  assert.equal(prompts, 0);
  const recovered = await connector.connect(wanted);
  await recovered.close();
  assert.equal(prompts, 1);
  const chosen = await connector.connect(null);
  await chosen.close();
  assert.equal(prompts, 2);
  assert.equal(a.opens, 2);
});

test("adding a second identical model cannot change the first handle's ID", async (ctx) => {
  const a = adapter(7);
  const b = adapter(7);
  const api = ports(ctx, a);
  const first = (await connector.remembered())[0]!;
  api.list = [b, a];
  const ids = (await connector.remembered()).map((d) => d.id);
  assert.equal(ids[1], first.id);
  assert.notEqual(ids[0], first.id);
  assert.equal(connector.port!.key(first), "web:USB 239a:0007");
});
