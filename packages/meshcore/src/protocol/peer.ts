/**
 * Peer-to-peer relay frames between apps sharing one radio — backed by Rust `meshcore-protocol::peer` via WASM.
 */

import * as wasm from "@meshnet/meshcore-wasm";

export const PEER_HELLO = 0;
export const PEER_ENTRY = 1;
export const PEER_KEEP = 2;
export const PEER_SAVED = 3;
export const KEEP_MIRRORS = 1;
export const KEEP_META = 2;
export const KEEP_VERSION = 2;
/** First phone relay that can route a tracked text's standard OK/SENT reply. */
export const TX_QUEUE_RELAY_VERSION = 3;

export function peerKeep(): Uint8Array {
  return wasm.peerKeep();
}

export function peerSaved(n: number, m = 0, k = 0): Uint8Array {
  return wasm.peerSaved(n >>> 0, m >>> 0, k >>> 0);
}

export type PeerSide = "phone" | "computer";

export const READ_MARK_PREFIX = "r:";
export const SETTING_PREFIX = "s:";
export const ECHO_PREFIX = "e:";
export const DELIVERY_PREFIX = "d:";

export function peerEntry(key: string, value: Uint8Array): Uint8Array {
  return wasm.peerEntry(key, value);
}

export function isMetaEntryKey(key: string): boolean {
  return wasm.isMetaEntryKey(key);
}

export interface ReadMark {
  timestamp: number;
  hash: number;
}

export function readMarkValue(mark: ReadMark): Uint8Array {
  return wasm.readMarkValue(mark.timestamp >>> 0, mark.hash >>> 0);
}

export function readMarkOf(value: Uint8Array): ReadMark | null {
  return (wasm.readMarkOf(value) as ReadMark | null) ?? null;
}

export interface PeerEchoKey {
  outgoing: boolean;
  conversation: string;
  timestamp: number;
  hash: number;
}

export interface PeerEcho {
  path: string[];
  snr: number;
}

export function echoEntryKey(outgoing: boolean, conversation: string, timestamp: number, hash: number): string {
  return wasm.echoEntryKey(outgoing, conversation, timestamp >>> 0, hash >>> 0);
}

export function parseEchoKey(key: string): PeerEchoKey | null {
  return (wasm.parseEchoKey(key) as PeerEchoKey | null) ?? null;
}

export function echoEntryValue(echoes: readonly PeerEcho[], maxBytes: number): Uint8Array {
  return wasm.echoEntryValue(echoes, maxBytes >>> 0);
}

export function echoesOf(value: Uint8Array): PeerEcho[] | null {
  return (wasm.echoesOf(value) as PeerEcho[] | null) ?? null;
}

export interface PeerDeliveryKey {
  conversation: string;
  timestamp: number;
  hash: number;
}

export interface PeerDelivery {
  delivered: boolean;
  flood: boolean;
  roundTripMs: number | null;
  route: string[] | null;
}

export function deliveryEntryKey(conversation: string, timestamp: number, hash: number): string {
  return wasm.deliveryEntryKey(conversation, timestamp >>> 0, hash >>> 0);
}

export function parseDeliveryKey(key: string): PeerDeliveryKey | null {
  return (wasm.parseDeliveryKey(key) as PeerDeliveryKey | null) ?? null;
}

export function deliveryEntryValue(delivery: PeerDelivery): Uint8Array {
  return wasm.deliveryEntryValue(delivery);
}

export function deliveryOf(value: Uint8Array): PeerDelivery | null {
  return (wasm.deliveryOf(value) as PeerDelivery | null) ?? null;
}

/** FNV-1a over the text as UTF-8. */
export function textHash(text: string): number {
  return wasm.textHash(text) >>> 0;
}
