/**
 * BLE on Windows through the shell's own GATT commands (`winble.rs`), which
 * exist because btleplug wedges on the firmware's encrypted UART service
 * there. The shell scans, connects and subscribes; frames arrive on a
 * channel; a drop arrives as an event.
 */

import { BaseTransport } from "@meshnet/meshcore";
import { Channel, invoke } from "@tauri-apps/api/core";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import { NeedsPairingError, type Connector, type FoundDevice } from "./types.js";
import { knownList } from "./known.js";
import { t } from "../i18n/index.js";

interface Closed { link: number; reason: string }

interface Found {
  address: string;
  name: string;
  rssi: number;
}

function pretty(address: string): string {
  return address.match(/.{2}/g)?.join(":") ?? address;
}

/** The shell's commands, handed in so a test can stand in for them. */
type Invoke = <T>(command: string, args: Record<string, unknown>) => Promise<T>;

export class TauriWinBleTransport extends BaseTransport {
  readonly kind = "ble" as const;
  private unlisten: UnlistenFn | null = null;

  constructor(
    readonly label: string,
    /** The shell's number for this link: closing it late, after another was opened, leaves that one up. */
    private readonly link: number,
    private readonly call: Invoke = invoke,
  ) {
    super();
  }

  watch(unlisten: UnlistenFn): void {
    this.unlisten = unlisten;
  }

  dropped(event: Closed): void {
    if (event.link !== this.link || this.isClosed) return;
    this.emitClose(new Error(event.reason || "Bluetooth device disconnected"));
    void this.shutdown();
  }

  receive(data: number[]): void {
    if (data.length === 0) return;
    this.emitFrame(Uint8Array.from(data));
  }

  /**
   * A write that does not go through ends the link. Windows can keep the
   * connection to a phone up after the phone's app went away and came back,
   * so no disconnect is heard, and every later write met the same dead
   * service. Ended here, the link is got back as after any drop, on fresh
   * objects and a fresh subscription, which the phone needs to know the
   * computer again.
   */
  async send(frame: Uint8Array): Promise<void> {
    if (this.isClosed) throw new Error("Bluetooth device disconnected");
    try {
      await this.call("winble_send", { link: this.link, data: Array.from(frame) });
    } catch (error) {
      const reason = new Error(String(error));
      this.dropped({ link: this.link, reason: reason.message });
      throw reason;
    }
  }

  protected async shutdown(): Promise<void> {
    this.unlisten?.();
    this.unlisten = null;
    await this.call("winble_disconnect", { link: this.link }).catch(() => undefined);
  }
}

/** Radios connected to before, so a launch can reach one without a scan. */
const known = knownList("meshnet.winble.known", "ble");

type PairStart = { status: "paired"; name: string } | { status: "pin"; name: string };

export const tauriWinBleConnector: Connector = {
  id: "tauri-winble",
  kind: "ble",
  get title() {
    return t("connect.transport.bluetooth");
  },
  get description() {
    return t("connect.describe.windowsBle");
  },
  mode: "scan",

  async scan(onFound, signal) {
    // One listen of a few seconds at a time, repeated while the panel is open;
    // an abort ends the listen in progress too, so a connection is not kept
    // waiting behind it.
    signal.addEventListener("abort", () => void invoke("winble_stop_scan").catch(() => undefined), { once: true });
    while (!signal.aborted) {
      const list = await invoke<Found[]>("winble_scan", { timeoutMs: 4000 });
      if (signal.aborted) return;
      onFound(list.map((f) => ({ id: f.address, name: f.name, detail: pretty(f.address), rssi: f.rssi })));
    }
  },

  async remembered() {
    return known.list();
  },

  async forget(id) {
    known.forget(id);
  },

  identify: (id, radioKey) => known.identify(id, radioKey),

  async connect(device, options) {
    if (!device) throw new Error(t("connect.error.pickRadio"));
    let transport: TauriWinBleTransport | null = null;
    const channel = new Channel<number[]>();
    channel.onmessage = (data) => transport?.receive(data);
    const open = () => invoke<{ name: string; link: number }>("winble_connect", { address: device.id, onFrame: channel });
    // A close can race the IPC result. Subscribe first and only replay the
    // event for the link we were actually given.
    const early = new Map<number, Closed>();
    const unlisten = await listen<Closed>("winble:closed", ({ payload }) => {
      if (transport) transport.dropped(payload);
      else early.set(payload.link, payload);
    });
    let name: string;
    let link: number;
    try {
      try {
        if (options?.signal?.aborted) throw new Error("connection cancelled");
        ({ name, link } = await open());
      } catch (error) {
        if (options?.signal?.aborted || !/NEEDS_PAIRING/.test(String(error))) throw error;
        // Start Windows pairing before asking for the PIN: radios with a
        // dynamic per-pairing passkey only generate and display the PIN once
        // SMP pairing begins. A phone sharing its radio completes without
        // asking for a PIN (`status: "paired"`), so we reconnect right away.
        const cancelPairing = () => {
          void invoke("winble_cancel_pair", { address: device.id }).catch(() => undefined);
        };
        options?.signal?.addEventListener("abort", cancelPairing, { once: true });
        let started: PairStart;
        try {
          started = await invoke<PairStart>("winble_begin_pair", { address: device.id });
        } finally {
          options?.signal?.removeEventListener("abort", cancelPairing);
        }
        if (options?.signal?.aborted) {
          cancelPairing();
          throw new Error("connection cancelled");
        }
        if (started.status === "pin") {
          throw new NeedsPairingError(t("connect.error.notPaired", { name: device.name }));
        }
        ({ name, link } = await open());
      }
    } catch (error) {
      unlisten();
      if (error instanceof NeedsPairingError) throw error;
      const text = String(error);
      if (/NEEDS_PAIRING/.test(text)) {
        throw new NeedsPairingError(t("connect.error.notPaired", { name: device.name }));
      }
      throw new Error(text);
    }
    transport = new TauriWinBleTransport(name || device.name, link);
    transport.watch(unlisten);
    const closed = early.get(link);
    early.clear();
    if (closed) {
      transport.dropped(closed);
      throw new Error(closed.reason);
    }
    if (options?.signal?.aborted) {
      await transport.close();
      throw new Error("connection cancelled");
    }
    known.remember({ ...device, name: name || device.name });
    return transport;
  },

  async beginPair(device) {
    const started = await invoke<PairStart>("winble_begin_pair", { address: device.id });
    return started.status === "pin";
  },

  async pair(device, pin, signal) {
    try {
      await invoke<string>("winble_submit_pin", { address: device.id, pin });
    } catch (error) {
      if (signal?.aborted) throw error;
      // Re-open pairing right away so a radio with a random PIN displays a
      // fresh code on its screen before the user retries.
      await invoke<PairStart>("winble_begin_pair", { address: device.id }).catch(() => undefined);
      throw error;
    }
  },

  async cancelPair(device) {
    if (!device) return;
    await invoke("winble_cancel_pair", { address: device.id }).catch(() => undefined);
  },
};
