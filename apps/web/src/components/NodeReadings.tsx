import { useEffect, useState } from "react";
import { AdvType, hasSpoolerClientFeature, isMeshCoreRsVersion, NoReplyError, TelemMode, type BatterySample, type ContactRecord, type CoreStats, type LppReading, type NodeStats, type RadioStats, type ReadingLine } from "@meshnet/meshcore";
import { errorText } from "../i18n/errors.js";
import { locale, t, type Key } from "../i18n/index.js";
import { BATTERY_TYPES, batteryTypeLabel, setBatteryType, useChosenBatteryType } from "../lib/batteryType.js";
import { ago, agoPhrase, batteryPercent, clockPast, errorShare, lowCharge, statusBattery, steadyMv } from "../lib/format.js";
import { openNodePage, push, showOnMap } from "../lib/nav.js";
import { useRemoteWait } from "../lib/remoteWait.js";
import { useNow } from "../lib/routes.js";
import { session, useSession } from "../lib/session.js";
import { isNodeSpooler, refreshSpoolerStats, startCatchup, useSpoolerStore } from "../lib/spooler.js";
import { reach } from "../lib/privacy.js";
import { useFollowStatus } from "../lib/followPhone.js";
import { act, toast } from "../lib/toast.js";
import { ActionRow, ChoiceRow, Group, InfoRow, LinkRow } from "../ui/List.js";
import { PushRows } from "./node/SensorPush.js";
import { Sheet } from "../ui/Sheet.js";
import { AlertIcon } from "./Icons.js";
import { ClearLineGroup, LineSheet, numberText, Readings } from "./Readings.js";
import { Sparkline } from "./node/Sparkline.js";

/** A week's fall this large says the battery is going down, and the week reads as from → to. */
const FALLING_MV = 50;
/** How often the readings page asks this radio again while it is open. */
const OWN_EVERY_MS = 30_000;

/** What a line can be of, as its toast names it. */
type LineKind = "battery" | "noise" | "voltage" | "current";

const CLEARED: Record<LineKind, Key> = {
  battery: "node.readings.cleared.battery",
  noise: "node.readings.cleared.noise",
  voltage: "node.readings.cleared.voltage",
  current: "node.readings.cleared.current",
};

/**
 * One of a node's lines cleared down to its latest reading, with the way back in the note it
 * leaves. `kind` names it when the line says otherwise: a battery line of a node with none is volts.
 */
function clearLine(key: string, line: ReadingLine, kind?: LineKind): void {
  const kept = session.restartLine(key, line);
  const named: LineKind = kind ?? (line === "battery" || line === "noise" ? line : line.endsWith(":current") ? "current" : "voltage");
  if (kept) toast(t(CLEARED[named]), "", { label: t("common.undo"), run: () => session.restoreReadings(kept) });
}

interface Tile {
  id: string;
  label: string;
  value: string;
  unit?: string | undefined;
  sub?: string | undefined;
  /** The value wants a look: it turns amber, with a sign so it is not colour alone. */
  low?: boolean | undefined;
  line?: { values: number[]; times: number[]; unit: string; digits: number } | undefined;
  onClick?: (() => void) | undefined;
  /** Its line cleared, from the sheet a tile with nothing else to open opens. */
  clear?: (() => void) | undefined;
}

function TileView({ tile, name }: { tile: Tile; name: string }) {
  const [open, setOpen] = useState(false);
  const clear = tile.line && tile.line.values.length > 1 ? tile.clear : undefined;
  const onClick = tile.onClick ?? (clear ? () => setOpen(true) : undefined);
  const body = (
    <>
      <span className="reading-label">{tile.label}</span>
      <span className={["reading-value", tile.low ? "low" : ""].join(" ")} title={tile.low ? t("node.readings.lowCharge") : undefined}>
        {tile.low ? <AlertIcon size={15} role="img" aria-hidden={false} aria-label={t("node.readings.lowCharge")} /> : null}
        {tile.value}
        {tile.unit ? <small>{tile.unit}</small> : null}
      </span>
      {tile.line && tile.line.values.length > 1 ? <Sparkline {...tile.line} /> : null}
      {tile.sub ? <span className="reading-sub">{tile.sub}</span> : null}
    </>
  );
  if (!onClick) return <div className="reading-tile">{body}</div>;
  return (
    <>
      <button type="button" className="reading-tile tap" onClick={onClick}>
        {body}
      </button>
      {clear && !tile.onClick ? <LineSheet open={open} onClose={() => setOpen(false)} title={t("node.readings.lineTitle", { what: tile.label, name })} count={tile.line!.values.length} onClear={clear} /> : null}
    </>
  );
}

function volts(mv: number): string {
  return `${numberText(mv / 1000, 2)} ${t("node.unit.volt")}`;
}

/**
 * The battery, as a charge by the cell someone picked for this node, or "≈" by Li-ion when
 * nobody did; this radio's own reads without "≈". `mv` is steadied over the last half hour. A low charge colours the number, judged by
 * the same cell. A week of answers draws its line, and a tap opens the cell, with the line to
 * clear below it. A node with no battery shows its volts alone.
 */
function batteryTile(mv: number, history: BatterySample[], chosen: ReturnType<typeof useChosenBatteryType>, own: boolean, onClick: () => void): Tile {
  const first = history[0];
  const last = history.at(-1);
  const falling = !!first && !!last && history.length > 1 && first.mv - last.mv >= FALLING_MV;
  const lowest = Math.min(...history.map((s) => s.mv));
  const highest = Math.max(...history.map((s) => s.mv));
  const week =
    history.length < 2
      ? null
      : falling
        ? `${numberText(first!.mv / 1000, 2)} → ${volts(last!.mv)}`
        : highest - lowest < 10
          ? volts(last!.mv)
          : `${numberText(lowest / 1000, 2)}–${volts(highest)}`;
  const line = { values: history.map((s) => s.mv / 1000), times: history.map((s) => s.at), unit: t("node.unit.volt"), digits: 2 };
  const weekText = week ? t("node.readings.week", { range: week }) : null;
  if (chosen === "none") {
    return {
      id: "battery",
      label: t("radio.readings.voltage"),
      value: numberText(mv / 1000, 2),
      unit: t("node.unit.volt"),
      sub: [batteryTypeLabel("none"), weekText].filter(Boolean).join(" · "),
      line,
      onClick,
    };
  }
  const type = chosen ?? "liion";
  const percent = batteryPercent(mv, type);
  const kind = chosen ? batteryTypeLabel(chosen) : own ? batteryTypeLabel("liion") : t("node.readings.typeUnknown");
  return {
    id: "battery",
    label: t("node.readings.battery"),
    value: chosen || own ? String(percent) : t("radio.readings.about", { value: percent }),
    unit: t("node.unit.percent"),
    sub: [volts(mv), kind, weekText].filter(Boolean).join(" · "),
    low: lowCharge(mv, type),
    line,
    onClick,
  };
}

/**
 * Picking the cell a node runs on, with the charge each one makes of the volts it reported; below,
 * its battery line cleared, once there is a line. `lineKey` is the line's in the session, "self" for this radio.
 * "Now" is the last reading as the radio took it, `latest`, not the half-hour mean `mv` the charge is
 * counted from: whoever tunes a board's divider against a meter needs the very reading it gave (#111).
 */
function BatterySheet({ open, onClose, nodeKey, lineKey, name, mv, latest, count }: { open: boolean; onClose: () => void; nodeKey: string; lineKey: string; name: string; mv: number; latest: number; count: number }) {
  const chosen = useChosenBatteryType(nodeKey);
  const now = volts(latest);
  const mean = volts(mv);
  return (
    <Sheet open={open} onClose={onClose} title={t("node.readings.typeTitle", { name })}>
      <Group note={t("node.readings.typeNote")}>
        <InfoRow label={t("node.readings.typeNow")} hint={mean !== now ? t("node.readings.typeMean", { volts: mean }) : undefined}>
          {now}
        </InfoRow>
        {BATTERY_TYPES.map((b) => (
          <ChoiceRow
            key={b.value}
            label={batteryTypeLabel(b.value)}
            hint={t(b.hint)}
            value={b.value === "none" ? undefined : `${batteryPercent(mv, b.value)} ${t("node.unit.percent")}`}
            checked={chosen === b.value}
            onSelect={() => {
              setBatteryType(nodeKey, b.value);
              onClose();
            }}
          />
        ))}
      </Group>
      {count > 1 ? (
        <ClearLineGroup
          count={count}
          onClear={() => {
            onClose();
            clearLine(lineKey, "battery", chosen === "none" ? "voltage" : "battery");
          }}
        />
      ) : null}
    </Sheet>
  );
}

/** The voltage on the channel a node reports itself on, in millivolts. */
function selfVolts(readings: LppReading[] | undefined): number | null {
  const r = readings?.find((x) => x.channel === 1 && x.type === "voltage");
  return r?.type === "voltage" ? Math.round(r.volts * 1000) : null;
}

function airTiles(stats: NodeStats, noise: { values: number[]; times: number[] }, room: boolean, clearNoise: () => void): Tile[] {
  const tiles: Tile[] = [
    {
      id: "noise",
      label: t("node.readings.noise"),
      value: String(stats.noiseFloor),
      unit: t("node.unit.dbm"),
      sub: t("node.readings.quieter"),
      line: { ...noise, unit: t("node.unit.dbm"), digits: 0 },
      clear: clearNoise,
    },
  ];
  if (room) {
    tiles.push({ id: "posts", label: t("node.readings.posts"), value: stats.posted === null ? "—" : String(stats.posted), unit: t("node.readings.stored"), sub: stats.postPushes !== null ? t("node.status.pushes", { count: stats.postPushes }) : undefined });
  } else {
    tiles.push({
      id: "air",
      label: t("node.readings.onAir"),
      value: stats.upTimeSecs > 0 ? numberText((stats.airTimeSecs / stats.upTimeSecs) * 100, 1) : "—",
      unit: t("node.unit.percent"),
      sub: stats.rxAirTimeSecs !== null ? t("node.status.txRx", { tx: duration(stats.airTimeSecs), rx: duration(stats.rxAirTimeSecs) }) : t("node.status.tx", { time: duration(stats.airTimeSecs) }),
    });
  }
  tiles.push({ id: "uptime", label: t("node.readings.uptime"), value: duration(stats.upTimeSecs) });
  // Receive errors as their share of everything heard, the figure people judge a repeater's spot by.
  if (stats.recvErrors !== null) {
    const share = errorShare(stats.recvErrors, stats.packetsRecv);
    tiles.push({
      id: "errors",
      label: t("node.status.recvErrors"),
      value: share === null ? "0" : share < 0.1 ? `< ${numberText(0.1, 1)}` : numberText(share, 1),
      unit: t("node.unit.percent"),
      sub: stats.recvErrors > 0 ? t("node.readings.errorsOf", { errors: n(stats.recvErrors), total: n(stats.packetsRecv + stats.recvErrors) }) : undefined,
    });
  }
  return tiles;
}

/**
 * How a node is doing. A repeater or a room answers two requests, each with a group and a button
 * of its own: its telemetry (battery, board, position and whatever is wired to it) and its status
 * (the air it sits on and its packets). Both answers carry the battery, so it stands with the
 * sensors and shows whichever answer came last. Anyone else answers telemetry alone, one group.
 */
export function NodeReadings({ contact }: { contact: ContactRecord }) {
  const state = useSession();
  const spoolerSnap = useSpoolerStore();
  const key = contact.key;
  const name = contact.name || contact.prefix;
  const online = state.status === "ready";
  const statusNode = contact.type === AdvType.Repeater || contact.type === AdvType.Room;
  const status = statusNode ? state.statuses[key] : undefined;
  const stats = status?.stats ?? null;
  const telemetry = state.telemetry[key];
  const login = state.logins[key];
  const chosen = useChosenBatteryType(key);
  const now = useNow(30_000);
  const telemetryWait = useRemoteWait(key, "telemetry");
  const statusWait = useRemoteWait(key, "status");
  const [pending, setPending] = useState<{ status: boolean; telemetry: boolean; spooler: boolean }>({ status: false, telemetry: false, spooler: false });
  // When the node last let a request go unanswered; an answer that comes after, however late, ends it.
  const [silentAt, setSilentAt] = useState<number | null>(null);
  const [picking, setPicking] = useState(false);

  const statusSamples = statusBattery(state.statusHistory[key]);
  const history: BatterySample[] = statusNode ? statusSamples : (state.batteryHistory[key] ?? []);
  const fromStatus = status && stats && stats.batteryMv > 0 ? { mv: stats.batteryMv, at: status.at } : null;
  const telemetryMv = selfVolts(telemetry?.readings);
  const fromTelemetry = telemetry && telemetryMv !== null && telemetryMv > 0 ? { mv: telemetryMv, at: telemetry.at } : null;
  const battery = fromStatus && fromTelemetry ? (fromStatus.at >= fromTelemetry.at ? fromStatus : fromTelemetry) : (fromStatus ?? fromTelemetry);
  // Steadied over the answers of the kind that brought it, which are the ones kept with it.
  const mv = battery ? steadyMv(battery === fromTelemetry ? (state.batteryHistory[key] ?? []) : statusSamples, battery.mv) : null;
  const batteryTiles: Tile[] = mv !== null ? [batteryTile(mv, history, chosen, false, () => setPicking(true))] : [];

  const ask = (what: "status" | "telemetry", request: () => Promise<unknown>) => async () => {
    setPending((p) => ({ ...p, [what]: true }));
    try {
      await request();
      setSilentAt(null);
    } catch (e) {
      if (e instanceof NoReplyError && !statusNode) setSilentAt(Date.now());
      else toast(errorText(e), "error");
    } finally {
      setPending((p) => ({ ...p, [what]: false }));
    }
  };
  const askTelemetry = ask("telemetry", () => session.requestTelemetry(key));
  const askStatus = ask("status", () => session.requestStatus(key));
  const telemetryBusy = pending.telemetry || telemetryWait.active || telemetryWait.queued;
  const statusBusy = pending.status || statusWait.active || statusWait.queued;
  const telemetryValue = telemetryBusy ? telemetryWait.text : telemetry ? clockPast(telemetry.at, now) : undefined;
  const statusValue = statusBusy ? statusWait.text : status ? clockPast(status.at, now) : undefined;
  const sheet = battery && mv !== null ? <BatterySheet open={picking} onClose={() => setPicking(false)} nodeKey={key} lineKey={key} name={name} mv={mv} latest={battery.mv} count={history.length} /> : null;

  if (!statusNode)
    return (
      <>
        <Group title={telemetry ? t("node.readings.titleAgo", { time: ago(telemetry.at, now) }) : t("node.readings.title")} note={silentAt !== null && (telemetry?.at ?? 0) < silentAt ? t("mesh.profile.readingsSilent") : contact.type === AdvType.Sensor ? (contact.name ? t("node.status.alerts", { name: contact.name }) : t("node.status.alertsUnnamed")) : undefined}>
          <TileGrid tiles={batteryTiles} name={name} />
          {telemetry ? <Readings readings={telemetry.readings} history={state.readingHistory[key]} name={name} onClear={(line) => clearLine(key, line)} skipBattery titled from={state.self} onMap={() => showOnMap(key, true)} /> : null}
          {contact.type === AdvType.Sensor && login?.ok ? <LinkRow label={t("node.page.history")} value={t("node.readings.historyHint")} onClick={() => openNodePage(key, "history")} /> : null}
          {/* A sensor on 1.18 sends by itself; only a radio on 1.18 hands up what it sends. */}
          {contact.type === AdvType.Sensor && login?.ok && (state.device?.firmwareVerCode ?? 0) >= 14 ? <PushRows contact={contact} online={online} /> : null}
          <ActionRow label={t("node.readings.refresh")} value={telemetryValue} air busy={telemetryBusy} disabled={!online || telemetryBusy} onClick={askTelemetry} />
        </Group>
        {sheet}
      </>
    );

  // The sensors' group dates from its own answer; before one, from the status that brought the battery.
  const sensorsAt = telemetry?.at ?? battery?.at;
  const noise = (state.statusHistory[key] ?? []).flatMap((s) => (s.noiseFloor !== undefined ? [{ at: s.at, dbm: s.noiseFloor }] : []));
  const sp = spoolerSnap.stats[key];
  const isSpooler = isNodeSpooler(state, key, spoolerSnap);
  const showSpoolerCard =
    contact.type === AdvType.Repeater &&
    (isSpooler || sp !== undefined || state.nodeMcrs[key] !== undefined || isMeshCoreRsVersion(state.ownerInfo[key]?.firmware));
  const askSpooler = async () => {
    setPending((p) => ({ ...p, spooler: true }));
    try {
      await refreshSpoolerStats(key);
    } catch (e) {
      toast(errorText(e), "error");
    } finally {
      setPending((p) => ({ ...p, spooler: false }));
    }
  };
  const spTiles: Tile[] = sp
    ? [
        {
          id: "sp-total",
          label: t("node.spooler.total"),
          value: n(sp.dm + sp.grp),
          sub: t("node.spooler.dmGrp", { dm: sp.dm, grp: sp.grp }),
        },
        {
          id: "sp-fill",
          label: t("node.spooler.fill"),
          value: String(sp.fillPct),
          unit: t("node.unit.percent"),
          sub: t("node.spooler.ttlValue", { hours: sp.ttlH }),
          low: sp.needsFormat || sp.fillPct >= 90,
        },
        {
          id: "sp-served",
          label: t("node.spooler.served"),
          value: n(sp.served),
        },
        {
          id: "sp-mode",
          label: t("node.spooler.mode"),
          value: sp.needsFormat ? t("node.spooler.needsFormatShort") : sp.enabled ? (sp.mode === "acl" ? t("node.spooler.modeAcl") : t("node.spooler.modePublic")) : t("node.spooler.disabled"),
          low: sp.needsFormat,
        },
      ]
    : [];
  return (
    <>
      <Group title={sensorsAt ? t("node.readings.sensorsAgo", { time: ago(sensorsAt, now) }) : t("node.readings.sensors")}>
        <TileGrid tiles={batteryTiles} name={name} />
        {telemetry ? <Readings readings={telemetry.readings} history={state.readingHistory[key]} name={name} onClear={(line) => clearLine(key, line)} skipBattery titled from={state.self} onMap={() => showOnMap(key, true)} /> : null}
        <ActionRow label={telemetry ? t("node.readings.refresh") : t("node.readings.ask")} hint={t("node.readings.sensorsHint")} value={telemetryValue} air busy={telemetryBusy} disabled={!online || telemetryBusy} onClick={askTelemetry} />
      </Group>
      <Group title={status ? t("node.readings.statsAgo", { time: ago(status.at, now) }) : t("node.readings.stats")}>
        {stats ? <TileGrid tiles={airTiles(stats, { values: noise.map((s) => s.dbm), times: noise.map((s) => s.at) }, contact.type === AdvType.Room, () => clearLine(key, "noise"))} name={name} /> : null}
        {status && !stats ? <InfoRow label={t("node.readings.answer")}>{t("node.status.unreadBytes", { count: status.raw.length / 2 })}</InfoRow> : null}
        {stats ? <PacketsAndSignal stats={stats} /> : null}
        <ActionRow label={status ? t("node.readings.refresh") : t("node.readings.ask")} hint={t("node.readings.statsHint")} value={statusValue} air busy={statusBusy} disabled={!online || statusBusy} onClick={askStatus} />
      </Group>
      {showSpoolerCard ? (
        <Group
          title={sp ? t("node.spooler.titleAgo", { time: ago(sp.at, now) }) : t("node.spooler.title")}
          note={sp?.needsFormat ? t("node.spooler.needsFormat") : sp && sp.enabled && !sp.timesync ? t("node.spooler.noClock") : undefined}
        >
          {spTiles.length > 0 ? <TileGrid tiles={spTiles} name={name} /> : null}
          {isSpooler && hasSpoolerClientFeature(state.mcrs) ? (
            <ActionRow
              label={t("node.spooler.catchupRow")}
              hint={t("node.spooler.catchupHint")}
              air
              disabled={!online}
              onClick={() => void act(() => startCatchup(key), t("mesh.profile.catchupStarted", { name }))}
            />
          ) : null}
          {login?.ok ? (
            <ActionRow
              label={sp ? t("node.readings.refresh") : t("node.spooler.askStats")}
              hint={t("node.spooler.statsHint")}
              value={sp ? clockPast(sp.at, now) : undefined}
              air
              busy={pending.spooler}
              disabled={!online || pending.spooler}
              onClick={() => void askSpooler()}
            />
          ) : null}
        </Group>
      ) : null}
      {sheet}
    </>
  );
}

function TileGrid({ tiles, name }: { tiles: Tile[]; name: string }) {
  if (tiles.length === 0) return null;
  return (
    <div className="line-block readings">
      <div className="reading-tiles">
        {tiles.map((tile) => (
          <TileView key={tile.id} tile={tile} name={name} />
        ))}
      </div>
    </div>
  );
}

/**
 * This radio's readings, on their own page: its battery, the air it hears, its board, its
 * position and whatever is wired to it. All of it is asked of the radio over its link, not of
 * the air, as the page opens and every half minute while it stays open.
 */
export function OwnReadings() {
  const state = useSession();
  const self = state.self;
  const online = state.status === "ready";
  const chosen = useChosenBatteryType(self?.key);
  const now = useNow(30_000);
  const gps = useFollowStatus(self?.key).gps;
  const [radio, setRadio] = useState<RadioStats | null>(null);
  const [core, setCore] = useState<CoreStats | null>(null);
  const [picking, setPicking] = useState(false);

  useEffect(() => {
    if (!online) return;
    const read = () => {
      void session.refreshBattery().catch(() => undefined);
      void session.requestTelemetry().catch(() => undefined);
      void session.radioStats().then(setRadio, () => undefined);
      void session.coreStats().then(setCore, () => undefined);
    };
    read();
    const timer = window.setInterval(read, OWN_EVERY_MS);
    return () => window.clearInterval(timer);
  }, [online]);

  if (!self) return null;
  const telemetry = state.telemetry["self"];
  const latest = state.battery?.mv ?? selfVolts(telemetry?.readings);
  // Both the battery question and the radio's own telemetry are kept in its week.
  const mv = latest !== null && latest > 0 ? steadyMv(state.batteryHistory["self"] ?? [], latest) : latest;
  const tiles: Tile[] = [];
  if (mv !== null && mv > 0) tiles.push(batteryTile(mv, state.batteryHistory["self"] ?? [], chosen, true, () => setPicking(true)));
  if (radio) tiles.push({ id: "noise", label: t("node.readings.noise"), value: String(radio.noiseFloor), unit: t("node.unit.dbm"), sub: t("node.readings.quieter") });
  if (radio && core) {
    tiles.push({
      id: "air",
      label: t("node.readings.onAir"),
      value: core.uptimeSecs > 0 ? numberText((radio.txAirSecs / core.uptimeSecs) * 100, 1) : "—",
      unit: t("node.unit.percent"),
      sub: t("node.status.txRx", { tx: duration(radio.txAirSecs), rx: duration(radio.rxAirSecs) }),
    });
  }
  if (core) tiles.push({ id: "uptime", label: t("node.readings.uptime"), value: duration(core.uptimeSecs) });
  const at = Math.max(state.battery?.at ?? 0, telemetry?.at ?? 0, radio?.at ?? 0);
  const mode = (value: number) => telemetryModes().find((o) => o.value === value)?.label.toLowerCase() ?? String(value);

  return (
    <>
      <Group title={at ? t("node.readings.titleAgo", { time: ago(at, now) }) : t("node.readings.title")} note={t("radio.sensors.read", { time: agoPhrase(at || null, now) })}>
        <TileGrid tiles={tiles} name={self.name} />
        {telemetry ? <Readings readings={telemetry.readings} history={state.readingHistory["self"]} name={self.name} onClear={(line) => clearLine("self", line)} skipBattery titled onCopy={(text) => void navigator.clipboard?.writeText(text).then(() => toast(t("common.copied")))} /> : null}
        <ActionRow label={t("node.readings.refresh")} value={at ? clockPast(at, now) : undefined} disabled={!online} onClick={() => void act(() => Promise.all([session.refreshBattery(), session.requestTelemetry(), session.radioStats().then(setRadio), session.coreStats().then(setCore)]))} />
      </Group>
      <Group>
        <LinkRow
          label={t("radio.sensors.who")}
          hint={
            // A position goes in an answer only from a radio's own GPS, so without one there is none to give.
            gps === true
              ? t("radio.sensors.whoValue", { battery: mode(self.telemetryModeBase), location: mode(reach(self.telemetryModeLocation, self.telemetryModeBase)), sensors: mode(reach(self.telemetryModeEnvironment, self.telemetryModeBase)) })
              : t("radio.sensors.whoValueNoGps", { battery: mode(self.telemetryModeBase), sensors: mode(reach(self.telemetryModeEnvironment, self.telemetryModeBase)) })
          }
          onClick={() => push({ kind: "radio", page: "privacy" })}
        />
      </Group>
      {latest !== null && mv !== null ? <BatterySheet open={picking} onClose={() => setPicking(false)} nodeKey={self.key} lineKey="self" name={self.name} mv={mv} latest={latest} count={(state.batteryHistory["self"] ?? []).length} /> : null}
    </>
  );
}

/** Who may ask for this radio's readings, as the privacy page words it. */
function telemetryModes(): { value: number; label: string }[] {
  return [
    { value: TelemMode.Deny, label: t("radio.telemetry.nobody") },
    { value: TelemMode.AllowFlags, label: t("radio.telemetry.trusted") },
    { value: TelemMode.AllowAll, label: t("radio.telemetry.anyone") },
  ];
}

/**
 * A node's counters since it last started, by direction: what it received, what it sent and what
 * it dropped as heard before, each total over its split by flood and direct. What it heard but
 * could not make out has a tile of its own above.
 */
function PacketsAndSignal({ stats }: { stats: NodeStats }) {
  const split = (flood: number, direct: number) => t("node.status.floodDirectSplit", { flood: n(flood), direct: n(direct) });
  return (
    <details className="more reading-more">
      <summary>{t("node.status.packetsAndSignal")}</summary>
      <div className="kv-grid">
        <Kv label={t("node.status.received")} sub={split(stats.recvFlood, stats.recvDirect)}>
          {n(stats.packetsRecv)}
        </Kv>
        <Kv label={t("node.status.sent")} sub={split(stats.sentFlood, stats.sentDirect)}>
          {n(stats.packetsSent)}
        </Kv>
        <Kv label={t("node.status.duplicates")} sub={split(stats.floodDups, stats.directDups)}>
          {n(stats.floodDups + stats.directDups)}
        </Kv>
        <Kv label={t("node.status.lastSignal")}>{t("node.status.signal", { rssi: stats.lastRssi, snr: numberText(stats.lastSnr, 2) })}</Kv>
        <Kv label={t("node.status.sendQueue")}>{stats.txQueueLen === 0 ? t("node.status.empty") : t("node.status.queuePackets", { count: stats.txQueueLen })}</Kv>
      </div>
    </details>
  );
}

function Kv({ label, sub, children }: { label: string; sub?: string | undefined; children: React.ReactNode }) {
  return (
    <div className="kv">
      <span className="kv-label">{label}</span>
      <span className="kv-value">
        {sub ? (
          <span className="kv-stack">
            <span>{children}</span>
            <span className="kv-sub">{sub}</span>
          </span>
        ) : (
          children
        )}
      </span>
    </div>
  );
}

function n(value: number): string {
  return value.toLocaleString(locale());
}

export function duration(secs: number): string {
  if (secs >= 86_400) return t("node.duration.days", { days: Math.floor(secs / 86_400), hours: Math.floor((secs % 86_400) / 3600) });
  if (secs >= 3600) return t("node.duration.hours", { hours: Math.floor(secs / 3600), minutes: Math.floor((secs % 3600) / 60) });
  return t("node.duration.minutes", { minutes: Math.floor(secs / 60) });
}
