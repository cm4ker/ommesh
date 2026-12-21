/**
 * Per-radio connection and reconnection state machine.
 *
 * Each simultaneous radio slot owns one `LinkController` paired with its
 * `MeshSession`, so a dropped Bluetooth or Wi-Fi link retries independently
 * without disturbing any other connected radio.
 */

import { ErrCode, MeshCoreError, type MeshSession, type Transport } from "@meshnet/meshcore";
import {
  bluetoothOff,
  needsPairing,
  type Connector,
  type FoundDevice,
  type ReachOptions,
  type RememberedLink,
} from "../transports/index.js";
import { t } from "../i18n/index.js";
import { errorText } from "../i18n/errors.js";
import { onRelayUp } from "./relay.js";

export interface LinkState {
  phase: "idle" | "connecting" | "connected" | "failed";
  error: string | null;
  /** Set while a dropped link is being retried. */
  retrying: boolean;
  /** Which try this is, while a link is being retried or a picked radio tried again; 0 otherwise. */
  attempt: number;
  /** The last try failed for want of a bond, whether or not the client can make one itself. */
  unpaired: boolean;
  /** The last try failed for want of a bond, and the connector can make one with a PIN (`pairLink`). */
  pair: boolean;
  /** A dropped link waits for its next try; `reconnectNow` brings it forward. */
  waiting: boolean;
  /** The last try found Bluetooth off. A try by hand asks to turn it on, where the phone lets the app ask. */
  bluetoothOff: boolean;
  /** The radio asked for, from the first try until a disconnect or a cancel; `device` is null for a chooser. */
  target: { connectorId: string; device: FoundDevice | null } | null;
  /**
   * The link dropped rather than was left, and is being got back: its chats
   * stay on screen meanwhile. A radio asked for anew, after a disconnect, is
   * connected from the connect screen instead.
   */
  dropped: boolean;
}

/** A link that neither opens nor fails within this is reported as failed rather than spun on forever. */
const OPEN_TIMEOUT_MS = 45_000;
/** How many times a radio picked by hand is tried before the failure is shown: a weak one often times out once. */
export const CONNECT_TRIES = 3;
/** The longest pause between two tries. */
const RETRY_MAX_MS = 30_000;
/**
 * How soon a link that found Bluetooth off looks again. The look costs next to
 * nothing, and Bluetooth turned on from the phone's quick settings leaves the
 * app on screen, with nothing to bring the next try forward.
 */
const OFF_RETRY_MS = 2_000;

function isUnsupportedCompanion(connector: Connector, error: unknown): boolean {
  return connector.kind === "tcp" && error instanceof MeshCoreError && error.command === "appStart" && error.code === ErrCode.UnsupportedCmd;
}

export interface LinkControllerCallbacks {
  /** A same-key slot that onReady will retire when this connection succeeds. */
  historyOwner?: (key: string) => MeshSession | undefined;
  /** Called as soon as the session becomes usable (`RESP_SELF_INFO` received). */
  onReady?: (remembered: RememberedLink) => void;
  /** Called when the controller disconnects explicitly. */
  onDisconnected?: () => void;
}

function initialLinkState(): LinkState {
  return {
    phase: "idle",
    error: null,
    retrying: false,
    attempt: 0,
    unpaired: false,
    pair: false,
    waiting: false,
    bluetoothOff: false,
    target: null,
    dropped: false,
  };
}

function withTimeout<T>(promise: Promise<T>, what: string): Promise<T> {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error(t("connect.error.noAnswer", { what, seconds: OPEN_TIMEOUT_MS / 1000 }))), OPEN_TIMEOUT_MS);
    promise.then(
      (value) => {
        clearTimeout(timer);
        resolve(value);
      },
      (error: unknown) => {
        clearTimeout(timer);
        reject(error instanceof Error ? error : new Error(String(error)));
      },
    );
  });
}

function canPair(connector: Connector, device: FoundDevice | null, error: unknown): boolean {
  return Boolean(device && connector.pair && needsPairing(error));
}

export class LinkController {
  private state: LinkState = initialLinkState();
  private readonly listeners = new Set<() => void>();
  private retryTimer: ReturnType<typeof setTimeout> | null = null;
  private wantedLink: { connector: Connector; device: FoundDevice | null } | null = null;
  /** Bumped by every connect and disconnect: an attempt from before it is no longer wanted. */
  private generation = 0;
  private pairing: AbortController | null = null;

  private newAttempt(): AbortController {
    this.pairing?.abort();
    return this.pairing = new AbortController();
  }

  private readonly stopSessionSub: () => void;
  private readonly stopRelayUp: (() => void) | null;
  private readonly onVisibility: (() => void) | null;

  constructor(
    private readonly session: MeshSession,
    private readonly callbacks: LinkControllerCallbacks = {},
  ) {
    // On an unexpected drop, retry with exponential backoff for as long as it takes.
    this.stopSessionSub = this.session.subscribe(() => {
      const status = this.session.getState().status;
      if (status !== "closed" || !this.wantedLink || this.state.phase !== "connected") return;
      if (!this.wantedLink.device || this.wantedLink.connector.mode === "picker") {
        // A chooser cannot be reopened without a click.
        this.set({ phase: "failed", error: t("connect.error.linkDropped"), dropped: true });
        return;
      }
      this.scheduleRetry();
    });

    if (typeof document !== "undefined") {
      this.onVisibility = () => {
        if (document.visibilityState === "visible") this.tryNow();
      };
      document.addEventListener("visibilitychange", this.onVisibility);
      this.stopRelayUp = onRelayUp((radio) => {
        if (this.wantedLink?.device?.id.toUpperCase() === radio.toUpperCase()) this.tryNow();
      });
    } else {
      this.onVisibility = null;
      this.stopRelayUp = null;
    }
  }

  private set(patch: Partial<LinkState>): void {
    this.state = { ...this.state, unpaired: false, pair: false, waiting: false, bluetoothOff: false, ...patch };
    for (const listener of this.listeners) listener();
  }

  getState(): LinkState {
    return this.state;
  }

  subscribe(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  getWanted(): { connector: Connector; device: FoundDevice | null } | null {
    return this.wantedLink;
  }

  /** Who the radio said it is, for the next launch to show its chats by; the PIN stays out of storage. */
  snapshotRemembered(): RememberedLink | null {
    const link = this.wantedLink;
    if (!link) return null;
    const { self, device, link: transport } = this.session.getState();
    return {
      connectorId: link.connector.id,
      device: link.device ?? { id: "", name: transport?.label ?? "", detail: null, rssi: null },
      radioName: self?.name,
      radio: self ? { self, device: device ? { ...device, blePin: 0 } : null } : undefined,
    };
  }

  private async open(connector: Connector, device: FoundDevice | null, gen: number, options: ReachOptions): Promise<Transport | null> {
    const attempt = this.newAttempt();
    const opening = connector.connect(device, { ...options, signal: attempt.signal });
    let transport: Transport;
    try {
      transport = await withTimeout(opening, device ? device.name : connector.title);
    } catch (error) {
      attempt.abort();
      void opening.then((late) => late.close(), () => undefined);
      throw error;
    }
    if (gen === this.generation && !attempt.signal.aborted) return transport;
    await transport.close().catch(() => undefined);
    return null;
  }

  connectWith(connector: Connector, device: FoundDevice | null): Promise<void> {
    return this.reach(connector, device, false);
  }

  /** `dropped`: gets back a link that dropped or resumes behind stored chats at launch. */
  async reach(connector: Connector, device: FoundDevice | null, dropped: boolean): Promise<void> {
    this.cancelRetry();
    const gen = ++this.generation;
    const previous = this.wantedLink;
    this.wantedLink = { connector, device };
    if (previous && (previous.connector !== connector || previous.device?.id !== device?.id)) {
      void previous.connector.cancelPair?.(previous.device).catch(() => undefined);
    }
    // A chooser cannot be reopened without a click, and a radio that wants a PIN will not stop wanting it.
    const tries = device && connector.mode !== "picker" ? CONNECT_TRIES : 1;
    for (let attempt = 1; ; attempt++) {
      this.set({
        phase: "connecting",
        error: null,
        retrying: false,
        attempt: tries > 1 ? attempt : 0,
        target: { connectorId: connector.id, device },
        dropped,
      });
      let usable = false;
      try {
        const transport = await this.open(connector, device, gen, { mayAsk: attempt === 1 });
        if (!transport) return;
        await this.session.connect(transport, () => {
          if (gen !== this.generation) return;
          usable = true;
          const radioKey = this.session.getState().self?.key;
          if (device && radioKey) connector.identify?.(device.id, radioKey);
          const remembered: RememberedLink = {
            connectorId: connector.id,
            device: device ?? { id: "", name: transport.label, detail: null, rssi: null },
            radioName: this.session.getState().self?.name,
            radio: this.shownBy(),
          };
          this.set({ phase: "connected", error: null, retrying: false, attempt: 0, dropped: false });
          this.callbacks.onReady?.(remembered);
        }, (key) => gen === this.generation ? this.callbacks.historyOwner?.(key) : undefined);
        return;
      } catch (error) {
        if (gen !== this.generation || usable) return;
        if (isUnsupportedCompanion(connector, error)) {
          this.set({ phase: "failed", error: t("connect.error.unsupportedCompanion"), attempt: 0, retrying: false });
          throw error;
        }
        const off = bluetoothOff(error);
        if (attempt < tries && !needsPairing(error) && !off) continue;
        const message = errorText(error);
        if (dropped && tries > 1 && !needsPairing(error)) {
          this.set({ error: message, attempt: 0 });
          this.scheduleRetry(off);
          return;
        }
        this.set({
          phase: "failed",
          error: message,
          attempt: 0,
          unpaired: needsPairing(error),
          pair: canPair(connector, device, error),
          bluetoothOff: off,
        });
        throw error;
      }
    }
  }

  private shownBy(): RememberedLink["radio"] {
    const { self, device } = this.session.getState();
    return self ? { self, device: device ? { ...device, blePin: 0 } : null } : undefined;
  }

  async beginPairLink(): Promise<boolean> {
    const link = this.wantedLink;
    if (!link?.device || !link.connector.beginPair) return true;
    const { signal } = this.newAttempt();
    let needsPin: boolean;
    try {
      needsPin = await link.connector.beginPair(link.device);
    } catch (error) {
      if (signal.aborted) return false;
      throw error;
    }
    if (signal.aborted || link !== this.wantedLink) return false;
    if (!needsPin) {
      void this.reach(link.connector, link.device, this.state.dropped).catch(() => undefined);
    }
    return needsPin;
  }

  async cancelPairLink(): Promise<void> {
    this.pairing?.abort();
    await this.wantedLink?.connector.cancelPair?.(this.wantedLink.device).catch(() => undefined);
  }

  async pairLink(pin: string): Promise<void> {
    const link = this.wantedLink;
    if (!link?.device || !link.connector.pair) throw new Error(t("connect.error.nothingToPair"));
    const { signal } = this.newAttempt();
    try {
      await link.connector.pair(link.device, pin, signal);
    } catch (error) {
      if (signal.aborted) return;
      throw error;
    }
    if (signal.aborted || link !== this.wantedLink) return;
    void this.reach(link.connector, link.device, this.state.dropped).catch(() => undefined);
  }

  async disconnect(): Promise<void> {
    this.cancelRetry();
    this.generation++;
    this.pairing?.abort();
    const previous = this.wantedLink;
    this.wantedLink = null;
    void previous?.connector.cancelPair?.(previous.device).catch(() => undefined);
    this.set({ phase: "idle", error: null, retrying: false, attempt: 0, target: null, dropped: false });
    await this.session.disconnect();
    this.callbacks.onDisconnected?.();
  }

  cancelConnect(): Promise<void> {
    return this.disconnect();
  }

  async pauseForUpdate(): Promise<() => Promise<void>> {
    // Pausing a link is temporary. Keep the remembered target and do not
    // invoke onDisconnected, which would rewrite the startup list.
    const previous = this.wantedLink;
    if (!previous || this.state.phase !== "connected") return async () => {};
    this.cancelRetry();
    const generation = ++this.generation;
    this.set({ phase: "idle", retrying: false, waiting: false });
    const resume = async () => {
      if (generation === this.generation) await this.connectWith(previous.connector, previous.device);
    };
    try {
      await this.session.disconnect();
    } catch (error) {
      await resume().catch(() => undefined);
      throw error;
    }
    return resume;
  }

  private cancelRetry(): void {
    if (this.retryTimer) clearTimeout(this.retryTimer);
    this.retryTimer = null;
  }

  private scheduleRetry(off = false): void {
    const attempt = off ? 0 : this.state.attempt + 1;
    const delay = off ? OFF_RETRY_MS : Math.min(RETRY_MAX_MS, 1000 * 2 ** (attempt - 1));
    const gen = this.generation;
    this.set({ phase: "connecting", retrying: true, attempt, error: null, waiting: true, dropped: true, bluetoothOff: off });
    this.retryTimer = setTimeout(() => void this.retry(gen, false), delay);
  }

  private async retry(gen: number, mayAsk: boolean): Promise<void> {
    this.retryTimer = null;
    const link = this.wantedLink;
    if (!link || gen !== this.generation) return;
    this.set({ waiting: false, bluetoothOff: this.state.bluetoothOff });
    let usable = false;
    try {
      const transport = await this.open(link.connector, link.device, gen, { mayAsk });
      if (!transport) return;
      await this.session.connect(transport, () => {
        if (gen !== this.generation) return;
        usable = true;
        this.set({ phase: "connected", retrying: false, attempt: 0, error: null, dropped: false });
        const snap = this.snapshotRemembered();
        if (snap) this.callbacks.onReady?.(snap);
      }, (key) => gen === this.generation ? this.callbacks.historyOwner?.(key) : undefined);
    } catch (error) {
      if (gen !== this.generation || usable) return;
      if (isUnsupportedCompanion(link.connector, error)) {
        this.set({ phase: "failed", error: t("connect.error.unsupportedCompanion"), retrying: false, attempt: 0 });
        return;
      }
      const message = errorText(error);
      if (needsPairing(error)) {
        this.set({ phase: "failed", error: message, retrying: false, attempt: 0, unpaired: true, pair: canPair(link.connector, link.device, error) });
        return;
      }
      this.set({ error: message });
      this.scheduleRetry(bluetoothOff(error));
    }
  }

  reconnectNow(): void {
    if (this.retryTimer) {
      clearTimeout(this.retryTimer);
      void this.retry(this.generation, true);
    } else if (this.state.phase === "failed" && this.wantedLink) {
      void this.reach(this.wantedLink.connector, this.wantedLink.device, this.state.dropped).catch(() => undefined);
    }
  }

  tryNow(): void {
    if (!this.retryTimer) return;
    clearTimeout(this.retryTimer);
    void this.retry(this.generation, false);
  }

  dispose(): void {
    this.cancelRetry();
    this.generation++;
    this.pairing?.abort();
    this.stopSessionSub();
    this.stopRelayUp?.();
    if (this.onVisibility && typeof document !== "undefined") {
      document.removeEventListener("visibilitychange", this.onVisibility);
    }
    this.listeners.clear();
  }
}
