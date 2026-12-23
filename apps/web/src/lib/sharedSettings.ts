/**
 * The settings two apps sharing one radio through a phone keep alike (`peer.ts`
 * in @meshnet/meshcore), by the rules of `settingsSync.ts`: how the app looks
 * and sounds, and what each chat and node is set to. What belongs to the
 * device stays its own: the text size, the language, where notices show,
 * windows, links, ports, drafts and passwords. What is read goes alike
 * always, through the session; these only while "Shared settings" is on, and
 * each app takes them only while it is on there.
 *
 * The stores need not know of it: each writes through `writeSetting`, after
 * which every setting here is compared with what it was.
 */

import { useSyncExternalStore } from "react";
import type { PeerSide } from "@meshnet/meshcore";
import { findTheme } from "../theme/themes.js";
import { getPreference, setPreference } from "../theme/store.js";
import { setAntennaHeight, antennaHeights } from "./antennas.js";
import { getAttachments, setAttachments } from "./attachments.js";
import { BATTERY_TYPES, batteryTypes, setBatteryType } from "./batteryType.js";
import { getBlocks, setBlock, type Block } from "./blocked.js";
import { BACKGROUNDS, backgroundPrefs, setBackground, setBackgroundScale, setBackgroundStrength, setChatBackground, type Background } from "./chatBackground.js";
import { CHAT_ORDERS, getChatOrder, setChatOrder, type ChatOrderPrefs } from "./chatOrder.js";
import { getPins, setPin, type Pin } from "./chatPins.js";
import { getOpenAtUnread, setOpenAtUnread } from "./firstUnread.js";
import { getJumboEmoji, setJumboEmoji } from "./jumboEmoji.js";
import { previewMode, setPreviewMode, type PreviewMode } from "./linkPreview.js";
import { getLookalikePrefs, setLookalikePrefs, type LookalikePrefs } from "./lookalikes.js";
import { getNeighbourSort, NEIGHBOUR_SORTS, setNeighbourSort } from "./neighbourSort.js";
import { DEFAULT_NODE_ORDER, getNodeOrder, NODE_ORDERS, setNodeOrder, type NodeOrderPrefs } from "./nodeOrder.js";
import { DEFAULT_QUIET, getNoticePrefs, setAppLevel, setAppSound, setChatSound, setChatUntil, setNoticePrefs, SIGNALS, type AppNoticeLevel, type ChatLevel, type NodeLevel, type NoticeKind, type QuietPrefs, type Signal } from "./noticePrefs.js";
import { RECENT_SIZE, recentReactions, setRecentReactions } from "./reactions.js";
import { getSendTries, SEND_TRIES_MAX, setSendTries } from "./sendTries.js";
import { session } from "./session.js";
import { SettingsSync } from "./settingsSync.js";
import { onSettingWritten, readSetting, writeSetting } from "./storage.js";

const ON_KEY = "meshnet.shared";
const TIMES_KEY = "meshnet.shared.at";
const HELD_KEY = "meshnet.shared.held";

let on = readSetting<boolean>(ON_KEY, true);
const onListeners = new Set<() => void>();

/** Straight to the slot: through `writeSetting` it would set off another look. */
function keep(key: string, value: unknown): void {
  try {
    localStorage.setItem(key, JSON.stringify(value));
  } catch {
    // Private window: it lives for this page only.
  }
}

/** Which app this is on a radio shared through a phone, once the radio is ready. */
function side(): PeerSide | null {
  const state = session.getState();
  return state.status === "ready" ? state.peer : null;
}

const sync = new SettingsSync({
  side,
  tell: (key, value) => void session.tellPeer(key, value),
  enabled: () => on,
  times: readSetting<Record<string, number>>(TIMES_KEY, {}),
  saveTimes: (times) => keep(TIMES_KEY, times),
  held: readSetting<Record<string, string>>(HELD_KEY, {}),
  saveHeld: (held) => keep(HELD_KEY, held),
  now: Date.now,
});

export function setSharedSettings(next: boolean): void {
  on = next;
  writeSetting(ON_KEY, next);
  for (const listener of onListeners) listener();
  if (next) sync.resume();
}

export function useSharedSettings(): boolean {
  return useSyncExternalStore(
    (listener) => {
      onListeners.add(listener);
      return () => onListeners.delete(listener);
    },
    () => on,
  );
}

let looking = false;

/** After a write, once the store is done with it. */
function lookSoon(): void {
  if (looking) return;
  looking = true;
  queueMicrotask(() => {
    looking = false;
    sync.look();
  });
}

/** This app's settings as a copy of the radio carries them, the radio's pins among them (`backup/format.ts`). */
export function settingsSnapshot(): Record<string, unknown> {
  return sync.snapshot();
}

/** Takes the settings a copy carried; the pins only once the radio is the copy's. Returns how many it took. */
export function adoptSettings(values: Readonly<Record<string, unknown>>): number {
  return sync.adopt(values);
}

/** Follows every setting written, and the other app; returns the stop. */
export function startSharedSettings(): () => void {
  const stops = [onSettingWritten(lookSoon), session.onPeerEntry((key, value) => sync.take(key, value)), session.onPeerReady(() => sync.tellAll())];
  return () => {
    for (const stop of stops) stop();
  };
}

// ---- what is shared ----

const isBool = (value: unknown): value is boolean => typeof value === "boolean";
const isShortString = (value: unknown): value is string => typeof value === "string" && value.length <= 128;
const isObject = (value: unknown): value is Record<string, unknown> => typeof value === "object" && value !== null && !Array.isArray(value);
function oneOf<T extends string>(values: readonly T[]): (value: unknown) => value is T {
  return (value: unknown): value is T => values.includes(value as T);
}
const isSignal = oneOf<Signal>(SIGNALS.map((s) => s.id));
const isLevel = oneOf<ChatLevel>(["all", "mentions", "off"]);
const isBackground = oneOf<Background>(BACKGROUNDS);
const inRange = (low: number, high: number) => (value: unknown): value is number => typeof value === "number" && value >= low && value <= high;

/** The radio the session is on, whose pins are shown. */
function radio(): { key: string; channels: Parameters<typeof getPins>[1] } | null {
  const state = session.getState();
  return state.self ? { key: state.self.key, channels: state.channels } : null;
}

sync.share<string>({
  key: "theme",
  read: getPreference,
  write: setPreference,
  valid: (value): value is string => value === "system" || (typeof value === "string" && findTheme(value) !== undefined),
  fallback: "system",
});
sync.share<Background>({ key: "background", read: () => backgroundPrefs().background, write: setBackground, valid: isBackground, fallback: "none" });
sync.share<number>({ key: "backgroundStrength", read: () => backgroundPrefs().strength, write: setBackgroundStrength, valid: inRange(0, 100), fallback: 100 });
sync.share<number>({ key: "backgroundScale", read: () => backgroundPrefs().scale, write: setBackgroundScale, valid: inRange(80, 160), fallback: 100 });
sync.share<boolean>({ key: "noticeDirect", read: () => getNoticePrefs().direct, write: (direct) => setNoticePrefs({ direct }), valid: isBool, fallback: true });
sync.share<ChatLevel>({ key: "noticeChats", read: () => getNoticePrefs().chats, write: (chats) => setNoticePrefs({ chats }), valid: isLevel, fallback: "all" });
sync.share<NodeLevel>({
  key: "noticeNodes",
  read: () => getNoticePrefs().nodes,
  write: (nodes) => setNoticePrefs({ nodes }),
  valid: oneOf<NodeLevel>(["people", "all", "off"]),
  fallback: "people",
});
sync.share<boolean>({ key: "noticeApps", read: () => getNoticePrefs().apps, write: (apps) => setNoticePrefs({ apps }), valid: isBool, fallback: true });
sync.share<Record<NoticeKind, Signal>>({
  key: "sounds",
  read: () => getNoticePrefs().sounds,
  write: (sounds) => setNoticePrefs({ sounds: { ...getNoticePrefs().sounds, ...sounds } }),
  valid: (value): value is Record<NoticeKind, Signal> =>
    isObject(value) && isSignal(value["direct"]) && isSignal(value["chats"]) && isSignal(value["nodes"]) && (value["apps"] === undefined || isSignal(value["apps"])),
  fallback: { direct: "chirp", chats: "chirp", nodes: "chirp", apps: "hop" },
});
sync.share<QuietPrefs>({
  key: "quiet",
  read: () => getNoticePrefs().quiet,
  write: (quiet) => setNoticePrefs({ quiet }),
  valid: (value): value is QuietPrefs =>
    isObject(value) &&
    oneOf<QuietPrefs["hand"]>(["off", "hour", "morning", "always"])(value["hand"]) &&
    ["until", "from", "to", "awake"].every((k) => typeof value[k] === "number") &&
    Array.isArray(value["days"]) &&
    value["days"].every((d) => typeof d === "number" && d >= 0 && d <= 6) &&
    isBool(value["nightly"]) &&
    isBool(value["favourites"]) &&
    isBool(value["mentions"]),
  fallback: DEFAULT_QUIET,
});
sync.share<boolean>({ key: "openAtUnread", read: getOpenAtUnread, write: setOpenAtUnread, valid: isBool, fallback: true });
sync.share<boolean>({ key: "jumboEmoji", read: getJumboEmoji, write: setJumboEmoji, valid: isBool, fallback: true });
sync.share<ChatOrderPrefs>({
  key: "chatOrder",
  read: getChatOrder,
  write: setChatOrder,
  valid: (value): value is ChatOrderPrefs => isObject(value) && oneOf(CHAT_ORDERS.map((o) => o.id))(value["order"]) && isBool(value["channelsFirst"]),
  fallback: { order: "latest", channelsFirst: false },
});
sync.share<NodeOrderPrefs>({
  key: "nodeOrder",
  read: getNodeOrder,
  write: setNodeOrder,
  valid: (value): value is NodeOrderPrefs => isObject(value) && oneOf(NODE_ORDERS.map((o) => o.id))(value["order"]) && isBool(value["pinned"]),
  fallback: DEFAULT_NODE_ORDER,
});
sync.share({ key: "neighbourSort", read: getNeighbourSort, write: setNeighbourSort, valid: oneOf(NEIGHBOUR_SORTS.map((s) => s.id)), fallback: "signal" });
sync.share<PreviewMode>({ key: "linkPreview", read: previewMode, write: setPreviewMode, valid: oneOf<PreviewMode>(["off", "tap", "auto"]), fallback: "auto" });
sync.share<number>({ key: "sendTries", read: getSendTries, write: setSendTries, valid: inRange(1, SEND_TRIES_MAX), fallback: 5 });
sync.share<LookalikePrefs>({
  key: "lookalikes",
  read: getLookalikePrefs,
  write: setLookalikePrefs,
  // An older app shares the first two alone.
  valid: (value): value is LookalikePrefs =>
    isObject(value) && isBool(value["on"]) && isBool(value["near"]) && (value["cursive"] === undefined || isBool(value["cursive"])) && (value["read"] === undefined || isBool(value["read"])),
  fallback: { on: true, near: false, cursive: false, read: true },
});
sync.share<readonly string[]>({
  key: "recentReactions",
  read: recentReactions,
  write: setRecentReactions,
  valid: (value): value is string[] => Array.isArray(value) && value.length <= RECENT_SIZE && value.every((e) => typeof e === "string" && e.length <= 16),
  fallback: [],
});

// S3 attachment settings sync one field per entry so each stays well inside the 176-byte BLE
// frame limit, and `backup: false` keeps credentials out of exported backup files.
type PathStyleChoice = "auto" | "path" | "host";
const isPathStyleChoice = oneOf<PathStyleChoice>(["auto", "path", "host"]);
sync.share<boolean>({ key: "s3On", read: () => getAttachments().enabled, write: (enabled) => setAttachments({ enabled }), valid: isBool, fallback: false, backup: false });
sync.share<string>({ key: "s3Endpoint", read: () => getAttachments().endpoint, write: (endpoint) => setAttachments({ endpoint }), valid: isShortString, fallback: "", backup: false });
sync.share<string>({ key: "s3Bucket", read: () => getAttachments().bucket, write: (bucket) => setAttachments({ bucket }), valid: isShortString, fallback: "", backup: false });
sync.share<string>({ key: "s3Region", read: () => getAttachments().region, write: (region) => setAttachments({ region }), valid: isShortString, fallback: "", backup: false });
sync.share<string>({ key: "s3AccessKey", read: () => getAttachments().accessKey, write: (accessKey) => setAttachments({ accessKey }), valid: isShortString, fallback: "", backup: false });
sync.share<string>({ key: "s3SecretKey", read: () => getAttachments().secretKey, write: (secretKey) => setAttachments({ secretKey }), valid: isShortString, fallback: "", backup: false });
sync.share<string>({ key: "s3PublicBase", read: () => getAttachments().publicBase, write: (publicBase) => setAttachments({ publicBase }), valid: isShortString, fallback: "", backup: false });
sync.share<PathStyleChoice>({
  key: "s3PathStyle",
  read: () => {
    const mode = getAttachments().pathStyle;
    return mode === true ? "path" : mode === false ? "host" : "auto";
  },
  write: (choice) => setAttachments({ pathStyle: choice === "path" ? true : choice === "host" ? false : undefined }),
  valid: isPathStyleChoice,
  fallback: "auto",
  backup: false,
});

sync.shareEach<Background>({ key: "chatBackground", entries: () => backgroundPrefs().chat, write: setChatBackground, valid: isBackground });
// A chat's level and how long it lasts go as two settings, so the level is written alone: it must not end the other's while.
sync.shareEach<ChatLevel>({
  key: "chatLevel",
  entries: () => getNoticePrefs().chat,
  write: (conversation, level) => {
    const chat = { ...getNoticePrefs().chat };
    if (level) chat[conversation] = level;
    else delete chat[conversation];
    setNoticePrefs({ chat });
  },
  valid: isLevel,
});
sync.shareEach<number>({ key: "chatUntil", entries: () => getNoticePrefs().chatUntil, write: setChatUntil, valid: (value): value is number => typeof value === "number" });
sync.shareEach<Signal>({ key: "chatSound", entries: () => getNoticePrefs().chatSound, write: setChatSound, valid: isSignal });
sync.shareEach<AppNoticeLevel>({ key: "appLevel", entries: () => getNoticePrefs().appLevel, write: setAppLevel, valid: oneOf<AppNoticeLevel>(["all", "silent", "off"]) });
sync.shareEach<Signal>({ key: "appSound", entries: () => getNoticePrefs().appSound, write: setAppSound, valid: isSignal });
// A pin is the radio's: named `<radio>/<conversation>`, so the time it changed on one radio says nothing of another's.
sync.shareEach<Pin>({
  key: "pin",
  entries: () => {
    const on = radio();
    if (!on) return null;
    const owner = on.key.slice(0, 12);
    return Object.fromEntries(Object.entries(getPins(on.key, on.channels)).map(([conversation, pin]) => [`${owner}/${conversation}`, pin]));
  },
  write: (id, pin) => {
    const on = radio();
    const at = id.indexOf("/");
    if (on && id.slice(0, at) === on.key.slice(0, 12)) setPin(on.key, on.channels, id.slice(at + 1), pin);
  },
  valid: (value): value is Pin => isObject(value) && typeof value["at"] === "number" && (value["name"] === undefined || typeof value["name"] === "string"),
  untouched: (pin) => pin.at === 0,
  scope: () => radio()?.key ?? "",
});
// The senders blocked (#114): the read marks the two apps tell each other pass over their messages, so they must agree.
sync.shareEach<Block>({
  key: "blocked",
  entries: getBlocks,
  write: setBlock,
  valid: (value): value is Block => isObject(value) && typeof value["name"] === "string" && value["name"].length <= 64 && typeof value["at"] === "number",
});
sync.shareEach({ key: "battery", entries: batteryTypes, write: setBatteryType, valid: oneOf(BATTERY_TYPES.map((b) => b.value)) });
sync.shareEach<number>({ key: "antenna", entries: antennaHeights, write: setAntennaHeight, valid: inRange(0, 1000) });
