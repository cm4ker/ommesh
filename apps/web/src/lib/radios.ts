/**
 * Simultaneous multi-radio manager for Ommesh (up to `MAX_RADIOS` concurrent
 * Bluetooth, Wi-Fi/TCP, USB, or Demo sessions).
 *
 * Each radio slot owns an independent `MeshSession`, `LinkController`, and saved
 * navigation stack (`Nav`). Switching radios updates the active-slot facade in
 * `session.ts` and restores that radio's navigation stack without disconnecting
 * any other radio.
 */

import { useSyncExternalStore } from "react";
import type { MeshSession } from "@meshnet/meshcore";
import {
  autoConnectWanted,
  connectorById,
  lastLink,
  rememberLink,
  type Connector,
  type FoundDevice,
  type RememberedLink,
} from "../transports/index.js";
import { ownKey } from "./instance.js";
import { totalUnread } from "./conversations.js";
import { ownBatteryMv } from "./format.js";
import { LinkController, type LinkState } from "./linkController.js";
import { emptyNav, getNav, replaceNav, type Nav } from "./nav.js";
import { createRadioSession, getActiveSession, releaseRadioSession, setActiveSession } from "./session.js";
import { readSetting, writeSetting } from "./storage.js";
import { toast } from "./toast.js";
import { unreadSplit } from "./tray.js";
import { t } from "../i18n/index.js";

/** Maximum number of radios connected simultaneously. */
export const MAX_RADIOS = 4;

const ACTIVE_KEY = ownKey("meshnet.link.active");

export interface RadioSlot {
  readonly id: string;
  readonly session: MeshSession;
  readonly link: LinkController;
  nav: Nav;
  /** Unsubscribe handles watching summary-relevant fields on this slot. */
  disposeWatch: () => void;
}

export interface RadioSlotSummary {
  id: string;
  active: boolean;
  name: string;
  radioKey: string | null;
  status: "idle" | "connecting" | "ready" | "closed";
  linkPhase: LinkState["phase"];
  reconnecting: boolean;
  linkKind: "ble" | "serial" | "tcp" | null;
  linkLabel: string | null;
  deviceId: string | null;
  connectorId: string | null;
  freqMhz: number | null;
  batteryMv: number | null;
  unread: number;
}

export interface RadiosSnapshot {
  slots: RadioSlotSummary[];
  activeSlotId: string;
  adding: boolean;
  switcherOpen: boolean;
  backgroundUnread: number;
}

let nextSlotSeq = 1;
const slots: RadioSlot[] = [];
let activeSlotId = "";
let addSlot: RadioSlot | null = null;
let switcherOpen = false;

const listeners = new Set<() => void>();
const linkListeners = new Set<() => void>();

let cachedSnapshot: RadiosSnapshot | null = null;
let cachedLink: LinkState | null = null;

function notifyLink(): void {
  const next = currentLinkController().getState();
  if (next === cachedLink) return;
  cachedLink = next;
  for (const listener of linkListeners) listener();
}

function summaryKey(slot: RadioSlot): string {
  const s = slot.session.getState();
  const l = slot.link.getState();
  const mv = ownBatteryMv(s);
  const split = unreadSplit(s);
  return [
    slot.id === activeSlotId ? "1" : "0",
    s.self?.key ?? "",
    s.self?.name ?? "",
    s.status,
    l.phase,
    l.retrying ? "1" : "0",
    s.link?.kind ?? "",
    s.link?.label ?? "",
    l.target?.connectorId ?? "",
    l.target?.device?.id ?? "",
    s.self?.frequencyKhz ?? "",
    mv ?? "",
    totalUnread(s),
    split.direct,
    split.chats,
  ].join("|");
}

function buildSlotSummary(slot: RadioSlot): RadioSlotSummary {
  const s = slot.session.getState();
  const l = slot.link.getState();
  const fallbackName = l.target?.device?.name ?? s.link?.label ?? t("connect.rail.theRadio");
  return {
    id: slot.id,
    active: slot.id === activeSlotId,
    name: s.self?.name || fallbackName,
    radioKey: s.self?.key ?? null,
    status: s.status,
    linkPhase: l.phase,
    reconnecting: l.phase === "connecting" && (l.retrying || l.dropped),
    linkKind: s.link?.kind ?? null,
    linkLabel: s.link?.label ?? l.target?.device?.name ?? null,
    deviceId: l.target?.device?.id ?? null,
    connectorId: l.target?.connectorId ?? null,
    freqMhz: s.self?.frequencyKhz ? s.self.frequencyKhz / 1000 : null,
    batteryMv: ownBatteryMv(s),
    unread: totalUnread(s),
  };
}

function buildSnapshot(): RadiosSnapshot {
  const summaries = slots.map(buildSlotSummary);
  let backgroundUnread = 0;
  for (const item of summaries) {
    if (!item.active) backgroundUnread += item.unread;
  }
  return {
    slots: summaries,
    activeSlotId,
    adding: addSlot !== null,
    switcherOpen,
    backgroundUnread,
  };
}

function emit(): void {
  cachedSnapshot = buildSnapshot();
  notifyLink();
  for (const listener of listeners) listener();
}

function slotIdentityKey(link: RememberedLink): string {
  const devId = link.device.id.trim().toUpperCase();
  if (devId) return `${link.connectorId}:${devId}`;
  const radioKey = link.radio?.self.key;
  if (radioKey) return `key:${radioKey}`;
  return `${link.connectorId}:${link.device.name}`;
}

/** Pure helper: deduplicates, filters out demo links, and caps at `MAX_RADIOS`. */
export function normalizeSavedRadios(links: RememberedLink[]): RememberedLink[] {
  const seen = new Set<string>();
  const out: RememberedLink[] = [];
  for (const item of links) {
    if (!item || !item.connectorId || item.connectorId === "demo") continue;
    const key = slotIdentityKey(item);
    if (seen.has(key)) continue;
    seen.add(key);
    out.push(item);
    if (out.length >= MAX_RADIOS) break;
  }
  return out;
}

function persistActiveRadios(): void {
  // Active slot first so startup immediately resumes the radio the user was viewing.
  const ordered = [...slots].sort((a, b) => Number(b.id === activeSlotId) - Number(a.id === activeSlotId));
  const saved: RememberedLink[] = [];
  for (const slot of ordered) {
    const snap = slot.link.snapshotRemembered();
    if (!snap) continue;
    if (slot.id === activeSlotId) rememberLink(snap);
    saved.push(snap);
  }
  const normalized = normalizeSavedRadios(saved);
  if (normalized.length > 0) writeSetting(ACTIVE_KEY, normalized);
  else writeSetting(ACTIVE_KEY, null);
}

function slotWithKey(incomingSlot: RadioSlot, radioKey: string): RadioSlot | undefined {
  return slots.find((s) => s.id !== incomingSlot.id && s.session.getState().self?.key === radioKey);
}

function handleRadioKeyConflict(incomingSlot: RadioSlot, radioKey: string): void {
  const existing = slotWithKey(incomingSlot, radioKey);
  if (!existing) return;
  // Handover: close the old slot for the same physical radio so two sessions never share one IndexedDB key.
  const index = slots.indexOf(existing);
  if (index >= 0) slots.splice(index, 1);
  existing.disposeWatch();
  existing.link.dispose();
  void existing.session.disconnect().catch(() => undefined);
  releaseRadioSession(existing.session);
  if (existing.id === activeSlotId && slots.includes(incomingSlot)) {
    // Background reconnect replaced the selected slot. Keep its chats on screen.
    activeSlotId = incomingSlot.id;
    setActiveSession(incomingSlot.session);
  }
}

function createSlot(existingSession?: MeshSession, isAdd = false): RadioSlot {
  const id = `slot-${nextSlotSeq++}`;
  const sess = existingSession ?? createRadioSession();
  let slot!: RadioSlot;

  const link = new LinkController(sess, {
    historyOwner: (key) => slotWithKey(slot, key)?.session,
    onReady: (remembered) => {
      const radioKey = sess.getState().self?.key;
      if (isAdd && addSlot === slot) {
        // Save current active slot's nav BEFORE conflict handover may remove it.
        const current = slots.find((s) => s.id === activeSlotId);
        if (current) current.nav = getNav();
        if (radioKey) handleRadioKeyConflict(slot, radioKey);
        slots.push(slot);
        addSlot = null;
        activeSlotId = slot.id;
        setActiveSession(slot.session);
        replaceNav(slot.nav);
        rememberLink(remembered);
        persistActiveRadios();
        emit();
        return;
      }
      if (radioKey) handleRadioKeyConflict(slot, radioKey);
      if (slot.id === activeSlotId) rememberLink(remembered);
      persistActiveRadios();
      emit();
    },
    onDisconnected: () => {
      if (slots.includes(slot)) persistActiveRadios();
      emit();
    },
  });

  let lastSig = "";
  const watch = () => {
    const sig = summaryKey(slot);
    if (slot === currentLinkSlot()) notifyLink();
    if (sig !== lastSig) {
      lastSig = sig;
      if (slots.includes(slot) || slot === addSlot) emit();
    }
  };
  const stopSess = sess.subscribe(watch);
  const stopLink = link.subscribe(watch);

  slot = {
    id,
    session: sess,
    link,
    nav: emptyNav(),
    disposeWatch: () => {
      stopSess();
      stopLink();
    },
  };
  lastSig = summaryKey(slot);
  return slot;
}

// Initialize slot-1 bound to the initial `active` session in `session.ts`.
const initialSlot = createSlot(getActiveSession(), false);
slots.push(initialSlot);
activeSlotId = initialSlot.id;
cachedSnapshot = buildSnapshot();
cachedLink = initialSlot.link.getState();

function currentLinkSlot(): RadioSlot {
  return addSlot ?? getActiveSlot();
}

export function currentLinkController(): LinkController {
  return currentLinkSlot().link;
}

export function getSlots(): readonly RadioSlot[] {
  return slots;
}

export function getActiveSlot(): RadioSlot {
  return slots.find((s) => s.id === activeSlotId) ?? slots[0]!;
}

export function getAddSlot(): RadioSlot | null {
  return addSlot;
}

export function isAddingRadio(): boolean {
  return addSlot !== null;
}

export function getRadiosSnapshot(): RadiosSnapshot {
  cachedSnapshot ??= buildSnapshot();
  return cachedSnapshot;
}

export function subscribeRadios(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function subscribeActiveLink(listener: () => void): () => void {
  linkListeners.add(listener);
  return () => linkListeners.delete(listener);
}

export function useRadios(): RadiosSnapshot {
  return useSyncExternalStore(subscribeRadios, getRadiosSnapshot);
}

export function openRadioSwitcher(): void {
  if (switcherOpen) return;
  switcherOpen = true;
  emit();
}

export function closeRadioSwitcher(): void {
  if (!switcherOpen) return;
  switcherOpen = false;
  emit();
}

export function openAddRadio(): void {
  if (slots.length >= MAX_RADIOS) {
    toast(t("connect.multi.limitReached", { max: MAX_RADIOS }));
    return;
  }
  switcherOpen = false;
  if (!addSlot) {
    addSlot = createSlot(undefined, true);
  }
  emit();
}

export function closeAddRadio(): void {
  if (!addSlot) return;
  const pending = addSlot;
  addSlot = null;
  pending.disposeWatch();
  void pending.link.disconnect().catch(() => undefined);
  pending.link.dispose();
  releaseRadioSession(pending.session);
  emit();
}

export function switchToSlot(slotId: string): boolean {
  const target = slots.find((s) => s.id === slotId);
  if (!target) return false;
  if (addSlot) closeAddRadio();
  switcherOpen = false;
  if (target.id === activeSlotId) {
    emit();
    return true;
  }
  const current = getActiveSlot();
  current.nav = getNav();
  activeSlotId = target.id;
  setActiveSession(target.session);
  replaceNav(target.nav);
  const snap = target.link.snapshotRemembered();
  if (snap) rememberLink(snap);
  persistActiveRadios();
  emit();
  return true;
}

/** Cycles to the next connected radio slot (long-press on the header tag). */
export function switchToNextSlot(): boolean {
  if (slots.length < 2) return false;
  const idx = slots.findIndex((s) => s.id === activeSlotId);
  const next = slots[(idx + 1) % slots.length]!;
  return switchToSlot(next.id);
}

/** Switches to the slot matching `radioKey` or BLE `deviceId` (e.g. from a notification click). */
export function switchToRadioMatch(identifier: string): boolean {
  const upper = identifier.toUpperCase();
  const bySlot = slots.find((s) => s.id === identifier);
  if (bySlot) return switchToSlot(bySlot.id);
  const byKey = slots.find((s) => s.session.getState().self?.key.toUpperCase() === upper);
  if (byKey) return switchToSlot(byKey.id);
  const byDev = slots.find((s) => s.link.getState().target?.device?.id.toUpperCase() === upper);
  if (byDev) return switchToSlot(byDev.id);
  return false;
}

/** Finds an already-active or connecting slot targeting the same transport/device. */
export function findConnectedSlot(connectorId: string, deviceId?: string | null): RadioSlot | null {
  const normalizedId = deviceId?.trim().toUpperCase() ?? "";
  for (const slot of slots) {
    const l = slot.link.getState();
    const s = slot.session.getState();
    const activeLink = l.phase === "connected" || l.phase === "connecting" || s.status === "ready";
    if (!activeLink) continue;
    if (l.target?.connectorId !== connectorId) continue;
    if (connectorId === "demo") return slot;
    if (normalizedId && l.target.device?.id.trim().toUpperCase() === normalizedId) return slot;
  }
  return null;
}

export async function connectRadio(connector: Connector, device: FoundDevice | null): Promise<void> {
  if (addSlot) {
    const duplicate = findConnectedSlot(connector.id, device?.id);
    if (duplicate) {
      const name = duplicate.session.getState().self?.name || device?.name || t("connect.rail.theRadio");
      closeAddRadio();
      switchToSlot(duplicate.id);
      toast(t("connect.multi.alreadyConnected", { name }));
      return;
    }
    return addSlot.link.connectWith(connector, device);
  }
  return getActiveSlot().link.connectWith(connector, device);
}

export async function disconnectSlot(slotId: string): Promise<void> {
  const index = slots.findIndex((s) => s.id === slotId);
  if (index < 0) return;
  const target = slots[index]!;
  if (slots.length <= 1) {
    switcherOpen = false;
    await target.link.disconnect();
    writeSetting(ACTIVE_KEY, null);
    emit();
    return;
  }
  slots.splice(index, 1);
  const wasActive = target.id === activeSlotId;
  if (wasActive) {
    const fallback = slots[0]!;
    activeSlotId = fallback.id;
    setActiveSession(fallback.session);
    replaceNav(fallback.nav);
  }
  target.disposeWatch();
  await target.link.disconnect().catch(() => undefined);
  target.link.dispose();
  releaseRadioSession(target.session);
  persistActiveRadios();
  emit();
}

export async function disconnectActiveOrCancelAdd(): Promise<void> {
  if (addSlot) {
    if (addSlot.link.getState().phase === "connecting" || addSlot.link.getState().phase === "failed") {
      await addSlot.link.disconnect();
      emit();
      return;
    }
    closeAddRadio();
    return;
  }
  await disconnectSlot(getActiveSlot().id);
}

export async function disconnectAllRadios(): Promise<void> {
  if (addSlot) closeAddRadio();
  switcherOpen = false;
  const primary = getActiveSlot();
  const extras = slots.filter((s) => s.id !== primary.id);
  slots.length = 0;
  slots.push(primary);
  activeSlotId = primary.id;
  setActiveSession(primary.session);
  for (const extra of extras) {
    extra.disposeWatch();
    await extra.link.disconnect().catch(() => undefined);
    extra.link.dispose();
    releaseRadioSession(extra.session);
  }
  await primary.link.disconnect().catch(() => undefined);
  writeSetting(ACTIVE_KEY, null);
  emit();
}

export async function flushAllRadios(): Promise<void> {
  await Promise.all(slots.map((s) => s.session.flush().catch(() => undefined)));
}

export async function readAllHistoriesAgain(): Promise<void> {
  await Promise.all(slots.map((s) => s.session.readHistoryAgain().catch(() => undefined)));
}

export function syncAllReadyRadios(withMiniApps: boolean): void {
  for (const slot of slots) {
    if (slot.session.getState().status !== "ready") continue;
    slot.session.syncMessages().catch(() => undefined);
    if (withMiniApps) slot.session.syncPeerData().catch(() => undefined);
  }
}

/**
 * Restores previously active radios at launch. The primary radio resumes its
 * stored chats immediately so the app opens straight to Chats; any additional
 * radios are stagger-connected in the background so BLE handshakes do not collide.
 */
export async function autoConnectAll(): Promise<void> {
  if (!autoConnectWanted()) return;
  const savedList = normalizeSavedRadios(readSetting<RememberedLink[]>(ACTIVE_KEY, []));
  const last = lastLink();
  const targets = savedList.length > 0 ? savedList : last ? [last] : [];
  if (targets.length === 0) return;

  const primary = getActiveSlot();
  if (primary.link.getState().phase !== "idle") return;

  const first = targets[0]!;
  const firstConnector = connectorById(first.connectorId);
  if (firstConnector) {
    const remembered = await firstConnector.remembered();
    const device =
      remembered.find((d) => d.id === first.device.id) ?? (firstConnector.mode === "scan" && first.device.id ? first.device : null);
    if (device && primary.link.getState().phase === "idle") {
      const shown = first.radio ? await primary.session.resume(first.radio.self, first.radio.device).catch(() => false) : false;
      if (primary.link.getState().phase === "idle") {
        void primary.link.reach(firstConnector, device, shown).catch(() => undefined);
      }
    }
  }

  // Restore additional saved radios staggered in the background.
  const extras = targets.slice(1, MAX_RADIOS);
  extras.forEach((entry, i) => {
    setTimeout(() => {
      void (async () => {
        if (slots.length >= MAX_RADIOS) return;
        const connector = connectorById(entry.connectorId);
        if (!connector) return;
        const remembered = await connector.remembered().catch(() => []);
        const device =
          remembered.find((d) => d.id === entry.device.id) ?? (connector.mode === "scan" && entry.device.id ? entry.device : null);
        if (!device) return;
        if (findConnectedSlot(connector.id, device.id)) return;
        const bgSlot = createSlot(undefined, false);
        slots.push(bgSlot);
        emit();
        const shown = entry.radio ? await bgSlot.session.resume(entry.radio.self, entry.radio.device).catch(() => false) : false;
        void bgSlot.link.reach(connector, device, shown).catch(() => undefined);
      })();
    }, (i + 1) * 700);
  });
}
