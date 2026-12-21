import assert from "node:assert/strict";
import { after, beforeEach, test } from "node:test";
import { Capacitor } from "@capacitor/core";
import { demoConnector } from "../transports/demo.js";
import { connectWith } from "./link.js";
import { disconnectAllRadios, getActiveSlot } from "./radios.js";
import { openRelay } from "./relay.js";
import { storage } from "./session.js";
import { getSurveys, loadSurveys, stopSurvey } from "./survey.js";

const originalWindow = Object.getOwnPropertyDescriptor(globalThis, "window");
const originalDocument = Object.getOwnPropertyDescriptor(globalThis, "document");

let surveyResponse: { json: string | null; running: boolean } = { json: null, running: false };
const relayCalls: { method: string; options: unknown }[] = [];

const methods = (plugin: string, names: string[]) => ({ name: plugin, methods: names.map((name) => ({ name, rtype: "promise" })) });
Object.assign(Capacitor, {
  isNativePlatform: () => true,
  getPlatform: () => "ios",
  PluginHeaders: [
    methods("MeshRelay", ["start", "share", "stop", "configure", "announced", "exits", "state", "attach", "detach", "send", "surveyStart", "surveyStop", "survey", "addListener"]),
  ],
  nativePromise: async (_plugin: string, method: string, options: unknown) => {
    relayCalls.push({ method, options });
    if (method === "start" || method === "state") return { on: false, computer: false, linked: true, up: true, radio: "BLE-1" };
    if (method === "stop") return { on: false, computer: false, linked: false, up: false };
    if (method === "survey") return surveyResponse;
    if (method === "surveyStop") {
      const prev = surveyResponse;
      surveyResponse = { json: null, running: false };
      return { json: prev.json, running: false };
    }
    return {};
  },
  addListener: (_plugin: string, _event: string, _cb: unknown) => ({ remove: async () => undefined }),
});

Object.defineProperty(globalThis, "window", {
  configurable: true,
  value: {
    Capacitor,
    setInterval: globalThis.setInterval.bind(globalThis),
    clearInterval: globalThis.clearInterval.bind(globalThis),
  },
});
Object.defineProperty(globalThis, "document", {
  configurable: true,
  value: {
    visibilityState: "visible",
    addEventListener: () => undefined,
    removeEventListener: () => undefined,
  },
});

beforeEach(() => {
  surveyResponse = { json: null, running: false };
  relayCalls.length = 0;
});

after(async () => {
  stopSurvey();
  await disconnectAllRadios();
  if (originalWindow) Object.defineProperty(globalThis, "window", originalWindow);
  else Reflect.deleteProperty(globalThis, "window");
  if (originalDocument) Object.defineProperty(globalThis, "document", originalDocument);
  else Reflect.deleteProperty(globalThis, "document");
});

test("loadSurveys reconciles saved core points when the BLE relay connects after an initial offline load", async (t) => {
  const extra = new Map<string, unknown>();
  t.mock.method(storage, "load", async () => null);
  t.mock.method(storage, "save", async () => undefined);
  t.mock.method(storage, "loadExtra", async (k: string) => structuredClone(extra.get(k) ?? null));
  t.mock.method(storage, "saveExtra", async (k: string, v: unknown) => { extra.set(k, structuredClone(v)); });

  // Connect a BLE-kind slot whose transport is not yet carried by relayCarries().
  const bleConnector = { ...demoConnector, id: "cap-ble-test", kind: "ble" as const };
  await connectWith(bleConnector, { id: "BLE-1", name: "MeshCore-Test", detail: null, rssi: null });
  const radioKey = getActiveSlot().session.getState().self!.key;

  const savedPoint = { at: 1_700_000_005_000, lat: 55.0, lon: 73.0, accuracy: 8, replies: [] };
  surveyResponse = {
    running: false,
    json: JSON.stringify({
      id: "surv-late",
      radio: radioKey,
      startedAt: 1_700_000_000_000,
      phase: "wait",
      lastPingAt: 1_700_000_005_000,
      count: 1,
      points: [savedPoint],
    }),
  };

  // First load happens before the native BLE relay route is open (e.g. cold start resume or pre-reconnect).
  await loadSurveys(radioKey);
  assert.equal(getSurveys().list?.length, 0);
  assert.equal(relayCalls.filter((c) => c.method === "survey").length, 0);

  // Now the native BLE relay opens for BLE-1; a follow-up loadSurveys() must reconcile and recover the saved points.
  const link = await openRelay("BLE-1", "MeshCore-Test", () => undefined, () => undefined, true);
  t.after(async () => {
    await link.close();
    await disconnectAllRadios();
  });

  await loadSurveys(radioKey);
  assert.equal(relayCalls.filter((c) => c.method === "survey").length, 1);
  assert.equal(getSurveys().list?.length, 1);
  assert.equal(getSurveys().list?.[0]?.id, "surv-late");
  assert.equal(getSurveys().list?.[0]?.points.length, 1);
});
