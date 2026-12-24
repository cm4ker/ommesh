/**
 * A command/response client over a transport — state machine backed by Rust
 * `meshcore-session::client` (`WasmClient`) via WASM.
 *
 * The firmware handles one command at a time and answers in order, and it
 * interleaves pushes (codes 0x80 and up) whenever it likes. So: commands are
 * queued and sent one at a time; every response frame belongs to the command
 * in flight; every push goes to the push listeners. Some commands answer with
 * several frames (`getContacts` streams them), so a request carries a
 * streaming end marker and accept rule.
 *
 * A radio with Bluetooth and Wi-Fi at once (MeshCore 1.18) writes every answer
 * to every link, so another app on the other link sees ours and we see its. A
 * request that names the kinds of answer it takes leaves the others alone, and
 * they go to the stray listeners with the answers nobody here asked for.
 */

import * as wasm from "@meshnet/meshcore-wasm";
import { ByteReader, ByteWriter } from "./protocol/bytes.js";
import { ErrCode, errorName } from "./protocol/codes.js";
import * as cmd from "./protocol/commands.js";
import {
  decodeFrame,
  type Contact,
  type DeviceInfo,
  type Frame,
  type PushFrame,
  type ResponseFrame,
  type SelfInfo,
} from "./protocol/frames.js";
import { normalizeLppReadings } from "./protocol/lpp.js";
import {
  McrsSub,
  decodeMcepMcspDecryptDmReply,
  decodeMcepMcspLiveHashesReply,
  decodeMcepMcspSendReply,
  encodeMcepMcspDecryptDmChunks,
  encodeMcepMcspLiveHashesReq,
  encodeMcepMcspSendReq,
  encodeSendPeerDataBody,
  readMcrsInfo,
  readPeerDataFrame,
  readPeerDataSent,
  type McepMcspDecryptDmReply,
  type McepMcspLiveHashesReply,
  type McepMcspSendReply,
  type McrsInfo,
  type PeerDataFrame,
  type PeerDataSent,
} from "./protocol/mcrs.js";
import type { Transport } from "./transport.js";

export class MeshCoreError extends Error {
  constructor(
    readonly code: number,
    readonly command: string,
  ) {
    super(`${command}: ${errorName(code)}`);
    this.name = "MeshCoreError";
  }
}

/**
 * Whether the radio refused a send for want of a free packet. A companion has
 * sixteen for everything it receives, sends and passes on, and a busy air
 * keeps them queued; its "table full" to a send means that. An anonymous
 * request says the same when the contacts are full, so it is left out.
 */
export function noRoom(error: unknown): error is MeshCoreError {
  return error instanceof MeshCoreError && error.code === ErrCode.TableFull && error.command.startsWith("send") && error.command !== "sendAnonReq";
}

export class TransportClosedError extends Error {
  constructor(reason: Error | null) {
    super(reason ? `link closed: ${reason.message}` : "link closed");
    this.name = "TransportClosedError";
  }
}

export class TimeoutError extends Error {
  constructor(command: string, ms: number) {
    super(`${command}: no answer in ${ms} ms`);
    this.name = "TimeoutError";
  }
}

/**
 * Another app on the same radio asked at the same moment: the answer that came
 * may have been that app's, or that app cut it short.
 */
export class OverlapError extends Error {
  constructor(command: string) {
    super(`${command}: another app on the radio asked at the same time`);
    this.name = "OverlapError";
  }
}

export interface ClientOptions {
  /** How long a command may go unanswered. Streaming answers restart it per frame. */
  timeoutMs?: number;
  /** How long a command that rewrites the radio's contacts file may go unanswered. */
  savingTimeoutMs?: number;
  /** Every frame in either direction, for a log pane. */
  trace?: (direction: "in" | "out", bytes: Uint8Array, frame?: Frame) => void;
  /** The clock a stray answer is dated by, milliseconds. */
  now?: () => number;
  /** The longest pause before a contact list read another app got in the way of is asked again. */
  retryPauseMs?: number;
}

/** The answers that carry a message from the radio's queue, and the one that says it is empty. */
const SYNC_ANSWERS: ResponseFrame["kind"][] = ["contactMessage", "channelMessage", "channelData", "noMoreMessages"];

/**
 * Some firmware (Smart UI 0.05 on a Heltec) writes its whole contacts file to
 * flash before it answers a command that changes a contact, and 350 contacts on
 * SPIFFS can take longer than the usual wait. An answer that comes after the
 * wait goes to the next command instead: a status request was once answered by
 * a forgotten route's "ok" (#78). The radio core on phones waits as long.
 */
const SAVING_TIMEOUT_MS = 30_000;

/** How many times the contact list is asked for while another app keeps reading it too. */
const CONTACT_READS = 4;

export interface TextSendResult {
  /** Whether the packet went out as a flood (no known route) or direct. */
  flood: boolean;
  /** Matches a later `sendConfirmed` push. Zero when no ack is expected. */
  ackTag: number;
  /** The firmware's guess at how long the ack will take. */
  estTimeoutMs: number;
}

export type MessageFrame = Extract<ResponseFrame, { kind: "contactMessage" | "channelMessage" | "channelData" }>;

export type AcceptRule =
  | { kind: "any" }
  | { kind: "contactsStream" }
  | { kind: "sentAckTag"; value: number }
  | { kind: "contactKey"; value: Uint8Array }
  | { kind: "channelIndex"; value: number }
  | { kind: "mcrsSub"; value: number };

interface WasmRequestSpec {
  name: string;
  bytes: Uint8Array;
  expect?: ResponseFrame["kind"][];
  accepts?: AcceptRule;
  cutBy?: ResponseFrame["kind"][];
  streamUntil?: ResponseFrame["kind"];
  timeoutMs?: number;
  fireAndForget?: boolean;
  answerless?: boolean;
}

type WasmClientError =
  | { kind: "meshCore"; code: number; command: string; message: string }
  | { kind: "timeout"; command: string; millis: number }
  | { kind: "transportClosed"; reason: string | null }
  | { kind: "overlap"; command: string }
  | { kind: "protocol"; message: string };

type WasmClientEffect =
  | { effect: "sendFrame"; id: number; bytes: number[] | Uint8Array }
  | { effect: "setTimer"; id: number; generation: number; millis: number }
  | { effect: "cancelTimer"; id: number; generation: number }
  | { effect: "push"; frame: PushFrame }
  | { effect: "stray"; frame: ResponseFrame; late: boolean }
  | { effect: "refused"; command: string; code: number }
  | { effect: "completed"; id: number; frames: ResponseFrame[] }
  | { effect: "failed"; id: number; error: WasmClientError }
  | { effect: "closed"; reason: string | null };

interface WasmEnqueueOut {
  id: number;
  effects: WasmClientEffect[];
}

/** Distinguish the local FIFO from a write that may already have reached the radio. */
export interface TrackedText {
  token: number;
  started: boolean;
  ackTag?: number;
}

interface PendingPromise {
  tracked?: TrackedText;
  resolve: (frames: ResponseFrame[]) => void;
  reject: (error: Error) => void;
  writeError?: Error;
}

function u8(v: unknown): Uint8Array {
  return v instanceof Uint8Array ? v : new Uint8Array(v as number[]);
}

function u8Opt(v: unknown): Uint8Array | null {
  return v == null ? null : u8(v);
}

function normContact(c: Contact): Contact {
  c.publicKey = u8(c.publicKey);
  c.outPath = u8(c.outPath);
  return c;
}

function normalizeFrame<T extends Frame>(f: T): T {
  switch (f.kind) {
    case "contact":
    case "newAdvert":
      normContact(f.contact);
      break;
    case "selfInfo":
      f.info.publicKey = u8(f.info.publicKey);
      break;
    case "contactMessage":
      f.senderPrefix = u8(f.senderPrefix);
      f.signerPrefix = u8Opt(f.signerPrefix);
      break;
    case "channelData":
      f.data = u8(f.data);
      break;
    case "exportContact":
      f.advert = u8(f.advert);
      break;
    case "privateKey":
      f.key = u8(f.key);
      break;
    case "channelInfo":
      f.secret = u8(f.secret);
      break;
    case "signature":
      f.signature = u8(f.signature);
      break;
    case "advertPath":
      f.path = u8(f.path);
      break;
    case "defaultFloodScope":
      f.key = u8Opt(f.key);
      break;
    case "mcrs":
    case "mcrsPush":
    case "rawData":
    case "controlData":
      f.payload = u8(f.payload);
      break;
    case "advert":
    case "pathUpdated":
    case "contactDeleted":
      f.publicKey = u8(f.publicKey);
      break;
    case "loginSuccess":
    case "loginFail":
      f.prefix = u8(f.prefix);
      break;
    case "statusResponse":
      f.prefix = u8(f.prefix);
      f.raw = u8(f.raw);
      break;
    case "logRxData":
    case "unknown":
      f.raw = u8(f.raw);
      break;
    case "traceData":
      f.hashes = u8(f.hashes);
      break;
    case "telemetryResponse":
      f.prefix = u8(f.prefix);
      f.raw = u8(f.raw);
      f.readings = normalizeLppReadings(f.readings);
      break;
    case "binaryResponse":
      f.data = u8(f.data);
      break;
    case "pathDiscoveryResponse":
      f.prefix = u8(f.prefix);
      f.outPath = u8(f.outPath);
      f.inPath = u8(f.inPath);
      break;
    case "mirror":
      f.command = u8(f.command);
      f.answer = u8(f.answer);
      break;
    case "peerEntry":
      f.value = u8(f.value);
      break;
  }
  return f;
}

export class MeshCoreClient {
  private wasm: wasm.WasmClient | null;
  private pending = new Map<number, PendingPromise>();
  private timers = new Map<number, { generation: number; handle: ReturnType<typeof setTimeout> }>();
  private pushListeners = new Set<(frame: PushFrame) => void>();
  private strayListeners = new Set<(frame: ResponseFrame, late: boolean) => void>();
  private closeListeners = new Set<(reason: Error | null) => void>();
  private refusedListeners = new Set<(error: MeshCoreError) => void>();
  private closedWith: Error | null | undefined;
  private readonly savingTimeoutMs: number;
  private readonly trace: ClientOptions["trace"];
  private readonly now: () => number;
  private readonly retryPauseMs: number;
  private readonly unsubscribe: (() => void)[] = [];

  constructor(readonly transport: Transport, options: ClientOptions = {}) {
    const timeoutMs = options.timeoutMs ?? 8000;
    this.savingTimeoutMs = options.savingTimeoutMs ?? Math.max(SAVING_TIMEOUT_MS, timeoutMs);
    this.trace = options.trace;
    this.now = options.now ?? Date.now;
    this.retryPauseMs = options.retryPauseMs ?? 1000;
    this.wasm = new wasm.WasmClient(this.now(), timeoutMs, this.savingTimeoutMs);
    this.unsubscribe.push(transport.onFrame((bytes) => this.onBytes(bytes)));
    this.unsubscribe.push(transport.onClose((reason) => this.onClosed(reason)));
  }

  get isClosed(): boolean {
    return this.closedWith !== undefined || !this.wasm || this.wasm.isClosed;
  }

  /** Includes local radio commands as well as requests waiting in the command queue. */
  get isBusy(): boolean {
    return this.wasm ? this.wasm.isBusy : false;
  }

  onPush(listener: (frame: PushFrame) => void): () => void {
    this.pushListeners.add(listener);
    return () => this.pushListeners.delete(listener);
  }

  /**
   * An answer no command here is waiting for: another app's, on a radio that
   * answers every link, or `late`, when it may be a late answer to one of ours.
   */
  onStray(listener: (frame: ResponseFrame, late: boolean) => void): () => void {
    this.strayListeners.add(listener);
    return () => this.strayListeners.delete(listener);
  }

  onClose(listener: (reason: Error | null) => void): () => void {
    if (this.closedWith !== undefined) {
      listener(this.closedWith);
      return () => {};
    }
    this.closeListeners.add(listener);
    return () => this.closeListeners.delete(listener);
  }

  /** A command the radio refused, heard before its caller hears it. */
  onRefused(listener: (error: MeshCoreError) => void): () => void {
    this.refusedListeners.add(listener);
    return () => this.refusedListeners.delete(listener);
  }

  async close(): Promise<void> {
    await this.transport.close();
  }

  // ---- the request machinery ----

  private onBytes(bytes: Uint8Array): void {
    if (this.trace) {
      this.trace("in", bytes, decodeFrame(bytes));
    }
    if (!this.wasm) return;
    const effects = this.wasm.onFrame(bytes, this.now()) as WasmClientEffect[];
    this.applyEffects(effects);
  }

  /** Resolves when a stray answer of this kind comes, or after `ms`. */
  private strayOf(kind: ResponseFrame["kind"], ms: number): Promise<void> {
    return new Promise((resolve) => {
      const done = () => {
        clearTimeout(timer);
        off();
        resolve();
      };
      const timer = setTimeout(done, ms);
      const off = this.onStray((frame) => {
        if (frame.kind === kind) done();
      });
    });
  }

  private clearAllTimers(): void {
    for (const { handle } of this.timers.values()) clearTimeout(handle);
    this.timers.clear();
  }

  private onClosed(reason: Error | null): void {
    if (this.closedWith !== undefined) return;
    this.closedWith = reason;
    for (const off of this.unsubscribe) off();
    this.unsubscribe.length = 0;
    this.clearAllTimers();
    const wasmClient = this.wasm;
    this.wasm = null;
    if (!wasmClient) return;
    let effects: WasmClientEffect[];
    try {
      effects = wasmClient.onClose(reason ? reason.message : null) as WasmClientEffect[];
    } finally {
      wasmClient.free();
    }
    this.applyEffects(effects);
  }

  private toError(error: WasmClientError, writeError?: Error): Error {
    switch (error.kind) {
      case "meshCore":
        return new MeshCoreError(error.code, error.command);
      case "timeout":
        return new TimeoutError(error.command, error.millis);
      case "transportClosed":
        return new TransportClosedError(
          this.closedWith !== undefined ? this.closedWith : error.reason ? new Error(error.reason) : null,
        );
      case "overlap":
        return new OverlapError(error.command);
      case "protocol":
        return writeError ?? new Error(error.message);
    }
  }

  private applyEffects(effects: WasmClientEffect[]): void {
    for (const effect of effects) {
      switch (effect.effect) {
        case "sendFrame": {
          if (this.closedWith !== undefined || !this.wasm) break;
          const frameBytes = u8(effect.bytes);
          const id = effect.id;
          const tracked = this.pending.get(id)?.tracked;
          if (tracked) tracked.started = true;
          this.trace?.("out", frameBytes);
          this.transport.send(frameBytes).then(
            () => {
              if (!this.wasm) return;
              const next = this.wasm.onWriteDone(id) as WasmClientEffect[];
              this.applyEffects(next);
            },
            (error: unknown) => {
              if (!this.wasm) return;
              const err = error instanceof Error ? error : new Error(String(error));
              const pending = this.pending.get(id);
              if (pending) pending.writeError = err;
              const next = this.wasm.onWriteError(id, err.message) as WasmClientEffect[];
              this.applyEffects(next);
            },
          );
          break;
        }
        case "setTimer": {
          if (this.closedWith !== undefined || !this.wasm) break;
          const existing = this.timers.get(effect.id);
          if (existing) clearTimeout(existing.handle);
          const { id, generation, millis } = effect;
          const handle = setTimeout(() => {
            const current = this.timers.get(id);
            if (!current || current.generation !== generation) return;
            this.timers.delete(id);
            if (!this.wasm) return;
            const next = this.wasm.onTimeout(id, generation, this.now()) as WasmClientEffect[];
            this.applyEffects(next);
          }, millis);
          this.timers.set(id, { generation, handle });
          break;
        }
        case "cancelTimer": {
          const existing = this.timers.get(effect.id);
          if (existing && existing.generation === effect.generation) {
            clearTimeout(existing.handle);
            this.timers.delete(effect.id);
          }
          break;
        }
        case "push": {
          const frame = normalizeFrame(effect.frame);
          for (const listener of this.pushListeners) {
            try {
              listener(frame);
            } catch (error) {
              console.error("push listener threw", error);
            }
          }
          break;
        }
        case "stray": {
          const frame = normalizeFrame(effect.frame);
          for (const listener of this.strayListeners) {
            try {
              listener(frame, effect.late);
            } catch (error) {
              console.error("stray listener threw", error);
            }
          }
          break;
        }
        case "refused": {
          const error = new MeshCoreError(effect.code, effect.command);
          for (const listener of this.refusedListeners) {
            try {
              listener(error);
            } catch (failure) {
              console.error("refused listener threw", failure);
            }
          }
          break;
        }
        case "completed": {
          const pending = this.pending.get(effect.id);
          if (!pending) break;
          this.pending.delete(effect.id);
          const frames = effect.frames.map((frame) => normalizeFrame(frame));
          // A push can follow SENT in the same read, before the promise resumes.
          if (pending.tracked && frames[0]?.kind === "sent") pending.tracked.ackTag = frames[0].ackTag;
          pending.resolve(frames);
          break;
        }
        case "failed": {
          const pending = this.pending.get(effect.id);
          if (!pending) break;
          this.pending.delete(effect.id);
          pending.reject(this.toError(effect.error, pending.writeError));
          break;
        }
        case "closed": {
          const reason = this.closedWith !== undefined ? this.closedWith : effect.reason ? new Error(effect.reason) : null;
          for (const listener of this.closeListeners) {
            try {
              listener(reason);
            } catch (error) {
              console.error("close listener threw", error);
            }
          }
          break;
        }
      }
    }
  }

  private enqueueSpec(spec: WasmRequestSpec, tracked?: TrackedText): Promise<ResponseFrame[]> {
    if (this.closedWith !== undefined || !this.wasm) {
      return Promise.reject(new TransportClosedError(this.closedWith ?? null));
    }
    return new Promise((resolve, reject) => {
      if (tracked) {
        const body = new ByteWriter().u32(tracked.token).bytes(spec.bytes).toBytes();
        spec = { ...spec, bytes: cmd.mcrsCommand(McrsSub.TxQueueSend, body) };
      }
      const { id, effects } = this.wasm!.enqueue(spec, this.now()) as WasmEnqueueOut;
      this.pending.set(id, { resolve, reject, ...(tracked ? { tracked } : {}) });
      this.applyEffects(effects);
    });
  }

  /** Sends a command and resolves with every response frame it produced. */
  request(
    name: string,
    bytes: Uint8Array,
    options: {
      expect?: ResponseFrame["kind"][];
      accepts?: AcceptRule;
      cutBy?: ResponseFrame["kind"][];
      streamUntil?: ResponseFrame["kind"];
      timeoutMs?: number;
      fireAndForget?: boolean;
      answerless?: boolean;
    } = {},
  ): Promise<ResponseFrame[]> {
    const raw = options as { complete?: unknown; accepts?: unknown };
    if (typeof raw.complete === "function") {
      return Promise.reject(new TypeError("request: callback option 'complete' is not supported; use 'streamUntil'"));
    }
    if (typeof raw.accepts === "function") {
      return Promise.reject(new TypeError("request: callback option 'accepts' is not supported; pass an AcceptRule"));
    }
    return this.enqueueSpec({
      name,
      bytes,
      ...(options.expect ? { expect: options.expect } : {}),
      ...(options.accepts ? { accepts: options.accepts } : {}),
      ...(options.cutBy ? { cutBy: options.cutBy } : {}),
      ...(options.streamUntil ? { streamUntil: options.streamUntil } : {}),
      ...(options.timeoutMs !== undefined ? { timeoutMs: options.timeoutMs } : {}),
      ...(options.fireAndForget !== undefined ? { fireAndForget: options.fireAndForget } : {}),
      ...(options.answerless !== undefined ? { answerless: options.answerless } : {}),
    });
  }

  private async one<K extends ResponseFrame["kind"]>(
    name: string,
    bytes: Uint8Array,
    kind: K,
    timeoutMs?: number,
  ): Promise<Extract<ResponseFrame, { kind: K }>> {
    const frames = await this.enqueueSpec({
      name,
      bytes,
      expect: [kind],
      ...(timeoutMs !== undefined ? { timeoutMs } : {}),
    });
    const frame = frames[0];
    if (!frame || frame.kind !== kind) {
      throw new Error(`${name}: expected ${kind}, got ${frame?.kind ?? "nothing"}`);
    }
    return frame as Extract<ResponseFrame, { kind: K }>;
  }

  private async ok(name: string, bytes: Uint8Array, timeoutMs?: number): Promise<void> {
    await this.one(name, bytes, "ok", timeoutMs);
  }

  // ---- the commands, typed ----

  /**
   * A frame for the other app sharing the radio through the phone (`peer.ts`).
   * The phone's relay takes it and answers nothing; it waits its turn behind
   * the commands before it all the same, since a link writes one frame at a time.
   */
  async tell(bytes: Uint8Array): Promise<void> {
    await this.enqueueSpec({ name: "tell", bytes, answerless: true });
  }

  deviceQuery(): Promise<DeviceInfo> {
    return this.one("deviceQuery", cmd.deviceQuery(), "deviceInfo").then((f) => f.info);
  }

  async appStart(appName: string): Promise<SelfInfo> {
    const { info } = await this.one("appStart", cmd.appStart(appName), "selfInfo");
    return info;
  }

  /**
   * Streams the radio's contacts. With `since`, only those modified after it;
   * `mostRecentLastMod` is the cursor for the next call.
   *
   * Another app on the radio's other link may read them at the same moment.
   * The radio reads out one list at a time and refuses the second, both apps
   * hear both answers, and neither can tell whose list came, which matters when
   * the two asked for changes since different times. So each asks again a
   * random moment later, which takes two apps asking in step out of step.
   */
  async getContacts(since?: number): Promise<{ total: number; contacts: Contact[]; mostRecentLastMod: number }> {
    for (let attempt = 1; ; attempt++) {
      try {
        return await this.readContacts(since);
      } catch (error) {
        const busy = error instanceof MeshCoreError && error.code === ErrCode.BadState;
        if (!(busy || error instanceof OverlapError) || attempt >= CONTACT_READS) throw error;
        // The other app's list is still coming out.
        if (busy) await this.strayOf("endOfContacts", 20000);
        await new Promise((resolve) => setTimeout(resolve, Math.random() * this.retryPauseMs));
      }
    }
  }

  private async readContacts(since?: number): Promise<{ total: number; contacts: Contact[]; mostRecentLastMod: number }> {
    const frames = await this.enqueueSpec({
      name: "getContacts",
      bytes: cmd.getContacts(since),
      expect: ["contactsStart", "contact", "endOfContacts"],
      // The end of another app's list, read just before, is not this one's.
      accepts: { kind: "contactsStream" },
      // Another app starting on the radio stops the list it is reading out.
      cutBy: ["selfInfo"],
      streamUntil: "endOfContacts",
      // A hundred contacts over BLE, paced by the firmware's write-busy check.
      timeoutMs: 20000,
    });
    let total = 0;
    let mostRecentLastMod = 0;
    const contacts: Contact[] = [];
    for (const frame of frames) {
      if (frame.kind === "contactsStart") total = frame.count;
      else if (frame.kind === "contact") contacts.push(frame.contact);
      else if (frame.kind === "endOfContacts") mostRecentLastMod = frame.mostRecentLastMod;
    }
    return { total, contacts, mostRecentLastMod };
  }

  async sendTextMessage(
    recipientPrefix: Uint8Array,
    text: string,
    options: Parameters<typeof cmd.sendTextMessage>[2] = {},
    tracked?: TrackedText,
  ): Promise<TextSendResult> {
    const bytes = cmd.sendTextMessage(recipientPrefix, text, options);
    const tag = this.wasm ? (this.wasm.textTag(bytes) ?? null) : null;
    return this.sent("sendTextMessage", bytes, tag, tracked);
  }

  /** Its `ackTag` is always zero: the answer is a `CliData` message, not an ack. */
  async sendCliCommand(recipientPrefix: Uint8Array, text: string, timestamp?: number): Promise<TextSendResult> {
    return this.sent("sendCliCommand", cmd.sendCliCommand(recipientPrefix, text, timestamp), 0);
  }

  /**
   * A send whose `sent` answer carries the tag given, when this side can work
   * it out, so that another app's send at the same moment is not taken for it.
   * `WasmClient` applies the tag check only while another app's answers are
   * heard and not behind a phone relay.
   */
  private async sent(name: string, bytes: Uint8Array, tag: number | null, tracked?: TrackedText): Promise<TextSendResult> {
    const [f] = await this.enqueueSpec({
      name,
      bytes,
      expect: ["sent"],
      ...(tag !== null ? { accepts: { kind: "sentAckTag", value: tag >>> 0 } } : {}),
    }, tracked);
    if (f?.kind !== "sent") throw new Error(`${name}: expected sent, got ${f?.kind ?? "nothing"}`);
    return { flood: f.flood, ackTag: f.ackTag, estTimeoutMs: f.estTimeoutMs };
  }

  sendChannelTextMessage(
    channelIndex: number,
    text: string,
    options: Parameters<typeof cmd.sendChannelTextMessage>[2] = {},
    tracked?: TrackedText,
  ): Promise<void> {
    const bytes = cmd.sendChannelTextMessage(channelIndex, text, options);
    return this.enqueueSpec({ name: "sendChannelTextMessage", bytes, expect: ["ok"] }, tracked).then(() => undefined);
  }

  /** Queue60 v1 shares the subcommand with older queries. Never trust another sender's reply. */
  async txQueueStatus(token: number): Promise<number | null> {
    const body = new ByteWriter().u8(1).u8(0).u32(token).toBytes();
    const payload = await this.mcrs(McrsSub.TxQueue, body);
    if (payload.length !== 8) return null;
    const r = new ByteReader(payload);
    if (r.u8() !== McrsSub.TxQueue || r.u8() !== 1 || r.u8() !== 0 || r.u32() !== token) return null;
    return r.u8();
  }

  /** The next queued message, or null when the radio's queue is empty. */
  async syncNextMessage(): Promise<MessageFrame | null> {
    const frames = await this.enqueueSpec({ name: "syncNextMessage", bytes: cmd.syncNextMessage(), expect: SYNC_ANSWERS });
    const frame = frames[0];
    if (!frame || frame.kind === "noMoreMessages") return null;
    if (frame.kind === "contactMessage" || frame.kind === "channelMessage" || frame.kind === "channelData") {
      return frame;
    }
    throw new Error(`syncNextMessage: unexpected ${frame.kind}`);
  }

  getDeviceTime(): Promise<number> {
    return this.one("getDeviceTime", cmd.getDeviceTime(), "currTime").then((f) => f.time);
  }

  setDeviceTime(unixSeconds?: number): Promise<void> {
    return this.ok("setDeviceTime", cmd.setDeviceTime(unixSeconds));
  }

  sendSelfAdvert(flood = false): Promise<void> {
    return this.ok("sendSelfAdvert", cmd.sendSelfAdvert(flood));
  }

  setAdvertName(name: string): Promise<void> {
    return this.ok("setAdvertName", cmd.setAdvertName(name));
  }

  setAdvertLatLon(lat: number, lon: number): Promise<void> {
    return this.ok("setAdvertLatLon", cmd.setAdvertLatLon(lat, lon));
  }

  addUpdateContact(contact: cmd.ContactRecordInput): Promise<void> {
    return this.ok("addUpdateContact", cmd.addUpdateContact(contact), this.savingTimeoutMs);
  }

  removeContact(publicKey: Uint8Array): Promise<void> {
    return this.ok("removeContact", cmd.removeContact(publicKey), this.savingTimeoutMs);
  }

  resetPath(publicKey: Uint8Array): Promise<void> {
    return this.ok("resetPath", cmd.resetPath(publicKey), this.savingTimeoutMs);
  }

  shareContact(publicKey: Uint8Array): Promise<void> {
    return this.ok("shareContact", cmd.shareContact(publicKey));
  }

  async getContactByKey(publicKey: Uint8Array): Promise<Contact> {
    const [frame] = await this.enqueueSpec({
      name: "getContactByKey",
      bytes: cmd.getContactByKey(publicKey),
      expect: ["contact"],
      accepts: { kind: "contactKey", value: publicKey },
    });
    if (frame?.kind !== "contact") throw new Error(`getContactByKey: expected contact, got ${frame?.kind ?? "nothing"}`);
    return frame.contact;
  }

  exportContact(publicKey?: Uint8Array): Promise<Uint8Array> {
    return this.one("exportContact", cmd.exportContact(publicKey), "exportContact").then((f) => f.advert);
  }

  importContact(advert: Uint8Array): Promise<void> {
    return this.ok("importContact", cmd.importContact(advert));
  }

  /** Resolves once the command is written; the radio reboots without answering. */
  reboot(): Promise<void> {
    return this.enqueueSpec({ name: "reboot", bytes: cmd.reboot(), fireAndForget: true, timeoutMs: 1500 }).then(() => undefined);
  }

  factoryReset(): Promise<void> {
    return this.enqueueSpec({ name: "factoryReset", bytes: cmd.factoryReset(), fireAndForget: true, timeoutMs: 3000 }).then(
      () => undefined,
    );
  }

  getBattAndStorage(): Promise<{ batteryMv: number; storageUsedKb: number; storageTotalKb: number }> {
    return this.one("getBattAndStorage", cmd.getBattAndStorage(), "battAndStorage");
  }

  setRadioParams(params: cmd.RadioParams): Promise<void> {
    return this.ok("setRadioParams", cmd.setRadioParams(params));
  }

  setRadioTxPower(dbm: number): Promise<void> {
    return this.ok("setRadioTxPower", cmd.setRadioTxPower(dbm));
  }

  getTuningParams(): Promise<{ rxDelayBase: number; airtimeFactor: number }> {
    return this.one("getTuningParams", cmd.getTuningParams(), "tuningParams");
  }

  setTuningParams(rxDelayBase: number, airtimeFactor: number): Promise<void> {
    return this.ok("setTuningParams", cmd.setTuningParams(rxDelayBase, airtimeFactor));
  }

  setOtherParams(params: cmd.OtherParams): Promise<void> {
    return this.ok("setOtherParams", cmd.setOtherParams(params));
  }

  setPathHashMode(mode: number): Promise<void> {
    return this.ok("setPathHashMode", cmd.setPathHashMode(mode));
  }

  async getChannel(index: number): Promise<{ index: number; name: string; secret: Uint8Array }> {
    const [frame] = await this.enqueueSpec({
      name: "getChannel",
      bytes: cmd.getChannel(index),
      expect: ["channelInfo"],
      accepts: { kind: "channelIndex", value: index },
    });
    if (frame?.kind !== "channelInfo") throw new Error(`getChannel: expected channelInfo, got ${frame?.kind ?? "nothing"}`);
    return frame;
  }

  setChannel(index: number, name: string, secret: Uint8Array): Promise<void> {
    return this.ok("setChannel", cmd.setChannel(index, name, secret));
  }

  /** The radio tags a sign-in with the first four bytes of the key it goes to. */
  sendLogin(publicKey: Uint8Array, password: string): Promise<TextSendResult> {
    const tag = new DataView(publicKey.buffer, publicKey.byteOffset, 4).getUint32(0, true);
    return this.sent("sendLogin", cmd.sendLogin(publicKey, password), tag);
  }

  logout(publicKey: Uint8Array): Promise<void> {
    return this.ok("logout", cmd.logout(publicKey));
  }

  async hasConnection(publicKey: Uint8Array): Promise<boolean> {
    try {
      await this.ok("hasConnection", cmd.hasConnection(publicKey));
      return true;
    } catch (error) {
      if (error instanceof MeshCoreError) return false;
      throw error;
    }
  }

  sendStatusReq(publicKey: Uint8Array): Promise<TextSendResult> {
    return this.one("sendStatusReq", cmd.sendStatusReq(publicKey), "sent");
  }

  /** For a contact, answered with `sent` then a `telemetryResponse` push; for self, only the push. */
  async sendTelemetryReq(publicKey?: Uint8Array): Promise<TextSendResult | null> {
    if (!publicKey) {
      await this.enqueueSpec({ name: "sendTelemetryReq", bytes: cmd.sendTelemetryReq(), fireAndForget: true, timeoutMs: 300 });
      return null;
    }
    return this.one("sendTelemetryReq", cmd.sendTelemetryReq(publicKey), "sent");
  }

  sendBinaryReq(publicKey: Uint8Array, request: Uint8Array): Promise<TextSendResult> {
    return this.one("sendBinaryReq", cmd.sendBinaryReq(publicKey, request), "sent");
  }

  sendAnonReq(publicKey: Uint8Array, request: Uint8Array): Promise<TextSendResult> {
    return this.one("sendAnonReq", cmd.sendAnonReq(publicKey, request), "sent");
  }

  /** The region floods are marked with until the radio restarts; null goes back to the one it keeps. */
  setFloodScope(regionKey: Uint8Array | null): Promise<void> {
    return this.ok("setFloodScope", cmd.setFloodScope(regionKey));
  }

  /** Floods without a region until `setFloodScope` (protocol 12). */
  setFloodUnscoped(): Promise<void> {
    return this.ok("setFloodUnscoped", cmd.setFloodUnscoped());
  }

  setDefaultFloodScope(region: { name: string; key: Uint8Array } | null): Promise<void> {
    return this.ok("setDefaultFloodScope", cmd.setDefaultFloodScope(region));
  }

  /** The region the radio keeps (protocol 11), or null when it keeps none. */
  async getDefaultFloodScope(): Promise<{ name: string; key: Uint8Array } | null> {
    const f = await this.one("getDefaultFloodScope", cmd.getDefaultFloodScope(), "defaultFloodScope");
    return f.name && f.key ? { name: f.name, key: f.key } : null;
  }

  sendTracePath(tag: number, auth: number, flags: number, path: Uint8Array): Promise<TextSendResult> {
    return this.sent("sendTracePath", cmd.sendTracePath(tag, auth, flags, path), tag >>> 0);
  }

  sendPathDiscoveryReq(publicKey: Uint8Array): Promise<TextSendResult> {
    return this.one("sendPathDiscoveryReq", cmd.sendPathDiscoveryReq(publicKey), "sent");
  }

  async getStats(type: number): Promise<Extract<ResponseFrame, { kind: "statsCore" | "statsRadio" | "statsPackets" }>> {
    const kind = (["statsCore", "statsRadio", "statsPackets"] as const)[type];
    const frames = await this.enqueueSpec({
      name: "getStats",
      bytes: cmd.getStats(type),
      expect: kind ? [kind] : ["statsCore", "statsRadio", "statsPackets"],
    });
    const frame = frames[0];
    if (frame && (frame.kind === "statsCore" || frame.kind === "statsRadio" || frame.kind === "statsPackets")) {
      return frame;
    }
    throw new Error(`getStats: unexpected ${frame?.kind ?? "nothing"}`);
  }

  getAdvertPath(publicKey: Uint8Array): Promise<{ receivedAt: number; pathLen: number; path: Uint8Array }> {
    return this.one("getAdvertPath", cmd.getAdvertPath(publicKey), "advertPath");
  }

  setDevicePin(pin: number): Promise<void> {
    return this.ok("setDevicePin", cmd.setDevicePin(pin));
  }

  getCustomVars(): Promise<Record<string, string>> {
    return this.one("getCustomVars", cmd.getCustomVars(), "customVars").then((f) => f.vars);
  }

  setCustomVar(name: string, value: string): Promise<void> {
    return this.ok("setCustomVar", cmd.setCustomVar(name, value));
  }

  /** The radio's private key, 64 bytes; null when its firmware was built not to give it (`ENABLE_PRIVATE_KEY_EXPORT`). */
  async exportPrivateKey(): Promise<Uint8Array | null> {
    const [frame] = await this.enqueueSpec({
      name: "exportPrivateKey",
      bytes: cmd.exportPrivateKey(),
      expect: ["disabled", "privateKey"],
    });
    if (frame?.kind === "disabled") return null;
    if (frame?.kind !== "privateKey") throw new Error(`exportPrivateKey: expected privateKey, got ${frame?.kind ?? "nothing"}`);
    return frame.key;
  }

  /**
   * Makes `privateKey` the radio's own from now on, and false when its firmware
   * was built not to take one (`ENABLE_PRIVATE_KEY_IMPORT`). A key it finds unfit
   * is refused as an illegal argument.
   */
  async importPrivateKey(privateKey: Uint8Array): Promise<boolean> {
    const [frame] = await this.enqueueSpec({
      name: "importPrivateKey",
      bytes: cmd.importPrivateKey(privateKey),
      expect: ["disabled", "ok"],
    });
    if (frame?.kind === "disabled") return false;
    if (frame?.kind !== "ok") throw new Error(`importPrivateKey: expected ok, got ${frame?.kind ?? "nothing"}`);
    return true;
  }

  /**
   * The radio's signature of `data` with its own key, 64 bytes: what another
   * holder of its public key checks to know the radio said it. The data goes
   * over in pieces that fit a frame, and the radio takes at most as much as it
   * says when asked to start.
   */
  async sign(data: Uint8Array): Promise<Uint8Array> {
    if (data.length === 0) throw new Error("sign: nothing to sign");
    const start = await this.one("signStart", cmd.signStart(), "signStart");
    if (data.length > start.maxLength) throw new Error(`sign: ${data.length} bytes, the radio takes ${start.maxLength}`);
    for (let at = 0; at < data.length; at += cmd.SIGN_CHUNK) await this.ok("signData", cmd.signData(data.subarray(at, at + cmd.SIGN_CHUNK)));
    return (await this.one("signFinish", cmd.signFinish(), "signature")).signature;
  }

  /** A console line run by this radio itself (protocol 14); an older radio refuses it as unsupported. */
  runCliCommand(text: string): Promise<string> {
    return this.one("runCliCommand", cmd.runCliCommand(text), "cliReply").then((f) => f.text);
  }

  /** A console line the radio does not answer, as it reboots or turns off at once (`poweroff`). */
  async runCliCommandUnanswered(text: string): Promise<void> {
    await this.enqueueSpec({ name: "runCliCommand", bytes: cmd.runCliCommand(text), fireAndForget: true, timeoutMs: 1500 });
  }

  /** A `meshcore-rs` extension command (`0x70`); returns the `[sub, ...body]` payload. */
  async mcrs(sub: number, payload?: Uint8Array): Promise<Uint8Array> {
    const [frame] = await this.enqueueSpec({
      name: "mcrs",
      bytes: cmd.mcrsCommand(sub, payload),
      expect: ["mcrs"],
      accepts: { kind: "mcrsSub", value: sub },
    });
    if (frame?.kind !== "mcrs") throw new Error(`mcrs: expected mcrs, got ${frame?.kind ?? "nothing"}`);
    return frame.payload;
  }

  /** Asks a `meshcore-rs` companion for its extension version, build identity and capabilities. */
  async mcrsInfo(): Promise<McrsInfo> {
    const payload = await this.mcrs(McrsSub.Info);
    const info = readMcrsInfo(payload);
    if (!info) throw new Error("mcrsInfo: malformed reply");
    return info;
  }

  /** Sends an ACKed, encrypted binary P2P datagram to a contact (MCRS v2). */
  async sendPeerData(
    recipientPrefix: Uint8Array,
    appId: number,
    payload: Uint8Array,
    options: { attempt?: number; timestamp?: number } = {},
  ): Promise<PeerDataSent> {
    const body = encodeSendPeerDataBody(recipientPrefix, appId, payload, options);
    const reply = await this.mcrs(McrsSub.SendPeerData, body);
    const sent = readPeerDataSent(reply);
    if (!sent) throw new Error("sendPeerData: malformed reply");
    return sent;
  }

  /** Pops the next queued incoming binary P2P datagram, or returns null when the queue is empty (MCRS v2). */
  async syncNextPeerData(): Promise<PeerDataFrame | null> {
    const reply = await this.mcrs(McrsSub.SyncPeerData);
    if (reply.length <= 1) return null;
    return readPeerDataFrame(reply);
  }

  /** Sends an MCSP v2.3 request (`0x0A`/`0x0C`) through the thin Companion MCEP `0x0B` proxy (`OP 0x01`). */
  async mcspSendReq(
    peerPub32: Uint8Array,
    useAnon: boolean,
    forceFlood: boolean,
    mcspPlain: Uint8Array,
  ): Promise<McepMcspSendReply> {
    const body = encodeMcepMcspSendReq(peerPub32, useAnon, forceFlood, mcspPlain);
    const reply = await this.mcrs(McrsSub.Mcsp, body);
    const parsed = decodeMcepMcspSendReply(reply);
    if (!parsed) throw new Error("mcspSendReq: malformed or failed reply");
    return parsed;
  }

  /** Read-only DM decryption via Companion MCEP `0x0B` (`OP 0x02`), auto-splitting >171 B payloads into 2 chunks. */
  async mcspDecryptDm(rawDm: Uint8Array): Promise<McepMcspDecryptDmReply> {
    const chunks = encodeMcepMcspDecryptDmChunks(rawDm);
    let last: McepMcspDecryptDmReply | null = null;
    for (let i = 0; i < chunks.length; i++) {
      const reply = await this.mcrs(McrsSub.Mcsp, chunks[i]!);
      const parsed = decodeMcepMcspDecryptDmReply(reply);
      if (!parsed) throw new Error("mcspDecryptDm: malformed reply");
      last = parsed;
      if (i < chunks.length - 1 && parsed.kind !== "needMore") {
        return parsed;
      }
    }
    if (!last) throw new Error("mcspDecryptDm: empty chunks");
    return last;
  }

  /** Drains Companion's live/own `pkt_hash5` ring (`OP 0x03 LIVE_HASHES`) since `sinceSeq`. */
  async mcspGetLiveHashes(sinceSeq: number): Promise<McepMcspLiveHashesReply> {
    const body = encodeMcepMcspLiveHashesReq(sinceSeq);
    const reply = await this.mcrs(McrsSub.Mcsp, body);
    const parsed = decodeMcepMcspLiveHashesReply(reply);
    if (!parsed) throw new Error("mcspGetLiveHashes: malformed reply");
    return parsed;
  }

  setAutoAddConfig(config: number, maxHops?: number): Promise<void> {
    return this.ok("setAutoAddConfig", cmd.setAutoAddConfig(config, maxHops));
  }

  getAutoAddConfig(): Promise<{ config: number; maxHops: number }> {
    return this.one("getAutoAddConfig", cmd.getAutoAddConfig(), "autoAddConfig");
  }

  getAllowedRepeatFreq(): Promise<{ lowerKhz: number; upperKhz: number }[]> {
    return this.one("getAllowedRepeatFreq", cmd.getAllowedRepeatFreq(), "allowedRepeatFreq").then((f) => f.ranges);
  }

  /** A zero-hop control packet (`nodeDiscoverRequest`); the answers come as `controlData` pushes. */
  sendControlData(payload: Uint8Array): Promise<void> {
    return this.ok("sendControlData", cmd.sendControlData(payload));
  }

  sendRawData(path: Uint8Array, payload: Uint8Array, hashSize = 1): Promise<void> {
    return this.ok("sendRawData", cmd.sendRawData(path, payload, hashSize));
  }

  sendChannelData(channelIndex: number, dataType: number, payload: Uint8Array, path?: Uint8Array, hashSize = 1): Promise<void> {
    return this.ok("sendChannelData", cmd.sendChannelData(channelIndex, dataType, payload, path, hashSize));
  }
}
