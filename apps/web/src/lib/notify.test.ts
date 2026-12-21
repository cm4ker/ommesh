import { after, before, beforeEach, test } from "node:test";
import assert from "node:assert/strict";
import { Capacitor } from "@capacitor/core";
import type { Notice } from "./announce.js";
import { dismissBanner, getBanner, showBanner } from "./banner.js";
import type { NativeNotice } from "./nativeNotices.js";
import { DEFAULT_PREFS, setNoticePrefs } from "./noticePrefs.js";
import type { SessionState } from "@meshnet/meshcore";
import { t } from "../i18n/index.js";
import { askPermissionOnce, noticeId, notify, pageOnScreen, tellChannels, withdraw } from "./notify.js";

const calls: { plugin: string; method: string; options: unknown }[] = [];
let platform = "ios";
const page = { visibilityState: "visible", hasFocus: () => true };
const originalWindow = Object.getOwnPropertyDescriptor(globalThis, "window");
const originalDocument = Object.getOwnPropertyDescriptor(globalThis, "document");

// Exercise the real Capacitor proxy up to the native boundary. This catches
// notices discarded by our code before they ever reach the native plugin.
const methods = (plugin: string, names: string[]) => ({ name: plugin, methods: names.map((name) => ({ name, rtype: "promise" })) });
Object.assign(Capacitor, {
  isNativePlatform: () => true,
  getPlatform: () => platform,
  PluginHeaders: [
    methods("LocalNotifications", ["checkPermissions", "requestPermissions", "removeDeliveredNotificationsById"]),
    methods("MeshWatch", ["post", "chime", "openSettings"]),
    methods("MeshRelay", ["announced", "configure"]),
    methods("Notices", ["post", "cancel", "chime", "channels", "openSettings"]),
  ],
  nativePromise: async (plugin: string, method: string, options: unknown) => {
    calls.push({ plugin, method, options });
    if (method === "checkPermissions") return { display: "prompt" };
    if (method === "requestPermissions") return { display: "granted" };
    return {};
  },
});
Object.defineProperty(globalThis, "window", { configurable: true, value: { Capacitor } });
Object.defineProperty(globalThis, "document", { configurable: true, value: page });

const channelMessage: Notice = {
  title: "Alice in Field team",
  body: "New message",
  tag: "c:ch:1",
  kind: "chats",
  face: { name: "Alice" },
};

/** No contacts: every chat but a channel is a person's. */
const state = { contacts: {} } as unknown as SessionState;

/** Lets calls the page does not wait for (the banner's signal) reach the native side. */
const settle = () => new Promise((resolve) => setTimeout(resolve, 20));

// The first native call imports the plugin layer; done once here, it is not racing the first test.
before(async () => {
  await withdraw(channelMessage.tag);
});

beforeEach(async () => {
  setNoticePrefs({ shownBy: DEFAULT_PREFS.shownBy, sounds: DEFAULT_PREFS.sounds, chatSound: {} });
  dismissBanner();
  await settle();
  calls.length = 0;
  platform = "ios";
  page.visibilityState = "visible";
  page.hasFocus = () => true;
});

after(() => {
  if (originalWindow) Object.defineProperty(globalThis, "window", originalWindow);
  else Reflect.deleteProperty(globalThis, "window");
  if (originalDocument) Object.defineProperty(globalThis, "document", originalDocument);
  else Reflect.deleteProperty(globalThis, "document");
});

test("an iOS message goes to the native side with the app's signal, in words alone", async () => {
  await notify(channelMessage);
  assert.equal(calls[0]?.plugin, "MeshWatch");
  assert.equal(calls[0]?.method, "post");
  // The writer's circle stays behind: a watch the phone passes the notice to has no room for it.
  assert.deepEqual(calls[0]?.options, {
    id: noticeId("c:ch:1"),
    tag: "c:ch:1",
    title: "Alice in Field team",
    body: "New message",
    kind: "chats",
    sound: "signal_chirp.wav",
    silent: false,
    quiet: false,
  } satisfies NativeNotice);
});

test("an iOS notice the page shows tells the radio core, after it is posted, that it needs no stand-in", async () => {
  await notify(channelMessage);
  assert.deepEqual(calls.map(({ plugin, method, options }) => ({ plugin, method, tag: method === "announced" ? options : undefined })), [
    { plugin: "MeshWatch", method: "post", tag: undefined },
    { plugin: "MeshRelay", method: "announced", tag: { tag: "c:ch:1" } },
  ]);
});

test("a quiet signal posts a notice without a sound", async () => {
  setNoticePrefs({ sounds: { ...DEFAULT_PREFS.sounds, chats: "none" } });
  await settle();
  calls.length = 0;
  await notify(channelMessage);
  assert.equal((calls[0]?.options as NativeNotice).sound, null);
});

test("a later notice of a burst keeps Android's channel for the signal, and drops the sound this once", async () => {
  platform = "android";
  await notify({ ...channelMessage, silent: true });
  const native = calls.find((c) => c.method === "post")?.options as NativeNotice;
  assert.equal(native.sound, "signal_chirp.wav");
  assert.equal(native.silent, true);
});

test("a later notice of a burst shows its banner without the signal", async () => {
  setNoticePrefs({ shownBy: "app" });
  await settle();
  calls.length = 0;
  await notify({ ...channelMessage, silent: true });
  await settle();
  assert.equal(getBanner()?.notice.tag, "c:ch:1");
  assert.deepEqual(calls, []);
});

test("a phone's page is on screen while it is visible, whatever it says about focus", () => {
  assert.equal(pageOnScreen(), true);
  page.hasFocus = () => false;
  assert.equal(pageOnScreen(), true);
  // WKWebView may still report focus after the phone locks.
  page.hasFocus = () => true;
  page.visibilityState = "hidden";
  assert.equal(pageOnScreen(), false);
});

test("a notice keeps one id per tag, so the next replaces it and a withdrawal finds it", async () => {
  await notify(channelMessage);
  await notify({ ...channelMessage, title: "Field team · 2 new", body: "one\ntwo" });
  await withdraw("c:ch:1");
  const ids = calls.filter((c) => c.method === "post").map((c) => (c.options as NativeNotice).id);
  assert.deepEqual(ids, [noticeId("c:ch:1"), noticeId("c:ch:1")]);
  assert.notEqual(noticeId("c:ch:1"), noticeId("c:ch:2"));
  assert.ok(noticeId("c:ch:1") > 0);
  assert.deepEqual(calls.at(-1), { plugin: "LocalNotifications", method: "removeDeliveredNotificationsById", options: { ids: [noticeId("c:ch:1")] } });
});

test("with the app's own notices, a phone on screen shows a banner and plays the signal, not a system notice", async () => {
  setNoticePrefs({ shownBy: "app" });
  await settle();
  calls.length = 0;
  await notify(channelMessage);
  // The signal plays alongside the banner, not before it shows.
  await settle();
  assert.equal(getBanner()?.notice.tag, "c:ch:1");
  assert.deepEqual(calls.map((c) => [c.plugin, c.method]), [["MeshWatch", "chime"]]);
  assert.deepEqual(calls[0]?.options, { signal: "chirp" });
});

test("with the app's own notices, a hidden phone app still gets the system's", async () => {
  setNoticePrefs({ shownBy: "app" });
  await settle();
  calls.length = 0;
  page.visibilityState = "hidden";
  await notify(channelMessage);
  assert.equal(calls.filter((c) => c.method === "post").length, 1);
});

test("a banner goes when what it said is withdrawn, and only then", async () => {
  showBanner(channelMessage);
  await withdraw("c:ch:2");
  assert.equal(getBanner()?.notice.tag, "c:ch:1");
  await withdraw("c:ch:1");
  assert.equal(getBanner(), null);
});

test("the first connection checks and requests notification permission", async () => {
  await askPermissionOnce();
  assert.deepEqual(calls.map(({ plugin, method }) => ({ plugin, method })), [
    { plugin: "LocalNotifications", method: "checkPermissions" },
    { plugin: "LocalNotifications", method: "requestPermissions" },
  ]);
});

test("Android makes its channels ring with the sounds, posts through its own plugin and withdraws there, never calling the iOS one", async () => {
  platform = "android";
  await tellChannels(state, true);
  await notify(channelMessage);
  await withdraw("c:ch:1");
  assert.deepEqual(calls.map((c) => `${c.plugin}.${c.method}`), ["Notices.channels", "Notices.post", "MeshRelay.announced", "Notices.cancel"]);
  assert.deepEqual(calls[0]?.options, {
    wanted: [
      { kind: "direct", sound: "signal_chirp.wav", label: null },
      { kind: "chats", sound: "signal_chirp.wav", label: null },
      { kind: "nodes", sound: "signal_chirp.wav", label: null },
      { kind: "apps", sound: "signal_hop.wav", label: null },
    ],
  });
  const native = calls[1]?.options as NativeNotice;
  assert.equal(native.kind, "chats");
  assert.equal(native.sound, "signal_chirp.wav");
  assert.deepEqual(calls[3]?.options, { id: noticeId("c:ch:1") });
});

test("a chat's own sound rings its notice, and the other chats ring with their kind's", async () => {
  setNoticePrefs({ sounds: { ...DEFAULT_PREFS.sounds, chats: "hop" }, chatSound: { "ch:1": "roger" } });
  await notify(channelMessage);
  await notify({ ...channelMessage, tag: "c:ch:2" });
  const sounds = calls.filter((c) => c.method === "post").map((c) => (c.options as NativeNotice).sound);
  assert.deepEqual(sounds, ["signal_roger.wav", "signal_hop.wav"]);
});

test("on Android a chat's own sound has a channel beside its kind's, named after the sound, and is told only when that changes", async () => {
  platform = "android";
  setNoticePrefs({ chatSound: { "ch:1": "roger", "ch:2": "roger", "c:a1": "chirp" } });
  await tellChannels(state, true);
  await tellChannels(state);
  const told = calls.filter((c) => c.method === "channels");
  assert.equal(told.length, 1);
  assert.deepEqual((told[0]?.options as { wanted: unknown[] }).wanted.slice(4), [{ kind: "chats", sound: "signal_roger.wav", label: t("radio.signals.roger") }]);
});

test("iOS keeps the same notice across slot changes and acknowledges only its radio", async () => {
  const deviceId = "01234567-89ab-cdef-0123-456789abcdef";
  const tag = "r:" + deviceId.toUpperCase() + "|" + channelMessage.tag;
  await notify(channelMessage, deviceId);
  await notify({ ...channelMessage, tag: "r:slot2|" + channelMessage.tag }, deviceId);
  const notices = calls.filter((c) => c.method === "post").map((c) => c.options as NativeNotice);
  assert.deepEqual(notices.map((n) => [n.id, n.tag]), [[noticeId(tag), tag], [noticeId(tag), tag]]);
  assert.deepEqual(calls.filter((c) => c.method === "announced").map((c) => c.options), [
    { tag: channelMessage.tag, deviceId: deviceId.toUpperCase() },
    { tag: channelMessage.tag, deviceId: deviceId.toUpperCase() },
  ]);
  await withdraw("r:slot1|" + channelMessage.tag, deviceId);
  const removal = calls.at(-1)?.options as { ids: number[] };
  assert.ok(removal.ids.includes(noticeId(tag)));
});

test("iOS does not replace another radio's notice for the same conversation", async () => {
  const first = "01234567-89AB-CDEF-0123-456789ABCDEF";
  const second = "11234567-89AB-CDEF-0123-456789ABCDEF";
  await notify(channelMessage, first);
  await notify(channelMessage, second);
  const posts = calls.filter((c) => c.method === "post").map((c) => c.options as NativeNotice);
  assert.equal(posts.length, 2);
  assert.notEqual(posts[0]!.id, posts[1]!.id);
  await withdraw(channelMessage.tag, first);
  const removal = calls.at(-1)?.options as { ids: number[] };
  assert.ok(removal.ids.includes(posts[0]!.id));
  assert.ok(!removal.ids.includes(posts[1]!.id));
});

test("iOS keeps per-chat custom and muted sounds when scoped to a radio deviceId", async () => {
  const deviceId = "01234567-89ab-cdef-0123-456789abcdef";
  setNoticePrefs({
    sounds: { ...DEFAULT_PREFS.sounds, chats: "hop" },
    chatSound: { "ch:1": "roger", "ch:2": "none" },
  });
  await settle();
  calls.length = 0;

  await notify(channelMessage, deviceId);
  await notify({ ...channelMessage, tag: "c:ch:2" }, deviceId);
  const posts = calls.filter((c) => c.method === "post").map((c) => c.options as NativeNotice);
  assert.deepEqual(posts.map((n) => n.sound), ["signal_roger.wav", null]);

  // In-app banner chime must also honor per-chat sound and mute.
  setNoticePrefs({
    shownBy: "app",
    sounds: { ...DEFAULT_PREFS.sounds, chats: "hop" },
    chatSound: { "ch:1": "roger", "ch:2": "none" },
  });
  await settle();
  calls.length = 0;
  await notify(channelMessage, deviceId);
  await notify({ ...channelMessage, tag: "c:ch:2" }, deviceId);
  await settle();
  const chimes = calls.filter((c) => c.method === "chime").map((c) => c.options);
  assert.deepEqual(chimes, [{ signal: "roger" }]);
});
