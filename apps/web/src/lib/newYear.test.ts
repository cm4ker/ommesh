import { test } from "node:test";
import assert from "node:assert/strict";
import {
  DEFAULT_HOLIDAY_SNOW,
  getNewYearState,
  isHolidaySeason,
  isNewYearMidnightMinute,
  isSnowVisible,
  MAX_TIMER_CHUNK_MS,
  msUntilNextCelebration,
  nextTimerDelayMs,
  parseHolidayQuery,
  previewYearFor,
} from "./newYear.js";

test("holiday season spans December 20 through January 10 inclusive", () => {
  assert.equal(isHolidaySeason(new Date(2026, 11, 19, 23, 59, 59)), false);
  assert.equal(isHolidaySeason(new Date(2026, 11, 20, 0, 0, 0)), true);
  assert.equal(isHolidaySeason(new Date(2026, 11, 25, 12, 0, 0)), true);
  assert.equal(isHolidaySeason(new Date(2026, 11, 31, 23, 59, 59)), true);
  assert.equal(isHolidaySeason(new Date(2027, 0, 1, 0, 0, 0)), true);
  assert.equal(isHolidaySeason(new Date(2027, 0, 10, 23, 59, 59)), true);
  assert.equal(isHolidaySeason(new Date(2027, 0, 11, 0, 0, 0)), false);
  assert.equal(isHolidaySeason(new Date(2026, 6, 15, 12, 0, 0)), false);
});

test("midnight celebration window matches only 00:00 on January 1", () => {
  assert.equal(isNewYearMidnightMinute(new Date(2026, 11, 31, 23, 59, 59, 999)), false);
  assert.equal(isNewYearMidnightMinute(new Date(2027, 0, 1, 0, 0, 0, 0)), true);
  assert.equal(isNewYearMidnightMinute(new Date(2027, 0, 1, 0, 0, 59, 999)), true);
  assert.equal(isNewYearMidnightMinute(new Date(2027, 0, 1, 0, 1, 0, 0)), false);
  assert.equal(isNewYearMidnightMinute(new Date(2027, 0, 1, 10, 0, 0, 0)), false);
  assert.equal(isNewYearMidnightMinute(new Date(2027, 0, 2, 0, 0, 0, 0)), false);
});

test("msUntilNextCelebration fires at 00:00 once per year and targets next Jan 1 afterwards", () => {
  const oneSecBefore = new Date(2026, 11, 31, 23, 59, 59, 0);
  assert.equal(msUntilNextCelebration(oneSecBefore, 2026), 1000);

  const exactMidnight = new Date(2027, 0, 1, 0, 0, 0, 0);
  assert.equal(msUntilNextCelebration(exactMidnight, 2026), 0);
  assert.equal(msUntilNextCelebration(new Date(2027, 0, 1, 0, 0, 42), 2026), 0);

  // Already celebrated for 2027: waits for Jan 1, 2028.
  const waitNext = msUntilNextCelebration(exactMidnight, 2027);
  assert.equal(waitNext, new Date(2028, 0, 1, 0, 0, 0, 0).getTime() - exactMidnight.getTime());

  // Missed the 00:00 minute on Jan 1 (opened at 00:05): does not fire until next year.
  const fivePast = new Date(2027, 0, 1, 0, 5, 0, 0);
  assert.equal(msUntilNextCelebration(fivePast, 2026), new Date(2028, 0, 1, 0, 0, 0, 0).getTime() - fivePast.getTime());
});

test("nextTimerDelayMs chunks long sleeps and tightens right before midnight", () => {
  assert.equal(nextTimerDelayMs(0), 0);
  assert.equal(nextTimerDelayMs(3_500), 3_500);
  assert.equal(nextTimerDelayMs(60_000), 58_000);
  assert.equal(nextTimerDelayMs(10 * 24 * 60 * 60 * 1000), MAX_TIMER_CHUNK_MS);
});

test("previewYearFor targets upcoming year in Nov-Dec and current year in Jan-Oct", () => {
  assert.equal(previewYearFor(new Date(2026, 11, 25)), 2027);
  assert.equal(previewYearFor(new Date(2026, 10, 1)), 2027);
  assert.equal(previewYearFor(new Date(2027, 0, 1)), 2027);
  assert.equal(previewYearFor(new Date(2027, 5, 15)), 2027);
});

test("parseHolidayQuery reads ?newyear, explicit year, and ?snow flags", () => {
  const dec25 = new Date(2026, 11, 25);
  assert.deepEqual(parseHolidayQuery("", dec25), { fireworksYear: null, forceSnow: false });
  assert.deepEqual(parseHolidayQuery("?demo&newyear", dec25), { fireworksYear: 2027, forceSnow: false });
  assert.deepEqual(parseHolidayQuery("?newyear=2030&snow=1", dec25), { fireworksYear: 2030, forceSnow: true });
  assert.deepEqual(parseHolidayQuery("?newyear=0&snow=false", dec25), { fireworksYear: null, forceSnow: false });
});

test("holiday snow is disabled by default and obeys opt-in or ?snow preview", () => {
  assert.equal(DEFAULT_HOLIDAY_SNOW, false);
  assert.equal(getNewYearState().snowEnabled, false);
  assert.equal(isSnowVisible({ active: null, snowEnabled: false, forceSnow: false, inSeason: true }), false);
  assert.equal(isSnowVisible({ active: null, snowEnabled: true, forceSnow: false, inSeason: true }), true);
  assert.equal(isSnowVisible({ active: null, snowEnabled: true, forceSnow: false, inSeason: false }), false);
  assert.equal(isSnowVisible({ active: null, snowEnabled: false, forceSnow: true, inSeason: false }), true);
});
