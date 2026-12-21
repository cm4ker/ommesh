import { test } from "node:test";
import assert from "node:assert/strict";
import { openMobileTcp, type MeshTcpPlugin } from "./capacitorTcp.js";
import { addressDevice } from "./tcp.js";

test("the phone bridge associates an early close with just its socket and drops failed writes", async () => {
  const closeCalls: string[] = [];
  let removed = 0;
  let first = true;
  let closed!: (e: { id: string; error?: string }) => void;
  const api: MeshTcpPlugin = {
    async addListener(name: string, handler: (e: never) => void) {
      if (name === "closed") {
        if (first) {
          first = false;
          throw new Error("listener failed");
        }
        closed = handler as typeof closed;
      }
      return { remove: async () => { removed++; } };
    },
    async open({ host }) {
      if (host === "gone.local") closed({ id: host, error: "gone during open" });
      return { id: host };
    },
    async write() { throw new Error("failed write"); },
    async close({ id }) { closeCalls.push(id); },
  };
  await assert.rejects(openMobileTcp(api, addressDevice("retry.local")!), /listener failed/);
  assert.equal(removed, 1);
  const failed = openMobileTcp(api, addressDevice("gone.local")!);
  const other = openMobileTcp(api, addressDevice("up.local")!);
  await assert.rejects(failed, /gone during open/);
  const link = await other;
  const notices: (Error | null)[] = [];
  link.onClose((e) => notices.push(e));
  assert.equal(link.isClosed, false);
  await assert.rejects(link.send(Uint8Array.of(5)), /failed write/);
  assert.equal(link.isClosed, true);
  closed({ id: "up.local" });
  await link.close();
  assert.equal(notices.length, 1);
  assert.deepEqual(closeCalls, ["up.local"]);
});
