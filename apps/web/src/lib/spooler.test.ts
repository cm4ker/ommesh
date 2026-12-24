import assert from "node:assert/strict";
import { describe, it } from "node:test";
import { AdvType, McepFeatureId, type ContactRecord, type SessionState } from "@meshnet/meshcore";
import {
  CATCHUP_SUGGEST_AWAY_MS,
  catchupSuggestion,
  isNodeSpooler,
  isSpoolerOnly,
  preferredSpoolerKey,
  spoolerCandidates,
  type SpoolerStoreState,
} from "./spooler.js";

function contact(key: string, name: string, type: number): ContactRecord {
  return {
    key,
    prefix: key.slice(0, 12),
    type,
    flags: 0,
    outPathLen: 0,
    outPath: "",
    name,
    lastAdvert: 1000,
    lat: 0,
    lon: 0,
    lastMod: 1000,
    lastHeardAt: 1000,
    pathSince: null,
  };
}

function makeState(patch: Partial<SessionState> = {}): SessionState {
  return {
    status: "ready",
    link: null,
    device: null,
    mcrs: { version: 4, board: 1, role: 2, counter: 1, caps: 0, productVersion: "ommesh-fw", features: [{ id: McepFeatureId.SpoolerClient, version: 1 }] },
    self: {
      key: "00".repeat(32),
      prefix: "00".repeat(6),
      name: "Me",
    } as SessionState["self"],
    contacts: {},
    contactsCursor: 0,
    removed: {},
    autoAdd: null,
    repeatFreqs: null,
    region: null,
    channelRegions: {},
    contactsFull: false,
    removing: null,
    channels: [],
    chatKeys: {},
    messages: [],
    unread: {},
    battery: null,
    tuning: null,
    logins: {},
    telemetry: {},
    statuses: {},
    statusHistory: {},
    batteryHistory: {},
    readingHistory: {},
    neighbours: {},
    accessLists: {},
    ownerInfo: {},
    nodeMcrs: {},
    series: {},
    nodeSettings: {},
    consoles: {},
    remote: { active: null, queued: [] },
    routing: { resetAfterMin: null, contacts: {} },
    log: [],
    error: null,
    syncing: false,
    connectStep: null,
    sharedAt: null,
    peer: null,
    wifi: null,
    companionAlerts: null,
    pushes: {},
    ...patch,
  };
}

function makeSnap(patch: Partial<SpoolerStoreState> = {}): SpoolerStoreState {
  return {
    mainSpooler: {},
    stats: {},
    acl: {},
    lastSeenAt: {},
    pendingAwayMs: {},
    syncState: {},
    catchup: {
      active: false,
      direct: false,
      peerKey: null,
      peerName: "",
      status: null,
      progress: null,
      startedAt: null,
      finishedAt: null,
      finishedRx: null,
      hasOlder: false,
      aborted: false,
      error: null,
    },
    ...patch,
  };
}

describe("spooler unified repeater helpers", () => {
  it("detects spooler repeaters via MCEP 0x18, cached stats, or repeat-off dedicated spooler", () => {
    const k1 = "11".repeat(32);
    const k2 = "22".repeat(32);
    const k3 = "33".repeat(32);
    const state = makeState({
      contacts: {
        [k1]: contact(k1, "PKIO2", AdvType.Repeater),
        [k2]: contact(k2, "PlainRep", AdvType.Repeater),
        [k3]: contact(k3, "Alice", AdvType.Chat),
      },
      nodeMcrs: {
        [k1]: { version: 4, board: 1, role: 1, counter: 1, caps: 0, productVersion: "ommesh-fw", features: [{ id: McepFeatureId.Spooler, version: 1 }], at: 100 },
      },
      nodeSettings: {
        [k1]: { repeat: { value: "off", at: 100 } },
      },
    });
    const snap = makeSnap();
    assert.equal(isNodeSpooler(state, k1, snap), true);
    assert.equal(isSpoolerOnly(state, k1, snap), true);
    assert.equal(isNodeSpooler(state, k2, snap), false);
    assert.equal(isNodeSpooler(state, k3, snap), false);

    const withStats = makeSnap({
      stats: { [k2]: { enabled: true, mode: "public", epoch: 1, dm: 4, grp: 2, served: 1, ttlH: 72, fillPct: 5, needsFormat: false, timesync: true, at: 200 } },
    });
    assert.equal(isNodeSpooler(state, k2, withStats), true);
    assert.equal(isSpoolerOnly(state, k2, withStats), false);
  });

  it("ranks main spooler first and suggests catch-up only after >= 15 min offline", () => {
    const k1 = "aa".repeat(32);
    const k2 = "bb".repeat(32);
    const state = makeState({
      contacts: {
        [k1]: contact(k1, "Alpha", AdvType.Repeater),
        [k2]: contact(k2, "Beta", AdvType.Repeater),
      },
      nodeMcrs: {
        [k1]: { version: 4, board: 1, role: 1, counter: 1, caps: 0, productVersion: "ommesh-fw", features: [{ id: McepFeatureId.Spooler, version: 1 }], at: 100 },
        [k2]: { version: 4, board: 1, role: 1, counter: 1, caps: 0, productVersion: "ommesh-fw", features: [{ id: McepFeatureId.Spooler, version: 1 }], at: 100 },
      },
    });
    const snap = makeSnap({
      mainSpooler: { [state.self!.key]: k2 },
      pendingAwayMs: { [state.self!.key]: CATCHUP_SUGGEST_AWAY_MS - 1 },
    });
    assert.equal(preferredSpoolerKey(state, snap), k2);
    assert.deepEqual(spoolerCandidates(state, snap).spoolers.map((c) => c.key), [k2, k1]);
    assert.equal(catchupSuggestion(state, snap), null);

    const due = makeSnap({
      mainSpooler: { [state.self!.key]: k2 },
      pendingAwayMs: { [state.self!.key]: CATCHUP_SUGGEST_AWAY_MS + 5000 },
    });
    assert.deepEqual(catchupSuggestion(state, due), { peerKey: k2, peerName: "Beta", awayMs: CATCHUP_SUGGEST_AWAY_MS + 5000 });
  });
});
