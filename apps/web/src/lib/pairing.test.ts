import assert from "node:assert/strict";
import { test } from "node:test";
import { MeshSession } from "@meshnet/meshcore";
import { NeedsPairingError, type Connector } from "../transports/types.js";
import { LinkController } from "./linkController.js";

function deferred<T>() {
  let finish!: (value: T) => void;
  const waiting = new Promise<T>((resolve) => { finish = resolve; });
  return { waiting, finish };
}

async function setup() {
  const beginning = deferred<boolean>();
  const submitting = deferred<void>();
  let attempts = 0;
  let cancelled = 0;
  const connector: Connector = {
    id: "pairing", kind: "ble", title: "Test", description: "", mode: "scan",
    remembered: async () => [],
    connect: async () => { attempts++; throw new NeedsPairingError("pair"); },
    beginPair: () => beginning.waiting,
    pair: () => submitting.waiting,
    cancelPair: async () => { cancelled++; },
  };
  const link = new LinkController(new MeshSession());
  await assert.rejects(link.connectWith(connector, { id: "A", name: "A", detail: null, rssi: null }), /pair/);
  return { link, beginning, submitting, attempts: () => attempts, cancelled: () => cancelled };
}

test("cancelling while Windows starts pairing suppresses a late PIN prompt or automatic reconnect", async () => {
  for (const needsPin of [true, false]) {
    const { link, beginning, attempts, cancelled } = await setup();
    const result = link.beginPairLink();
    await link.cancelPairLink();
    beginning.finish(needsPin);
    assert.equal(await result, false);
    assert.equal(attempts(), 1);
    assert.equal(cancelled(), 1);
    link.dispose();
  }
});

test("a late pairing completion cannot reopen a cancelled or disconnected radio", async () => {
  for (const disconnect of [false, true]) {
    const { link, submitting, attempts } = await setup();
    const result = link.pairLink("test");
    if (disconnect) await link.disconnect();
    else await link.cancelPairLink();
    submitting.finish();
    await result;
    assert.equal(attempts(), 1);
    assert.equal(link.getState().phase, disconnect ? "idle" : "failed");
    link.dispose();
  }
});

test("successful pairing reconnects the intended radio exactly once", async () => {
  const { link, submitting, attempts } = await setup();
  const result = link.pairLink("test");
  submitting.finish();
  await result;
  assert.equal(attempts(), 2);
  link.dispose();
});
