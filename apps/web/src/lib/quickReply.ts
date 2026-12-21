/**
 * A reply typed into a notice rather than in the chat (the desktop's own
 * cards): sent as the composer would send it, with lookalike letters packed
 * and, when it is too long for one message, in parts.
 */

import { AdvType, type MeshSession, parseConversation } from "@meshnet/meshcore";
import { ceilingOf, costOf, headerBytes, pathBytes, splitParts } from "./composer.js";
import { getLookalikePrefs, packLookalikes } from "./lookalikes.js";
import { getDraft, setDraft } from "./drafts.js";
import { noticeConversation, noticeTarget } from "./noticeTag.js";
import type { CardAction } from "./notify.js";

/** Only a stable radio identity can authorize a card action. A missing or
 * retired slot must never fall back to whichever radio is selected now. */
export async function actOnCard(
  action: CardAction,
  sessions: readonly MeshSession[],
): Promise<"done" | "draft" | "unavailable"> {
  const { radio } = noticeTarget(action.tag);
  const conversation = noticeConversation(action.tag);
  if (!radio || !conversation || !/^[0-9a-f]{64}$/i.test(radio)) return "unavailable";
  const radioLower = radio.toLowerCase();
  const session = sessions.find((s) => s.getState().self?.key.toLowerCase() === radioLower);
  if (action.action === "read") {
    if (!session) return "unavailable";
    session.markRead(conversation);
    return "done";
  }
  const body = action.text.trim();
  if (!body) return "done";
  if (!session?.isReady) {
    const earlier = getDraft(radioLower, conversation);
    setDraft(radioLower, conversation, earlier ? earlier + "\n" + body : body);
    return "draft";
  }
  await quickReply(session, radioLower, conversation, body);
  return "done";
}

async function quickReply(session: MeshSession, radio: string, conversation: string, body: string): Promise<void> {
  const state = session.getState();
  const target = parseConversation(conversation);
  const contact = target.kind === "contact" ? state.contacts[target.key] : undefined;
  const pack = (t: string) => packLookalikes(t, getLookalikePrefs());
  const prefix = target.kind === "channel" ? `${state.self?.name ?? ""}: ` : "";
  const header = target.kind === "channel" ? headerBytes("channel") : headerBytes("direct", contact ? pathBytes(contact.outPathLen) : 0);
  const kind = target.kind === "channel" ? "channel" : contact?.type === AdvType.Room ? "room" : "direct";
  const cost = costOf(body, { pack, prefix, ceiling: ceilingOf(kind), header, radio: null });
  if (cost.over <= 0) {
    await session.sendText(conversation, pack(body), { original: body });
    return;
  }
  for (const part of splitParts(pack(body), cost.budget)) {
    if (!session.isReady || session.getState().self?.key.toLowerCase() !== radio) throw new Error("not connected");
    await session.sendText(conversation, part);
  }
}
