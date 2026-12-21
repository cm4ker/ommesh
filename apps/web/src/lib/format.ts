/** Small formatters shared by the views. */

import * as wasm from "@meshnet/meshcore-wasm";
import { lppTypeName, type BatterySample, type LppReading, type SeriesSummary, type SessionState, type StatusSample } from "@meshnet/meshcore";
import { locale, t } from "../i18n/index.js";

/*
 * `toLocale*String` with options builds a new `Intl.DateTimeFormat` on every call, a tenth of
 * a millisecond or more on a phone. A list of nodes or a long chat asks for hundreds of dates
 * on each render, so the formats are made once for each language the reader picks.
 */
let formats: { locale: string; clock: Intl.DateTimeFormat; weekday: Intl.DateTimeFormat; day: Intl.DateTimeFormat; dayOfYear: Intl.DateTimeFormat } | null = null;

function dates() {
  const tag = locale();
  if (formats?.locale !== tag) {
    formats = {
      locale: tag,
      clock: new Intl.DateTimeFormat(tag, { hour: "2-digit", minute: "2-digit" }),
      weekday: new Intl.DateTimeFormat(tag, { weekday: "short" }),
      day: new Intl.DateTimeFormat(tag, { day: "numeric", month: "short" }),
      dayOfYear: new Intl.DateTimeFormat(tag, { day: "numeric", month: "short", year: "numeric" }),
    };
  }
  return formats;
}

export function timeOfDay(unixSeconds: number): string {
  return dates().clock.format(unixSeconds * 1000);
}

/** A moment ahead: its clock reading within a day, with the weekday before it after that ("07:00", "Mon 07:00"). */
export function clockAhead(ms: number, now = Date.now()): string {
  const clock = dates().clock.format(ms);
  return ms - now < 86_400_000 ? clock : `${dates().weekday.format(ms)} ${clock}`;
}

/** A moment past: its clock reading today, with the day before it after that ("16:34", "Yesterday 21:10", "9 Dec 21:10"). */
export function clockPast(ms: number, now = Date.now()): string {
  const date = new Date(ms);
  const today = new Date(now);
  const sameDay = (a: Date, b: Date) =>
    a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth() && a.getDate() === b.getDate();
  const clock = dates().clock.format(date);
  if (sameDay(date, today)) return clock;
  const yesterday = new Date(now - 86_400_000);
  if (sameDay(date, yesterday)) return `${t("common.yesterday")} ${clock}`;
  if (date.getFullYear() === today.getFullYear()) return `${dates().day.format(date)} ${clock}`;
  return dates().dayOfYear.format(date);
}

export function dayLabel(unixSeconds: number, now = Date.now()): string {
  const date = new Date(unixSeconds * 1000);
  const today = new Date(now);
  const sameDay = (a: Date, b: Date) =>
    a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth() && a.getDate() === b.getDate();
  if (sameDay(date, today)) return t("common.today");
  const yesterday = new Date(now - 86_400_000);
  if (sameDay(date, yesterday)) return t("common.yesterday");
  return (date.getFullYear() === today.getFullYear() ? dates().day : dates().dayOfYear).format(date);
}

/** "just now", "5 min", "3 h", "2 d", or a date for anything older. */
export function ago(ms: number | null, now = Date.now()): string {
  if (!ms) return t("common.never");
  const delta = Math.max(0, now - ms);
  if (delta < 60_000) return t("common.justNow");
  if (delta < 3_600_000) return t("common.minutes", { count: Math.floor(delta / 60_000) });
  if (delta < 86_400_000) return t("common.hours", { count: Math.floor(delta / 3_600_000) });
  if (delta < 7 * 86_400_000) return t("common.days", { count: Math.floor(delta / 86_400_000) });
  return dates().day.format(ms);
}

/** A stretch of time in seconds, either way: "40 s", "5 min", "3 h", "2 d". */
export function span(seconds: number): string {
  const s = Math.abs(Math.round(seconds));
  if (s < 60) return t("common.seconds", { count: s });
  if (s < 3600) return t("common.minutes", { count: Math.round(s / 60) });
  if (s < 86_400) return t("common.hours", { count: Math.round(s / 3600) });
  return t("common.days", { count: Math.round(s / 86_400) });
}

/** The day with its year, whatever year it is: "15 May 2024". */
export function fullDate(unixSeconds: number): string {
  return dates().dayOfYear.format(unixSeconds * 1000);
}

export function frequency(khz: number): string {
  return t("common.megahertz", { value: (khz / 1000).toFixed(3) });
}

export function bandwidth(hz: number): string {
  return t("common.kilohertz", { value: (hz / 1000).toFixed(hz % 1000 === 0 ? 0 : 2) });
}

export function shortKey(hex: string, n = 6): string {
  return hex.slice(0, n * 2);
}

export function initials(name: string): string {
  // Letters and digits only: "Bob (bike)" is BB, not "B(".
  const words = name
    .split(/\s+/)
    .map((w) => w.replace(/[^\p{L}\p{N}]/gu, ""))
    .filter(Boolean);
  if (words.length === 0) return "?";
  if (words.length === 1) return words[0]!.slice(0, 2).toUpperCase();
  return (words[0]![0]! + words[1]![0]!).toUpperCase();
}

const graphemes = typeof Intl !== "undefined" && "Segmenter" in Intl ? new Intl.Segmenter(undefined, { granularity: "grapheme" }) : null;

/**
 * The emoji a name ends with, "Fox 🦊" gives "🦊", for the node's circle as
 * the official app draws it; null when it ends otherwise. A symbol drawn as
 * text by default, such as "©", does not count unless it asks to be an emoji.
 */
export function trailingEmoji(name: string): string | null {
  const text = name.trimEnd();
  if (!text || !graphemes) return null;
  const [, last] = splitLast(text);
  return isEmoji(last) ? last : null;
}

/**
 * The text up to its last letter, and that letter, "Fox 🦊" gives "Fox " and
 * "🦊". A letter is what the reader sees as one, so a flag or a family emoji
 * stays whole. Without Intl.Segmenter it falls back to the last code point.
 */
export function splitLast(text: string): [string, string] {
  let last = Array.from(text).at(-1) ?? "";
  if (graphemes) for (const { segment } of graphemes.segment(text)) last = segment;
  return [text.slice(0, text.length - last.length), last];
}

/** One grapheme drawn as an emoji: a flag, a keycap, or a picture that is not text by default. */
function isEmoji(segment: string): boolean {
  if (/\p{Regional_Indicator}/u.test(segment) || segment.includes("\u20E3")) return true;
  return /\p{Extended_Pictographic}/u.test(segment) && (/\p{Emoji_Presentation}/u.test(segment) || segment.includes("\uFE0F"));
}

/**
 * How many emoji a message is when it is nothing else, one to three, as a
 * chat draws those large without a bubble (#41); 0 for anything with a
 * letter, a digit or a fourth emoji in it. Spaces between them do not count.
 */
export function emojiOnly(text: string): number {
  return wasm.emojiOnlyCount(text) ?? 0;
}

/** A stable hue from a name, for the swatch behind its initials. */
export function hue(seed: string): number {
  let h = 0;
  for (let i = 0; i < seed.length; i++) h = (h * 31 + seed.charCodeAt(i)) >>> 0;
  return h % 360;
}

export function battery(mv: number): string {
  return t("common.volts", { value: (mv / 1000).toFixed(2) });
}

/** What a cell is made of. The radio reports only its voltage. */
export type Chemistry = "liion" | "linear" | "lifepo4" | "naion" | "lto1s" | "lto2s";

/**
 * A node's cell, or none at all (#107): a node run straight from mains or a panel, often with
 * nothing wired to read a battery, reports volts that say no charge.
 */
export type BatteryType = Chemistry | "none";

/** A cell's charge from its voltage — backed by Rust `meshcore-domain::battery` via WASM. */
export function batteryPercent(mv: number, type: Chemistry = "liion"): number {
  return wasm.batteryPercent(Math.max(0, Math.min(65535, Math.round(mv))), type) ?? 0;
}

/** How far back a battery's readings count toward its charge; a cell's voltage hardly moves in that time. */
const STEADY_MS = 30 * 60 * 1000;

/**
 * A battery's voltage, mV, as the mean of its readings over the half hour up to the last one,
 * or `latest` with none kept. A radio's reading of its own battery can wander a tenth of a volt
 * from one to the next, and on LiFePO4's flat middle a tenth of a volt is half the charge: by
 * the latest reading alone the percent leapt from 23 to 78 and back within a minute.
 */
export function steadyMv(samples: readonly { at: number; mv: number; n?: number | undefined }[], latest: number): number {
  const since = (samples.at(-1)?.at ?? 0) - STEADY_MS;
  let sum = 0;
  let count = 0;
  for (const s of samples) {
    if (s.at < since || s.mv <= 0) continue;
    sum += s.mv * (s.n ?? 1);
    count += s.n ?? 1;
  }
  return count > 0 ? Math.round(sum / count) : latest;
}

/** The battery's readings among a node's status answers, its line; an answer whose battery is left out has none. */
export function statusBattery(history: readonly StatusSample[] | undefined): BatterySample[] {
  return (history ?? []).flatMap((s) => (s.batteryMv !== undefined ? [{ at: s.at, mv: s.batteryMv }] : []));
}

/** This radio's battery, mV, steadied over its last readings; none before one is read. */
export function ownBatteryMv(state: Pick<SessionState, "battery" | "batteryHistory">): number | null {
  return state.battery ? steadyMv(state.batteryHistory["self"] ?? [], state.battery.mv) : null;
}

/** At or below this charge a cell wants charging soon, whatever it is made of. */
export const LOW_CHARGE_PERCENT = 20;

/**
 * Whether a cell is low, judged by its charge on the curve of what it is made of (#31): a fixed
 * voltage made for Li-ion calls every LiFePO4 flat. No reading is not low, nor is a node with no battery.
 */
export function lowCharge(mv: number, type: BatteryType = "liion"): boolean {
  return mv > 0 && type !== "none" && batteryPercent(mv, type) <= LOW_CHARGE_PERCENT;
}

/**
 * The share of what a radio heard that it could not make out, in percent: its receive errors
 * over everything it heard, the errors included. None when it has no error to speak of.
 */
export function errorShare(errors: number, received: number): number | null {
  return errors > 0 ? (errors / (errors + received)) * 100 : null;
}

export function utf8Length(text: string): number {
  return new TextEncoder().encode(text).length;
}

/** "just now", "12 min ago", "3 h ago": `ago` as it reads after a verb. */
export function agoPhrase(ms: number | null, now = Date.now()): string {
  const text = ago(ms, now);
  return !ms || now - ms < 60_000 || now - ms >= 7 * 86_400_000 ? text : t("common.ago", { time: text });
}

/**
 * A power reading's watts. The firmware sends power in whole watts (LPP_POWER), so a sensor
 * drawing 0.4 W says 0; when its channel also carries voltage and current, their product is
 * the finer figure.
 */
export function powerWatts(reading: { channel: number; watts: number }, readings: readonly LppReading[]): number {
  let volts: number | null = null;
  let amps: number | null = null;
  for (const r of readings) {
    if (r.channel !== reading.channel) continue;
    if (r.type === "voltage") volts = r.volts;
    else if (r.type === "current") amps = r.amps;
  }
  return volts !== null && amps !== null ? volts * amps : reading.watts;
}

/**
 * A power series, which comes in whole watts too, so a sensor drawing 0.4 W reads 0 all through.
 * Only marginal summaries are available. Estimate the mean from the two means. Include
 * all four products in the bounds since the current can be negative or change direction.
 */
export function powerSummary(summary: SeriesSummary, series: readonly SeriesSummary[]): SeriesSummary {
  const on = (type: LppReading["type"]) => series.find((s) => s.channel === summary.channel && lppTypeName(s.lppType) === type);
  const volts = on("voltage");
  const amps = on("current");
  if (!volts || !amps) return summary;
  const bounds = [volts.min * amps.min, volts.min * amps.max, volts.max * amps.min, volts.max * amps.max];
  return { ...summary, min: Math.min(...bounds), max: Math.max(...bounds), avg: volts.avg * amps.avg };
}
