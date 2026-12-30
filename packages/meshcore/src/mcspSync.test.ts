import assert from "node:assert/strict";
import { describe, it } from "node:test";
import { ByteWriter, fromHex, toHex } from "./protocol/bytes.js";
import { channelHash, groupTextPayload } from "./protocol/group.js";
import {
  McrsSub,
  McspFlag,
  McspIngestStatus,
  McspPayloadType,
  McspStatus,
  decodeMcepMcspDecryptDmReply,
  mcspPktHash5Hex,
  type McepMcspDecryptDmReply,
  type McepMcspLiveHashesReply,
  type McepMcspPush,
  type McepMcspSendReply,
} from "./protocol/mcrs.js";
import {
  cloneMcspSyncStore,
  drainMcspLiveHashes,
  emptyMcspSyncStore,
  highestCovered,
  lowestCovered,
  mergeIntervals,
  runMcspDirectSync,
  type McspSyncHost,
  type McspSyncProgress,
} from "./mcspSync.js";
import type { MessageRecord, SessionState } from "./session.js";

const PEER_KEY = "aa".repeat(32);
const SELF_KEY = "11".repeat(32);
const CH0_SECRET = fromHex("00112233445566778899aabbccddeeff");

interface FakeRecord {
  seqId: number;
  ts: number;
  ptype: number;
  raw: Uint8Array;
  dmPlain?: { senderPrefix: string; text: string; ts: number };
}

function writeVarint(out: number[], v: number): void {
  let n = v >>> 0;
  while (n >= 0x80) {
    out.push((n & 0x7f) | 0x80);
    n >>>= 7;
  }
  out.push(n);
}

function readVarint(buf: Uint8Array, posRef: { pos: number }): number {
  let val = 0;
  let shift = 0;
  while (posRef.pos < buf.length) {
    const b = buf[posRef.pos++]!;
    val |= (b & 0x7f) << shift;
    if ((b & 0x80) === 0) return val >>> 0;
    shift += 7;
  }
  return val >>> 0;
}

function wrU16(buf: number[], v: number): void {
  buf.push(v & 0xff, (v >>> 8) & 0xff);
}

function wrU32(buf: number[], v: number): void {
  buf.push(v & 0xff, (v >>> 8) & 0xff, (v >>> 16) & 0xff, (v >>> 24) & 0xff);
}

function rdU16(buf: Uint8Array, off: number): number {
  return buf[off]! | (buf[off + 1]! << 8);
}

function rdU32(buf: Uint8Array, off: number): number {
  return (buf[off]! | (buf[off + 1]! << 8) | (buf[off + 2]! << 16) | (buf[off + 3]! << 24)) >>> 0;
}

function makeFakeHost(opts: {
  records: FakeRecord[];
  epochId?: number;
  nowSec: number;
  existingMessages?: MessageRecord[];
  liveHashes?: string[];
  rejectV23?: boolean;
  rejectV22?: boolean;
  onReq?: (flags: number, afterSeq: number, maxAgeS: number) => void;
}) {
  const epochId = opts.epochId ?? 7;
  const listeners = new Set<(push: McepMcspPush) => void>();
  const ingestedChannel: { channelIndex: number; ts: number; text: string }[] = [];
  const ingestedDm: { senderPrefix: string; ts: number; text: string }[] = [];
  const liveHashes = opts.liveHashes ?? [];
  const dmMap = new Map<string, { senderPrefix: string; text: string; ts: number }>();
  for (const r of opts.records) {
    if (r.ptype === McspPayloadType.TxtMsg && r.dmPlain) {
      dmMap.set(toHex(r.raw), r.dmPlain);
    }
  }

  let lastFragRec: FakeRecord | null = null;
  let reqCount = 0;
  const state = {
    self: { key: SELF_KEY, prefix: SELF_KEY.slice(0, 12), name: "Me" },
    channels: [{ index: 0, name: "#test", secret: toHex(CH0_SECRET) }],
    messages: opts.existingMessages ?? [],
  } as unknown as SessionState;

  const pushResp = (plain: number[]) => {
    const u8 = new Uint8Array(plain);
    queueMicrotask(() => {
      for (const cb of listeners) cb({ peerPub0: 0xaa, plain: u8 });
    });
  };

  const host: McspSyncHost = {
    getState: () => state,
    subscribeMcspPush: (cb) => {
      listeners.add(cb);
      return () => listeners.delete(cb);
    },
    mcspGetLiveHashes: async (sinceSeq): Promise<McepMcspLiveHashesReply> => {
      const headSeq = liveHashes.length;
      const start = sinceSeq > headSeq ? 0 : sinceSeq;
      const slice = liveHashes.slice(start, start + 32);
      return {
        truncated: sinceSeq > headSeq,
        hasMore: start + slice.length < headSeq,
        headSeq,
        firstSeq: start,
        hashes5: slice,
      };
    },
    mcspDecryptDm: async (rawDm): Promise<McepMcspDecryptDmReply> => {
      const found = dmMap.get(toHex(rawDm));
      const wire = found
        ? new ByteWriter()
            .u8(McrsSub.Mcsp)
            .u8(0x02)
            .u8(McspIngestStatus.Accepted)
            .bytes(fromHex(found.senderPrefix))
            .u8(0)
            .u32(found.ts)
            .bytes(new TextEncoder().encode(found.text))
            .toBytes()
        : new Uint8Array([McrsSub.Mcsp, 0x02, McspIngestStatus.NoKey]);
      const parsed = decodeMcepMcspDecryptDmReply(wire);
      if (!parsed) throw new Error("mcspDecryptDm: malformed test reply");
      return parsed;
    },
    ingestArchivedChannelMessage: async (channelIndex, timestamp, _txtType, text) => {
      ingestedChannel.push({ channelIndex, ts: timestamp, text });
      return true;
    },
    ingestArchivedDirectMessage: async (senderPrefix, _txtType, timestamp, text) => {
      // Exercise fromHex just like MeshSession.ingestArchivedDirectMessage does.
      ingestedDm.push({ senderPrefix: toHex(fromHex(senderPrefix)), ts: timestamp, text });
      return true;
    },
    mcspSendReq: async (_peerPub32, _useAnon, _forceFlood, mcspPlain): Promise<McepMcspSendReply> => {
      const reqTag = rdU32(mcspPlain, 0);
      const op = mcspPlain[4]!;
      if (op === 0x0c) {
        // MCSP_PAGE_ACK (fire and forget)
        return { flood: false, hops: 1, estTimeoutMs: 500 };
      }
      reqCount++;
      const flags = mcspPlain[6]!;
      const maxItems = mcspPlain[7]!;
      const sessId = rdU16(mcspPlain, 8);
      const pageSeq = rdU16(mcspPlain, 10);
      const reqEpoch = rdU32(mcspPlain, 12);
      const afterSeq = rdU32(mcspPlain, 16);
      const chCnt = mcspPlain[21]!;
      const fragWant = rdU16(mcspPlain, 22);
      let pos = 24 + chCnt;
      const hasAge = (flags & McspFlag.MaxAge) !== 0;
      const maxAgeS = hasAge ? rdU32(mcspPlain, pos) : 0;
      if (hasAge) pos += 4;

      opts.onReq?.(flags, afterSeq, maxAgeS);

      const header = (status: number, itemCnt: number, scanEnd: number, snapRem: number): number[] => {
        const out: number[] = [];
        wrU32(out, reqTag);
        out.push(0x8a, 2, status, itemCnt);
        wrU16(out, sessId);
        wrU16(out, pageSeq);
        wrU32(out, epochId);
        wrU32(out, scanEnd);
        wrU16(out, snapRem);
        return out;
      };

      if (opts.rejectV23 && (flags & (McspFlag.Reverse | McspFlag.MaxAge)) !== 0) {
        pushResp(header(McspStatus.BadReq, 0, afterSeq, 0));
        return { flood: false, hops: 1, estTimeoutMs: 500 };
      }
      if (opts.rejectV22 && (flags & McspFlag.IndexOnly) !== 0) {
        pushResp(header(McspStatus.BadReq, 0, afterSeq, 0));
        return { flood: false, hops: 1, estTimeoutMs: 500 };
      }
      if (reqEpoch !== 0 && reqEpoch !== epochId) {
        pushResp(header(McspStatus.StaleEpoch, 0, afterSeq, 0));
        return { flood: false, hops: 1, estTimeoutMs: 500 };
      }

      // RESUME_FRAG
      if ((flags & McspFlag.ResumeFrag) !== 0) {
        const rec = lastFragRec!;
        const chunk = rec.raw.subarray(fragWant, fragWant + 140);
        const isFinal = fragWant + chunk.length >= rec.raw.length;
        const out = header(McspStatus.FragData, 1, isFinal ? rec.seqId : afterSeq, 0);
        wrU32(out, rec.seqId);
        out.push(rec.ptype, rec.raw.length, fragWant, chunk.length, ...chunk);
        pushResp(out);
        return { flood: false, hops: 1, estTimeoutMs: 500 };
      }

      // REVERSE | INDEX_ONLY
      if ((flags & McspFlag.Reverse) !== 0 && (flags & McspFlag.IndexOnly) !== 0) {
        const maxSeqIncl = afterSeq === 0 ? Math.max(0, ...opts.records.map((r) => r.seqId)) : afterSeq - 1;
        const eligible = opts.records
          .filter((r) => r.seqId <= maxSeqIncl)
          .filter((r) => !hasAge || maxAgeS === 0 || r.ts + maxAgeS >= opts.nowSec)
          .sort((a, b) => b.seqId - a.seqId);
        if (eligible.length === 0) {
          const olderExists = opts.records.some((r) => r.seqId <= maxSeqIncl);
          pushResp(header(McspStatus.Empty, 0, olderExists ? Math.max(2, maxSeqIncl) : 0, 0));
          return { flood: false, hops: 1, estTimeoutMs: 500 };
        }
        const page = eligible.slice(0, Math.min(23, maxItems));
        const rem = eligible.length - page.length;
        const anchor = page[0]!.seqId;
        const scanEnd = page[page.length - 1]!.seqId;
        const out = header(McspStatus.IndexData, page.length, scanEnd, rem);
        wrU32(out, anchor);
        wrU32(out, page[0]!.ts);
        wrU32(out, page[page.length - 1]!.ts);
        let prev = anchor;
        for (const r of page) {
          writeVarint(out, prev - r.seqId);
          out.push(...fromHex(mcspPktHash5Hex(r.ptype, r.raw)));
          prev = r.seqId;
        }
        pushResp(out);
        return { flood: false, hops: 1, estTimeoutMs: 500 };
      }

      // Forward INDEX_ONLY (v2.2 fallback)
      if ((flags & McspFlag.IndexOnly) !== 0) {
        const eligible = opts.records.filter((r) => r.seqId > afterSeq).sort((a, b) => a.seqId - b.seqId);
        if (eligible.length === 0) {
          pushResp(header(McspStatus.Empty, 0, afterSeq, 0));
          return { flood: false, hops: 1, estTimeoutMs: 500 };
        }
        const page = eligible.slice(0, Math.min(25, maxItems));
        const scanEnd = page[page.length - 1]!.seqId;
        const out = header(McspStatus.IndexData, page.length, scanEnd, eligible.length - page.length);
        let prev = afterSeq;
        for (const r of page) {
          writeVarint(out, r.seqId - prev);
          out.push(...fromHex(mcspPktHash5Hex(r.ptype, r.raw)));
          prev = r.seqId;
        }
        pushResp(out);
        return { flood: false, hops: 1, estTimeoutMs: 500 };
      }

      // FETCH_LIST
      if ((flags & McspFlag.FetchList) !== 0) {
        const fcnt = mcspPlain[pos++]!;
        const pRef = { pos };
        const wanted: number[] = [];
        let prev = afterSeq;
        for (let i = 0; i < fcnt; i++) {
          prev += readVarint(mcspPlain, pRef);
          wanted.push(prev);
        }
        const matches = wanted
          .map((s) => opts.records.find((r) => r.seqId === s))
          .filter((r): r is FakeRecord => Boolean(r));
        if (matches.length === 0) {
          pushResp(header(McspStatus.Empty, 0, wanted[wanted.length - 1] ?? afterSeq, 0));
          return { flood: false, hops: 1, estTimeoutMs: 500 };
        }
        // If first record > 148B -> FRAG_DATA
        if (matches[0]!.raw.length > 148) {
          const rec = matches[0]!;
          lastFragRec = rec;
          const chunk = rec.raw.subarray(0, 140);
          const out = header(McspStatus.FragData, 1, afterSeq, matches.length - 1);
          wrU32(out, rec.seqId);
          out.push(rec.ptype, rec.raw.length, 0, chunk.length, ...chunk);
          pushResp(out);
          return { flood: false, hops: 1, estTimeoutMs: 500 };
        }
        const packed: FakeRecord[] = [];
        let bytes = 22;
        for (const m of matches) {
          if (bytes + 6 + m.raw.length > 176) break;
          packed.push(m);
          bytes += 6 + m.raw.length;
        }
        const scanEnd = packed[packed.length - 1]!.seqId;
        const out = header(McspStatus.OkData, packed.length, scanEnd, matches.length - packed.length);
        for (const m of packed) {
          wrU32(out, m.seqId);
          out.push(m.ptype, m.raw.length, ...m.raw);
        }
        pushResp(out);
        return { flood: false, hops: 1, estTimeoutMs: 500 };
      }

      // v2.1 forward OK_DATA fallback
      const eligible = opts.records.filter((r) => r.seqId > afterSeq).sort((a, b) => a.seqId - b.seqId);
      if (eligible.length === 0) {
        pushResp(header(McspStatus.Empty, 0, afterSeq, 0));
        return { flood: false, hops: 1, estTimeoutMs: 500 };
      }
      const packed: FakeRecord[] = [];
      let bytes = 22;
      for (const m of eligible) {
        if (bytes + 6 + m.raw.length > 176) break;
        packed.push(m);
        bytes += 6 + m.raw.length;
      }
      const scanEnd = packed[packed.length - 1]!.seqId;
      const out = header(McspStatus.OkData, packed.length, scanEnd, eligible.length - packed.length);
      for (const m of packed) {
        wrU32(out, m.seqId);
        out.push(m.ptype, m.raw.length, ...m.raw);
      }
      pushResp(out);
      return { flood: false, hops: 1, estTimeoutMs: 500 };
    },
  };

  return { host, ingestedChannel, ingestedDm, getReqCount: () => reqCount };
}

describe("MCSP v2.3 direct sync engine", () => {
  it("merges overlapping and adjacent covered intervals", () => {
    const merged = mergeIntervals([
      [10, 20],
      [1, 5],
      [6, 9],
      [15, 25],
      [30, 35],
    ]);
    assert.deepEqual(merged, [
      [1, 25],
      [30, 35],
    ]);
    assert.equal(lowestCovered(merged), 1);
    assert.equal(highestCovered(merged), 35);
  });

  it("cold-start reverse scan uses MAX_AGE=2h, skips retroactive known GRP_TXT, and only fetches missed items", async () => {
    const nowSec = 1770500000;
    const records: FakeRecord[] = [];
    // 10 old records (5h ago) — outside 2h cold-start window!
    for (let i = 1; i <= 10; i++) {
      const ts = nowSec - 5 * 3600 + i * 10;
      const raw = await groupTextPayload(CH0_SECRET, ts, "Alice", `old-${i}`);
      records.push({ seqId: i, ts, ptype: McspPayloadType.GrpTxt, raw });
    }
    // 5 recent records (10 min ago): 11..13 already in App DB, 14..15 missed!
    const existingMessages: MessageRecord[] = [];
    for (let i = 11; i <= 15; i++) {
      const ts = nowSec - 600 + i * 10;
      const text = `recent-${i}`;
      const raw = await groupTextPayload(CH0_SECRET, ts, "Alice", text);
      records.push({ seqId: i, ts, ptype: McspPayloadType.GrpTxt, raw });
      if (i <= 13) {
        existingMessages.push({
          id: `m-${i}`,
          conversation: "ch:0",
          direction: "in",
          text,
          sender: "Alice",
          senderPrefix: null,
          timestamp: ts,
          receivedAt: ts * 1000,
          snr: null,
          hops: null,
          txtType: 0,
          status: null,
          ackTag: null,
          roundTripMs: null,
          flood: null,
          attempt: 0,
          error: null,
          echoes: [],
          route: null,
          retryPlan: null,
        });
      }
    }

    const { host, ingestedChannel, getReqCount } = makeFakeHost({ records, nowSec, existingMessages });
    const res = await runMcspDirectSync(host, {
      peerKey: PEER_KEY,
      store: emptyMcspSyncStore(),
      now: () => nowSec * 1000,
      minTimeoutMs: 500,
      retryDelayMs: 10,
    });

    assert.equal(res.aborted, false);
    assert.equal(res.progress.proto, "v2.3");
    assert.equal(res.progress.scannedItems, 5);
    assert.equal(res.progress.skippedKnown, 3);
    assert.equal(res.progress.missingTotal, 2);
    assert.equal(res.progress.ingestedCount, 2);
    assert.equal(res.progress.hasOlder, true);
    assert.deepEqual(ingestedChannel.map((m) => m.text), ["Alice: recent-14", "Alice: recent-15"]);
    // Only 2 LoRa round-trips (1 reverse index + 1 fetch_list) instead of scanning all 15!
    assert.equal(getReqCount(), 2);
    assert.deepEqual(res.store.spoolers[PEER_KEY]?.covered, [[11, 15]]);

    // Now click "Older…" to pull the 5h-old records (1..10)!
    const resOlder = await runMcspDirectSync(host, {
      peerKey: PEER_KEY,
      mode: "older",
      store: res.store,
      now: () => nowSec * 1000,
      minTimeoutMs: 500,
      retryDelayMs: 10,
    });
    assert.equal(resOlder.progress.ingestedCount, 10);
    assert.deepEqual(resOlder.store.spoolers[PEER_KEY]?.covered, [[1, 15]]);
  });

  it("handles 180B FRAG_DATA + RESUME_FRAG and DM decrypt + Companion LIVE_HASHES dedup", async () => {
    const nowSec = 1770500000;
    const rawKnown = await groupTextPayload(CH0_SECRET, nowSec - 120, "Bob", "heard-live");
    const knownH5 = mcspPktHash5Hex(McspPayloadType.GrpTxt, rawKnown);

    const longDmRaw = new Uint8Array(180);
    longDmRaw[0] = 0x11; // matches SELF_KEY[0]
    for (let i = 1; i < 180; i++) longDmRaw[i] = (i * 7) & 0xff;

    const records: FakeRecord[] = [
      { seqId: 1, ts: nowSec - 120, ptype: McspPayloadType.GrpTxt, raw: rawKnown },
      {
        seqId: 2,
        ts: nowSec - 60,
        ptype: McspPayloadType.TxtMsg,
        raw: longDmRaw,
        dmPlain: { senderPrefix: "223344556677", text: "Long fragmented secret DM!", ts: nowSec - 60 },
      },
    ];

    const { host, ingestedChannel, ingestedDm } = makeFakeHost({
      records,
      nowSec,
      liveHashes: [knownH5],
    });

    const res = await runMcspDirectSync(host, {
      peerKey: PEER_KEY,
      store: emptyMcspSyncStore(),
      now: () => nowSec * 1000,
      minTimeoutMs: 500,
      retryDelayMs: 10,
    });

    assert.equal(res.store.liveHashSeq, 1);
    assert.equal(res.progress.skippedKnown, 1);
    assert.equal(res.progress.missingTotal, 1);
    assert.equal(res.progress.ingestedCount, 1);
    assert.equal(ingestedChannel.length, 0);
    assert.deepEqual(ingestedDm, [{ senderPrefix: "223344556677", ts: nowSec - 60, text: "Long fragmented secret DM!" }]);

    // Verify Companion reboot truncation in drainMcspLiveHashes
    const drained = await drainMcspLiveHashes(host, { ...cloneMcspSyncStore(res.store), liveHashSeq: 99 });
    assert.equal(drained.truncated, true);
    assert.equal(drained.store.liveHashSeq, 1);
  });

  it("falls back automatically v2.3 -> v2.2 -> v2.1 on BAD_REQ", async () => {
    const nowSec = 1770500000;
    const raw = await groupTextPayload(CH0_SECRET, nowSec - 30, "Carol", "legacy-repeater");
    const records: FakeRecord[] = [{ seqId: 1, ts: nowSec - 30, ptype: McspPayloadType.GrpTxt, raw }];

    const { host, ingestedChannel } = makeFakeHost({
      records,
      nowSec,
      rejectV23: true,
      rejectV22: true,
    });

    const res = await runMcspDirectSync(host, {
      peerKey: PEER_KEY,
      store: emptyMcspSyncStore(),
      now: () => nowSec * 1000,
      minTimeoutMs: 500,
      retryDelayMs: 10,
    });

    assert.equal(res.progress.proto, "v2.1");
    assert.equal(res.progress.ingestedCount, 1);
    assert.deepEqual(ingestedChannel.map((m) => m.text), ["Carol: legacy-repeater"]);
  });

  it("does not commit covered interval if aborted mid-fetch", async () => {
    const nowSec = 1770500000;
    const records: FakeRecord[] = [];
    for (let i = 1; i <= 4; i++) {
      const raw = await groupTextPayload(CH0_SECRET, nowSec - 60 + i, "Dan", `msg-${i}`);
      records.push({ seqId: i, ts: nowSec - 60 + i, ptype: McspPayloadType.GrpTxt, raw });
    }
    const ctrl = new AbortController();
    const { host } = makeFakeHost({ records, nowSec });
    const res = await runMcspDirectSync(host, {
      peerKey: PEER_KEY,
      store: emptyMcspSyncStore(),
      signal: ctrl.signal,
      now: () => nowSec * 1000,
      minTimeoutMs: 500,
      retryDelayMs: 10,
      onProgress: (p: McspSyncProgress) => {
        if (p.phase === "fetching") ctrl.abort();
      },
    });
    assert.equal(res.aborted, true);
    assert.equal(res.store.spoolers[PEER_KEY], undefined);
  });

  it("incremental auto sync stops at highestCovered seq", async () => {
    const nowSec = 1770500000;
    const records: FakeRecord[] = [];
    for (let i = 1; i <= 12; i++) {
      const raw = await groupTextPayload(CH0_SECRET, nowSec - 300 + i * 5, "Eve", `m-${i}`);
      records.push({ seqId: i, ts: nowSec - 300 + i * 5, ptype: McspPayloadType.GrpTxt, raw });
    }
    const initialStore = emptyMcspSyncStore();
    initialStore.spoolers[PEER_KEY] = {
      epochId: 7,
      covered: [[1, 10]],
      oldestTs: nowSec - 295,
      newestTs: nowSec - 250,
      hasOlder: false,
      lastSyncAt: (nowSec - 120) * 1000,
    };

    const { host, ingestedChannel } = makeFakeHost({ records, nowSec });
    const res = await runMcspDirectSync(host, {
      peerKey: PEER_KEY,
      mode: "auto",
      store: initialStore,
      now: () => nowSec * 1000,
      minTimeoutMs: 500,
      retryDelayMs: 10,
    });
    assert.equal(res.progress.scannedItems, 2);
    assert.equal(res.progress.ingestedCount, 2);
    assert.deepEqual(ingestedChannel.map((m) => m.text), ["Eve: m-11", "Eve: m-12"]);
    assert.deepEqual(res.store.spoolers[PEER_KEY]?.covered, [[1, 12]]);
  });
});
