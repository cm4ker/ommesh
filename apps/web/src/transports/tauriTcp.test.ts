import { test } from "node:test";
import assert from "node:assert/strict";
import { clearMocks, mockIPC } from "@tauri-apps/api/mocks";
import { MeshCoreClient } from "@meshnet/meshcore";
import { addressDevice } from "./tcp.js";
import { tauriTcpConnector } from "./tauriTcp.js";

test("a TCP drop during open fails the connection and a failed write retires that socket", async (ctx) => {
  Object.defineProperty(globalThis, "window", { value: { crypto: globalThis.crypto }, configurable: true });
  ctx.after(() => {
    clearMocks();
    Reflect.deleteProperty(globalThis, "window");
  });
  const calls: string[] = [];
  let early = true;
  let closed!: (reason: string) => void;
  mockIPC((op, args) => {
    calls.push(op);
    if (op === "tcp_open") {
      const channel = (args as { onClosed: { onmessage: (reason: string) => void } }).onClosed;
      closed = (reason) => channel.onmessage(reason);
      if (early) closed("early close");
      return 12;
    }
    assert.equal((args as { id: number }).id, 12);
    if (op === "tcp_write") throw new Error("write timeout");
    assert.equal(op, "tcp_close");
  });

  const device = addressDevice("radio.local");
  await assert.rejects(tauriTcpConnector.connect(device), /early close/);
  early = false;
  calls.length = 0;
  const transport = await tauriTcpConnector.connect(device);
  const client = new MeshCoreClient(transport);
  const events: (Error | null)[] = [];
  client.onClose((reason) => events.push(reason));
  await assert.rejects(client.getDeviceTime(), /write timeout/);
  closed("late close");
  assert.equal(client.isClosed, true);
  await assert.rejects(client.getDeviceTime());
  await client.close();
  assert.equal(events.length, 1);
  assert.match(events[0]!.message, /write timeout/);
  assert.deepEqual(calls, ["tcp_open", "tcp_write", "tcp_close"]);
});
