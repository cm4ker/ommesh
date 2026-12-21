import assert from "node:assert/strict";
import { test } from "node:test";
import { Cmd, type PersistedState } from "@meshnet/meshcore";
import { demoConnector } from "../transports/demo.js";
import { connectWith } from "./link.js";
import { closeAddRadio, disconnectAllRadios, getActiveSlot, getSlots, openAddRadio } from "./radios.js";
import { storage } from "./session.js";

const connect = (id: string) => connectWith({ ...demoConnector, id }, { id, name: id, detail: null, rssi: null });

test("switching transports hands off the newest history and waits for earlier writes", async (t) => {
  const saved = new Map<string, PersistedState>();
  let started!: () => void;
  const writing = new Promise<void>((resolve) => { started = resolve; });
  let unblock!: () => void;
  const stalled = new Promise<void>((resolve) => { unblock = resolve; });
  let delay = false;
  let saving = false;
  let overlap = false;
  t.mock.method(storage, "load", async (key: string) => structuredClone(saved.get(key) ?? null));
  t.mock.method(storage, "save", async (key: string, value: PersistedState) => {
    if (saving) overlap = true;
    saving = true;
    if (delay) {
      started();
      await stalled;
    }
    saved.set(key, structuredClone(value));
    saving = false;
  });
  t.after(async () => { unblock(); await disconnectAllRadios(); });

  await connect("ble-a");
  const old = getActiveSlot().session;
  const key = old.getState().self!.key;
  await old.flush();
  delay = true;
  const earlier = old.flush();
  await writing;
  old.setDefaultRouteReset(720);
  const sent = await old.sendText("ch:0", "handover");
  assert.equal(sent.status, "sent");
  openAddRadio();
  await connect("tcp-b");
  const current = getActiveSlot().session;
  assert.notEqual(current, old);
  assert.equal(getSlots().length, 1);
  assert.equal(current.getState().self?.key, key);
  assert.equal(current.getState().routing.resetAfterMin, 720);
  assert.equal(current.getState().messages.filter((m) => m.id === sent.id).length, 1);
  delay = false;
  const latest = current.flush();
  await new Promise((resolve) => setTimeout(resolve, 0));
  unblock();
  await Promise.all([earlier, latest]);
  assert.equal(overlap, false);
  assert.equal(saved.get(key)?.routing?.resetAfterMin, 720);
  assert.equal(saved.get(key)?.messages.filter((m) => m.id === sent.id).length, 1);
});

test("a failed replacement handshake leaves the original radio and its writes intact", async (t) => {
  let saved: PersistedState | null = null;
  t.mock.method(storage, "load", async () => null);
  t.mock.method(storage, "save", async (_key: string, value: PersistedState) => { saved = structuredClone(value); });
  t.after(async () => { closeAddRadio(); await disconnectAllRadios(); });
  await connect("working");
  const original = getActiveSlot().session;
  const failing = {
    ...demoConnector, id: "incomplete",
    connect: async () => {
      const radio = await demoConnector.connect(null);
      const send = radio.send.bind(radio);
      radio.send = async (frame: Uint8Array) => {
        if (frame[0] === Cmd.GetDeviceTime) throw new Error("clock unavailable");
        await send(frame);
      };
      return radio;
    },
  };
  openAddRadio();
  await assert.rejects(connectWith(failing, null));
  closeAddRadio();
  assert.equal(getActiveSlot().session, original);
  assert.ok(original.isReady);
  original.setDefaultRouteReset(360);
  await original.flush();
  assert.equal((saved as PersistedState | null)?.routing?.resetAfterMin, 360);
});

test("handover marks an in-flight sending message from the retiring transport as failed", async (t) => {
  t.mock.method(storage, "load", async () => null);
  t.mock.method(storage, "save", async () => undefined);
  t.after(async () => { closeAddRadio(); await disconnectAllRadios(); });

  let stallSend = false;
  const stallingConnector = {
    ...demoConnector,
    id: "stalling-ble",
    connect: async () => {
      const radio = await demoConnector.connect(null);
      const send = radio.send.bind(radio);
      radio.send = async (frame: Uint8Array) => {
        if (stallSend && frame[0] === Cmd.SendChannelTxtMsg) return new Promise<void>(() => undefined);
        await send(frame);
      };
      return radio;
    },
  };
  await connectWith(stallingConnector, { id: "stalling-ble", name: "stalling-ble", detail: null, rssi: null });
  const old = getActiveSlot().session;
  stallSend = true;
  const pending = old.sendText("ch:0", "stuck-on-old-link").catch(() => undefined);
  await new Promise((resolve) => setTimeout(resolve, 0));
  assert.equal(old.getState().messages.some((m) => m.text === "stuck-on-old-link" && m.status === "sending"), true);

  openAddRadio();
  await connect("tcp-replacement");
  await pending;
  const current = getActiveSlot().session;
  const carried = current.getState().messages.find((m) => m.text === "stuck-on-old-link");
  assert.ok(carried, "message should be carried over to the new session");
  assert.equal(carried.status, "failed", "in-flight send from retired transport must not remain stuck in sending");
});
