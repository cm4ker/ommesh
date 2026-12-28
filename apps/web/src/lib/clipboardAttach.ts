/**
 * Native iOS clipboard image bridge for the Capacitor shell (`ClipboardAttachPlugin`
 * in `apps/mobile/ios/App/App/MeshViewController.swift`).
 *
 * WKWebView's `<textarea>` does not offer Paste when `UIPasteboard` holds only an
 * image, and `navigator.clipboard.read()` is unreliable inside `capacitor://`. The
 * native plugin reads `UIPasteboard.general` on demand for the Attach menu and
 * adds a localized "Paste image" item to the iOS edit menu while the composer has
 * focus and the pasteboard holds an image.
 */

import { t } from "../i18n/index.js";
import { nameOfPaste } from "./attachments.js";
import { isCapacitor, nativePlatform } from "./platform.js";

export interface NativeClipboardPayload {
  base64?: string;
  mime?: string;
  name?: string;
  error?: "too-big" | "empty";
  size?: number;
}

export type NativeClipboardResult =
  | { status: "ok"; file: File }
  | { status: "too-big"; size: number }
  | { status: "empty" };

interface ClipboardAttachPlugin {
  readImage(): Promise<NativeClipboardPayload>;
  set(options: { title?: string }): Promise<void>;
  addListener(event: "paste", listener: (data: NativeClipboardPayload) => void): Promise<unknown>;
}

/** Whether the iOS Capacitor shell provides the native clipboard image bridge. */
export const nativeClipboardAttach = typeof window !== "undefined" && isCapacitor() && nativePlatform() === "ios";

let onNativePaste: ((res: NativeClipboardResult) => void) | null = null;
let offered = false;
// Kept in a box: a promise resolved with the plugin's proxy itself would ask it for `then` and hang.
let plugin: Promise<{ it: ClipboardAttachPlugin } | null> | null = null;

function load(): Promise<{ it: ClipboardAttachPlugin } | null> {
  plugin ??= import("@capacitor/core")
    .then(({ registerPlugin }) => {
      const it = registerPlugin<ClipboardAttachPlugin>("ClipboardAttach");
      void it.addListener("paste", (data) => onNativePaste?.(decodeNativeClipboard(data))).catch(() => undefined);
      return { it };
    })
    .catch(() => null);
  return plugin;
}

/** Turns a base64 payload from iOS `UIPasteboard` into a `File` the attachment pipeline takes. */
export function decodeNativeClipboard(data: NativeClipboardPayload | null | undefined): NativeClipboardResult {
  if (!data) return { status: "empty" };
  if (data.error === "too-big") return { status: "too-big", size: data.size ?? 0 };
  if (!data.base64) return { status: "empty" };
  try {
    const raw = atob(data.base64);
    const bytes = new Uint8Array(raw.length);
    for (let i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
    if (bytes.length === 0) return { status: "empty" };
    const mime = data.mime || "image/png";
    const name = data.name?.trim() || nameOfPaste(new File([], "", { type: mime }));
    return { status: "ok", file: new File([bytes], name, { type: mime }) };
  } catch {
    return { status: "empty" };
  }
}

/** Reads an image directly from iOS `UIPasteboard.general`. */
export async function readNativeClipboardImage(): Promise<NativeClipboardResult> {
  if (!nativeClipboardAttach) return { status: "empty" };
  const box = await load();
  if (!box) return { status: "empty" };
  try {
    return decodeNativeClipboard(await box.it.readImage());
  } catch {
    return { status: "empty" };
  }
}

/**
 * Offers "Paste image" in the iOS text edit menu while the composer has focus,
 * and clears it on blur so other fields are unaffected.
 */
export function offerNativeImagePaste(handler: ((res: NativeClipboardResult) => void) | null): void {
  onNativePaste = handler;
  if (!nativeClipboardAttach || offered === (handler !== null)) return;
  offered = handler !== null;
  const options = offered ? { title: t("chats.attach.pasteImage") } : {};
  void load().then((box) => box?.it.set(options).catch(() => undefined));
}
