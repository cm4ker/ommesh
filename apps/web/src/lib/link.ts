/**
 * Connecting, and reconnecting: facade over the currently active radio slot
 * (or the pending add-radio slot while `ConnectView` is open in add mode).
 *
 * Per-slot state machines live in `linkController.ts`, coordinated by `radios.ts`.
 */

import { useSyncExternalStore } from "react";
import type { Connector, FoundDevice } from "../transports/index.js";
import { CONNECT_TRIES, type LinkState } from "./linkController.js";
import {
  autoConnectAll,
  connectRadio,
  currentLinkController,
  disconnectActiveOrCancelAdd,
  subscribeActiveLink,
} from "./radios.js";

export { CONNECT_TRIES, type LinkState };

export function getLink(): LinkState {
  return currentLinkController().getState();
}

export function useLink(): LinkState {
  return useSyncExternalStore(subscribeActiveLink, () => currentLinkController().getState());
}

export function connectWith(connector: Connector, device: FoundDevice | null): Promise<void> {
  return connectRadio(connector, device);
}

export function beginPairLink(): Promise<boolean> {
  return currentLinkController().beginPairLink();
}

export function cancelPairLink(): Promise<void> {
  return currentLinkController().cancelPairLink();
}

export function pairLink(pin: string): Promise<void> {
  return currentLinkController().pairLink(pin);
}

export function disconnect(): Promise<void> {
  return disconnectActiveOrCancelAdd();
}

export function cancelConnect(): Promise<void> {
  return disconnectActiveOrCancelAdd();
}

export function reconnectNow(): void {
  currentLinkController().reconnectNow();
}

export function autoConnect(): Promise<void> {
  return autoConnectAll();
}
