/**
 * Client-side state for unified Repeater · Spooler (`MCSP` v2.1) archives and
 * companion catch-up sessions. Kept outside `SessionState` so cached archive
 * counters, ACL snapshots, preferred main spooler, and disconnect suggestions
 * persist cleanly per radio without touching the core session schema.
 */

import { useSyncExternalStore } from "react";
import {
  AdvType,
  hasSpoolerClientFeature,
  hasSpoolerFeature,
  isCliError,
  NodeCommandError,
  parseCatchupStatus,
  parseSpoolerAcl,
  parseSpoolerState,
  parseSpoolerStats,
  type CatchupStatus,
  type ContactRecord,
  type SessionState,
  type SpoolerStats,
} from "@meshnet/meshcore";
import { t } from "../i18n/index.js";
import { ownKey } from "./instance.js";
import { kindLabel } from "./nodes.js";
import { session } from "./session.js";
import { readSetting, writeSetting } from "./storage.js";

/** Minimum offline interval before suggesting a manual catch-up check after reconnect (15 minutes). */
export const CATCHUP_SUGGEST_AWAY_MS = 15 * 60_000;
const CATCHUP_POLL_MS = 1500;
const STORAGE_KEY = ownKey("meshnet.spooler");

export interface CachedSpoolerStats extends SpoolerStats {
  at: number;
}

export interface CachedSpoolerAcl {
  entries: string[];
  at: number;
}

export interface CatchupRun {
  active: boolean;
  peerKey: string | null;
  peerName: string;
  status: CatchupStatus | null;
  startedAt: number | null;
  finishedAt: number | null;
  finishedRx: number | null;
  error: string | null;
}

export interface SpoolerStoreState {
  /** Preferred main spooler node key, per connected companion radio key. */
  mainSpooler: Record<string, string>;
  /** Last read `spooler stats` / `get spooler` per repeater key. */
  stats: Record<string, CachedSpoolerStats>;
  /** Last read read-only `spooler acl list` per repeater key. */
  acl: Record<string, CachedSpoolerAcl>;
  /** When this radio was last known connected (ms), used to compute offline span on reconnect. */
  lastSeenAt: Record<string, number>;
  /** Offline gap observed on the latest reconnect, per companion key, until acted on or dismissed. */
  pendingAwayMs: Record<string, number>;
  /** Live companion catch-up progress. */
  catchup: CatchupRun;
}

interface PersistedSpooler {
  mainSpooler?: Record<string, string>;
  stats?: Record<string, CachedSpoolerStats>;
  lastSeenAt?: Record<string, number>;
}

const EMPTY_RUN: CatchupRun = {
  active: false,
  peerKey: null,
  peerName: "",
  status: null,
  startedAt: null,
  finishedAt: null,
  finishedRx: null,
  error: null,
};

function restore(): SpoolerStoreState {
  const saved = readSetting<PersistedSpooler | null>(STORAGE_KEY, null);
  return {
    mainSpooler: saved?.mainSpooler && typeof saved.mainSpooler === "object" ? { ...saved.mainSpooler } : {},
    stats: saved?.stats && typeof saved.stats === "object" ? { ...saved.stats } : {},
    acl: {},
    lastSeenAt: saved?.lastSeenAt && typeof saved.lastSeenAt === "object" ? { ...saved.lastSeenAt } : {},
    pendingAwayMs: {},
    catchup: EMPTY_RUN,
  };
}

let store: SpoolerStoreState = restore();
const listeners = new Set<() => void>();
let pollTimer: ReturnType<typeof setInterval> | null = null;
let lastStatus: SessionState["status"] = "idle";
let lastSelfKey: string | null = null;

function persist(): void {
  writeSetting(STORAGE_KEY, {
    mainSpooler: store.mainSpooler,
    stats: store.stats,
    lastSeenAt: store.lastSeenAt,
  } satisfies PersistedSpooler);
}

function emit(next: SpoolerStoreState, save = false): void {
  store = next;
  if (save) persist();
  for (const listener of listeners) listener();
}

export function getSpoolerStore(): SpoolerStoreState {
  return store;
}

export function subscribeSpooler(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function useSpoolerStore(): SpoolerStoreState {
  return useSyncExternalStore(subscribeSpooler, getSpoolerStore);
}

/** Whether a repeater is known to act as a Spooler (via MCEP v4 feature `0x18`, cached stats, or settings). */
export function isNodeSpooler(state: SessionState, key: string, snap: SpoolerStoreState = store): boolean {
  const c = state.contacts[key];
  if (!c || c.type !== AdvType.Repeater) return false;
  if (hasSpoolerFeature(state.nodeMcrs[key])) return true;
  const st = snap.stats[key];
  if (st && (st.enabled || st.needsFormat)) return true;
  const raw = state.nodeSettings[key]?.["spooler"]?.value?.trim().toLowerCase();
  return Boolean(raw && (raw === "on" || raw.startsWith("on ") || raw.includes("needs_format")));
}

/** True when a repeater-spooler has forwarding (`repeat`) explicitly disabled and operates as a dedicated archive node. */
export function isSpoolerOnly(state: SessionState, key: string, snap: SpoolerStoreState = store): boolean {
  if (!isNodeSpooler(state, key, snap)) return false;
  const repeat = state.nodeSettings[key]?.["repeat"]?.value?.trim().toLowerCase();
  return repeat === "off" || repeat === "0";
}

/** Human-readable node role: "Repeater · Spooler" (or "Spooler" when `repeat off`), falling back to `kindLabel`. */
export function nodeRoleLabel(state: SessionState, c: ContactRecord, snap: SpoolerStoreState = store): string {
  if (c.type === AdvType.Repeater) {
    if (isSpoolerOnly(state, c.key, snap)) return t("mesh.kind.spooler");
    if (isNodeSpooler(state, c.key, snap)) return t("mesh.kind.repeaterSpooler");
  }
  return kindLabel(c.type);
}

/** Set of repeater keys currently known to carry a Spooler capability, for map rendering. */
export function spoolerKeySet(state: SessionState, snap: SpoolerStoreState = store): Set<string> {
  const set = new Set<string>();
  for (const key of Object.keys(state.contacts)) {
    if (isNodeSpooler(state, key, snap)) set.add(key);
  }
  return set;
}

/** Repeaters available for catch-up: preferred main spooler first, then detected spoolers, then remaining repeaters. */
export function spoolerCandidates(state: SessionState, snap: SpoolerStoreState = store): { spoolers: ContactRecord[]; others: ContactRecord[] } {
  const selfKey = state.self?.key ?? "";
  const mainKey = selfKey ? snap.mainSpooler[selfKey] : undefined;
  const spoolers: ContactRecord[] = [];
  const others: ContactRecord[] = [];
  for (const c of Object.values(state.contacts)) {
    if (c.type !== AdvType.Repeater) continue;
    if (isNodeSpooler(state, c.key, snap) || c.key === mainKey) spoolers.push(c);
    else others.push(c);
  }
  const byName = (a: ContactRecord, b: ContactRecord) => {
    if (a.key === mainKey) return -1;
    if (b.key === mainKey) return 1;
    return (a.name || a.prefix).localeCompare(b.name || b.prefix);
  };
  spoolers.sort(byName);
  others.sort(byName);
  return { spoolers, others };
}

/** Main spooler key for a radio: explicitly chosen one if still in contacts, else first detected spooler. */
export function preferredSpoolerKey(state: SessionState, snap: SpoolerStoreState = store): string | null {
  const selfKey = state.self?.key;
  if (selfKey) {
    const saved = snap.mainSpooler[selfKey];
    if (saved && state.contacts[saved]?.type === AdvType.Repeater) return saved;
  }
  const { spoolers } = spoolerCandidates(state, snap);
  return spoolers[0]?.key ?? null;
}

/** Returns a manual catch-up suggestion when returning online after >= 15 min offline. */
export function catchupSuggestion(state: SessionState, snap: SpoolerStoreState = store): { peerKey: string; peerName: string; awayMs: number } | null {
  if (state.status !== "ready" || !state.self || !hasSpoolerClientFeature(state.mcrs)) return null;
  if (snap.catchup.active) return null;
  const awayMs = snap.pendingAwayMs[state.self.key] ?? 0;
  if (awayMs < CATCHUP_SUGGEST_AWAY_MS) return null;
  const peerKey = preferredSpoolerKey(state, snap);
  if (!peerKey) return null;
  const peer = state.contacts[peerKey];
  if (!peer) return null;
  return { peerKey, peerName: peer.name || peer.prefix, awayMs };
}

export function setMainSpooler(radioKey: string, nodeKey: string | null): void {
  const next = { ...store.mainSpooler };
  if (nodeKey) next[radioKey] = nodeKey;
  else delete next[radioKey];
  emit({ ...store, mainSpooler: next }, true);
}

export function dismissCatchupSuggestion(radioKey: string): void {
  if (!(radioKey in store.pendingAwayMs)) return;
  const pendingAwayMs = { ...store.pendingAwayMs };
  delete pendingAwayMs[radioKey];
  emit({ ...store, pendingAwayMs });
}

export function dismissCatchupSummary(): void {
  if (store.catchup.active) return;
  emit({ ...store, catchup: EMPTY_RUN });
}

/** Tracks companion connection transitions to detect offline windows >= 15 minutes. */
export function syncSessionPresence(state: SessionState, now = Date.now()): void {
  const selfKey = state.self?.key ?? null;
  const status = state.status;
  if (status === "ready" && selfKey) {
    const becameReady = lastStatus !== "ready" || lastSelfKey !== selfKey;
    const prevSeen = store.lastSeenAt[selfKey];
    const nextSeen = { ...store.lastSeenAt, [selfKey]: now };
    let pendingAwayMs = store.pendingAwayMs;
    if (becameReady && prevSeen && now - prevSeen >= CATCHUP_SUGGEST_AWAY_MS) {
      pendingAwayMs = { ...pendingAwayMs, [selfKey]: now - prevSeen };
    }
    if (becameReady || !prevSeen || now - prevSeen >= 60_000) {
      emit({ ...store, lastSeenAt: nextSeen, pendingAwayMs }, true);
    }
  } else if (lastStatus === "ready" && lastSelfKey) {
    const nextSeen = { ...store.lastSeenAt, [lastSelfKey]: now };
    emit({ ...store, lastSeenAt: nextSeen }, true);
  }
  lastStatus = status;
  lastSelfKey = selfKey;
}

/** Clears polling and updates store from a fresh `catchup status` read. */
export async function pollCatchupStatus(): Promise<CatchupStatus | null> {
  try {
    const st = await session.getCatchupStatus();
    if (!st) return null;
    const prev = store.catchup;
    const active = st.active;
    if (!active && pollTimer !== null) {
      clearInterval(pollTimer);
      pollTimer = null;
    }
    emit({
      ...store,
      catchup: {
        ...prev,
        active,
        status: st,
        finishedAt: !active && prev.active ? Date.now() : prev.finishedAt,
        finishedRx: !active && prev.active ? st.rxItems : prev.finishedRx,
        error: null,
      },
    });
    return st;
  } catch (e) {
    if (pollTimer !== null) {
      clearInterval(pollTimer);
      pollTimer = null;
    }
    emit({
      ...store,
      catchup: { ...store.catchup, active: false, error: (e as Error).message },
    });
    return null;
  }
}

function ensurePolling(): void {
  if (pollTimer !== null) return;
  pollTimer = setInterval(() => {
    if (session.getState().status !== "ready") {
      if (pollTimer !== null) {
        clearInterval(pollTimer);
        pollTimer = null;
      }
      return;
    }
    void pollCatchupStatus();
  }, CATCHUP_POLL_MS);
}

/** Starts MCSP v2.1 catch-up against a specific repeater-spooler (or the main spooler). */
export async function startCatchup(peerKey?: string): Promise<void> {
  const state = session.getState();
  const targetKey = peerKey ?? preferredSpoolerKey(state) ?? undefined;
  const contact = targetKey ? state.contacts[targetKey] : undefined;
  const peerName = contact?.name || contact?.prefix || "";
  if (state.self?.key) dismissCatchupSuggestion(state.self.key);
  emit({
    ...store,
    catchup: {
      active: true,
      peerKey: targetKey ?? null,
      peerName,
      status: null,
      startedAt: Date.now(),
      finishedAt: null,
      finishedRx: null,
      error: null,
    },
  });
  try {
    await session.startCatchup(contact?.prefix ?? targetKey);
    ensurePolling();
    void pollCatchupStatus();
  } catch (e) {
    emit({
      ...store,
      catchup: { ...store.catchup, active: false, error: (e as Error).message },
    });
    throw e;
  }
}

export async function stopCatchup(): Promise<void> {
  if (pollTimer !== null) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
  await session.stopCatchup();
  emit({
    ...store,
    catchup: {
      ...store.catchup,
      active: false,
      finishedAt: Date.now(),
      finishedRx: store.catchup.status?.rxItems ?? store.catchup.finishedRx,
    },
  });
}

export async function retryCatchupDeferred(): Promise<number> {
  const recovered = await session.retryCatchupDeferred();
  void pollCatchupStatus();
  return recovered;
}

/** Reads `spooler stats` from a remote repeater (falls back to `get spooler` on older builds). */
export async function refreshSpoolerStats(nodeKey: string): Promise<CachedSpoolerStats> {
  const reply = await session.runCli(nodeKey, "spooler stats");
  if (isCliError(reply)) throw new NodeCommandError(reply);
  let parsed = parseSpoolerStats(reply);
  if (!parsed) {
    const fallback = await session.runCli(nodeKey, "get spooler");
    if (isCliError(fallback)) throw new NodeCommandError(fallback);
    const st = parseSpoolerState(fallback);
    if (!st) throw new NodeCommandError(reply);
    parsed = {
      enabled: st.enabled,
      mode: st.mode,
      epoch: 0,
      dm: 0,
      grp: 0,
      served: 0,
      ttlH: 72,
      fillPct: 0,
      needsFormat: st.needsFormat,
      timesync: false,
    };
  }
  const entry: CachedSpoolerStats = { ...parsed, at: Date.now() };
  emit({ ...store, stats: { ...store.stats, [nodeKey]: entry } }, true);
  return entry;
}

export async function setSpoolerEnabled(nodeKey: string, enabled: boolean): Promise<CachedSpoolerStats> {
  const reply = await session.runCli(nodeKey, enabled ? "set spooler on" : "set spooler off");
  if (isCliError(reply)) throw new NodeCommandError(reply);
  return refreshSpoolerStats(nodeKey);
}

export async function setSpoolerMode(nodeKey: string, mode: "public" | "acl"): Promise<CachedSpoolerStats> {
  const reply = await session.runCli(nodeKey, `set spooler mode ${mode}`);
  if (isCliError(reply)) throw new NodeCommandError(reply);
  return refreshSpoolerStats(nodeKey);
}

export async function setSpoolerTtl(nodeKey: string, hours: number): Promise<CachedSpoolerStats> {
  const clamped = Math.max(1, Math.min(720, Math.round(hours)));
  const reply = await session.runCli(nodeKey, `spooler ttl ${clamped}`);
  if (isCliError(reply)) throw new NodeCommandError(reply);
  return refreshSpoolerStats(nodeKey);
}

export async function formatSpoolerPartition(nodeKey: string): Promise<CachedSpoolerStats> {
  const reply = await session.runCli(nodeKey, "spooler format");
  if (isCliError(reply)) throw new NodeCommandError(reply);
  return refreshSpoolerStats(nodeKey);
}

export async function clearSpoolerArchive(nodeKey: string): Promise<CachedSpoolerStats> {
  const reply = await session.runCli(nodeKey, "spooler clear");
  if (isCliError(reply)) throw new NodeCommandError(reply);
  return refreshSpoolerStats(nodeKey);
}

/** Reads read-only `spooler acl list` from a remote repeater. */
export async function refreshSpoolerAcl(nodeKey: string): Promise<CachedSpoolerAcl> {
  const reply = await session.runCli(nodeKey, "spooler acl list");
  if (isCliError(reply)) throw new NodeCommandError(reply);
  const entries = parseSpoolerAcl(reply);
  if (entries === null) throw new NodeCommandError(reply);
  const record: CachedSpoolerAcl = { entries, at: Date.now() };
  emit({ ...store, acl: { ...store.acl, [nodeKey]: record } });
  return record;
}

export async function addSpoolerAcl(nodeKey: string, targetPubKeyHex: string): Promise<CachedSpoolerAcl> {
  const reply = await session.runCli(nodeKey, `spooler acl add ${targetPubKeyHex}`);
  if (isCliError(reply)) throw new NodeCommandError(reply);
  return refreshSpoolerAcl(nodeKey);
}

export async function removeSpoolerAcl(nodeKey: string, targetPubKeyHex: string): Promise<CachedSpoolerAcl> {
  const reply = await session.runCli(nodeKey, `spooler acl del ${targetPubKeyHex}`);
  if (isCliError(reply)) throw new NodeCommandError(reply);
  return refreshSpoolerAcl(nodeKey);
}

/** Subscribes once to session updates so disconnect/reconnect presence tracking runs automatically. */
let presenceBound = false;
export function bindSpoolerPresence(): void {
  if (presenceBound) return;
  presenceBound = true;
  session.subscribe(() => syncSessionPresence(session.getState()));
}
