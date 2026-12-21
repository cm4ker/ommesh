import assert from "node:assert/strict";
import { test } from "node:test";
import { MeshSession } from "@meshnet/meshcore";
import { getDraft, setDraft } from "./drafts.js";
import { noticeConversation, radioNoticeTag } from "./noticeTag.js";
import { actOnCard } from "./quickReply.js";

const key = "a1".repeat(32);
const other = "b2".repeat(32);
const tag = radioNoticeTag(key, "c:ch:0");

function radio(identity: string, actions: string[]) {
  const session = new MeshSession();
  const base = session.getState();
  const state = { ...base, self: { ...base.self!, key: identity, name: "test" } };
  session.getState = () => state;
  Object.defineProperty(session, "isReady", { value: true });
  session.markRead = (chat) => { actions.push("read " + chat); };
  session.sendText = async (chat, body) => {
    actions.push(chat + " " + body);
    return base.messages[0]!;
  };
  return session;
}

test("a card shown before a second radio was added still replies and reads on the originating radio", async () => {
  const a: string[] = [], b: string[] = [];
  const sessions = [radio(other, b), radio(key, a)];
  assert.equal(noticeConversation(tag), "ch:0");
  assert.equal(noticeConversation(radioNoticeTag(key, "c:")), null);
  assert.equal(noticeConversation(radioNoticeTag(key, "n:node")), null);
  assert.equal(await actOnCard({ action: "reply", tag, text: "hello" }, sessions), "done");
  assert.equal(await actOnCard({ action: "read", tag }, sessions), "done");
  assert.deepEqual(a, ["ch:0 hello", "read ch:0"]);
  assert.deepEqual(b, []);
});

test("a retired radio keeps a reply in its own draft and never falls back to the active chat", async () => {
  const actions: string[] = [];
  const sessions = [radio(other, actions)];
  setDraft(key, "ch:0", "previous");
  assert.equal(await actOnCard({ action: "reply", tag, text: "new" }, sessions), "draft");
  assert.equal(getDraft(key, "ch:0"), "previous\nnew");
  assert.equal(getDraft(other, "ch:0"), "");
  setDraft(key, "ch:0", "");
  assert.equal(await actOnCard({ action: "read", tag }, sessions), "unavailable");
  for (const raw of ["c:ch:0", "r:slot-1|c:ch:0", "r:|c:ch:0", radioNoticeTag(key, "c:")]) {
    assert.equal(await actOnCard({ action: "reply", tag: raw, text: "test" }, sessions), "unavailable");
  }
  assert.deepEqual(actions, []);
});
