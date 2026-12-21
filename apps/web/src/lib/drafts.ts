/**
 * What was typed and not sent, one per conversation of each radio: it
 * outlives leaving the chat and restarting the app, and the chat list shows
 * it in place of the last message.
 */

import { useSyncExternalStore } from "react";
import { draftStorage } from "./draftStorage.js";
import { flushPlaceDrafts } from "./placeDraft.js";

const drafts = draftStorage<string>("meshnet.drafts");

/** Unlike a background save, failure here must prevent the updater from exiting. */
export function flushDrafts(): void {
  drafts.flush();
  flushPlaceDrafts();
}

export function getDraft(radio: string, conversation: string): string {
  return drafts.get(`${radio}/${conversation}`) ?? "";
}

export function setDraft(radio: string, conversation: string, text: string): void {
  drafts.set(`${radio}/${conversation}`, text.trim() ? text : null);
}

export function useDraft(radio: string, conversation: string): string {
  return useSyncExternalStore(drafts.subscribe, () => getDraft(radio, conversation));
}
