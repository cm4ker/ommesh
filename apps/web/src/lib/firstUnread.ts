import { useSyncExternalStore } from "react";
import { readSetting, writeSetting } from "./storage.js";

/**
 * Where a chat opens: at its first unread message, or at its latest one.
 *
 * The session marks a chat read the moment it comes on screen, before its view
 * draws, so the count is noted here first and the view takes it on opening.
 */

const KEY = "meshnet.openAtUnread";
let openAtUnread = readSetting<boolean>(KEY, true);
const listeners = new Set<() => void>();

export function setOpenAtUnread(on: boolean): void {
  openAtUnread = on;
  writeSetting(KEY, on);
  for (const listener of listeners) listener();
}

export function getOpenAtUnread(): boolean {
  return openAtUnread;
}

export function useOpenAtUnread(): boolean {
  return useSyncExternalStore(
    (listener) => {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    () => openAtUnread,
  );
}

let noted: { conversation: string; count: number } | null = null;
/** The chat last noted, with its radio: two radios may each have a channel in the same slot. */
let shown: string | null = null;

/**
 * The conversation on screen, with the unread count it had; called just before the session reads it.
 *
 * Reading it changes the radio's unread total, which calls this again for the same chat, with none
 * left unread and its view not drawn yet. That zero must not take the place of the count (#239).
 */
export function noteUnread(radio: string, conversation: string | null, count: number): void {
  const now = conversation ? `${radio}:${conversation}` : null;
  if (now !== null && now === shown && count === 0) return;
  shown = now;
  noted = conversation ? { conversation, count } : null;
}

/** How many were unread when the conversation came on screen; taken once, by the view that opens it. */
export function takeUnread(conversation: string): number {
  if (noted?.conversation !== conversation) return 0;
  const { count } = noted;
  noted = null;
  return count;
}
