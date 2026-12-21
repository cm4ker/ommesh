/**
 * BLE through the desktop shell's plugin (`tauri-plugin-blec`, btleplug
 * underneath): the shell scans and lists, the client picks. One connection at
 * a time is what the plugin offers. Keep a second slot from replacing the first.
 */

import { BaseTransport, BLE } from "@meshnet/meshcore";
import type { Connector, FoundDevice } from "./types.js";
import { t } from "../i18n/index.js";

type Blec = typeof import("@mnlphlp/plugin-blec");

let plugin: Promise<Blec> | null = null;
async function blec(): Promise<Blec> {
  await finishListing();
  plugin ??= import("@mnlphlp/plugin-blec");
  return plugin;
}

let owner: TauriBleTransport | null = null;

class TauriBleTransport extends BaseTransport {
  private closing: Promise<void> | null = null;
  readonly kind = "ble" as const;

  constructor(
    private readonly api: Blec,
    readonly label: string,
  ) {
    super();
  }

  async send(frame: Uint8Array): Promise<void> {
    if (this.isClosed || owner !== this || this.closing) throw new Error("Bluetooth device disconnected");
    // With response, on purpose. The firmware's UART characteristics demand an
    // encrypted, MITM-protected link (the PIN pairing); an unacknowledged
    // write to one over a link that is not yet encrypted is dropped by the
    // stack without a word, whereas an acknowledged write either makes
    // Windows raise the link to the bond's encryption or fails out loud.
    try {
      await this.api.send(BLE.rx, Array.from(frame), "withResponse", BLE.service);
    } catch (error) {
      throw new Error(explainBleError(error));
    }
  }

  receive(data: number[]): void {
    if (data.length === 0) return;
    this.emitFrame(Uint8Array.from(data));
  }

  onDropped(): void {
    if (owner !== this || this.closing) return;
    this.emitClose(new Error("Bluetooth device disconnected"));
    void this.shutdown();
  }

  protected shutdown(): Promise<void> {
    return this.closing ??= Promise.resolve().then(() => this.release());
  }

  private async release(): Promise<void> {
    if (owner !== this) return;
    try {
      await this.api.unsubscribe(BLE.tx, BLE.service);
    } catch {
      // Already gone.
    }
    try {
      await this.api.disconnect();
    } catch {
      // Already gone.
    } finally {
      if (owner === this) owner = null;
    }
  }
}

/** The words the stack uses when the bond is missing or stale, turned into what to do about it. */
function explainBleError(error: unknown): string {
  const text = error instanceof Error ? error.message : String(error);
  if (/auth|encrypt|pair|bond|access.?denied|insufficient/i.test(text)) {
    return t("connect.error.bleWantsPairing", { error: text });
  }
  return text;
}

function looksLikeRadio(device: import("@mnlphlp/plugin-blec").BleDevice): boolean {
  return (
    device.services.some((s) => s.toLowerCase() === BLE.service) ||
    (device.name?.startsWith(BLE.namePrefix) ?? false)
  );
}

function found(device: import("@mnlphlp/plugin-blec").BleDevice): FoundDevice {
  return {
    id: device.address,
    name: device.name || "MeshCore",
    detail: device.address,
    rssi: device.rssi || null,
  };
}

const SCAN_MS = 10_000;

let scanUpdates: Promise<void> | undefined;
let scanState: ((scanning: boolean) => void) | undefined;
let listing: { cancel: () => void; done: Promise<void> } | undefined;

async function finishListing(): Promise<void> {
  const active = listing;
  if (!active) return;
  active.cancel();
  await active.done;
}

/** The plugin resolves startScan when it launches its background task.
 * Keep one state listener for the webview. A new listener also receives an
 * initial snapshot, so wait for the start before accepting a stop. */
async function listRadios(api: Blec, onFound: (devices: FoundDevice[]) => void, signal: AbortSignal) {
  const allowed = await api.checkPermissions(true);
  if (signal.aborted) return;
  if (!allowed) throw new Error(t("connect.error.blePermission"));
  scanUpdates ??= api.getScanningUpdates((value) => scanState?.(value)).catch((error) => {
    scanUpdates = undefined;
    throw error;
  });
  await scanUpdates;
  if (signal.aborted) return;

  const seen = new Map<string, FoundDevice>();
  let started = false;
  let completed = false;
  let cancelled = false;
  let finish!: () => void;
  const end = new Promise<void>((resolve) => { finish = resolve; });
  const cancel = () => { cancelled = true; finish(); };
  scanState = (scanning) => {
    if (scanning) started = true;
    else if (started) { completed = true; finish(); }
  };
  signal.addEventListener("abort", cancel, { once: true });
  const run = async () => {
    await api.startScan((devices) => {
      if (completed || cancelled) return;
      for (const d of devices) if (looksLikeRadio(d)) seen.set(d.address, found(d));
      onFound([...seen.values()]);
    }, SCAN_MS);
    // Allow time for the last native batch. Bound the wait if the adapter disappears.
    const fallback = setTimeout(cancel, SCAN_MS + 1000);
    await end;
    clearTimeout(fallback);
    // An abort during startup must stop the scan after it has started.
    if (!completed) await api.stopScan().catch(() => undefined);
  };
  const task = run();
  const active = { cancel, done: task.catch(() => undefined) };
  listing = active;
  try {
    await task;
  } finally {
    cancelled = true;
    signal.removeEventListener("abort", cancel);
    if (listing === active) {
      listing = undefined;
      scanState = undefined;
    }
  }
}

export const tauriBleConnector: Connector = {
  id: "tauri-ble",
  kind: "ble",
  get title() {
    return t("connect.transport.bluetooth");
  },
  get description() {
    return t("connect.describe.shellBle");
  },
  mode: "scan",

  async scan(onFound, signal) {
    if (signal.aborted) return;
    try {
      const api = await blec();
      if (!signal.aborted) await listRadios(api, onFound, signal);
    } catch (error) {
      if (signal.aborted) return;
      const text = error instanceof Error ? error.message : String(error);
      if (/no bluetooth adapters found/i.test(text)) throw new Error(t("connect.error.noBleAdapter"));
      if (/system_bus_socket|org\.bluez.*service|service.*org\.bluez/i.test(text)) {
        throw new Error(t("connect.error.noBleService"));
      }
      throw error;
    }
  },

  async remembered() {
    return [];
  },

  async connect(device, options) {
    if (!device) throw new Error(t("connect.error.pickRadio"));
    options?.signal?.throwIfAborted();
    return openPluginRadio(await blec(), device, options?.signal);
  },
};

/** The blec plugin takes no link id on writes. Reserve it before discovery
 * and keep it through unsubscribe/disconnect, including a failed open. */
export async function openPluginRadio(api: Blec, device: FoundDevice, signal?: AbortSignal): Promise<BaseTransport> {
  signal?.throwIfAborted();
  if (owner) throw new Error(t("connect.error.onePluginRadio"));
  const transport = new TauriBleTransport(api, device.name);
  owner = transport;
  let opening = true;
  let dropped = false;
  try {
    // blec resolves remembered addresses and scans for unknown ones itself.
    // A separate startScan clears its device cache and can race that lookup.
    await api.connect(device.id, () => {
      if (opening) dropped = true;
      else transport.onDropped();
    });
    if (dropped) throw new Error("Bluetooth device disconnected");
    signal?.throwIfAborted();
    await api.subscribe(BLE.tx, BLE.service, (data) => transport.receive(data));
    if (dropped) throw new Error("Bluetooth device disconnected");
    signal?.throwIfAborted();
    opening = false;
    return transport;
  } catch (error) {
    await transport.close();
    throw error;
  }
}
