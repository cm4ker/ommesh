import { useEffect, useMemo, useState } from "react";
import { hasMcepFeature, McepFeatureId, type CompanionAlertStatus, type McrsInfo } from "@meshnet/meshcore";
import { t } from "../i18n/index.js";
import { session, useSession } from "../lib/session.js";
import { readSetting, writeSetting } from "../lib/storage.js";
import { openLink } from "../lib/webLinks.js";
import { Button } from "../ui/Button.js";
import { Dialog } from "../ui/Dialog.js";
import { Input } from "../ui/Field.js";
import { ActionRow, Block, Group, LinkRow, SelectRow, SwitchRow } from "../ui/List.js";
import { ExternalIcon, InfoIcon } from "./Icons.js";

const NO_QUIET = 0xffff;
const RELEASES_URL = "https://github.com/cm4ker/ommesh-fw/releases";
const ALL_BOARDS_GUIDE_URL = "https://github.com/cm4ker/ommesh-fw/blob/main/docs/alerts/README.md";

interface BoardWiringGuide {
  boardId: number;
  boardName: string;
  revision?: string;
  ground?: string;
  piezoA?: string;
  piezoB?: string;
  externalLed?: string;
  onboardLed: string;
  anchor: string;
}

const WIRING_GUIDES: readonly BoardWiringGuide[] = [
  { boardId: 1, boardName: "Heltec WiFi LoRa 32 V4", revision: "V4.2 / V4.3", ground: "J3-1", piezoA: "J3-15 · GPIO4", piezoB: "J3-17 · GPIO6", externalLed: "J2-13 · GPIO47", onboardLed: "GPIO35", anchor: "7-heltec-wifi-lora-32-v4" },
  { boardId: 2, boardName: "Heltec WiFi LoRa 32 V3", revision: "V3.1 / V3.2", ground: "J3-1", piezoA: "J3-15 · GPIO4", piezoB: "J3-17 · GPIO6", externalLed: "J3-18 · GPIO7", onboardLed: "GPIO35", anchor: "6-heltec-wifi-lora-32-v3" },
  { boardId: 3, boardName: "Seeed XIAO ESP32-C6 + Core2021-HF", ground: "GND", piezoA: "D6 · GPIO16", piezoB: "D7 · GPIO17", externalLed: "D4 · GPIO22", onboardLed: "GPIO15", anchor: "9-seeed-xiao-esp32-c6--core2021-hf" },
  { boardId: 4, boardName: "LilyGO T-Echo", ground: "CN1-10", piezoA: "CN1-9 · P0.06", piezoB: "CN1-7 · P1.07", externalLed: "CN1-6 · P1.06", onboardLed: "P0.15", anchor: "4-lilygo-t-echo" },
  { boardId: 5, boardName: "ProMicro / FakeTec", revision: "nice!nano V2 / SuperMini nRF52840", ground: "GND · Pin 3/4", piezoA: "Pin 12 · P1.06 (106)", piezoB: "Pin 8 · P0.24 (024)", externalLed: "Pad 107 · P1.07", onboardLed: "P0.15", anchor: "3-promicro--faketec-nrf52840" },
  { boardId: 6, boardName: "Heltec Wireless Paper", revision: "V1.0–V1.2", onboardLed: "GPIO18", anchor: "10-heltec-wireless-paper" },
  { boardId: 7, boardName: "Heltec T114", revision: "V2.0 / V2.1", ground: "P2-2", piezoA: "P2-10 · D31", piezoB: "P2-11 · D29", externalLed: "P2-12 · D30", onboardLed: "P1.03", anchor: "2-heltec-mesh-node-t114" },
  { boardId: 8, boardName: "LilyGO LoRa32 T3-S3", revision: "V1.0–V1.3", ground: "JP1-4", piezoA: "JP2-12 · IO15", piezoB: "JP2-13 · IO16", externalLed: "JP2-7 · IO47", onboardLed: "GPIO37", anchor: "8-lilygo-lora32-t3-s3" },
  { boardId: 9, boardName: "Heltec T096", revision: "V0.2", ground: "P3-1", piezoA: "P3-3 · D31", piezoB: "P3-4 · D29", externalLed: "P3-7 · D45", onboardLed: "P0.28", anchor: "1-heltec-mesh-node-t096" },
  { boardId: 10, boardName: "Heltec MeshPocket", ground: "P1-7", piezoA: "P1-5 · P0.07", piezoB: "P1-6 · P0.06", onboardLed: "P0.13", anchor: "5-heltec-meshpocket" },
];

function wiringGuideFor(mcrs: McrsInfo | null): BoardWiringGuide | null {
  if (!mcrs) return null;
  return WIRING_GUIDES.find((g) => g.boardId === mcrs.board) ?? null;
}

function guideUrl(guide: BoardWiringGuide | null): string {
  return guide ? `${ALL_BOARDS_GUIDE_URL}#${guide.anchor}` : ALL_BOARDS_GUIDE_URL;
}

function formatTime(minutes: number): string {
  if (minutes < 0 || minutes >= 1440) return "";
  const h = String(Math.floor(minutes / 60)).padStart(2, "0");
  const m = String(minutes % 60).padStart(2, "0");
  return `${h}:${m}`;
}

function parseTime(text: string): number | null {
  const m = /^(\d{2}):(\d{2})$/.exec(text.trim());
  if (!m) return null;
  const h = Number(m[1]);
  const min = Number(m[2]);
  if (h > 23 || min > 59) return null;
  return h * 60 + min;
}

function buzzerModes(outputs: number): number[] {
  const modes: number[] = [];
  if (outputs & 2) modes.push(1);
  if (outputs & 4) modes.push(2);
  return modes;
}

function ledChoices(outputs: number, extSupported: boolean): number[] {
  const opts = [0];
  if (outputs & 1) opts.push(1);
  if (extSupported && (outputs & 8)) opts.push(2);
  return opts;
}

interface DraftState {
  led: number;
  tone: number;
  pattern: number;
  quiet: boolean;
  start: string;
  end: string;
  repeat: boolean;
  interval: string;
}

function draftFromStatus(s: CompanionAlertStatus, rememberedTone: number): DraftState {
  const quiet = s.start !== NO_QUIET && s.end !== NO_QUIET;
  return {
    led: s.led,
    tone: s.tone !== 0 ? s.tone : rememberedTone,
    pattern: s.pattern,
    quiet,
    start: quiet ? formatTime(s.start) : "22:00",
    end: quiet ? formatTime(s.end) : "07:00",
    repeat: s.reminderMinutes > 0,
    interval: s.reminderMinutes > 0 ? String(s.reminderMinutes) : "15",
  };
}

/**
 * Companion-local sound & light alert settings (MCEP v4 + quiet CLI),
 * matching Android `CompanionAlertsSubPage.kt` 1-to-1.
 */
export function CompanionAlertsPage({ online }: { online: boolean }) {
  const state = useSession();
  const mcrs = state.mcrs;
  const alerts = state.companionAlerts;
  const hasAlerts = hasMcepFeature(mcrs, McepFeatureId.Alerts, 1);
  const radioKey = state.self?.key ?? "";
  const wiringPrefKey = radioKey ? `ommesh.buzzerWiring.${radioKey}` : null;

  const [busy, setBusy] = useState(false);
  const [feedback, setFeedback] = useState<string | null>(null);
  const [wiringOpen, setWiringOpen] = useState(false);
  const [rememberedTone, setRememberedTone] = useState<number>(() =>
    wiringPrefKey ? readSetting<number>(wiringPrefKey, 0) : 0,
  );
  const [draft, setDraft] = useState<DraftState | null>(null);

  useEffect(() => {
    if (wiringPrefKey) setRememberedTone(readSetting<number>(wiringPrefKey, 0));
  }, [wiringPrefKey]);

  // Read fresh status when opening the page.
  useEffect(() => {
    if (!online || !hasAlerts) return;
    setBusy(true);
    void session.readCompanionAlerts().catch(() => undefined).finally(() => setBusy(false));
  }, [online, hasAlerts]);

  const status = alerts?.status ?? null;
  const outputs = status?.outputs ?? 0;
  const piezoSupported = Boolean(alerts?.piezoSupported);
  const extLedSupported = Boolean(alerts?.extLedSupported);
  const reminderSupported = Boolean(alerts?.reminderSupported);
  const modes = useMemo(() => (piezoSupported ? buzzerModes(outputs) : []), [piezoSupported, outputs]);
  const leds = useMemo(() => ledChoices(outputs, extLedSupported), [outputs, extLedSupported]);
  const guide = useMemo(() => wiringGuideFor(mcrs), [mcrs]);

  useEffect(() => {
    if (!status) {
      setDraft(null);
      return;
    }
    if (status.tone !== 0 && modes.includes(status.tone)) {
      setRememberedTone(status.tone);
      if (wiringPrefKey) writeSetting(wiringPrefKey, status.tone);
    }
    const wired = (status.tone !== 0 && modes.includes(status.tone) ? status.tone : 0)
      || (modes.includes(rememberedTone) ? rememberedTone : 0)
      || (modes.length === 1 ? (modes[0] ?? 0) : 0);
    setDraft(draftFromStatus(status, wired));
    // Re-sync draft whenever a fresh readback arrives from the radio.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [status]);

  if (!hasAlerts) {
    return (
      <Group>
        <div className="line"><span className="line-text">{t("radio.alerts.unsupported")}</span></div>
        <LinkRow
          label={t("radio.alerts.openReleases")}
          trailing={<ExternalIcon size={14} className="line-chev" />}
          onClick={() => openLink(RELEASES_URL)}
        />
      </Group>
    );
  }

  if (!status || !draft) {
    return (
      <Group>
        <div className="line">
          <span className="line-text">{busy ? t("radio.alerts.reading") : t("radio.alerts.notConfirmed")}</span>
        </div>
        <ActionRow
          label={t("radio.alerts.refresh")}
          disabled={!online || busy}
          onClick={() => {
            setBusy(true);
            setFeedback(null);
            void session.readCompanionAlerts().catch(() => setFeedback(t("radio.alerts.statusError"))).finally(() => setBusy(false));
          }}
        />
      </Group>
    );
  }

  const quietStart = draft.quiet ? parseTime(draft.start) : NO_QUIET;
  const quietEnd = draft.quiet ? parseTime(draft.end) : NO_QUIET;
  const quietValid = !draft.quiet || (quietStart !== null && quietEnd !== null && quietStart !== quietEnd);

  const parsedInterval = draft.repeat ? Number(draft.interval) : 0;
  const intervalValid = !reminderSupported || !draft.repeat || (Number.isInteger(parsedInterval) && parsedInterval >= 1 && parsedInterval <= 1440);

  const effectiveTone = status.tone === 0 ? 0 : draft.tone;
  const changed =
    draft.led !== status.led ||
    effectiveTone !== status.tone ||
    draft.pattern !== status.pattern ||
    (quietStart ?? NO_QUIET) !== status.start ||
    (quietEnd ?? NO_QUIET) !== status.end ||
    (reminderSupported && parsedInterval !== status.reminderMinutes) ||
    !status.durable;

  const canApply = online && !busy && quietValid && intervalValid && outputs !== 0 && changed;
  const buzzerEnabled = status.tone !== 0;
  const restoreTone = modes.includes(rememberedTone) ? rememberedTone : (modes.length === 1 ? (modes[0] ?? 0) : 0);
  const canToggleBuzzer = online && !busy && (buzzerEnabled || restoreTone !== 0);

  const rememberMode = (mode: number) => {
    if (mode === 1 || mode === 2) {
      setRememberedTone(mode);
      if (wiringPrefKey) writeSetting(wiringPrefKey, mode);
    }
  };

  const toggleBuzzer = async (on: boolean) => {
    const nextTone = on ? restoreTone : 0;
    if (on && nextTone === 0) return;
    if (buzzerEnabled && modes.includes(status.tone)) rememberMode(status.tone);
    setBusy(true);
    setFeedback(null);
    try {
      const updated = await session.applyCompanionAlerts({
        led: status.led,
        tone: nextTone,
        pattern: status.pattern,
        start: status.start,
        end: status.end,
        outputs,
        reminderMinutes: reminderSupported ? status.reminderMinutes : null,
      });
      setFeedback(updated.durable ? t("radio.alerts.statusSaved") : t("radio.alerts.statusTemporary"));
    } catch {
      setFeedback(t("radio.alerts.statusError"));
    } finally {
      setBusy(false);
    }
  };

  const applyDraft = async () => {
    if (!canApply || quietStart === null || quietEnd === null) return;
    setBusy(true);
    setFeedback(null);
    try {
      const updated = await session.applyCompanionAlerts({
        led: draft.led,
        tone: effectiveTone,
        pattern: draft.pattern,
        start: quietStart,
        end: quietEnd,
        outputs,
        reminderMinutes: reminderSupported ? parsedInterval : null,
      });
      setFeedback(updated.durable ? t("radio.alerts.statusSaved") : t("radio.alerts.statusTemporary"));
    } catch {
      setFeedback(t("radio.alerts.statusError"));
    } finally {
      setBusy(false);
    }
  };

  const previewDraft = async () => {
    if (!online || busy || (draft.led === 0 && effectiveTone === 0)) return;
    setBusy(true);
    setFeedback(null);
    try {
      await session.previewCompanionAlerts({
        led: draft.led,
        tone: effectiveTone,
        pattern: draft.pattern,
        outputs,
      });
      setFeedback(t("radio.alerts.statusTested"));
    } catch {
      setFeedback(t("radio.alerts.statusError"));
    } finally {
      setBusy(false);
    }
  };

  const stopAlert = async () => {
    if (!online || busy) return;
    setBusy(true);
    setFeedback(null);
    try {
      await session.stopCompanionAlerts();
      setFeedback(t("radio.alerts.statusSilenced"));
    } catch {
      setFeedback(t("radio.alerts.statusError"));
    } finally {
      setBusy(false);
    }
  };

  const refresh = async () => {
    if (!online || busy) return;
    setBusy(true);
    setFeedback(null);
    try {
      await session.readCompanionAlerts();
    } catch {
      setFeedback(t("radio.alerts.statusError"));
    } finally {
      setBusy(false);
    }
  };

  const ledLabels: Record<number, string> = {
    0: t("radio.alerts.ledOff"),
    1: t("radio.alerts.ledStock"),
    2: t("radio.alerts.ledExt"),
  };

  const wiringOptions = [
    ...(modes.includes(1) ? [{ value: "1", label: t("radio.alerts.buzzerSingle") }] : []),
    ...(modes.includes(2) ? [{ value: "2", label: t("radio.alerts.buzzerBridge") }] : []),
  ];

  const patternOptions = [
    { value: "0", label: piezoSupported ? t("radio.alerts.patTiny") : t("radio.alerts.patShort") },
    { value: "1", label: t("radio.alerts.patDouble") },
    { value: "2", label: t("radio.alerts.patLong") },
  ];

  const statusText = feedback ?? (status.durable ? t("radio.alerts.statusStored") : t("radio.alerts.statusTemporary"));

  return (
    <>
      {piezoSupported && modes.length > 0 ? (
        <Group>
          <SwitchRow
            label={t("radio.alerts.buzzerSwitch")}
            hint={!buzzerEnabled && restoreTone === 0 ? t("radio.alerts.buzzerPickFirst") : t("radio.alerts.buzzerHint")}
            checked={buzzerEnabled}
            disabled={!canToggleBuzzer}
            onChange={(on) => void toggleBuzzer(on)}
          />
        </Group>
      ) : null}

      {reminderSupported ? (
        <Group title={t("radio.alerts.repeatTitle")} note={t("radio.alerts.repeatNote")}>
          <SwitchRow
            label={t("radio.alerts.repeatSwitch")}
            checked={draft.repeat}
            disabled={!online || busy}
            onChange={(repeat) => setDraft({ ...draft, repeat })}
          />
          {draft.repeat ? (
            <Block className="alerts-field-row">
              <div className="line-text">
                <span>{t("radio.alerts.repeatInterval")}</span>
                <small>{t("radio.alerts.repeatRange")}</small>
              </div>
              <Input
                className="alerts-num-input"
                type="text"
                inputMode="numeric"
                value={draft.interval}
                disabled={!online || busy}
                onChange={(e) => {
                  const v = e.target.value;
                  if (v.length <= 4 && /^\d*$/.test(v)) setDraft({ ...draft, interval: v });
                }}
              />
            </Block>
          ) : null}
        </Group>
      ) : null}

      <Group note={t("radio.alerts.mainNote")}>
        {leds.length > 1 ? (
          <SelectRow
            label={t("radio.alerts.led")}
            hint={draft.led === 2 ? t("radio.alerts.ledExtHint") : undefined}
            value={String(draft.led)}
            options={leds.map((m) => ({ value: String(m), label: ledLabels[m] ?? String(m) }))}
            disabled={!online || busy}
            onChange={(v) => setDraft({ ...draft, led: Number(v) })}
          />
        ) : null}

        {modes.length > 0 ? (
          <SelectRow
            label={t("radio.alerts.buzzerWiring")}
            value={modes.includes(draft.tone) ? String(draft.tone) : ""}
            options={[
              ...(!modes.includes(draft.tone) ? [{ value: "", label: t("radio.alerts.buzzerChoose") }] : []),
              ...wiringOptions,
            ]}
            disabled={!online || busy}
            onChange={(v) => {
              const mode = Number(v);
              if (mode === 1 || mode === 2) {
                if (status.tone === 0) rememberMode(mode);
                setDraft({ ...draft, tone: mode });
              }
            }}
          />
        ) : null}

        {guide ? (
          <LinkRow
            icon={<InfoIcon size={17} />}
            label={t("radio.alerts.wiringHow")}
            hint={guide.boardName}
            onClick={() => setWiringOpen(true)}
          />
        ) : null}

        <LinkRow
          icon={<ExternalIcon size={16} />}
          label={t("radio.alerts.wiringGithub")}
          hint={guide?.boardName ?? t("radio.alerts.wiringAllBoards")}
          trailing={<ExternalIcon size={14} className="line-chev" />}
          onClick={() => openLink(guideUrl(guide))}
        />

        {outputs !== 0 ? (
          <SelectRow
            label={t("radio.alerts.pattern")}
            value={String(draft.pattern)}
            options={patternOptions}
            disabled={!online || busy}
            onChange={(v) => setDraft({ ...draft, pattern: Number(v) })}
          />
        ) : (
          <div className="line"><span className="line-text">{t("radio.alerts.noOutputs")}</span></div>
        )}
      </Group>

      {piezoSupported && (outputs & 6) !== 0 ? (
        <Group title={t("radio.alerts.quietTitle")} note={t("radio.alerts.quietNote")}>
          <SwitchRow
            label={t("radio.alerts.quietSwitch")}
            checked={draft.quiet}
            disabled={!online || busy}
            onChange={(quiet) => setDraft({ ...draft, quiet })}
          />
          {draft.quiet ? (
            <Block className="alerts-quiet-fields">
              <label className="alerts-time-box">
                <span>{t("radio.alerts.quietFrom")}</span>
                <Input
                  type="text"
                  value={draft.start}
                  disabled={!online || busy}
                  placeholder="22:00"
                  onChange={(e) => setDraft({ ...draft, start: e.target.value })}
                />
              </label>
              <label className="alerts-time-box">
                <span>{t("radio.alerts.quietTo")}</span>
                <Input
                  type="text"
                  value={draft.end}
                  disabled={!online || busy}
                  placeholder="07:00"
                  onChange={(e) => setDraft({ ...draft, end: e.target.value })}
                />
              </label>
              {!quietValid ? <p className="alerts-err">{t("radio.alerts.quietInvalid")}</p> : null}
            </Block>
          ) : null}
        </Group>
      ) : null}

      <Group>
        <ActionRow label={t("radio.alerts.apply")} disabled={!canApply} busy={busy} onClick={() => void applyDraft()} />
        <ActionRow
          label={t("radio.alerts.preview")}
          hint={t("radio.alerts.previewHint")}
          disabled={!online || busy || (draft.led === 0 && effectiveTone === 0)}
          onClick={() => void previewDraft()}
        />
        <ActionRow
          label={t("radio.alerts.stop")}
          disabled={!online || busy || outputs === 0}
          onClick={() => void stopAlert()}
        />
        <ActionRow
          label={t("radio.alerts.refresh")}
          disabled={!online || busy}
          onClick={() => void refresh()}
        />
        <div className="line alerts-status">
          <span className="line-text"><small>{statusText}</small></span>
        </div>
      </Group>

      {guide ? (
        <WiringDialog
          open={wiringOpen}
          guide={guide}
          modes={modes}
          hasExtLed={extLedSupported && (outputs & 8) !== 0 && Boolean(guide.externalLed && guide.ground)}
          hasOnboardLed={(outputs & 1) !== 0}
          onClose={() => setWiringOpen(false)}
        />
      ) : null}
    </>
  );
}

function WiringDialog({
  open,
  guide,
  modes,
  hasExtLed,
  hasOnboardLed,
  onClose,
}: {
  open: boolean;
  guide: BoardWiringGuide;
  modes: number[];
  hasExtLed: boolean;
  hasOnboardLed: boolean;
  onClose: () => void;
}) {
  const gnd = guide.ground ? (guide.ground.startsWith("GND") ? guide.ground : `${guide.ground} · GND`) : null;
  return (
    <Dialog
      open={open}
      title={guide.revision ? `${guide.boardName} (${guide.revision})` : guide.boardName}
      onClose={onClose}
      footer={<Button onClick={onClose}>{t("common.ok")}</Button>}
    >
      <p className="alerts-wiring-warn">{t("radio.alerts.wiringWarn")}</p>
      {modes.length > 0 || hasExtLed ? (
        <div className="alerts-wiring-box">
          {modes.length === 2 ? <p className="alerts-wiring-hint">{t("radio.alerts.wiringChoose")}</p> : null}
          {modes.includes(1) && guide.piezoA && gnd ? (
            <div className="alerts-circuit-row">
              <strong>{t("radio.alerts.wiringSingle")}</strong>
              <span className="mono">{guide.piezoA} — {gnd}</span>
            </div>
          ) : null}
          {modes.includes(2) && guide.piezoA && guide.piezoB ? (
            <div className="alerts-circuit-row">
              <strong>{t("radio.alerts.wiringBridge")}</strong>
              <span className="mono">{guide.piezoA} — {guide.piezoB}</span>
            </div>
          ) : null}
          {hasExtLed && guide.externalLed && gnd ? (
            <div className="alerts-circuit-row">
              <strong>{t("radio.alerts.wiringExtLed")}</strong>
              <span className="mono">{guide.externalLed} — {gnd}</span>
            </div>
          ) : null}
        </div>
      ) : null}
      {modes.length > 0 ? <p className="alerts-wiring-hint">{t("radio.alerts.wiringPassiveNote")}</p> : null}
      {hasOnboardLed ? <p className="alerts-wiring-led">{t("radio.alerts.wiringOnboardLed", { pin: guide.onboardLed })}</p> : null}
      <Group>
        <LinkRow
          label={t("radio.alerts.wiringOpenGithub")}
          hint={guide.boardName}
          trailing={<ExternalIcon size={14} className="line-chev" />}
          onClick={() => openLink(guideUrl(guide))}
        />
      </Group>
    </Dialog>
  );
}
