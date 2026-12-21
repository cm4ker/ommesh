/**
 * Web Serial, for a browser tab on the desktop: the radio over its USB cable,
 * at the speed and with the lines its port settings name (portSettings.ts).
 */

import { BaseTransport, frameForStream, StreamFrameDecoder } from "@meshnet/meshcore";
import type { Connector, FoundDevice } from "./types.js";
import { linesOf, portSettings, type Lines } from "./portSettings.js";
import { lowerLines, writeLines, type LineWriter, type RawPort } from "./rawPort.js";
import { t } from "../i18n/index.js";

function lineWriter(port: SerialPort): LineWriter {
  return {
    dtr: (level) => port.setSignals({ dataTerminalReady: level }),
    rts: (level) => port.setSignals({ requestToSend: level }),
  };
}

class WebSerialTransport extends BaseTransport {
  readonly kind = "serial" as const;
  readonly label: string;
  private readonly decoder = new StreamFrameDecoder();
  private writer: WritableStreamDefaultWriter<Uint8Array> | null = null;
  private reader: ReadableStreamDefaultReader<Uint8Array> | null = null;
  private writing: Promise<void> = Promise.resolve();
  private closing: Promise<void> | null = null;

  /** `lines`: set both as picked in the port's settings; null ("auto") leaves them as the browser opens the port. */
  constructor(
    private readonly port: SerialPort,
    private readonly baud: number,
    private readonly lines: Lines | null,
  ) {
    super();
    this.label = describe(port);
  }

  async open(): Promise<void> {
    await this.port.open({ baudRate: this.baud });
    try {
      if (!this.port.readable || !this.port.writable) throw new Error(t("connect.error.noStreams"));
      if (this.lines) await writeLines(lineWriter(this.port), this.lines);
      this.writer = this.port.writable.getWriter();
      this.reader = this.port.readable.getReader();
      void this.readLoop(this.reader);
    } catch (error) {
      // Only a successful port.open gives us a port to release.
      await this.shutdown();
      throw error;
    }
  }

  private async readLoop(reader: ReadableStreamDefaultReader<Uint8Array>): Promise<void> {
    try {
      for (;;) {
        const { value, done } = await reader.read();
        if (done) break;
        if (value) for (const frame of this.decoder.push(value)) this.emitFrame(frame);
      }
      await this.end(new Error("the port closed"));
    } catch (error) {
      await this.end(error instanceof Error ? error : new Error(String(error)));
    }
  }

  send(frame: Uint8Array): Promise<void> {
    const writer = this.writer;
    if (!writer || this.closing) return Promise.reject(new Error(t("connect.error.portNotOpen")));
    const bytes = frameForStream(frame);
    // Writes are serialised: a second `write` before the first settles is an error on some stacks.
    this.writing = this.writing.then(() => writer.write(bytes)).catch(async (error) => {
      await this.end(error instanceof Error ? error : new Error(String(error)));
      throw error;
    });
    return this.writing;
  }

  protected shutdown(): Promise<void> {
    return this.end(null);
  }

  private end(reason: Error | null): Promise<void> {
    // Cancelling the reader also wakes readLoop. Keep the first close reason
    // and release the stream locks before a new connection can use the port.
    return this.closing ??= Promise.resolve().then(async () => {
      // With RTS up, an ESP32 on its own USB would restart into its loader as the port closes.
      if (this.lines?.rts) await lowerLines(lineWriter(this.port), this.lines).catch(() => undefined);
      await closePort(this.port, this.reader, this.writer);
      this.emitClose(reason);
    });
  }
}

async function closePort(port: SerialPort, reader: ReadableStreamDefaultReader<Uint8Array> | null, writer: WritableStreamDefaultWriter<Uint8Array> | null): Promise<void> {
  try {
    await reader?.cancel();
  } catch {
    // Already closed.
  }
  reader?.releaseLock();
  try {
    await writer?.close();
  } catch {
    // Already closed.
  }
  writer?.releaseLock();
  try {
    await port.close();
  } catch {
    // Already closed.
  }
}

/** The port bare, for its log: what comes in is handed on as it comes, nothing is framed. */
class WebRawPort implements RawPort {
  private readonly dataListeners = new Set<(bytes: Uint8Array) => void>();
  private readonly closeListeners = new Set<(reason: Error | null) => void>();
  private reader: ReadableStreamDefaultReader<Uint8Array> | null = null;
  private writer: WritableStreamDefaultWriter<Uint8Array> | null = null;
  private closing: Promise<void> | null = null;
  private setting = Promise.resolve();
  private lines: Lines | null = null;

  constructor(private readonly port: SerialPort) {}

  start(): void {
    if (!this.port.readable || !this.port.writable) throw new Error(t("connect.error.noStreams"));
    this.writer = this.port.writable.getWriter();
    this.reader = this.port.readable.getReader();
    void this.readLoop(this.reader);
  }

  private async readLoop(reader: ReadableStreamDefaultReader<Uint8Array>): Promise<void> {
    try {
      for (;;) {
        const { value, done } = await reader.read();
        if (done) break;
        if (!this.closing && value) for (const listener of this.dataListeners) listener(value);
      }
      void this.end(new Error("the port closed"));
    } catch (error) {
      void this.end(error instanceof Error ? error : new Error(String(error)));
    }
  }

  setLines(lines: Lines): Promise<void> {
    if (this.closing) return Promise.reject(new Error(t("connect.error.portClosed")));
    const applied = this.setting.then(async () => {
      await writeLines(lineWriter(this.port), lines);
      this.lines = lines;
    });
    this.setting = applied.catch(() => undefined);
    return applied;
  }

  async readSignals(): Promise<{ cts: boolean; dsr: boolean } | null> {
    if (this.closing) return null;
    try {
      const signals = await this.port.getSignals();
      return { cts: signals.clearToSend, dsr: signals.dataSetReady };
    } catch {
      return null;
    }
  }

  async write(bytes: Uint8Array): Promise<void> {
    if (this.closing || !this.writer) throw new Error(t("connect.error.portClosed"));
    try {
      await this.writer.write(bytes);
    } catch (error) {
      await this.end(error instanceof Error ? error : new Error(String(error)));
      throw error;
    }
  }

  onData(listener: (bytes: Uint8Array) => void): void {
    this.dataListeners.add(listener);
  }

  onClose(listener: (reason: Error | null) => void): void {
    this.closeListeners.add(listener);
  }

  close(): Promise<void> {
    return this.end(null);
  }

  private end(reason: Error | null): Promise<void> {
    return this.closing ??= Promise.resolve().then(async () => {
      // An unexpected close can bypass the journal's normal RTS/DTR release.
      await this.setting;
      if (this.lines) await lowerLines(lineWriter(this.port), this.lines).catch(() => undefined);
      await closePort(this.port, this.reader, this.writer);
      for (const listener of this.closeListeners) listener(reason);
    });
  }
}

function describe(port: SerialPort): string {
  const info = port.getInfo();
  if (info.usbVendorId !== undefined) {
    return `USB ${info.usbVendorId.toString(16).padStart(4, "0")}:${(info.usbProductId ?? 0).toString(16).padStart(4, "0")}`;
  }
  return t("connect.transport.serialPort");
}

function found(port: SerialPort, id: string): FoundDevice {
  const info = port.getInfo();
  const usb = info.usbVendorId !== undefined ? { vid: info.usbVendorId, pid: info.usbProductId ?? 0 } : undefined;
  return { id, name: describe(port), detail: null, rssi: null, usb };
}

// getPorts() can change order while the picker or port settings are open.
// Keep a handle's identity for this page. An unambiguous USB model stays
// stable across reboots/replugs as long as no other live handle owns it.
const handles = new WeakMap<SerialPort, string>();

async function grantedPorts() {
  const ports = await navigator.serial.getPorts();
  const models = ports.map((port) => {
    const { usbVendorId: vid, usbProductId: pid } = port.getInfo();
    return vid !== undefined && pid !== undefined ? `usb:${vid}:${pid}` : null;
  });
  return ports.map((port, i) => {
    let id = handles.get(port);
    if (!id) {
      const model = models[i];
      const takenLive = model ? ports.some((other) => other !== port && handles.get(other) === model) : false;
      id = model && !takenLive && models.indexOf(model) === models.lastIndexOf(model)
        ? model
        : `port:${crypto.getRandomValues(new Uint32Array(4)).join("-")}`;
      handles.set(port, id);
    }
    return { port, id };
  });
}

async function findPort(device: FoundDevice): Promise<SerialPort | null> {
  const match = (await grantedPorts()).find(({ id }) => id === device.id);
  return match?.port ?? null;
}

async function portOf(device: FoundDevice): Promise<SerialPort> {
  const port = await findPort(device);
  if (!port) throw new Error(t("connect.error.pickPort"));
  return port;
}

/** Preserve the existing per-model baud rate and line settings. */
function keyOf(device: FoundDevice): string {
  return `web:${device.name}`;
}

export const webSerialConnector: Connector = {
  id: "web-serial",
  kind: "serial",
  get title() {
    return t("connect.transport.usb");
  },
  get description() {
    return t("connect.describe.browserSerial");
  },
  mode: "picker",

  async remembered() {
    try {
      return (await grantedPorts()).map(({ port, id }) => found(port, id));
    } catch {
      return [];
    }
  },

  async connect(device, options) {
    let port = device ? await findPort(device) : null;
    if (!port) {
      if (device && options?.mayAsk === false) throw new Error(t("connect.error.pickPort"));
      port = await navigator.serial.requestPort();
    }
    const settings = portSettings(keyOf(device ?? found(port, "")));
    const transport = new WebSerialTransport(port, settings.baud, settings.lines === "auto" ? null : linesOf(settings.lines));
    await transport.open();
    return transport;
  },

  port: {
    key: keyOf,
    // The browser opens the port with the lines it likes; "auto" does not touch them.
    autoLines: () => null,
    async openRaw(device, baud) {
      const port = await portOf(device);
      await port.open({ baudRate: baud });
      const raw = new WebRawPort(port);
      try {
        raw.start();
      } catch (error) {
        await raw.close();
        throw error;
      }
      return raw;
    },
  },
};
