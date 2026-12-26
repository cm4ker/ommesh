/**
 * New Year celebration scheduling, holiday season window, and preferences.
 *
 * The fireworks animation triggers automatically only right at 00:00 on
 * January 1 (local time) while the app is open on screen, at most once per
 * year. Gentle falling snow decor runs during the winter holiday window
 * (December 20 through January 10) when enabled in Appearance and when the
 * user has not asked for reduced motion.
 *
 * All clock calculations accept an explicit timestamp so they are deterministic
 * and thoroughly unit-tested without sleeping or stubbing globals.
 */

import { useSyncExternalStore } from "react";
import { readSetting, writeSetting } from "./storage.js";

const SNOW_KEY = "meshnet.holidaySnow";
const CELEBRATED_KEY = "meshnet.newYearCelebrated";

/** Seasonal snowfall stays opt-in so screens stay clean unless the user turns it on. */
export const DEFAULT_HOLIDAY_SNOW = false;

/** Cap each timer hop to one hour to avoid 32-bit timeout overflow and system-sleep drift. */
export const MAX_TIMER_CHUNK_MS = 60 * 60 * 1000;

/** Local date is in the New Year decor season: December 20 through January 10 inclusive. */
export function isHolidaySeason(now: Date | number = Date.now()): boolean {
  const d = now instanceof Date ? now : new Date(now);
  const month = d.getMonth();
  const day = d.getDate();
  return (month === 11 && day >= 20) || (month === 0 && day <= 10);
}

/** Local clock is right at 00:00 on January 1 (00:00:00.000 .. 00:00:59.999). */
export function isNewYearMidnightMinute(now: Date | number = Date.now()): boolean {
  const d = now instanceof Date ? now : new Date(now);
  return d.getMonth() === 0 && d.getDate() === 1 && d.getHours() === 0 && d.getMinutes() === 0;
}

/**
 * Milliseconds until the next automatic 00:00 January 1 celebration should fire.
 * Returns 0 if `now` is already inside the 00:00 minute of January 1 and that
 * year has not yet been celebrated.
 */
export function msUntilNextCelebration(now: Date | number, celebratedYear: number): number {
  const d = now instanceof Date ? now : new Date(now);
  const year = d.getFullYear();
  if (isNewYearMidnightMinute(d) && celebratedYear < year) return 0;
  const nextMidnight = new Date(year + 1, 0, 1, 0, 0, 0, 0).getTime();
  return Math.max(0, nextMidnight - d.getTime());
}

/**
 * How long the scheduler should sleep before re-checking the clock.
 * Wakes up two seconds early during the final five minutes so timer throttling
 * cannot miss the exact stroke of 00:00:00.
 */
export function nextTimerDelayMs(remainingMs: number): number {
  if (remainingMs <= 0) return 0;
  if (remainingMs <= 10_000) return remainingMs;
  if (remainingMs <= 5 * 60 * 1000) return Math.max(1000, remainingMs - 2000);
  return Math.min(remainingMs, MAX_TIMER_CHUNK_MS);
}

/**
 * The year shown when previewing fireworks manually: November and December
 * preview the upcoming year (e.g. Dec 25, 2026 -> 2027); earlier months show
 * the current year.
 */
export function previewYearFor(now: Date | number = Date.now()): number {
  const d = now instanceof Date ? now : new Date(now);
  return d.getMonth() >= 10 ? d.getFullYear() + 1 : d.getFullYear();
}

export interface HolidayQueryFlags {
  fireworksYear: number | null;
  forceSnow: boolean;
}

/** Parses optional preview query parameters (`?newyear`, `?newyear=2027`, `?snow`). */
export function parseHolidayQuery(search: string, now: Date | number = Date.now()): HolidayQueryFlags {
  const params = new URLSearchParams(search);
  let fireworksYear: number | null = null;
  if (params.has("newyear")) {
    const raw = (params.get("newyear") ?? "").trim().toLowerCase();
    if (raw !== "0" && raw !== "false" && raw !== "off") {
      const parsed = Number(raw);
      fireworksYear = Number.isInteger(parsed) && parsed >= 2000 && parsed <= 2100 ? parsed : previewYearFor(now);
    }
  }
  let forceSnow = false;
  if (params.has("snow")) {
    const raw = (params.get("snow") ?? "").trim().toLowerCase();
    forceSnow = raw !== "0" && raw !== "false" && raw !== "off";
  }
  return { fireworksYear, forceSnow };
}

export interface ActiveCelebration {
  year: number;
  preview: boolean;
  id: number;
}

export interface NewYearState {
  active: ActiveCelebration | null;
  snowEnabled: boolean;
  forceSnow: boolean;
  inSeason: boolean;
}

let seq = 0;
let queryConsumed = false;
let state: NewYearState = {
  active: null,
  snowEnabled: readSetting<boolean>(SNOW_KEY, DEFAULT_HOLIDAY_SNOW),
  forceSnow: false,
  inSeason: isHolidaySeason(),
};

const listeners = new Set<() => void>();

function emit(): void {
  for (const listener of listeners) listener();
}

function update(patch: Partial<NewYearState>): void {
  const next: NewYearState = { ...state, ...patch };
  if (
    next.active === state.active &&
    next.snowEnabled === state.snowEnabled &&
    next.forceSnow === state.forceSnow &&
    next.inSeason === state.inSeason
  ) {
    return;
  }
  state = next;
  emit();
}

export function getNewYearState(): NewYearState {
  return state;
}

export function subscribeNewYear(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function useNewYear(): NewYearState {
  return useSyncExternalStore(subscribeNewYear, getNewYearState);
}

/** Enables or disables the seasonal snowfall decor across the app. */
export function setHolidaySnow(enabled: boolean): void {
  writeSetting(SNOW_KEY, enabled);
  update({ snowEnabled: enabled });
}

/** Starts a manual preview of the New Year fireworks without consuming the real midnight trigger. */
export function previewNewYearFireworks(year = previewYearFor()): void {
  update({ active: { year, preview: true, id: ++seq } });
}

/** Dismisses the currently visible New Year celebration overlay. */
export function dismissNewYear(): void {
  if (!state.active) return;
  update({ active: null });
}

/** Whether the holiday controls section should appear in Appearance settings. */
export function isHolidayControlsVisible(s: NewYearState = state): boolean {
  return s.inSeason || s.forceSnow;
}

/** Whether the gentle snowfall canvas should paint right now (respects opt-in default and `?snow` preview). */
export function isSnowVisible(s: NewYearState = state): boolean {
  return (s.inSeason && s.snowEnabled) || s.forceSnow;
}

/**
 * Watches the local clock for 00:00 on January 1 while the app is open, and
 * honours `?newyear` / `?snow` preview query flags on first mount.
 */
export function startNewYearScheduler(): () => void {
  if (typeof window === "undefined") return () => undefined;

  if (!queryConsumed) {
    queryConsumed = true;
    const flags = parseHolidayQuery(window.location.search);
    if (flags.forceSnow) update({ forceSnow: true });
    if (flags.fireworksYear !== null) {
      update({ active: { year: flags.fireworksYear, preview: true, id: ++seq } });
    }
  }

  let timer: ReturnType<typeof setTimeout> | null = null;

  const arm = (): void => {
    if (timer !== null) {
      clearTimeout(timer);
      timer = null;
    }
    const now = new Date();
    const inSeason = isHolidaySeason(now);
    if (inSeason !== state.inSeason) update({ inSeason });

    const celebratedYear = readSetting<number>(CELEBRATED_KEY, 0);
    const remaining = msUntilNextCelebration(now, celebratedYear);

    if (remaining === 0) {
      // Only fire automatically while the app is actually visible on screen.
      if (document.visibilityState === "visible") {
        const year = now.getFullYear();
        writeSetting(CELEBRATED_KEY, year);
        update({ active: { year, preview: false, id: ++seq } });
      }
      // Schedule next year's midnight (or re-check on visibility change if hidden right now).
      const nextWait = nextTimerDelayMs(msUntilNextCelebration(now, now.getFullYear()));
      timer = setTimeout(arm, Math.max(1000, nextWait));
      return;
    }

    const delay = nextTimerDelayMs(remaining);
    timer = setTimeout(arm, Math.max(50, delay));
  };

  arm();
  const onWake = () => {
    if (document.visibilityState === "visible") arm();
  };
  document.addEventListener("visibilitychange", onWake);
  window.addEventListener("focus", onWake);

  return () => {
    if (timer !== null) clearTimeout(timer);
    document.removeEventListener("visibilitychange", onWake);
    window.removeEventListener("focus", onWake);
  };
}
