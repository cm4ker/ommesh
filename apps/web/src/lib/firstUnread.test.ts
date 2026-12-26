import { test } from "node:test";
import assert from "node:assert/strict";
import { noteUnread, takeUnread } from "./firstUnread.js";
import { getNav, openConversation, shownConversation, subscribeNav } from "./nav.js";
import { getActiveSlot, subscribeRadios } from "./radios.js";

test("reading a chat as it opens leaves its unread count for the view (#239)", (t) => {
  const { id, session } = getActiveSlot();
  const unread = { "ch:1": 30 };
  // Wired as in App: the session reads the chat, its radio's unread total changes, and that calls this again.
  const counts: number[] = [];
  const update = () => {
    const conversation = shownConversation(getNav(), true);
    const count = conversation ? (session.getState().unread[conversation] ?? 0) : 0;
    if (conversation) counts.push(count);
    noteUnread(id, conversation, count);
    session.focus(conversation);
  };
  openConversation(null);
  (session as unknown as { set(patch: object): void }).set({ unread });
  const stops = [subscribeNav(update), subscribeRadios(update)];
  t.after(() => {
    for (const stop of stops) stop();
    session.focus(null);
    openConversation(null);
    noteUnread(id, null, 0);
  });

  openConversation("ch:1");
  assert.deepEqual(counts, [30, 0]);
  assert.equal(takeUnread("ch:1"), 30);
  assert.equal(takeUnread("ch:1"), 0);
});

test("a chat left before its view took the count opens with none", () => {
  noteUnread("a", "ch:1", 5);
  noteUnread("a", null, 0);
  noteUnread("a", "ch:1", 0);
  assert.equal(takeUnread("ch:1"), 0);
});

test("the same channel slot on another radio does not take the count", () => {
  noteUnread("a", "ch:1", 5);
  noteUnread("b", "ch:1", 0);
  assert.equal(takeUnread("ch:1"), 0);
});
