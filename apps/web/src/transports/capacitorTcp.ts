/**
 * A radio on the network, from a phone (see `tcp.ts` for what the firmware
 * serves). The socket is the app's own plugin, `MeshTcp`
 * (`MeshTcpPlugin.swift` on iOS, `MeshTcpPlugin.java` on Android); the
 * framing is done here.
 */

import type { PluginListenerHandle } from "@capacitor/core";
import { BaseTransport, frameForStream, StreamFrameDecoder } from "@meshnet/meshcore";
import { addressOf, knownAddresses, TCP_CONNECT_TIMEOUT_S } from "./tcp.js";
import type { Connector, FoundDevice } from "./types.js";
import { t } from "../i18n/index.js";

export interface MeshTcpPlugin {
  open(options: { host: string; port: number; timeout?: number }): Promise<{ id: string }>;
  write(options: { id: string; data: string }): Promise<void>;
  close(options: { id: string }): Promise<void>;
  addListener(event: "data", listener: (event: { id: string; data: string }) => void): Promise<PluginListenerHandle>;
  addListener(event: "closed", listener: (event: { id: string; error?: string }) => void): Promise<PluginListenerHandle>;
}

let plugin: MeshTcpPlugin | null = null;

/**
 * Runs `use` with the plugin. Never resolve a Promise with the plugin itself:
 * the Capacitor proxy answers `then`, and the promise would hang (see relay.ts).
 * That hang kept every phone at "Connecting" to a radio on the network.
 */
async function withTcp<T>(use: (api: MeshTcpPlugin) => Promise<T>): Promise<T> {
  if (!plugin) {
    const { registerPlugin } = await import("@capacitor/core");
    plugin = registerPlugin<MeshTcpPlugin>("MeshTcp");
  }
  return use(plugin);
}

function toBase64(bytes: Uint8Array): string {
  let text = "";
  for (const byte of bytes) text += String.fromCharCode(byte);
  return btoa(text);
}

function fromBase64(data: string): Uint8Array {
  const text = atob(data);
  const bytes = new Uint8Array(text.length);
  for (let i = 0; i < text.length; i++) bytes[i] = text.charCodeAt(i);
  return bytes;
}

/** Open connections by the plugin's id; the plugin's events carry the id. */
const routes = new Map<string, CapacitorTcpTransport>();

// Both phone plugins start reading as soon as they resolve open(). A close can
// reach JavaScript before the continuation registers the returned socket ID.
let opening = 0;
const earlyCloses = new Map<string, Error>();
let listening: Promise<void> | null = null;

/** Keep one pair of listeners. A failed setup must be retryable without duplicate callbacks. */
async function listen(api: MeshTcpPlugin): Promise<void> {
  const data = await api.addListener("data", (event) => routes.get(event.id)?.receive(event.data));
  try {
    await api.addListener("closed", (event) => {
      const route = routes.get(event.id);
      if (route) route.dropped(event.error);
      else if (opening) earlyCloses.set(event.id, new Error(event.error || "the radio closed the connection"));
    });
  } catch (error) {
    await data.remove().catch(() => undefined);
    throw error;
  }
}

class CapacitorTcpTransport extends BaseTransport {
  readonly kind = "tcp" as const;
  private readonly decoder = new StreamFrameDecoder();

  constructor(
    private readonly api: MeshTcpPlugin,
    private readonly id: string,
    readonly label: string,
  ) {
    super();
    routes.set(id, this);
  }

  receive(data: string): void {
    for (const frame of this.decoder.push(fromBase64(data))) this.emitFrame(frame);
  }

  dropped(error: string | undefined): void {
    routes.delete(this.id);
    this.emitClose(new Error(error || "the radio closed the connection"));
  }

  async send(frame: Uint8Array): Promise<void> {
    if (this.isClosed) throw new Error(t("connect.error.connectionClosed"));
    try {
      await this.api.write({ id: this.id, data: toBase64(frameForStream(frame)) });
    } catch (error) {
      // A prefix of the frame may have reached the socket. Start the next one on a fresh stream.
      const reason = error instanceof Error ? error : new Error(String(error));
      if (!this.isClosed) {
        this.emitClose(reason);
        void this.shutdown();
      }
      throw reason;
    }
  }

  protected async shutdown(): Promise<void> {
    routes.delete(this.id);
    await this.api.close({ id: this.id }).catch(() => undefined);
  }
}

export const capacitorTcpConnector: Connector = {
  id: "cap-tcp",
  kind: "tcp",
  get title() {
    return t("connect.transport.wifi");
  },
  get description() {
    return t("connect.describe.tcp");
  },
  mode: "address",

  async remembered() {
    return knownAddresses.list();
  },

  async forget(id) {
    knownAddresses.forget(id);
  },

  async connect(device) {
    if (!device) throw new Error(t("connect.error.typeAddress"));
    return withTcp((api) => openMobileTcp(api, device));
  },
};

export async function openMobileTcp(api: MeshTcpPlugin, device: FoundDevice): Promise<BaseTransport> {
  const address = addressOf(device);
  listening ??= listen(api).catch((error) => {
    listening = null;
    throw error;
  });
  await listening;
  opening++;
  try {
    const { id } = await api.open({ ...address, timeout: TCP_CONNECT_TIMEOUT_S });
    const error = earlyCloses.get(id);
    if (error) throw error;
    const transport = new CapacitorTcpTransport(api, id, device.name);
    knownAddresses.remember(device);
    return transport;
  } finally {
    if (--opening === 0) earlyCloses.clear();
  }
}
