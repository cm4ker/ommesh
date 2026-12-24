/**
 * MCSP v2.3 Direct-to-App Archive Sync Engine.
 *
 * Runs entirely in the App over the ultra-thin Companion MCEP `0x0B` proxy:
 * - Zero `msgq` involvement, zero Companion Flash wear, zero Companion catch-up state.
 * - Newest-first `REVERSE | INDEX_ONLY | MAX_AGE` scanning (23 hashes/packet + timestamps).
 * - Full App-DB dedup: Companion `LIVE_HASHES` ring + retroactive deterministic `GRP_TXT` hashing.
 * - Persistent covered `seq_id` intervals per `(radio, spooler)` + automatic v2.3 -> v2.2 -> v2.1 fallback.
 * - Targeted `FETCH_LIST` batches (up to 16 seqs/req) + client-side `FRAG_DATA`/`RESUME_FRAG` reassembly.
 * - Local WASM `GRP_TXT` decryption + read-only Companion `OP 0x02 DECRYPT_DM` (auto 2-chunk for >171 B).
 */

import { fromHex, toHex } from "./protocol/bytes.js";
import { channelHash, decryptGroupTextPayload } from "./protocol/group.js";
import {
  MCSP_FETCH_MAX_SEQS,
  MCSP_MAX_CHANNELS,
  McspAckFlag,
  McspFlag,
  McspIngestStatus,
  McspPayloadType,
  McspStatus,
  decodeMcspRespPage,
  encodeMcspPageAck,
  encodeMcspReqPage,
  mcspGroupMsgHashes5Hex,
  mcspPktHash5Hex,
  type McepMcspDecryptDmReply,
  type McepMcspLiveHashesReply,
  type McepMcspPush,
  type McepMcspSendReply,
  type McspDataItem,
  type McspRespPage,
} from "./protocol/mcrs.js";
import { splitChannelText, type SessionState } from "./session.js";

/** Inclusive covered sequence range `[lo, hi]` (`lo >= 1`, `hi >= lo`). */
export type McspSeqInterval = [number, number];

export interface McspSpoolerCursor {
  epochId: number;
  covered: McspSeqInterval[];
  /** Oldest UTC timestamp (sec) reached on this spooler, if repeater clock was synced. */
  oldestTs: number | null;
  /** Newest UTC timestamp (sec) seen on this spooler, if repeater clock was synced. */
  newestTs: number | null;
  /** Whether records older than our lowest covered seq are likely available. */
  hasOlder: boolean;
  /** Local wall-clock ms of last completed sync with this spooler. */
  lastSyncAt: number;
}

export interface McspSyncStore {
  /** Last drained Companion `LIVE_HASHES` head sequence number. */
  liveHashSeq: number;
  /** Rolling LRU of 10-hex-char `pkt_hash5` values (cap 4000). */
  knownHashes: string[];
  /** Per-spooler (`peerKey` lowercase 64-hex) covered interval cursors. */
  spoolers: Record<string, McspSpoolerCursor>;
}

export interface McspSyncHost {
  getState(): SessionState;
  subscribeMcspPush(cb: (push: McepMcspPush) => void): () => void;
  mcspSendReq(peerPub32: Uint8Array, useAnon: boolean, forceFlood: boolean, mcspPlain: Uint8Array): Promise<McepMcspSendReply>;
  mcspDecryptDm(rawDm: Uint8Array): Promise<McepMcspDecryptDmReply>;
  mcspGetLiveHashes(sinceSeq: number): Promise<McepMcspLiveHashesReply>;
  ingestArchivedChannelMessage(channelIndex: number, timestamp: number, txtType: number, text: string): Promise<boolean>;
  ingestArchivedDirectMessage(senderPrefixHex: string, txtType: number, timestamp: number, text: string): Promise<boolean>;
}

export type McspSyncMode = "auto" | "window" | "older";
export type McspSyncPhase = "liveHashes" | "scanning" | "fetching" | "done" | "aborted";
export type McspSyncProto = "v2.3" | "v2.2" | "v2.1";

export interface McspSyncProgress {
  phase: McspSyncPhase;
  pages: number;
  scannedItems: number;
  missingTotal: number;
  fetchedItems: number;
  ingestedCount: number;
  skippedKnown: number;
  oldestTs: number | null;
  newestTs: number | null;
  historyGap: boolean;
  hasOlder: boolean;
  proto: McspSyncProto;
}

export interface McspSyncOptions {
  peerKey: string;
  mode?: McspSyncMode;
  /** Explicit window in seconds (`window` mode, cold-start override, or step size for `older`). */
  maxAgeSec?: number;
  /** Detected offline duration (ms) for smart cold-start lookback (`clamp(away + 15m, 2h, 24h)`). */
  awayMs?: number;
  store: McspSyncStore;
  signal?: AbortSignal;
  onProgress?: (progress: McspSyncProgress) => void;
  now?: () => number;
  minTimeoutMs?: number;
  retryDelayMs?: number;
}

export interface McspSyncResult {
  store: McspSyncStore;
  progress: McspSyncProgress;
  aborted: boolean;
}

export const MCSP_KNOWN_HASH_CAP = 4000;
export const MCSP_DEFAULT_COLD_WINDOW_SEC = 2 * 3600;
export const MCSP_OLDER_STEP_SEC = 6 * 3600;
const MCSP_RETRO_MAX_AGE_SEC = 31 * 86400; // Spooler max TTL is 720h (30 days)
const MCSP_OLDER_FALLBACK_MAX_PAGES = 6; // Safety bound if repeater clock is unsynced

export function emptyMcspSyncStore(): McspSyncStore {
  return { liveHashSeq: 0, knownHashes: [], spoolers: {} };
}

export function cloneMcspSyncStore(store: McspSyncStore | null | undefined): McspSyncStore {
  if (!store || typeof store !== "object") return emptyMcspSyncStore();
  const spoolers: Record<string, McspSpoolerCursor> = {};
  for (const [k, v] of Object.entries(store.spoolers ?? {})) {
    if (!v || typeof v !== "object") continue;
    spoolers[k.toLowerCase()] = {
      epochId: Number(v.epochId) >>> 0,
      covered: mergeIntervals(Array.isArray(v.covered) ? v.covered : []),
      oldestTs: typeof v.oldestTs === "number" && v.oldestTs > 0 ? v.oldestTs : null,
      newestTs: typeof v.newestTs === "number" && v.newestTs > 0 ? v.newestTs : null,
      hasOlder: Boolean(v.hasOlder),
      lastSyncAt: typeof v.lastSyncAt === "number" ? v.lastSyncAt : 0,
    };
  }
  return {
    liveHashSeq: Number(store.liveHashSeq) >>> 0,
    knownHashes: trimKnownHashes(Array.isArray(store.knownHashes) ? store.knownHashes : []),
    spoolers,
  };
}

/** Merges overlapping or adjacent inclusive `[lo, hi]` sequence intervals. */
export function mergeIntervals(raw: readonly McspSeqInterval[]): McspSeqInterval[] {
  const clean: McspSeqInterval[] = [];
  for (const item of raw) {
    if (!Array.isArray(item) || item.length !== 2) continue;
    const lo = Math.floor(Number(item[0]));
    const hi = Math.floor(Number(item[1]));
    if (!Number.isFinite(lo) || !Number.isFinite(hi) || lo < 1 || hi < lo) continue;
    clean.push([lo, hi]);
  }
  if (clean.length <= 1) return clean;
  clean.sort((a, b) => a[0] - b[0] || a[1] - b[1]);
  const out: McspSeqInterval[] = [clean[0]!];
  for (let i = 1; i < clean.length; i++) {
    const [lo, hi] = clean[i]!;
    const last = out[out.length - 1]!;
    if (lo <= last[1] + 1) {
      if (hi > last[1]) last[1] = hi;
    } else {
      out.push([lo, hi]);
    }
  }
  return out;
}

export function isSeqCovered(intervals: readonly McspSeqInterval[], seq: number): boolean {
  for (const [lo, hi] of intervals) {
    if (seq >= lo && seq <= hi) return true;
    if (seq < lo) return false;
  }
  return false;
}

export function highestCovered(intervals: readonly McspSeqInterval[]): number {
  return intervals.length > 0 ? intervals[intervals.length - 1]![1] : 0;
}

export function lowestCovered(intervals: readonly McspSeqInterval[]): number {
  return intervals.length > 0 ? intervals[0]![0] : 0;
}

export function trimKnownHashes(hashes: readonly string[], cap = MCSP_KNOWN_HASH_CAP): string[] {
  const seen = new Set<string>();
  const reversed: string[] = [];
  for (let i = hashes.length - 1; i >= 0 && reversed.length < cap; i--) {
    const h = hashes[i];
    if (typeof h !== "string" || h.length !== 10) continue;
    const lower = h.toLowerCase();
    if (!seen.has(lower)) {
      seen.add(lower);
      reversed.push(lower);
    }
  }
  reversed.reverse();
  return reversed;
}

/** Drains Companion's volatile `LIVE_HASHES` ring into `store` (call on reconnect and before sync). */
export async function drainMcspLiveHashes(
  host: Pick<McspSyncHost, "mcspGetLiveHashes">,
  store: McspSyncStore,
  signal?: AbortSignal,
): Promise<{ store: McspSyncStore; added: number; truncated: boolean }> {
  const next = cloneMcspSyncStore(store);
  let curSeq = next.liveHashSeq;
  let added = 0;
  let truncated = false;
  const known = new Set<string>(next.knownHashes);

  for (let iter = 0; iter < 16; iter++) {
    if (signal?.aborted) break;
    const reply = await host.mcspGetLiveHashes(curSeq);
    if (reply.truncated) truncated = true;
    for (const h of reply.hashes5) {
      const lower = h.toLowerCase();
      if (!known.has(lower)) {
        known.add(lower);
        next.knownHashes.push(lower);
        added++;
      }
    }
    if (reply.hashes5.length === 0) {
      curSeq = reply.headSeq;
      break;
    }
    const nextSeq = (reply.firstSeq + reply.hashes5.length) >>> 0;
    curSeq = nextSeq > reply.headSeq ? reply.headSeq : nextSeq;
    if (!reply.hasMore) {
      curSeq = reply.headSeq;
      break;
    }
  }

  next.liveHashSeq = curSeq;
  next.knownHashes = trimKnownHashes(next.knownHashes);
  return { store: next, added, truncated };
}

interface ChannelEntry {
  index: number;
  name: string;
  secret: Uint8Array;
  hash: number;
}

async function buildChannelTable(state: SessionState): Promise<{
  chHashes: number[];
  byHash: Map<number, ChannelEntry[]>;
  byIndex: Map<number, ChannelEntry>;
}> {
  const chHashes: number[] = [];
  const chHashSeen = new Set<number>();
  const byHash = new Map<number, ChannelEntry[]>();
  const byIndex = new Map<number, ChannelEntry>();

  for (const ch of state.channels) {
    if (!ch.secret || (ch.name === "" && /^0+$/.test(ch.secret))) continue;
    let secret: Uint8Array;
    try {
      secret = fromHex(ch.secret);
    } catch {
      continue;
    }
    if (secret.length !== 16) continue;
    const hash = await channelHash(secret);
    const entry: ChannelEntry = { index: ch.index, name: ch.name, secret, hash };
    byIndex.set(ch.index, entry);
    const bucket = byHash.get(hash);
    if (bucket) bucket.push(entry);
    else byHash.set(hash, [entry]);
    if (!chHashSeen.has(hash) && chHashes.length < MCSP_MAX_CHANNELS) {
      chHashSeen.add(hash);
      chHashes.push(hash);
    }
  }
  return { chHashes, byHash, byIndex };
}

function addRetroactiveChannelHashes(
  state: SessionState,
  byIndex: Map<number, ChannelEntry>,
  knownSet: Set<string>,
  nowSec: number,
): void {
  const cutoffSec = nowSec > MCSP_RETRO_MAX_AGE_SEC ? nowSec - MCSP_RETRO_MAX_AGE_SEC : 0;
  const selfName = state.self?.name ?? null;
  let processed = 0;
  for (let i = state.messages.length - 1; i >= 0 && processed < 4000; i--) {
    const m = state.messages[i]!;
    if (!m.conversation.startsWith("ch:")) continue;
    if (m.timestamp <= 0 || m.timestamp < cutoffSec) continue;
    const chIdx = Number(m.conversation.slice(3));
    const ch = byIndex.get(chIdx);
    if (!ch) continue;
    const sender = m.direction === "out" ? selfName : m.sender;
    const hashes = mcspGroupMsgHashes5Hex(ch.secret, m.timestamp, sender, m.text);
    for (const h of hashes) knownSet.add(h);
    processed++;
  }
}

function readU32LE(buf: Uint8Array, off: number): number {
  return ((buf[off]! | (buf[off + 1]! << 8) | (buf[off + 2]! << 16) | (buf[off + 3]! << 24)) >>> 0);
}

function sleepAbortable(ms: number, signal?: AbortSignal): Promise<void> {
  if (ms <= 0) return Promise.resolve();
  return new Promise((resolve, reject) => {
    if (signal?.aborted) {
      reject(new DOMException("Aborted", "AbortError"));
      return;
    }
    const timer = setTimeout(() => {
      signal?.removeEventListener("abort", onAbort);
      resolve();
    }, ms);
    const onAbort = () => {
      clearTimeout(timer);
      reject(new DOMException("Aborted", "AbortError"));
    };
    signal?.addEventListener("abort", onAbort, { once: true });
  });
}

function isAbortError(err: unknown): boolean {
  return (err instanceof Error && err.name === "AbortError") || Boolean((err as { name?: string })?.name === "AbortError");
}

function randomSessId(): number {
  const c = globalThis.crypto;
  if (c && typeof c.getRandomValues === "function") {
    const v = c.getRandomValues(new Uint16Array(1))[0]!;
    return v === 0 ? 1 : v;
  }
  return Math.max(1, Math.floor(Math.random() * 0xfffe) + 1);
}

/**
 * Executes a full MCSP v2.3 direct sync against a Repeater · Spooler over Companion MCEP `0x0B`.
 */
export async function runMcspDirectSync(host: McspSyncHost, opts: McspSyncOptions): Promise<McspSyncResult> {
  const peerKey = opts.peerKey.trim().toLowerCase();
  const peerPub32 = fromHex(peerKey);
  if (peerPub32.length !== 32) {
    throw new Error(`Invalid spooler public key: ${opts.peerKey}`);
  }
  const peerPub0 = peerPub32[0]!;
  const nowFn = opts.now ?? Date.now;
  const nowMs = nowFn();
  const nowSec = Math.floor(nowMs / 1000);
  const minTimeoutMs = opts.minTimeoutMs ?? 4000;
  const retryDelayMs = opts.retryDelayMs ?? 500;
  const signal = opts.signal;

  let store = cloneMcspSyncStore(opts.store);
  const mode: McspSyncMode = opts.mode ?? "auto";

  const progress: McspSyncProgress = {
    phase: "liveHashes",
    pages: 0,
    scannedItems: 0,
    missingTotal: 0,
    fetchedItems: 0,
    ingestedCount: 0,
    skippedKnown: 0,
    oldestTs: null,
    newestTs: null,
    historyGap: false,
    hasOlder: false,
    proto: "v2.3",
  };
  const notify = () => opts.onProgress?.({ ...progress });
  notify();

  const checkAbort = () => {
    if (signal?.aborted) throw new DOMException("Aborted", "AbortError");
  };

  let sessId = randomSessId();
  let pageSeq = 0;
  let tagCounter = 0;
  let firstExchange = true;
  const nextReqTag = () => {
    tagCounter = (tagCounter + 1) & 0xffff;
    if (tagCounter === 0) tagCounter = 1;
    return (((sessId & 0xffff) << 16) | tagCounter) >>> 0;
  };

  const sendAndAwaitResp = async (
    plain: Uint8Array,
    reqTag: number,
    reqAfterSeq: number,
    isReverse: boolean,
  ): Promise<McspRespPage> => {
    let lastError: Error = new Error("No response from spooler");
    for (let attempt = 0; attempt < 3; attempt++) {
      checkAbort();
      const useAnon = firstExchange || attempt >= 2;
      const forceFlood = attempt >= 2;

      let unsub: (() => void) | null = null;
      let timer: ReturnType<typeof setTimeout> | null = null;
      let onAbort: (() => void) | null = null;

      try {
        const resp = await new Promise<McspRespPage>((resolve, reject) => {
          let settled = false;
          const finish = (fn: () => void) => {
            if (settled) return;
            settled = true;
            if (timer !== null) {
              clearTimeout(timer);
              timer = null;
            }
            if (unsub) {
              unsub();
              unsub = null;
            }
            if (onAbort) {
              signal?.removeEventListener("abort", onAbort);
              onAbort = null;
            }
            fn();
          };

          onAbort = () => finish(() => reject(new DOMException("Aborted", "AbortError")));
          signal?.addEventListener("abort", onAbort, { once: true });

          unsub = host.subscribeMcspPush((push) => {
            if (push.peerPub0 !== peerPub0) return;
            if (push.plain.length < 22) return;
            if (readU32LE(push.plain, 0) !== reqTag) return;
            const decoded = decodeMcspRespPage(push.plain, reqAfterSeq, isReverse);
            if (!decoded) return;
            finish(() => resolve(decoded));
          });

          host
            .mcspSendReq(peerPub32, useAnon, forceFlood, plain)
            .then((sent) => {
              if (settled) return;
              const waitMs = Math.max(minTimeoutMs, (sent.estTimeoutMs || 0) + 1500);
              timer = setTimeout(() => {
                finish(() => reject(new Error(`Spooler reply timeout (${Math.round(waitMs / 1000)} s)`)));
              }, waitMs);
            })
            .catch((err) => {
              finish(() => reject(err instanceof Error ? err : new Error(String(err))));
            });
        });

        firstExchange = false;
        return resp;
      } catch (err) {
        if (isAbortError(err)) throw err;
        lastError = err instanceof Error ? err : new Error(String(err));
        if (attempt < 2) {
          await sleepAbortable(retryDelayMs, signal);
        }
      }
    }
    throw lastError;
  };

  try {
    // 1. Drain Companion's live/own pkt_hash5 ring first.
    checkAbort();
    const drained = await drainMcspLiveHashes(host, store, signal);
    store = drained.store;

    // 2. Build local knownSet (Companion live hashes + stored known hashes + retroactive App-DB GRP_TXT hashes).
    const state = host.getState();
    const { chHashes, byHash, byIndex } = await buildChannelTable(state);
    const knownSet = new Set<string>(store.knownHashes);
    addRetroactiveChannelHashes(state, byIndex, knownSet, nowSec);

    const selfKey0 = state.self?.key && state.self.key.length >= 2 ? Number.parseInt(state.self.key.slice(0, 2), 16) : null;
    const selfName = state.self?.name ?? null;
    const baseZoneFlags = McspFlag.ZoneDm | (chHashes.length > 0 ? McspFlag.ZoneGrp : 0);

    let cursor: McspSpoolerCursor = store.spoolers[peerKey]
      ? {
          ...store.spoolers[peerKey]!,
          covered: mergeIntervals(store.spoolers[peerKey]!.covered),
        }
      : {
          epochId: 0,
          covered: [],
          oldestTs: null,
          newestTs: null,
          hasOlder: false,
          lastSyncAt: 0,
        };

    // Helper: ingest one decoded MCSP record directly into Session (bypassing Companion msgq).
    const ingestItem = async (item: McspDataItem): Promise<void> => {
      const h5 = mcspPktHash5Hex(item.ptype, item.raw);
      if (knownSet.has(h5)) return;

      if (item.ptype === McspPayloadType.GrpTxt) {
        if (item.raw.length < 19) return;
        const chHash = item.raw[0]!;
        const candidates = byHash.get(chHash);
        if (!candidates || candidates.length === 0) return;

        for (const ch of candidates) {
          const dec = decryptGroupTextPayload(ch.secret, item.raw);
          if (!dec) continue;

          // Skip echo of our own sent message if already in App history.
          const { sender, text } = splitChannelText(dec.text);
          const conv = `ch:${ch.index}`;
          const curMessages = host.getState().messages;
          const isOwnEcho =
            Boolean(selfName && sender === selfName) &&
            curMessages.some(
              (m) =>
                m.conversation === conv &&
                m.direction === "out" &&
                m.text === text &&
                Math.abs(m.timestamp - dec.timestamp) <= 60,
            );
          if (!isOwnEcho) {
            const added = await host.ingestArchivedChannelMessage(ch.index, dec.timestamp, dec.txtType, dec.text);
            if (added) progress.ingestedCount++;
          }
          knownSet.add(h5);
          store.knownHashes.push(h5);
          return;
        }
        return;
      }

      if (item.ptype === McspPayloadType.TxtMsg) {
        if (item.raw.length < 20) return;
        if (selfKey0 !== null && item.raw[0] !== selfKey0) {
          knownSet.add(h5);
          store.knownHashes.push(h5);
          return;
        }
        const dm = await host.mcspDecryptDm(item.raw);
        if (dm.kind === "accepted") {
          const added = await host.ingestArchivedDirectMessage(dm.senderPrefix, dm.txtType, dm.timestamp, dm.text);
          if (added) progress.ingestedCount++;
          knownSet.add(h5);
          store.knownHashes.push(h5);
        } else if (dm.kind === "rejected" && dm.status !== McspIngestStatus.NoKey) {
          knownSet.add(h5);
          store.knownHashes.push(h5);
        }
      }
    };

    // Helper: reassemble FRAG_DATA using RESUME_FRAG until complete.
    const receiveFragmentedItem = async (
      firstResp: McspRespPage,
      reqEpochId: number,
    ): Promise<{ item: McspDataItem; scanEndSeq: number; snapRem: number } | null> => {
      const firstFrag = firstResp.frag;
      if (!firstFrag || firstFrag.totalLen === 0 || firstFrag.fragOff !== 0) return null;
      const totalLen = firstFrag.totalLen;
      const buf = new Uint8Array(totalLen);
      let received = Math.min(totalLen, firstFrag.fragBytes.length);
      buf.set(firstFrag.fragBytes.subarray(0, received), 0);
      let lastResp = firstResp;

      while (received < totalLen) {
        checkAbort();
        pageSeq++;
        progress.pages++;
        notify();
        const tag = nextReqTag();
        const reqPlain = encodeMcspReqPage({
          reqTag: tag,
          flags: baseZoneFlags | McspFlag.ResumeFrag,
          maxItems: 1,
          sessId,
          pageSeq,
          epochId: reqEpochId,
          afterSeq: firstFrag.seqId,
          fragWant: received,
          chHashes,
        });
        const nextResp = await sendAndAwaitResp(reqPlain, tag, firstFrag.seqId, false);
        if (nextResp.status !== McspStatus.FragData || !nextResp.frag) {
          return null;
        }
        if (nextResp.frag.seqId !== firstFrag.seqId || nextResp.frag.fragOff !== received) {
          return null;
        }
        const copyLen = Math.min(totalLen - received, nextResp.frag.fragBytes.length);
        if (copyLen === 0) return null;
        buf.set(nextResp.frag.fragBytes.subarray(0, copyLen), received);
        received += copyLen;
        lastResp = nextResp;
      }

      return {
        item: { seqId: firstFrag.seqId, ptype: firstFrag.ptype, raw: buf },
        scanEndSeq: lastResp.scanEndSeq,
        snapRem: lastResp.snapRem,
      };
    };

    // 3. Determine initial window / reverse scan parameters.
    const computeColdWindowSec = (): number => {
      if (opts.maxAgeSec && opts.maxAgeSec > 0) return opts.maxAgeSec;
      if (opts.awayMs && opts.awayMs > 0) {
        const awaySec = Math.ceil(opts.awayMs / 1000);
        return Math.min(86400, Math.max(MCSP_DEFAULT_COLD_WINDOW_SEC, awaySec + 900));
      }
      return MCSP_DEFAULT_COLD_WINDOW_SEC;
    };

    let epochId = cursor.epochId;
    let highSeq = highestCovered(cursor.covered);
    let lowSeq = lowestCovered(cursor.covered);

    let proto: McspSyncProto = "v2.3";
    let stopAtSeq = 0;
    let cursorSeq = 0; // before_seq in v2.3 reverse; after_seq in v2.2/v2.1 forward
    let maxAgeSec = 0;
    let olderPagesLimit = 0;

    const configureScan = (forProto: McspSyncProto) => {
      proto = forProto;
      progress.proto = forProto;
      if (forProto === "v2.3") {
        if (mode === "older" && lowSeq > 1) {
          cursorSeq = lowSeq;
          stopAtSeq = 0;
          const stepSec = opts.maxAgeSec && opts.maxAgeSec > 0 ? opts.maxAgeSec : MCSP_OLDER_STEP_SEC;
          if (cursor.oldestTs && cursor.oldestTs > 0 && nowSec > cursor.oldestTs) {
            maxAgeSec = (nowSec - cursor.oldestTs) + stepSec;
            olderPagesLimit = 0;
          } else {
            maxAgeSec = 0;
            olderPagesLimit = MCSP_OLDER_FALLBACK_MAX_PAGES;
          }
        } else if (mode === "window") {
          cursorSeq = 0;
          stopAtSeq = 0;
          maxAgeSec = opts.maxAgeSec && opts.maxAgeSec > 0 ? opts.maxAgeSec : MCSP_DEFAULT_COLD_WINDOW_SEC;
          olderPagesLimit = 0;
        } else if (highSeq > 0) {
          // Incremental reverse delta down to highSeq (with 24h cap if returning after >24h away).
          cursorSeq = 0;
          stopAtSeq = highSeq;
          const staleMs = cursor.lastSyncAt > 0 ? nowMs - cursor.lastSyncAt : opts.awayMs ?? 0;
          maxAgeSec = staleMs >= 86400_000 ? 86400 : 0;
          olderPagesLimit = 0;
        } else {
          // Cold start: reverse scan bounded by MAX_AGE (default 2h).
          cursorSeq = 0;
          stopAtSeq = 0;
          maxAgeSec = computeColdWindowSec();
          olderPagesLimit = 0;
        }
      } else {
        // v2.2 / v2.1 forward fallback
        cursorSeq = highSeq;
        stopAtSeq = 0;
        maxAgeSec = 0;
        olderPagesLimit = 0;
      }
    };

    configureScan("v2.3");

    // 4. Scan Phase (v2.3 reverse index, or automatic fallback to v2.2 forward index / v2.1 forward data).
    progress.phase = "scanning";
    notify();

    const missingSeqs: number[] = [];
    const missingSet = new Set<number>();
    let scanTopSeq = 0;
    let scanBotSeq = 0;
    let reachedStop = false;
    let scanCompleted = false;
    let busyRetries = 0;
    let staleRetries = 0;
    let scanPages = 0;

    while (true) {
      checkAbort();
      pageSeq++;
      progress.pages++;
      scanPages++;
      notify();

      const isReverse = proto === "v2.3";
      const reqFlags =
        proto === "v2.3"
          ? baseZoneFlags | McspFlag.IndexOnly | McspFlag.Reverse | (maxAgeSec > 0 ? McspFlag.MaxAge : 0)
          : proto === "v2.2"
            ? baseZoneFlags | McspFlag.IndexOnly
            : baseZoneFlags;
      const reqMaxItems = proto === "v2.3" ? 23 : proto === "v2.2" ? 25 : 16;

      const reqTag = nextReqTag();
      const reqPlain = encodeMcspReqPage({
        reqTag,
        flags: reqFlags,
        maxItems: reqMaxItems,
        sessId,
        pageSeq,
        epochId,
        afterSeq: cursorSeq,
        chHashes,
        maxAgeS: proto === "v2.3" ? maxAgeSec : 0,
      });

      const resp = await sendAndAwaitResp(reqPlain, reqTag, cursorSeq, isReverse);
      if (resp.historyGap) progress.historyGap = true;

      if (resp.status === McspStatus.BadReq) {
        if (proto === "v2.3") {
          configureScan("v2.2");
          sessId = randomSessId();
          pageSeq = 0;
          scanPages = 0;
          continue;
        }
        if (proto === "v2.2") {
          configureScan("v2.1");
          sessId = randomSessId();
          pageSeq = 0;
          scanPages = 0;
          continue;
        }
        throw new Error("Spooler rejected MCSP request (BAD_REQ)");
      }

      if (resp.status === McspStatus.Forbidden) {
        throw new Error("Spooler access denied (ACL)");
      }

      if (resp.status === McspStatus.Busy) {
        if (busyRetries++ < 2) {
          await sleepAbortable(retryDelayMs * 2, signal);
          continue;
        }
        throw new Error("Spooler is busy serving another client");
      }

      if (resp.status === McspStatus.StaleEpoch) {
        if (staleRetries++ >= 1) {
          throw new Error("Spooler archive epoch changed repeatedly");
        }
        // Repeater formatted/cleared archive: reset cursor & retry with bounded cold-start window.
        cursor = {
          epochId: resp.epochId,
          covered: [],
          oldestTs: null,
          newestTs: null,
          hasOlder: false,
          lastSyncAt: 0,
        };
        epochId = resp.epochId;
        highSeq = 0;
        lowSeq = 0;
        missingSeqs.length = 0;
        missingSet.clear();
        scanTopSeq = 0;
        scanBotSeq = 0;
        sessId = randomSessId();
        pageSeq = 0;
        scanPages = 0;
        configureScan(proto);
        continue;
      }

      if (resp.epochId > 0) epochId = resp.epochId;

      if (resp.status === McspStatus.Empty) {
        if (isReverse && maxAgeSec > 0 && resp.scanEndSeq > 1) {
          progress.hasOlder = true;
        } else if (isReverse && mode === "older" && lowSeq > 1) {
          progress.hasOlder = false;
        }
        if (isReverse && resp.scanEndSeq > 0) {
          if (scanTopSeq === 0 && cursorSeq > 1) scanTopSeq = cursorSeq - 1;
          if (scanBotSeq === 0 || resp.scanEndSeq < scanBotSeq) scanBotSeq = resp.scanEndSeq;
        }
        scanCompleted = true;
        break;
      }

      if (resp.status === McspStatus.IndexData) {
        if (resp.newestTs && resp.newestTs > 0) {
          progress.newestTs = progress.newestTs === null ? resp.newestTs : Math.max(progress.newestTs, resp.newestTs);
        }
        if (resp.oldestTs && resp.oldestTs > 0) {
          progress.oldestTs = progress.oldestTs === null ? resp.oldestTs : Math.min(progress.oldestTs, resp.oldestTs);
        }
        if (isReverse && resp.anchorSeq && resp.anchorSeq > scanTopSeq) {
          scanTopSeq = resp.anchorSeq;
        }

        for (const it of resp.indexItems) {
          if (isReverse && stopAtSeq > 0 && it.seqId <= stopAtSeq) {
            reachedStop = true;
            break;
          }
          if (it.seqId > scanTopSeq) scanTopSeq = it.seqId;
          if (scanBotSeq === 0 || it.seqId < scanBotSeq) scanBotSeq = it.seqId;

          progress.scannedItems++;
          const lowerHash = it.hash5.toLowerCase();
          if (isSeqCovered(cursor.covered, it.seqId) || knownSet.has(lowerHash)) {
            progress.skippedKnown++;
          } else if (!missingSet.has(it.seqId)) {
            missingSet.add(it.seqId);
            missingSeqs.push(it.seqId);
            progress.missingTotal = missingSeqs.length;
          }
        }
        notify();

        if (isReverse) {
          if (reachedStop) {
            progress.hasOlder = cursor.hasOlder || lowSeq > 1;
            scanCompleted = true;
            break;
          }
          if (olderPagesLimit > 0 && scanPages >= olderPagesLimit) {
            progress.hasOlder = resp.snapRem > 0 || resp.scanEndSeq > 1;
            scanCompleted = true;
            break;
          }
          if (resp.snapRem === 0 || resp.scanEndSeq <= 1 || resp.indexItems.length === 0) {
            // Under MAX_AGE, snapRem==0 means no more items in this time window, yet older items may exist below scanEndSeq.
            if (maxAgeSec > 0) {
              progress.hasOlder = resp.scanEndSeq > 1 || scanBotSeq > 1;
            } else {
              progress.hasOlder = false;
            }
            scanCompleted = true;
            break;
          }
          cursorSeq = resp.scanEndSeq;
        } else {
          // v2.2 forward INDEX_ONLY
          if (resp.scanEndSeq > scanTopSeq) scanTopSeq = resp.scanEndSeq;
          if (scanBotSeq === 0 && cursorSeq > 0) scanBotSeq = cursorSeq + 1;
          else if (scanBotSeq === 0 && resp.indexItems.length > 0) scanBotSeq = resp.indexItems[0]!.seqId;
          if (resp.snapRem === 0 || resp.indexItems.length === 0 || resp.scanEndSeq <= cursorSeq) {
            progress.hasOlder = false;
            scanCompleted = true;
            break;
          }
          cursorSeq = resp.scanEndSeq;
        }
        continue;
      }

      // v2.1 forward full-data fallback (`OK_DATA` / `FRAG_DATA`)
      if (resp.status === McspStatus.OkData) {
        for (const it of resp.items) {
          progress.scannedItems++;
          progress.fetchedItems++;
          if (it.seqId > scanTopSeq) scanTopSeq = it.seqId;
          if (scanBotSeq === 0 || it.seqId < scanBotSeq) scanBotSeq = it.seqId;
          await ingestItem(it);
        }
        notify();
        if (resp.snapRem === 0 || resp.scanEndSeq <= cursorSeq) {
          progress.hasOlder = false;
          scanCompleted = true;
          break;
        }
        cursorSeq = resp.scanEndSeq;
        continue;
      }

      if (resp.status === McspStatus.FragData) {
        const assembled = await receiveFragmentedItem(resp, epochId);
        if (!assembled) throw new Error("Failed to reassemble fragmented archive record");
        progress.scannedItems++;
        progress.fetchedItems++;
        if (assembled.item.seqId > scanTopSeq) scanTopSeq = assembled.item.seqId;
        if (scanBotSeq === 0 || assembled.item.seqId < scanBotSeq) scanBotSeq = assembled.item.seqId;
        await ingestItem(assembled.item);
        notify();
        if (assembled.snapRem === 0 || assembled.scanEndSeq <= cursorSeq) {
          progress.hasOlder = false;
          scanCompleted = true;
          break;
        }
        cursorSeq = assembled.scanEndSeq;
        continue;
      }

      throw new Error(`Unexpected MCSP scan status: ${resp.status}`);
    }

    // 5. Targeted FETCH_LIST phase for all missing seq_ids (sorted ascending, chronological order).
    if (missingSeqs.length > 0) {
      progress.phase = "fetching";
      notify();

      missingSeqs.sort((a, b) => a - b);
      let remaining = missingSeqs.slice();

      while (remaining.length > 0) {
        checkAbort();
        const batch = remaining.slice(0, MCSP_FETCH_MAX_SEQS);
        const batchAfterSeq = batch[0]! - 1;
        pageSeq++;
        progress.pages++;
        notify();

        const reqTag = nextReqTag();
        const reqPlain = encodeMcspReqPage({
          reqTag,
          flags: baseZoneFlags | McspFlag.FetchList,
          maxItems: batch.length,
          sessId,
          pageSeq,
          epochId,
          afterSeq: batchAfterSeq,
          chHashes,
          fetchSeqs: batch,
        });

        const resp = await sendAndAwaitResp(reqPlain, reqTag, batchAfterSeq, false);
        if (resp.historyGap) progress.historyGap = true;

        if (resp.status === McspStatus.Empty) {
          // Batch records aged out or unavailable; skip this batch.
          const lastInBatch = batch[batch.length - 1]!;
          remaining = remaining.filter((s) => s > lastInBatch);
          continue;
        }

        if (resp.status === McspStatus.OkData) {
          for (const it of resp.items) {
            await ingestItem(it);
            progress.fetchedItems++;
          }
          notify();
          const cut = resp.scanEndSeq > batchAfterSeq ? resp.scanEndSeq : batch[batch.length - 1]!;
          remaining = remaining.filter((s) => s > cut);
          continue;
        }

        if (resp.status === McspStatus.FragData) {
          const assembled = await receiveFragmentedItem(resp, epochId);
          if (!assembled) {
            // Skip this single seq so we don't stall on a corrupted/evicted record.
            remaining = remaining.slice(1);
            continue;
          }
          await ingestItem(assembled.item);
          progress.fetchedItems++;
          notify();
          const cut = assembled.scanEndSeq > batchAfterSeq ? assembled.scanEndSeq : assembled.item.seqId;
          remaining = remaining.filter((s) => s > cut);
          continue;
        }

        if (resp.status === McspStatus.Busy) {
          await sleepAbortable(retryDelayMs * 2, signal);
          continue;
        }

        if (resp.status === McspStatus.StaleEpoch) {
          // Epoch rotated mid-fetch: stop without committing partial interval.
          scanCompleted = false;
          break;
        }

        throw new Error(`Unexpected MCSP fetch status: ${resp.status}`);
      }
    }

    // 6. Send final fire-and-forget MCSP_PAGE_ACK (DONE) so repeater frees session slot immediately.
    const ackedSeq = scanTopSeq > 0 ? scanTopSeq : highSeq;
    try {
      const ackPlain = encodeMcspPageAck(nextReqTag(), McspAckFlag.Done, 0, sessId, pageSeq, ackedSeq);
      await host.mcspSendReq(peerPub32, false, false, ackPlain);
    } catch {
      // Best-effort session release; never fail a completed sync.
    }

    // 7. Commit covered sequence interval ONLY when scan+fetch fully completed.
    store.knownHashes = trimKnownHashes(store.knownHashes);
    if (scanCompleted && epochId > 0) {
      let nextCovered = cursor.covered;
      if (scanTopSeq > 0) {
        const lo = reachedStop && stopAtSeq > 0 ? stopAtSeq : scanBotSeq > 0 ? scanBotSeq : scanTopSeq;
        const hi = scanTopSeq;
        if (hi >= lo && lo >= 1) {
          nextCovered = mergeIntervals([...nextCovered, [lo, hi]]);
        }
      }
      const nextOldestTs =
        progress.oldestTs !== null
          ? cursor.oldestTs !== null
            ? Math.min(cursor.oldestTs, progress.oldestTs)
            : progress.oldestTs
          : cursor.oldestTs;
      const nextNewestTs =
        progress.newestTs !== null
          ? cursor.newestTs !== null
            ? Math.max(cursor.newestTs, progress.newestTs)
            : progress.newestTs
          : cursor.newestTs;

      store.spoolers[peerKey] = {
        epochId,
        covered: nextCovered,
        oldestTs: nextOldestTs,
        newestTs: nextNewestTs,
        hasOlder: progress.hasOlder,
        lastSyncAt: nowFn(),
      };
    }

    progress.phase = "done";
    notify();
    return { store, progress, aborted: false };
  } catch (err) {
    if (isAbortError(err)) {
      // Best-effort PAUSED ACK + preserve already-ingested knownHashes without marking unfetched seqs covered.
      try {
        const ackPlain = encodeMcspPageAck(nextReqTag(), McspAckFlag.Paused, 2, sessId, pageSeq, 0);
        await host.mcspSendReq(peerPub32, false, false, ackPlain);
      } catch {
        // Ignore on abort.
      }
      store.knownHashes = trimKnownHashes(store.knownHashes);
      progress.phase = "aborted";
      notify();
      return { store, progress, aborted: true };
    }
    throw err;
  }
}
