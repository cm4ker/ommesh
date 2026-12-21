import { t } from "../i18n/index.js";
import { flushDrafts } from "./drafts.js";
import { getAddSlot, getSlots, type RadioSlot } from "./radios.js";
import { radioBusyForUpdate } from "./updateSafety.js";

function radios(): RadioSlot[] {
  const pending = getAddSlot();
  return pending ? [...getSlots(), pending] : [...getSlots()];
}

function busy({ link, session }: RadioSlot): boolean {
  return link.getState().phase === "connecting" || session.hasPendingCommands || radioBusyForUpdate(session.getState());
}

/** Pause every radio together. A user disconnect would remove it from the startup list. */
export async function prepareInstallation(): Promise<() => Promise<void>> {
  const deadline = Date.now() + 45_000;
  while (radios().some(busy)) {
    if (Date.now() >= deadline) throw new Error(t("app.update.error.radioBusy"));
    await new Promise((resolve) => setTimeout(resolve, 200));
  }
  const slots = radios();
  function checkSlots(): void {
    const current = radios();
    if (current.length !== slots.length || current.some((slot, i) => slot !== slots[i] || busy(slot))) {
      throw new Error(t("app.update.error.radioBusy"));
    }
  }
  const save = async () => {
    flushDrafts();
    await Promise.all(slots.map(({ session }) => session.flush()));
    checkSlots();
  };
  // Surface storage failures before closing any connection. The second pass
  // includes changes that arrived during the first write or while closing.
  await save();
  const paused = await Promise.allSettled(slots.map(({ link }) => link.pauseForUpdate()));
  const resume = async () => {
    await Promise.allSettled(paused.map((result) => result.status === "fulfilled" ? result.value() : undefined));
  };
  try {
    for (const result of paused) if (result.status === "rejected") throw result.reason;
    await save();
    if (slots.some(({ session }) => session.isReady)) throw new Error(t("app.update.error.radioBusy"));
    return resume;
  } catch (error) {
    await resume();
    throw error;
  }
}
