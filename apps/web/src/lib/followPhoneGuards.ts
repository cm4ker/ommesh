export const FOLLOW_FIX_MAX_AGE_MS = 30_000;

type LocationSample = { lat: number; lon: number; accuracy: number; at: number };

/** A watch can leave a cached fix behind after sleep, timeout or a reconnect. */
export function freshPhoneFix(fix: LocationSample, now: number): boolean {
  return Number.isFinite(fix.at) && fix.at > 0 && now >= fix.at && now - fix.at <= FOLLOW_FIX_MAX_AGE_MS;
}

export function validPhoneFix(fix: LocationSample): boolean {
  return Number.isFinite(fix.accuracy) && fix.accuracy >= 0 &&
    Number.isFinite(fix.lat) && Math.abs(fix.lat) <= 90 &&
    Number.isFinite(fix.lon) && Math.abs(fix.lon) <= 180 &&
    (fix.lat !== 0 || fix.lon !== 0);
}

/** A missing GPS setting in an actual reply means no hardware GPS setting.
 * Do not turn a missing reply or an unfamiliar setting into permission to write. */
export function reportedRadioGps(vars: Record<string, string>): boolean | null {
  const value = vars["gps"];
  if (value === "1") return true;
  if (value === "0" || value === undefined) return false;
  return null;
}

export function canFollowRadio(gps: boolean | null | undefined, visible: boolean): boolean {
  return visible && gps === false;
}
