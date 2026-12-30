import assert from "node:assert/strict";
import test from "node:test";
import { ByteWriter, fromHex } from "./bytes.js";
import { Push } from "./codes.js";
import { decodeFrame } from "./frames.js";
import {
  MAX_PEER_DATA_LEN,
  MCEP_VERSION,
  MCRS_VERSION,
  McepFeatureId,
  McrsBoard,
  McrsCap,
  McrsRole,
  McrsSub,
  McspIngestStatus,
  decodeMcepMcspDecryptDmReply,
  encodeSendPeerDataBody,
  formatCliAlertPreview,
  formatCliSetAlert,
  hasMcepFeature,
  hasMcrsCap,
  hasMcrsVersion,
  isMeshCoreRsVersion,
  mcepFeatureVersion,
  mcrsBoardName,
  mcrsRoleName,
  parseCliAlertStatus,
  readMcrsInfo,
  readPeerDataFrame,
  readPeerDataSent,
} from "./mcrs.js";

function encodeInfo(info: { version: number; board: number; role: number; counter: number; caps: number; productVersion: string }, extra: number[] = []): Uint8Array {
  const ver = new TextEncoder().encode(info.productVersion);
  return new ByteWriter()
    .u8(McrsSub.Info)
    .u8(info.version)
    .u8(info.board)
    .u8(info.role)
    .u32(info.counter)
    .u32(info.caps)
    .u8(ver.length)
    .bytes(ver)
    .bytes(new Uint8Array(extra))
    .toBytes();
}

test("decodes MCRS info payloads and ignores trailing bytes from newer versions", () => {
  const caps = McrsCap.Screen | McrsCap.Led | McrsCap.Wifi | McrsCap.Ota | McrsCap.TimeSync;
  const payload = encodeInfo(
    { version: MCRS_VERSION, board: McrsBoard.HeltecV4, role: McrsRole.Companion, counter: 168, caps, productVersion: "0.9.0" },
    [0xde, 0xad, 0xbe, 0xef],
  );
  const info = readMcrsInfo(payload);
  assert.deepEqual(info, {
    version: MCRS_VERSION,
    board: McrsBoard.HeltecV4,
    role: McrsRole.Companion,
    counter: 168,
    caps,
    productVersion: "0.9.0",
    features: [
      { id: McepFeatureId.Screen, version: 1 },
      { id: McepFeatureId.Led, version: 1 },
      { id: McepFeatureId.Wifi, version: 1 },
      { id: McepFeatureId.Ota, version: 1 },
      { id: McepFeatureId.TimeSync, version: 1 },
    ],
  });
  assert.equal(mcrsBoardName(info.board), "heltec-v4");
  assert.equal(mcrsRoleName(info.role), "companion");
  assert.equal(hasMcrsVersion(info, 1), true);
  assert.equal(hasMcrsVersion(info, 2), true);
  assert.equal(hasMcrsVersion(info, 3), true);
  assert.equal(hasMcrsVersion(info, MCRS_VERSION + 1), false);
  assert.equal(hasMcrsCap(info, McrsCap.Screen | McrsCap.Ota), true);
  assert.equal(hasMcrsCap(info, McrsCap.Gps), false);
  assert.equal(hasMcepFeature(info, McepFeatureId.Wifi, 1), true);
  assert.equal(hasMcepFeature(info, McepFeatureId.Alerts, 1), false);
});

test("decodes MCEP v4 versioned feature list and alert CLI helpers", () => {
  const ver = new TextEncoder().encode("ommesh-fw D321");
  const feats: [number, number][] = [
    [McepFeatureId.Wifi, 1],
    [McepFeatureId.PeerData, 2],
    [McepFeatureId.Alerts, 1],
    [McepFeatureId.AlertPiezo, 1],
    [McepFeatureId.AlertReminder, 1],
  ];
  const w = new ByteWriter()
    .u8(McrsSub.Info)
    .u8(MCEP_VERSION)
    .u8(McrsBoard.HeltecT096)
    .u8(McrsRole.Companion)
    .u32(321)
    .u8(ver.length)
    .bytes(ver)
    .u8(feats.length);
  for (const [id, v] of feats) w.u8(id).u8(v);
  const info = readMcrsInfo(w.toBytes());
  assert.ok(info);
  assert.equal(info.version, MCEP_VERSION);
  assert.equal(info.board, McrsBoard.HeltecT096);
  assert.equal(info.counter, 321);
  assert.equal(mcepFeatureVersion(info, McepFeatureId.PeerData), 2);
  assert.equal(hasMcepFeature(info, McepFeatureId.Alerts, 1), true);
  assert.equal(hasMcepFeature(info, McepFeatureId.AlertExtLed, 1), false);
  assert.equal(hasMcrsCap(info, McrsCap.Wifi | McrsCap.PeerData), true);

  const parsed = parseCliAlertStatus("> led:stock tone:bridge pat:two quiet:23:00-07:00 rem:15m out:0x0F saved:1");
  assert.deepEqual(parsed, {
    outputs: 0x0f,
    durable: true,
    led: 1,
    tone: 2,
    pattern: 1,
    start: 23 * 60,
    end: 7 * 60,
    reminderMinutes: 15,
    reminderDurable: true,
  });
  assert.equal(
    formatCliSetAlert(1, 2, 1, 23 * 60, 7 * 60, 0x0f, 15),
    "set alert stock bridge two 23:00-07:00 15",
  );
  assert.equal(formatCliAlertPreview(1, 2, 0, 0x0f), "alert test stock bridge tiny");
});

test("rejects truncated, empty or wrong-subcommand MCRS info payloads", () => {
  assert.equal(readMcrsInfo(new Uint8Array()), null);
  assert.equal(readMcrsInfo(new Uint8Array(12)), null);
  const valid = encodeInfo({ version: 1, board: 0, role: 0, counter: 0, caps: 0, productVersion: "0.9.0" });
  const wrongSub = valid.slice();
  wrongSub[0] = 0x01;
  assert.equal(readMcrsInfo(wrongSub), null);
  assert.equal(readMcrsInfo(valid.subarray(0, valid.length - 1)), null);
});

test("detects ommesh-fw and legacy meshcore-rs firmware version strings", () => {
  assert.equal(isMeshCoreRsVersion("ommesh-fw"), true);
  assert.equal(isMeshCoreRsVersion("ommesh-fw 1"), true);
  assert.equal(isMeshCoreRsVersion("ommesh-fw D325"), true);
  assert.equal(isMeshCoreRsVersion("ommesh-fw D328"), true);
  assert.equal(isMeshCoreRsVersion("ommesh-fw-D328"), true);
  assert.equal(isMeshCoreRsVersion("Ommesh-FW D328"), true);
  assert.equal(isMeshCoreRsVersion("ommesh-fw D320-rs"), true);
  assert.equal(isMeshCoreRsVersion("v1.18.0-rs"), true);
  assert.equal(isMeshCoreRsVersion("v1.18.0-rs "), true);
  assert.equal(isMeshCoreRsVersion("v1.18.0"), false);
  assert.equal(isMeshCoreRsVersion("v1.17.1"), false);
  assert.equal(isMeshCoreRsVersion("MeshCore v1.19"), false);
  assert.equal(isMeshCoreRsVersion("ommesh-fwfoo"), false);
  assert.equal(isMeshCoreRsVersion(null), false);
  assert.equal(isMeshCoreRsVersion(undefined), false);
});

test("encodes and decodes MCRS v2 peer data frames and pushes", () => {
  const prefix = new Uint8Array([0xaa, 0xbb, 0xcc, 0xdd, 0xee, 0xff]);
  const move = new Uint8Array([0x04, 0xf2, 0xa4, 0x01, 0x00, 0x00, 0x0c, 0x5a]);
  const body = encodeSendPeerDataBody(prefix, 0x0100, move, { attempt: 2, timestamp: 1_700_000_001 });
  assert.equal(body.length, 13 + move.length);
  assert.equal(body[0], 2);
  assert.deepEqual(body.subarray(5, 11), prefix);
  assert.deepEqual(body.subarray(13), move);

  assert.throws(() => encodeSendPeerDataBody(prefix, 0, move));
  assert.throws(() => encodeSendPeerDataBody(prefix, 0x0100, new Uint8Array(MAX_PEER_DATA_LEN + 1)));

  const sentBytes = new ByteWriter().u8(McrsSub.SendPeerData).u8(1).u32(0x12345678).u32(4200).toBytes();
  assert.deepEqual(readPeerDataSent(sentBytes), { flood: true, ackTag: 0x12345678, estTimeoutMs: 4200 });

  const recvBytes = new ByteWriter()
    .u8(McrsSub.SyncPeerData)
    .i8(24) // +6.0 dB
    .bytes(prefix)
    .u8(0xff) // direct
    .u32(1_700_000_001)
    .u16(0x0100)
    .u8(move.length)
    .bytes(move)
    .toBytes();
  assert.deepEqual(readPeerDataFrame(recvBytes), {
    snr: 6,
    senderPrefix: prefix,
    hops: null,
    timestamp: 1_700_000_001,
    appId: 0x0100,
    payload: move,
  });
  assert.equal(readPeerDataFrame(new Uint8Array([McrsSub.SyncPeerData])), null);

  const push = decodeFrame(new Uint8Array([Push.Mcrs, McrsSub.PeerDataWaiting]));
  assert.equal(push.kind, "mcrsPush");
  if (push.kind === "mcrsPush") assert.equal(push.sub, McrsSub.PeerDataWaiting);
});

test("decodes MCEP 0x0B DECRYPT_DM replies with camelCase fields across WASM", () => {
  assert.deepEqual(
    decodeMcepMcspDecryptDmReply(new Uint8Array([McrsSub.Mcsp, 0x02, McspIngestStatus.NeedMore])),
    { kind: "needMore" },
  );
  assert.deepEqual(
    decodeMcepMcspDecryptDmReply(new Uint8Array([McrsSub.Mcsp, 0x02, McspIngestStatus.NoKey])),
    { kind: "rejected", status: McspIngestStatus.NoKey },
  );
  const acceptedBytes = new ByteWriter()
    .u8(McrsSub.Mcsp)
    .u8(0x02)
    .u8(McspIngestStatus.Accepted)
    .bytes(fromHex("223344556677"))
    .u8(2)
    .u32(1_770_500_000)
    .bytes(new TextEncoder().encode("Secret DM"))
    .toBytes();
  const decoded = decodeMcepMcspDecryptDmReply(acceptedBytes);
  assert.deepEqual(decoded, {
    kind: "accepted",
    senderPrefix: "223344556677",
    txtType: 2,
    timestamp: 1_770_500_000,
    text: "Secret DM",
  });
  assert.equal(decoded?.kind, "accepted");
  if (decoded?.kind === "accepted") {
    assert.deepEqual(fromHex(decoded.senderPrefix), new Uint8Array([0x22, 0x33, 0x44, 0x55, 0x66, 0x77]));
  }
  assert.equal(decodeMcepMcspDecryptDmReply(new Uint8Array([McrsSub.Mcsp, 0x02, McspIngestStatus.Accepted, 1, 2])), null);
});
