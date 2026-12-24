/**
 * The `meshcore-rs` extension protocol (`MCRS`) — backed by Rust `meshcore-protocol::mcrs` via WASM.
 */

import * as wasm from "@meshnet/meshcore-wasm";
import { unixNow } from "./bytes.js";

/** Highest `MCEP` extension protocol version this client understands. */
export const MCEP_VERSION = 4;
/** Legacy alias for MCEP_VERSION. */
export const MCRS_VERSION = 3;

/** Vendor opcode shared by companion frames (`Cmd.Mcrs` / `Resp.Mcrs`) and LoRa binary requests (`ReqType.Mcrs`). */
export const MCRS_OPCODE = 0x70;
export const MCEP_OPCODE = MCRS_OPCODE;

/** Unprompted push opcode (`0xE0`) from a `meshcore-rs` / `ommesh-fw` companion. */
export const MCRS_PUSH_OPCODE = 0xe0;
export const MCEP_PUSH_OPCODE = MCRS_PUSH_OPCODE;

/** Maximum binary payload size of an MCEP peer datagram (`TXT_TYPE_PEER_DATA`). */
export const MAX_PEER_DATA_LEN = 150;

export const McrsSub = {
  Info: 0x00,
  SendPeerData: 0x01,
  SyncPeerData: 0x02,
  PeerDataWaiting: 0x03,
  AclPage: 0x04,
  Screen: 0x05,
  AlertFocus: 0x07,
  TxQueue: 0x09,
  TxQueueSend: 0x0a,
  Mcsp: 0x0b,
} as const;

export const McepFeatureId = {
  Screen: 0x01,
  Led: 0x02,
  Gps: 0x03,
  Wifi: 0x04,
  FemLna: 0x05,
  AdcMult: 0x06,
  Ota: 0x07,
  Rollback: 0x08,
  TimeSync: 0x09,
  Sensors: 0x0a,
  Room: 0x0b,
  BleOta: 0x0c,
  WifiOta: 0x0d,
  Powersaving: 0x0e,
  Mqtt: 0x0f,
  PeerData: 0x10,
  AclPages: 0x11,
  Alerts: 0x12,
  AlertPiezo: 0x13,
  AlertExtLed: 0x14,
  AlertFocus: 0x15,
  AlertReminder: 0x16,
  TxQueue: 0x17,
  Spooler: 0x18,
  SpoolerClient: 0x19,
} as const;

export const TxQueueState = { Waiting: 1, Sent: 2, Expired: 3, Failed: 4 } as const;

export const McrsCap = {
  Screen: 1 << 0,
  Led: 1 << 1,
  Buzzer: 1 << 2,
  Gps: 1 << 3,
  Wifi: 1 << 4,
  FemLna: 1 << 5,
  AdcMult: 1 << 6,
  Ota: 1 << 7,
  Rollback: 1 << 8,
  TimeSync: 1 << 9,
  Sensors: 1 << 10,
  Room: 1 << 11,
  BleOta: 1 << 12,
  WifiOta: 1 << 13,
  Powersaving: 1 << 14,
  Mqtt: 1 << 15,
  PeerData: 1 << 16,
  AclPages: 1 << 17,
} as const;

export const McrsBoard = {
  HeltecV4: 1,
  HeltecV3: 2,
  XiaoC6: 3,
  TEcho: 4,
  ProMicro: 5,
  HeltecPaper: 6,
  HeltecT114: 7,
  T3S3: 8,
  HeltecT096: 9,
  HeltecMeshPocket: 10,
} as const;

export const McrsRole = {
  Repeater: 1,
  Companion: 2,
} as const;

export interface McepFeature {
  id: number;
  version: number;
}

export interface McrsInfo {
  version: number;
  board: number;
  role: number;
  counter: number;
  caps: number;
  productVersion: string;
  features?: McepFeature[];
}

export interface CompanionAlertStatus {
  outputs: number;
  durable: boolean;
  led: number;
  tone: number;
  pattern: number;
  start: number;
  end: number;
  reminderMinutes: number;
  reminderDurable: boolean;
}

export function isMeshCoreRsVersion(firmwareVersion: string | null | undefined): boolean {
  return wasm.isMeshcoreRsVersion(firmwareVersion ?? undefined);
}

export function hasMcrsVersion(info: McrsInfo | null | undefined, minVersion = 1): boolean {
  return wasm.hasMcrsVersion(info ?? null, minVersion);
}

export function hasMcrsCap(info: McrsInfo | null | undefined, mask: number): boolean {
  return wasm.hasMcrsCap(info ?? null, mask >>> 0);
}

export function mcepFeatureVersion(info: McrsInfo | null | undefined, featId: number): number {
  return wasm.mcepFeatureVersion(info ?? null, featId & 0xff);
}

export function hasMcepFeature(info: McrsInfo | null | undefined, featId: number, minVersion = 1): boolean {
  return wasm.hasMcepFeature(info ?? null, featId & 0xff, minVersion & 0xff);
}

export function parseCliAlertStatus(raw: string): CompanionAlertStatus | null {
  return (wasm.parseCliAlertStatus(raw) as CompanionAlertStatus | null) ?? null;
}

export function formatCliSetAlert(
  led: number,
  tone: number,
  pattern: number,
  start: number,
  end: number,
  outputs: number,
  reminderMinutes?: number | null,
): string | null {
  return wasm.formatCliSetAlert(
    led & 0xff,
    tone & 0xff,
    pattern & 0xff,
    start & 0xffff,
    end & 0xffff,
    outputs & 0xff,
    reminderMinutes == null ? undefined : reminderMinutes & 0xffff,
  ) ?? null;
}

export function formatCliAlertPreview(led: number, tone: number, pattern: number, outputs: number): string | null {
  return wasm.formatCliAlertPreview(led & 0xff, tone & 0xff, pattern & 0xff, outputs & 0xff) ?? null;
}

export function mcrsBoardName(board: number): string | null {
  return wasm.mcrsBoardName(board & 0xff) ?? null;
}

export function mcrsRoleName(role: number): string | null {
  return wasm.mcrsRoleName(role & 0xff) ?? null;
}

export function readMcrsInfo(data: Uint8Array): McrsInfo | null {
  return (wasm.readMcrsInfo(data) as McrsInfo | null) ?? null;
}

export interface PeerDataSent {
  flood: boolean;
  ackTag: number;
  estTimeoutMs: number;
}

export interface PeerDataFrame {
  snr: number;
  senderPrefix: Uint8Array;
  hops: number | null;
  timestamp: number;
  appId: number;
  payload: Uint8Array;
}

export type SpoolerMode = "public" | "acl";

export interface SpoolerStats {
  enabled: boolean;
  mode: SpoolerMode;
  epoch: number;
  dm: number;
  grp: number;
  served: number;
  ttlH: number;
  fillPct: number;
  needsFormat: boolean;
  timesync: boolean;
}

export interface SpoolerState {
  enabled: boolean;
  mode: SpoolerMode;
  needsFormat: boolean;
}

export interface CatchupStatus {
  active: boolean;
  page: number;
  ram: number;
  flash: number;
  gap: boolean;
  deferred: number;
  rxItems: number;
  remaining: number;
}

export function hasSpoolerFeature(info: McrsInfo | null | undefined): boolean {
  return hasMcepFeature(info, McepFeatureId.Spooler, 1);
}

/** Repeater supports MCSP v2.3 (`REVERSE` + `MAX_AGE` + timestamps). */
export function hasSpoolerV23Feature(info: McrsInfo | null | undefined): boolean {
  return hasMcepFeature(info, McepFeatureId.Spooler, 2);
}

export function hasSpoolerClientFeature(info: McrsInfo | null | undefined): boolean {
  return hasMcepFeature(info, McepFeatureId.SpoolerClient, 1);
}

/** Companion supports MCEP `0x0B` direct-to-App MCSP v2.3 proxy (`SpoolerClient >= 2`). */
export function hasSpoolerDirectFeature(info: McrsInfo | null | undefined): boolean {
  return hasMcepFeature(info, McepFeatureId.SpoolerClient, 2);
}

export function parseSpoolerStats(raw: string): SpoolerStats | null {
  return (wasm.parseSpoolerStats(raw) as SpoolerStats | null) ?? null;
}

export function parseSpoolerState(raw: string): SpoolerState | null {
  return (wasm.parseSpoolerState(raw) as SpoolerState | null) ?? null;
}

export function parseSpoolerAcl(raw: string): string[] | null {
  return (wasm.parseSpoolerAcl(raw) as string[] | null) ?? null;
}

export function parseCatchupStatus(raw: string): CatchupStatus | null {
  return (wasm.parseCatchupStatus(raw) as CatchupStatus | null) ?? null;
}

export function encodeSendPeerDataBody(
  recipientPrefix: Uint8Array,
  appId: number,
  payload: Uint8Array,
  options: { attempt?: number; timestamp?: number } = {},
): Uint8Array {
  if (!Number.isInteger(appId) || appId <= 0 || appId > 0xffff) {
    throw new Error(`appId must be 1..65535, got ${appId}`);
  }
  return wasm.encodeSendPeerDataBody(
    recipientPrefix,
    appId,
    payload,
    (options.attempt ?? 0) & 0xff,
    (options.timestamp ?? unixNow()) >>> 0,
  );
}

export function readPeerDataSent(data: Uint8Array): PeerDataSent | null {
  return (wasm.readPeerDataSent(data) as PeerDataSent | null) ?? null;
}

export function readPeerDataFrame(data: Uint8Array): PeerDataFrame | null {
  const raw = wasm.readPeerDataFrame(data) as PeerDataFrame | null;
  if (!raw) return null;
  return {
    ...raw,
    senderPrefix: raw.senderPrefix instanceof Uint8Array ? raw.senderPrefix : new Uint8Array(raw.senderPrefix as unknown as number[]),
    payload: raw.payload instanceof Uint8Array ? raw.payload : new Uint8Array(raw.payload as unknown as number[]),
  };
}

/* ---- MCSP v2.3 Direct-to-App Archive Protocol (`MCEP 0x0B`) ---- */

export const MCSP_PROTO_VER = 2;
export const MCSP_MAX_CHANNELS = 16;
export const MCSP_FETCH_MAX_SEQS = 16;

export const McspFlag = {
  ZoneDm: 0x01,
  ZoneGrp: 0x02,
  ResumeFrag: 0x04,
  IndexOnly: 0x08,
  FetchList: 0x10,
  Reverse: 0x20,
  MaxAge: 0x40,
} as const;

export const McspStatus = {
  OkData: 0x00,
  Empty: 0x01,
  FragData: 0x02,
  StaleEpoch: 0x03,
  Busy: 0x04,
  BadReq: 0x05,
  Forbidden: 0x06,
  IndexData: 0x07,
} as const;

export const McspAckFlag = {
  Done: 0x01,
  Paused: 0x02,
} as const;

export const McspPayloadType = {
  TxtMsg: 0x02,
  GrpTxt: 0x05,
} as const;

export const McspIngestStatus = {
  Accepted: 0,
  Dup: 1,
  Ignored: 2,
  NoKey: 3,
  ForeignTag: 4,
  QueueFull: 5,
  Corrupt: 6,
  NeedMore: 0xff,
} as const;

export interface McspReqPageInput {
  reqTag: number;
  flags: number;
  maxItems: number;
  sessId: number;
  pageSeq: number;
  epochId: number;
  afterSeq: number;
  subVer?: number;
  fragWant?: number;
  chHashes?: number[];
  maxAgeS?: number;
  fetchSeqs?: number[];
}

export interface McspDataItem {
  seqId: number;
  ptype: number;
  raw: Uint8Array;
}

export interface McspFragItem {
  seqId: number;
  ptype: number;
  totalLen: number;
  fragOff: number;
  fragBytes: Uint8Array;
}

export interface McspIndexItem {
  seqId: number;
  hash5: string;
}

export interface McspRespPage {
  reqTag: number;
  status: number;
  historyGap: boolean;
  itemCnt: number;
  sessId: number;
  pageSeq: number;
  epochId: number;
  scanEndSeq: number;
  snapRem: number;
  anchorSeq: number | null;
  newestTs: number | null;
  oldestTs: number | null;
  items: McspDataItem[];
  frag: McspFragItem | null;
  indexItems: McspIndexItem[];
}

export interface McepMcspSendReply {
  flood: boolean;
  hops: number;
  estTimeoutMs: number;
}

export type McepMcspDecryptDmReply =
  | { kind: "needMore" }
  | { kind: "accepted"; senderPrefix: string; txtType: number; timestamp: number; text: string }
  | { kind: "rejected"; status: number };

export interface McepMcspLiveHashesReply {
  truncated: boolean;
  hasMore: boolean;
  headSeq: number;
  firstSeq: number;
  hashes5: string[];
}

export interface McepMcspPush {
  peerPub0: number;
  plain: Uint8Array;
}

function asBytes(v: unknown): Uint8Array {
  return v instanceof Uint8Array ? v : new Uint8Array(v as number[]);
}

export function mcspPktHash5Hex(ptype: number, raw: Uint8Array): string {
  return wasm.mcspPktHash5Hex(ptype & 0xff, raw);
}

export function mcspGroupMsgHashes5Hex(
  secret: Uint8Array,
  timestamp: number,
  senderName: string | null | undefined,
  text: string,
): string[] {
  return wasm.mcspGroupMsgHashes5Hex(secret, timestamp >>> 0, senderName ?? undefined, text) as string[];
}

export function encodeMcspReqPage(input: McspReqPageInput): Uint8Array {
  return wasm.encodeMcspReqPage({
    reqTag: input.reqTag >>> 0,
    flags: input.flags & 0xff,
    maxItems: input.maxItems & 0xff,
    sessId: input.sessId & 0xffff,
    pageSeq: input.pageSeq & 0xffff,
    epochId: input.epochId >>> 0,
    afterSeq: input.afterSeq >>> 0,
    subVer: (input.subVer ?? 0) & 0xff,
    fragWant: (input.fragWant ?? 0) & 0xffff,
    chHashes: input.chHashes ?? [],
    maxAgeS: (input.maxAgeS ?? 0) >>> 0,
    fetchSeqs: input.fetchSeqs ?? [],
  });
}

export function encodeMcspPageAck(
  reqTag: number,
  flags: number,
  reason: number,
  sessId: number,
  pageSeq: number,
  ackedSeq: number,
): Uint8Array {
  return wasm.encodeMcspPageAck(
    reqTag >>> 0,
    flags & 0xff,
    reason & 0xff,
    sessId & 0xffff,
    pageSeq & 0xffff,
    ackedSeq >>> 0,
  );
}

export function decodeMcspRespPage(
  plain: Uint8Array,
  reqAfterSeq: number,
  isReverse: boolean,
): McspRespPage | null {
  const raw = wasm.decodeMcspRespPage(plain, reqAfterSeq >>> 0, isReverse) as McspRespPage | null;
  if (!raw) return null;
  return {
    ...raw,
    items: (raw.items ?? []).map((it) => ({ ...it, raw: asBytes(it.raw) })),
    frag: raw.frag ? { ...raw.frag, fragBytes: asBytes(raw.frag.fragBytes) } : null,
    indexItems: raw.indexItems ?? [],
  };
}

export function encodeMcepMcspSendReq(
  peerPub32: Uint8Array,
  useAnon: boolean,
  forceFlood: boolean,
  mcspPlain: Uint8Array,
): Uint8Array {
  return wasm.encodeMcepMcspSendReq(peerPub32, useAnon, forceFlood, mcspPlain);
}

export function decodeMcepMcspSendReply(reply: Uint8Array): McepMcspSendReply | null {
  return (wasm.decodeMcepMcspSendReply(reply) as McepMcspSendReply | null) ?? null;
}

export function encodeMcepMcspDecryptDmChunks(rawDm: Uint8Array): Uint8Array[] {
  const chunks = wasm.encodeMcepMcspDecryptDmChunks(rawDm) as (Uint8Array | number[])[];
  return chunks.map((c) => asBytes(c));
}

export function decodeMcepMcspDecryptDmReply(reply: Uint8Array): McepMcspDecryptDmReply | null {
  return (wasm.decodeMcepMcspDecryptDmReply(reply) as McepMcspDecryptDmReply | null) ?? null;
}

export function encodeMcepMcspLiveHashesReq(sinceSeq: number): Uint8Array {
  return wasm.encodeMcepMcspLiveHashesReq(sinceSeq >>> 0);
}

export function decodeMcepMcspLiveHashesReply(reply: Uint8Array): McepMcspLiveHashesReply | null {
  return (wasm.decodeMcepMcspLiveHashesReply(reply) as McepMcspLiveHashesReply | null) ?? null;
}

export function decodeMcepMcspPush(payload: Uint8Array): McepMcspPush | null {
  const raw = wasm.decodeMcepMcspPush(payload) as McepMcspPush | null;
  if (!raw) return null;
  return { peerPub0: raw.peerPub0, plain: asBytes(raw.plain) };
}
