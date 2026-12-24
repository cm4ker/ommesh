/**
 * Group / channel packet encryption & MAC (AES-128-ECB + HMAC-SHA256) — backed by Rust
 * `meshcore-protocol::group` via WASM (works everywhere, including plain HTTP without WebCrypto).
 */

import * as wasm from "@meshnet/meshcore-wasm";

/** The longest `name: text` this client puts in a channel message (10 cipher blocks). */
export const CHANNEL_TEXT_LEN = 155;

/** Whether a repeater's copy of our channel message could reach the app at all. */
export function relaysAudible(senderName: string, text: string): boolean {
  return wasm.relaysAudible(senderName, text);
}

/** The first byte of SHA-256 of the secret: how a packet names its channel. */
export async function channelHash(secret: Uint8Array): Promise<number> {
  return wasm.channelHash(secret);
}

/** The payload of a group packet: channel hash, MAC, cipher text of `plain`. */
export async function groupPayload(secret: Uint8Array, plain: Uint8Array): Promise<Uint8Array> {
  return wasm.groupPayload(secret, plain);
}

/** The payload of a channel text message (`timestamp`, `TXT_TYPE_PLAIN`, `name: text`). */
export async function groupTextPayload(secret: Uint8Array, timestamp: number, senderName: string, text: string): Promise<Uint8Array> {
  return wasm.groupTextPayload(secret, timestamp >>> 0, senderName, text);
}

/** The payload of a channel datagram (`dataType`, `length`, `data`). */
export async function groupDataPayload(secret: Uint8Array, dataType: number, data: Uint8Array): Promise<Uint8Array> {
  return wasm.groupDataPayload(secret, dataType & 0xffff, data);
}

/** The payload of an overheard channel message (`timestamp`, `txtType << 2`, `text`). */
export async function heardGroupTextPayload(secret: Uint8Array, timestamp: number, txtType: number, text: string): Promise<Uint8Array> {
  return wasm.heardGroupTextPayload(secret, timestamp >>> 0, txtType & 0xff, text);
}

export interface DecryptedGroupText {
  timestamp: number;
  txtType: number;
  text: string;
}

/** Verifies MAC and decrypts a raw `PT_GRP_TXT` payload (`[ch_hash, mac2, cipher...]`). */
export function decryptGroupTextPayload(secret: Uint8Array, raw: Uint8Array): DecryptedGroupText | null {
  return (wasm.decryptGroupTextPayload(secret, raw) as DecryptedGroupText | null) ?? null;
}
