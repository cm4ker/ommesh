import { test, type TestContext } from "node:test";
import assert from "node:assert/strict";
import { clearMocks, mockIPC } from "@tauri-apps/api/mocks";
import { NeedsPairingError } from "./types.js";
import { TauriWinBleTransport, tauriWinBleConnector } from "./tauriWinBle.js";

test("a write that fails ends the link and lets the shell close it", async () => {
  const calls: [string, Record<string, unknown>][] = [];
  const call = async <T>(command: string, args: Record<string, unknown>): Promise<T> => {
    calls.push([command, args]);
    if (command === "winble_send") throw "write: ProtocolError";
    return undefined as T;
  };
  const transport = new TauriWinBleTransport("Phone", 7, call);
  const closed: (Error | null)[] = [];
  transport.onClose((reason) => closed.push(reason));

  await assert.rejects(transport.send(new Uint8Array([0x16, 0x03])), /write: ProtocolError/);
  assert.equal(transport.isClosed, true);
  assert.equal(closed.length, 1);
  assert.match(String(closed[0]?.message), /write: ProtocolError/);
  assert.deepEqual(calls.map(([command, args]) => [command, args.link]), [["winble_send", 7], ["winble_disconnect", 7]]);
});

test("two Windows BLE links route sends separately and only the matching drop closes a link", async () => {
  const calls: [string, unknown][] = [];
  let stopped = 0;
  const call = async <T>(command: string, args: Record<string, unknown>): Promise<T> => {
    calls.push([command, args.link]);
    return undefined as T;
  };
  const a = new TauriWinBleTransport("A", 3, call);
  const b = new TauriWinBleTransport("B", 4, call);
  a.watch(() => { stopped++; });
  b.watch(() => { stopped++; });
  await a.send(Uint8Array.of(5));
  await b.send(Uint8Array.of(5));
  const drop = { link: 3, reason: "lost A" };
  a.dropped(drop);
  b.dropped(drop);
  a.dropped(drop);
  assert.equal(stopped, 1);
  assert.equal(b.isClosed, false);
  await assert.rejects(a.send(Uint8Array.of(5)), /disconnected/);
  await b.send(Uint8Array.of(20));
  await b.close();
  assert.equal(stopped, 2);
  assert.deepEqual(calls, [
    ["winble_send", 3], ["winble_send", 4], ["winble_disconnect", 3],
    ["winble_send", 4], ["winble_disconnect", 4],
  ]);
});

test("aborting during winble_begin_pair cancels pairing and does not surface NeedsPairingError", async (ctx: TestContext) => {
  Object.defineProperty(globalThis, "window", { value: { crypto: globalThis.crypto }, configurable: true });
  ctx.after(() => {
    clearMocks();
    Reflect.deleteProperty(globalThis, "window");
  });

  const calls: string[] = [];
  let finishPair!: (v: { status: "pin"; name: string }) => void;
  let pairStarted!: () => void;
  const started = new Promise<void>((resolve) => { pairStarted = resolve; });

  mockIPC((cmd) => {
    calls.push(cmd);
    if (cmd === "plugin:event|listen") return 1;
    if (cmd === "plugin:event|unlisten") return null;
    if (cmd === "winble_connect") throw "NEEDS_PAIRING";
    if (cmd === "winble_begin_pair") {
      pairStarted();
      return new Promise((resolve) => { finishPair = resolve; });
    }
    if (cmd === "winble_cancel_pair") return null;
    return null;
  });

  const abort = new AbortController();
  const connecting = tauriWinBleConnector.connect(
    { id: "AA:BB:CC:DD:EE:FF", name: "Radio", detail: null, rssi: null },
    { signal: abort.signal },
  );
  await started;
  abort.abort();
  finishPair({ status: "pin", name: "Radio" });
  await assert.rejects(connecting, (err: unknown) => {
    assert.ok(!(err instanceof NeedsPairingError), "cancelled connect must not throw NeedsPairingError");
    assert.match(String(err), /cancelled/);
    return true;
  });
  assert.ok(calls.includes("winble_cancel_pair"), "winble_cancel_pair must be called on abort");
});
