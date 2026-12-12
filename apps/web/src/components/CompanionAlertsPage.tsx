import { useEffect, useMemo, useRef, useState } from "react";
import { hasMcepFeature, McepFeatureId, type CompanionAlertStatus, type McrsInfo } from "@meshnet/meshcore";
import { t } from "../i18n/index.js";
import { session, useSession } from "../lib/session.js";
import { openLink } from "../lib/webLinks.js";
import { Input } from "../ui/Field.js";
import { ActionRow, Block, Group, LinkRow, SelectRow, SwitchRow } from "../ui/List.js";
import { ExternalIcon } from "./Icons.js";

const NO_QUIET = 0xffff;
const RELEASES_URL = "https://github.com/cm4ker/ommesh-fw/releases";
const ALL_BOARDS_GUIDE_URL = "https://github.com/cm4ker/ommesh-fw/blob/main/docs/alerts/README.md";

interface BoardGuideRef {
  boardId: number;
  boardName: string;
  anchor: string;
}

const BOARD_GUIDES: readonly BoardGuideRef[] = [
  { boardId: 1, boardName: "Heltec WiFi LoRa 32 V4", anchor: "7-heltec-wifi-lora-32-v4" },
  { boardId: 2, boardName: "Heltec WiFi LoRa 32 V3", anchor: "6-heltec-wifi-lora-32-v3" },
  { boardId: 3, boardName: "Seeed XIAO ESP32-C6 + Core2021-HF", anchor: "9-seeed-xiao-esp32-c6--core2021-hf" },
  { boardId: 4, boardName: "LilyGO T-Echo", anchor: "4-lilygo-t-echo" },
  { boardId: 5, boardName: "ProMicro / FakeTec", anchor: "3-promicro--faketec-nrf52840" },
  { boardId: 6, boardName: "Heltec Wireless Paper", anchor: "10-heltec-wireless-paper" },
  { boardId: 7, boardName: "Heltec T114", anchor: "2-heltec-mesh-node-t114" },
  { boardId: 8, boardName: "LilyGO LoRa32 T3-S3", anchor: "8-lilygo-lora32-t3-s3" },
  { boardId: 9, boardName: "Heltec T096", anchor: "1-heltec-mesh-node-t096" },
  { boardId: 10, boardName: "Heltec MeshPocket", anchor: "5-heltec-meshpocket" },
];

function boardGuideFor(mcrs: McrsInfo | null): BoardGuideRef | null {
  if (!mcrs) return null;
  return BOARD_GUIDES.find((g) => g.boardId === mcrs.board) ?? null;
}

function guideUrl(guide: BoardGuideRef | null): string {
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

/**
 * Companion-local sound & light alert settings (MCEP v4 + quiet CLI),
 * matching Android `CompanionAlertsSubPage.kt` 1-to-1.
 * Every control applies immediately to the radio without an Apply/Refresh button.
 */
export function CompanionAlertsPage({ online }: { online: boolean }) {
  const state = useSession();
  const mcrs = state.mcrs;
  const alerts = state.companionAlerts;
  const hasAlerts = hasMcepFeature(mcrs, McepFeatureId.Alerts, 1);

  const [busy, setBusy] = useState(false);
  const [feedback, setFeedback] = useState<string | null>(null);

  // Text-field local inputs so typing doesn't jump mid-edit; valid changes auto-apply on debounce / blur.
  const [intervalText, setIntervalText] = useState("15");
  const [startText, setStartText] = useState("22:00");
  const [endText, setEndText] = useState("07:00");
  const debounceRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  // Auto-read fresh status when opening the page or coming online.
  useEffect(() => {
    if (!online || !hasAlerts) return;
    setBusy(true);
    void session.readCompanionAlerts().catch(() => undefined).finally(() => setBusy(false));
  }, [online, hasAlerts]);

  useEffect(() => () => {
    if (debounceRef.current) clearTimeout(debounceRef.current);
  }, []);

  const status = alerts?.status ?? null;
  const outputs = status?.outputs ?? 0;
  const piezoSupported = Boolean(alerts?.piezoSupported);
  const extLedSupported = Boolean(alerts?.extLedSupported);
  const reminderSupported = Boolean(alerts?.reminderSupported);
  const modes = useMemo(() => (piezoSupported ? buzzerModes(outputs) : []), [piezoSupported, outputs]);
  const leds = useMemo(() => ledChoices(outputs, extLedSupported), [outputs, extLedSupported]);
  const guide = useMemo(() => boardGuideFor(mcrs), [mcrs]);

  useEffect(() => {
    if (!status) return;
    if (status.reminderMinutes > 0) setIntervalText(String(status.reminderMinutes));
    if (status.start !== NO_QUIET && status.end !== NO_QUIET) {
      setStartText(formatTime(status.start));
      setEndText(formatTime(status.end));
    }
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

  if (!status) {
    return (
      <Group>
        <div className="line">
          <span className="line-text">{busy ? t("radio.alerts.reading") : t("radio.alerts.notConfirmed")}</span>
        </div>
      </Group>
    );
  }

  const quietEnabled = status.start !== NO_QUIET && status.end !== NO_QUIET;
  const parsedStart = parseTime(startText);
  const parsedEnd = parseTime(endText);
  const quietValid = !quietEnabled || (parsedStart !== null && parsedEnd !== null && parsedStart !== parsedEnd);
  const repeatEnabled = status.reminderMinutes > 0;
  const parsedInterval = Number(intervalText);
  const intervalValid = !repeatEnabled || (Number.isInteger(parsedInterval) && parsedInterval >= 1 && parsedInterval <= 1440);

  const applyImmediate = async (patch: Partial<{
    led: number;
    tone: number;
    pattern: number;
    start: number;
    end: number;
    reminderMinutes: number;
  }>) => {
    if (!online) return;
    if (debounceRef.current) {
      clearTimeout(debounceRef.current);
      debounceRef.current = null;
    }
    const next: CompanionAlertStatus = {
      ...status,
      ...patch,
    };
    setBusy(true);
    setFeedback(null);
    try {
      const updated = await session.applyCompanionAlerts({
        led: next.led,
        tone: next.tone,
        pattern: next.pattern,
        start: next.start,
        end: next.end,
        outputs,
        reminderMinutes: reminderSupported ? next.reminderMinutes : null,
      });
      setFeedback(updated.durable ? t("radio.alerts.statusSaved") : t("radio.alerts.statusTemporary"));
    } catch {
      setFeedback(t("radio.alerts.statusError"));
    } finally {
      setBusy(false);
    }
  };

  const scheduleApply = (fn: () => void) => {
    if (debounceRef.current) clearTimeout(debounceRef.current);
    debounceRef.current = setTimeout(fn, 600);
  };

  const commitInterval = (raw: string) => {
    const mins = Number(raw);
    if (!Number.isInteger(mins) || mins < 1 || mins > 1440) return;
    if (mins === status.reminderMinutes) return;
    void applyImmediate({ reminderMinutes: mins });
  };

  const commitQuietTimes = (fromRaw: string, toRaw: string) => {
    const s = parseTime(fromRaw);
    const e = parseTime(toRaw);
    if (s === null || e === null || s === e) return;
    if (s === status.start && e === status.end) return;
    void applyImmediate({ start: s, end: e });
  };

  const previewNow = async () => {
    if (!online || busy || (status.led === 0 && status.tone === 0)) return;
    setBusy(true);
    setFeedback(null);
    try {
      await session.previewCompanionAlerts({
        led: status.led,
        tone: status.tone,
        pattern: status.pattern,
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

  const ledLabels: Record<number, string> = {
    0: t("radio.alerts.ledOff"),
    1: t("radio.alerts.ledStock"),
    2: t("radio.alerts.ledExt"),
  };

  const buzzerOptions = [
    { value: "0", label: t("radio.alerts.buzzerOff") },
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
      <Group note={t("radio.alerts.mainNote")}>
        {leds.length > 1 ? (
          <SelectRow
            label={t("radio.alerts.led")}
            hint={status.led === 2 ? t("radio.alerts.ledExtHint") : undefined}
            value={String(status.led)}
            options={leds.map((m) => ({ value: String(m), label: ledLabels[m] ?? String(m) }))}
            disabled={!online || busy}
            onChange={(v) => void applyImmediate({ led: Number(v) })}
          />
        ) : null}

        {modes.length > 0 ? (
          <SelectRow
            label={t("radio.alerts.buzzer")}
            value={String(status.tone)}
            options={buzzerOptions}
            disabled={!online || busy}
            onChange={(v) => void applyImmediate({ tone: Number(v) })}
          />
        ) : null}

        {outputs !== 0 ? (
          <SelectRow
            label={t("radio.alerts.pattern")}
            value={String(status.pattern)}
            options={patternOptions}
            disabled={!online || busy}
            onChange={(v) => void applyImmediate({ pattern: Number(v) })}
          />
        ) : (
          <div className="line"><span className="line-text">{t("radio.alerts.noOutputs")}</span></div>
        )}

        <LinkRow
          icon={<ExternalIcon size={16} />}
          label={t("radio.alerts.wiringGithub")}
          hint={guide?.boardName ?? t("radio.alerts.wiringAllBoards")}
          trailing={<ExternalIcon size={14} className="line-chev" />}
          onClick={() => openLink(guideUrl(guide))}
        />
      </Group>

      {reminderSupported ? (
        <Group title={t("radio.alerts.repeatTitle")} note={t("radio.alerts.repeatNote")}>
          <SwitchRow
            label={t("radio.alerts.repeatSwitch")}
            checked={repeatEnabled}
            disabled={!online || busy}
            onChange={(on) => {
              const fallback = Number.isInteger(parsedInterval) && parsedInterval >= 1 && parsedInterval <= 1440 ? parsedInterval : 15;
              if (on) setIntervalText(String(fallback));
              void applyImmediate({ reminderMinutes: on ? fallback : 0 });
            }}
          />
          {repeatEnabled ? (
            <Block className="alerts-field-row">
              <div className="line-text">
                <span>{t("radio.alerts.repeatInterval")}</span>
                <small>{t("radio.alerts.repeatRange")}</small>
              </div>
              <Input
                className="alerts-num-input"
                type="text"
                inputMode="numeric"
                value={intervalText}
                disabled={!online}
                aria-invalid={!intervalValid}
                onChange={(e) => {
                  const v = e.target.value;
                  if (v.length <= 4 && /^\d*$/.test(v)) {
                    setIntervalText(v);
                    scheduleApply(() => commitInterval(v));
                  }
                }}
                onBlur={() => commitInterval(intervalText)}
                onKeyDown={(e) => {
                  if (e.key === "Enter") commitInterval(intervalText);
                }}
              />
            </Block>
          ) : null}
        </Group>
      ) : null}

      {piezoSupported && (outputs & 6) !== 0 ? (
        <Group title={t("radio.alerts.quietTitle")} note={t("radio.alerts.quietNote")}>
          <SwitchRow
            label={t("radio.alerts.quietSwitch")}
            checked={quietEnabled}
            disabled={!online || busy}
            onChange={(on) => {
              if (!on) {
                void applyImmediate({ start: NO_QUIET, end: NO_QUIET });
              } else {
                const s = parsedStart !== null && parsedEnd !== null && parsedStart !== parsedEnd ? parsedStart : 22 * 60;
                const e = parsedStart !== null && parsedEnd !== null && parsedStart !== parsedEnd ? parsedEnd : 7 * 60;
                setStartText(formatTime(s));
                setEndText(formatTime(e));
                void applyImmediate({ start: s, end: e });
              }
            }}
          />
          {quietEnabled ? (
            <Block className="alerts-quiet-fields">
              <label className="alerts-time-box">
                <span>{t("radio.alerts.quietFrom")}</span>
                <Input
                  type="text"
                  value={startText}
                  disabled={!online}
                  placeholder="22:00"
                  onChange={(e) => {
                    const v = e.target.value;
                    setStartText(v);
                    scheduleApply(() => commitQuietTimes(v, endText));
                  }}
                  onBlur={() => commitQuietTimes(startText, endText)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter") commitQuietTimes(startText, endText);
                  }}
                />
              </label>
              <label className="alerts-time-box">
                <span>{t("radio.alerts.quietTo")}</span>
                <Input
                  type="text"
                  value={endText}
                  disabled={!online}
                  placeholder="07:00"
                  onChange={(e) => {
                    const v = e.target.value;
                    setEndText(v);
                    scheduleApply(() => commitQuietTimes(startText, v));
                  }}
                  onBlur={() => commitQuietTimes(startText, endText)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter") commitQuietTimes(startText, endText);
                  }}
                />
              </label>
              {!quietValid ? <p className="alerts-err">{t("radio.alerts.quietInvalid")}</p> : null}
            </Block>
          ) : null}
        </Group>
      ) : null}

      <Group>
        <ActionRow
          label={t("radio.alerts.preview")}
          hint={t("radio.alerts.previewHint")}
          disabled={!online || busy || (status.led === 0 && status.tone === 0)}
          onClick={() => void previewNow()}
        />
        <ActionRow
          label={t("radio.alerts.stop")}
          disabled={!online || busy || outputs === 0}
          onClick={() => void stopAlert()}
        />
        <div className="line alerts-status">
          <span className="line-text"><small>{statusText}</small></span>
        </div>
      </Group>
    </>
  );
}
