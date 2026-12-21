import { test } from "node:test";
import assert from "node:assert/strict";
import { AdvType, type SessionState } from "@meshnet/meshcore";
import { badgePng, badgeText, trayUnread, unreadSplit } from "./tray.js";

const BOB = "0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20";
const ROOM = "2102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20";

function state(unread: Record<string, number>): SessionState {
  return { unread, contacts: { [ROOM]: { key: ROOM, type: AdvType.Room } } } as unknown as SessionState;
}

test("people and chats are counted apart", () => {
  assert.deepEqual(unreadSplit(state({ [`c:${BOB}`]: 2, "ch:0": 3, "ch:1": 1, [`c:${ROOM}`]: 4 })), { direct: 2, chats: 8 });
});

test("a sender known only by prefix is a person", () => {
  assert.deepEqual(unreadSplit(state({ "p:0102030405": 1 })), { direct: 1, chats: 0 });
});

test("nothing unread is nothing", () => {
  assert.deepEqual(unreadSplit(state({ "ch:0": 0 })), { direct: 0, chats: 0 });
});

test("the badge reads the count up to two digits", () => {
  assert.equal(badgeText(7), "7");
  assert.equal(badgeText(99), "99");
  assert.equal(badgeText(100), "99+");
});

test("no badge while nothing is unread", () => {
  assert.equal(badgePng({ direct: 0, chats: 0 }), null);
});

test("the tray counts background radios without combining their channel identities", () => {
  const one = state({ ["c:" + BOB]: 2, "ch:0": 4 });
  const two = state({ ["c:" + ROOM]: 3, "ch:0": 1 });
  assert.deepEqual(trayUnread([one, two]), { direct: 2, chats: 8 });
  assert.deepEqual(trayUnread([two, one]), { direct: 2, chats: 8 });
  assert.deepEqual(trayUnread([]), { direct: 0, chats: 0 });
});

test("tray unread split counts a four-part message once", () => {
  const parts = [1, 2, 3, 4].map((n) => ({
    id: `p${n}`,
    conversation: `c:${BOB}`,
    direction: "in" as const,
    text: `chunk (${n}/4)`,
    sender: "Bob",
    senderPrefix: null,
    timestamp: n,
    receivedAt: n * 1000,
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
  }));
  const s = {
    unread: { [`c:${BOB}`]: 4, "ch:0": 1 },
    contacts: { [ROOM]: { key: ROOM, type: AdvType.Room } },
    messages: parts,
  } as unknown as SessionState;
  assert.deepEqual(unreadSplit(s), { direct: 1, chats: 1 });
  assert.deepEqual(trayUnread([s, state({ "ch:0": 2 })]), { direct: 1, chats: 3 });
});
