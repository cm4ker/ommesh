/**
 * Companion-side Spooler (`MCSP` v2.3 direct + legacy v2.1) UI pieces:
 * - `CatchUpButton`: header button in Chats to pick a time window & Repeater · Spooler.
 * - `CatchUpStrip`: compact live progress bar, summary + "Older…" button, and >15 min offline suggestion.
 * - `SpoolerRadioPage`: Settings › Archive (Spooler) page for main spooler choice & sync status.
 */

import { useEffect, useState } from "react";
import { hasSpoolerClientFeature, hasSpoolerDirectFeature, type ContactRecord } from "@meshnet/meshcore";
import { t } from "../i18n/index.js";
import {
  bindSpoolerPresence,
  catchupSuggestion,
  clearSpoolerCursor,
  dismissCatchupSuggestion,
  dismissCatchupSummary,
  getSpoolerCursor,
  pollCatchupStatus,
  preferredSpoolerKey,
  retryCatchupDeferred,
  setMainSpooler,
  spoolerCandidates,
  startCatchup,
  stopCatchup,
  useSpoolerStore,
  type CatchupWindowChoice,
} from "../lib/spooler.js";
import { useSession } from "../lib/session.js";
import { act, toast } from "../lib/toast.js";
import { IconButton } from "../ui/Button.js";
import { ActionRow, ChoiceRow, Group, InfoRow, LinkRow } from "../ui/List.js";
import { Sheet } from "../ui/Sheet.js";
import { Avatar } from "./Avatar.js";
import { CloseIcon, SpoolerIcon } from "./Icons.js";

const WINDOW_CHOICES: readonly CatchupWindowChoice[] = ["auto", "2h", "12h", "24h", "72h"];

function awaySpan(ms: number): string {
  const mins = Math.max(1, Math.round(ms / 60_000));
  if (mins < 60) return t("chats.catchup.awayMins", { count: mins });
  const hours = Math.round(mins / 60);
  if (hours < 48) return t("chats.catchup.awayHours", { count: hours });
  return t("chats.catchup.awayDays", { count: Math.round(hours / 24) });
}

function formatHm(tsSec: number): string {
  const d = new Date(tsSec * 1000);
  const hh = String(d.getHours()).padStart(2, "0");
  const mm = String(d.getMinutes()).padStart(2, "0");
  return `${hh}:${mm}`;
}

function formatRange(oldestTs: number, newestTs: number): string {
  const a = new Date(oldestTs * 1000);
  const b = new Date(newestTs * 1000);
  const sameDay =
    a.getFullYear() === b.getFullYear() &&
    a.getMonth() === b.getMonth() &&
    a.getDate() === b.getDate();
  if (sameDay) return `${formatHm(oldestTs)}–${formatHm(newestTs)}`;
  const dA = `${String(a.getDate()).padStart(2, "0")}.${String(a.getMonth() + 1).padStart(2, "0")}`;
  const dB = `${String(b.getDate()).padStart(2, "0")}.${String(b.getMonth() + 1).padStart(2, "0")}`;
  return `${dA} ${formatHm(oldestTs)}–${dB} ${formatHm(newestTs)}`;
}

function windowChoiceLabel(choice: CatchupWindowChoice): string {
  switch (choice) {
    case "auto":
      return t("chats.catchup.winAuto");
    case "2h":
      return t("chats.catchup.win2h");
    case "12h":
      return t("chats.catchup.win12h");
    case "24h":
      return t("chats.catchup.win24h");
    case "72h":
      return t("chats.catchup.win72h");
  }
}

/** Header button in Chats to pick a Repeater · Spooler and trigger manual MCSP catch-up. */
export function CatchUpButton() {
  const state = useSession();
  const snap = useSpoolerStore();
  const [open, setOpen] = useState(false);
  const [windowChoice, setWindowChoice] = useState<CatchupWindowChoice>("auto");

  useEffect(() => {
    bindSpoolerPresence();
  }, []);

  if (!hasSpoolerClientFeature(state.mcrs)) return null;
  const online = state.status === "ready";
  const direct = hasSpoolerDirectFeature(state.mcrs);
  const { spoolers, others } = spoolerCandidates(state, snap);
  const mainKey = state.self ? snap.mainSpooler[state.self.key] : undefined;

  const pick = (c: ContactRecord) => {
    setOpen(false);
    void act(
      () => startCatchup(c.key, direct ? { window: windowChoice } : undefined),
      t("mesh.profile.catchupStarted", { name: c.name || c.prefix }),
    );
  };

  return (
    <>
      <IconButton
        label={t("chats.catchup.button")}
        disabled={!online}
        className={snap.catchup.active ? "on" : undefined}
        onClick={() => setOpen(true)}
      >
        <SpoolerIcon size={18} />
      </IconButton>
      <Sheet open={open} onClose={() => setOpen(false)} title={t("chats.catchup.sheetTitle")}>
        <p className="group-note">{t(direct ? "chats.catchup.sheetHintDirect" : "chats.catchup.sheetHint")}</p>
        {direct ? (
          <div className="chips" role="radiogroup" aria-label={t("chats.catchup.windowLabel")}>
            {WINDOW_CHOICES.map((w) => (
              <button
                key={w}
                type="button"
                role="radio"
                aria-checked={windowChoice === w}
                className={windowChoice === w ? "chip on" : "chip"}
                onClick={() => setWindowChoice(w)}
              >
                {windowChoiceLabel(w)}
              </button>
            ))}
          </div>
        ) : null}
        {spoolers.length === 0 && others.length === 0 ? (
          <div className="empty muted">{t("chats.catchup.none")}</div>
        ) : (
          <>
            {spoolers.length > 0 ? (
              <Group title={t("chats.catchup.knownSpoolers")}>
                {spoolers.map((c) => {
                  const st = snap.stats[c.key];
                  const count = st ? st.dm + st.grp : null;
                  const meta = [c.key === mainKey ? t("chats.catchup.mainBadge") : null, count !== null ? `${count}` : null, st ? `${st.fillPct}%` : null]
                    .filter(Boolean)
                    .join(" · ");
                  return (
                    <LinkRow
                      key={c.key}
                      icon={<Avatar name={c.name || c.prefix} type={c.type} size={26} spooler />}
                      label={c.name || c.prefix}
                      value={meta || undefined}
                      disabled={!online}
                      onClick={() => pick(c)}
                    />
                  );
                })}
              </Group>
            ) : null}
            {others.length > 0 ? (
              <Group title={t("chats.catchup.otherRepeaters")}>
                {others.map((c) => (
                  <LinkRow
                    key={c.key}
                    icon={<Avatar name={c.name || c.prefix} type={c.type} size={26} />}
                    label={c.name || c.prefix}
                    disabled={!online}
                    onClick={() => pick(c)}
                  />
                ))}
              </Group>
            ) : null}
          </>
        )}
      </Sheet>
    </>
  );
}

/**
 * Compact strip at the top of Chats:
 * 1. Live catch-up progress + Stop button (human-readable time range / fetched count for MCSP v2.3).
 * 2. Dismissible finished summary (+ "Older…" button when earlier records exist).
 * 3. Manual reconnect prompt after >= 15 min offline.
 */
export function CatchUpStrip() {
  const state = useSession();
  const snap = useSpoolerStore();

  useEffect(() => {
    bindSpoolerPresence();
  }, []);

  if (!hasSpoolerClientFeature(state.mcrs)) return null;
  const run = snap.catchup;
  const st = run.status;
  const pr = run.progress;

  if (run.active) {
    let label: string;
    let pct = 20;
    let gap = false;
    const name = run.peerName || "Spooler";

    if (run.direct) {
      gap = Boolean(pr?.historyGap);
      if (!pr || pr.phase === "liveHashes") {
        label = t("chats.catchup.starting", { name });
        pct = 12;
      } else if (pr.phase === "scanning") {
        if (pr.oldestTs && pr.newestTs) {
          label = t("chats.catchup.scanningRange", {
            name,
            range: formatRange(pr.oldestTs, pr.newestTs),
            missing: pr.missingTotal,
          });
        } else {
          label = t("chats.catchup.scanning", { name, pages: pr.pages || 1, missing: pr.missingTotal });
        }
        pct = Math.min(48, 16 + pr.pages * 8);
      } else {
        const total = Math.max(1, pr.missingTotal);
        label = t("chats.catchup.fetching", { name, fetched: pr.fetchedItems, total });
        pct = Math.max(50, Math.min(100, Math.round(50 + (pr.fetchedItems / total) * 50)));
      }
    } else {
      const rx = st?.rxItems ?? 0;
      const rem = st?.remaining ?? 0;
      const page = st?.page || 1;
      const total = rx + rem;
      pct = total > 0 ? Math.max(8, Math.min(100, Math.round((rx / total) * 100))) : 25;
      gap = Boolean(st?.gap);
      label = st
        ? rem > 0
          ? t("chats.catchup.activeRem", { name, page, rx, rem })
          : t("chats.catchup.active", { name, page, rx })
        : t("chats.catchup.starting", { name });
    }

    return (
      <div className="memory-strip busy" role="status">
        <span className="grow">
          {label}
          {gap ? ` · ${t("chats.catchup.gap")}` : ""}
          <span className="memory-bar">
            <i style={{ width: `${pct}%` }} />
          </span>
        </span>
        <button type="button" className="memory-act" onClick={() => void act(() => stopCatchup())}>
          {t("chats.catchup.stop")}
        </button>
      </div>
    );
  }

  if (run.finishedAt !== null) {
    const count = run.finishedRx ?? 0;
    const deferred = run.direct ? 0 : (st?.deferred ?? 0);
    const gap = run.direct ? Boolean(pr?.historyGap) : Boolean(st?.gap);
    const name = run.peerName || "Spooler";
    const text = count > 0 ? t("chats.catchup.done", { count, name }) : t("chats.catchup.doneEmpty", { name });
    return (
      <div className={["memory-strip", gap || deferred > 0 ? "warn" : "news"].join(" ")} role="status">
        <span className="grow">
          {text}
          {gap ? ` · ${t("chats.catchup.gap")}` : ""}
          {deferred > 0 ? ` · ${t("chats.catchup.deferred", { count: deferred })}` : ""}
        </span>
        {run.direct && run.hasOlder && run.peerKey && state.status === "ready" ? (
          <button
            type="button"
            className="memory-act"
            onClick={() => void act(() => startCatchup(run.peerKey!, { older: true }))}
          >
            {t("chats.catchup.older")}
          </button>
        ) : null}
        {deferred > 0 ? (
          <button
            type="button"
            className="memory-act"
            onClick={() =>
              void act(async () => {
                const n = await retryCatchupDeferred();
                toast(t("chats.catchup.recovered", { count: n }));
              })
            }
          >
            {t("chats.catchup.retry")}
          </button>
        ) : null}
        <IconButton label={t("common.close")} className="strip-close" onClick={dismissCatchupSummary}>
          <CloseIcon size={15} />
        </IconButton>
      </div>
    );
  }

  const suggestion = catchupSuggestion(state, snap);
  if (!suggestion || !state.self) return null;
  return (
    <div className="memory-strip news" role="status">
      <span className="grow">{t("chats.catchup.suggest", { span: awaySpan(suggestion.awayMs), name: suggestion.peerName })}</span>
      <button
        type="button"
        className="memory-act"
        onClick={() => void act(() => startCatchup(suggestion.peerKey), t("mesh.profile.catchupStarted", { name: suggestion.peerName }))}
      >
        {t("chats.catchup.fetch")}
      </button>
      <IconButton label={t("common.close")} className="strip-close" onClick={() => dismissCatchupSuggestion(state.self!.key)}>
        <CloseIcon size={15} />
      </IconButton>
    </div>
  );
}

/** Settings › Archive (Spooler) page for selecting main spooler and managing catch-up. */
export function SpoolerRadioPage({ online }: { online: boolean }) {
  const state = useSession();
  const snap = useSpoolerStore();
  const [busy, setBusy] = useState(false);
  const selfKey = state.self?.key ?? "";
  const direct = hasSpoolerDirectFeature(state.mcrs);
  const chosenMain = selfKey ? (snap.mainSpooler[selfKey] ?? "") : "";
  const { spoolers, others } = spoolerCandidates(state, snap);
  const allRepeaters = [...spoolers, ...others];
  const activeKey = preferredSpoolerKey(state, snap);
  const st = snap.catchup.status;
  const cursor = getSpoolerCursor(selfKey, activeKey, snap);
  const knownCount = selfKey ? (snap.syncState[selfKey]?.knownHashes.length ?? 0) : 0;

  useEffect(() => {
    if (!online) return;
    setBusy(true);
    void pollCatchupStatus().finally(() => setBusy(false));
  }, [online]);

  return (
    <>
      <Group title={t("radio.spooler.mainGroup")} note={t("radio.spooler.mainNote")}>
        <ChoiceRow
          label={t("radio.spooler.mainAuto")}
          checked={!chosenMain}
          onSelect={() => {
            if (selfKey) setMainSpooler(selfKey, null);
          }}
        />
        {allRepeaters.map((c) => {
          const cached = snap.stats[c.key];
          const hint = cached ? `${cached.dm + cached.grp} · ${cached.fillPct}% · TTL ${cached.ttlH} ч` : undefined;
          return (
            <ChoiceRow
              key={c.key}
              label={c.name || c.prefix}
              hint={hint}
              checked={chosenMain === c.key}
              onSelect={() => {
                if (selfKey) setMainSpooler(selfKey, c.key);
              }}
            />
          );
        })}
      </Group>

      <Group title={t("radio.spooler.statusGroup")} note={direct ? t("radio.spooler.directNote") : undefined}>
        <InfoRow label={t("radio.spooler.stateLabel")}>
          {snap.catchup.active
            ? t("radio.spooler.stateRunning", { page: snap.catchup.progress?.pages || st?.page || 1 })
            : t("radio.spooler.stateIdle")}
        </InfoRow>
        {direct ? (
          <>
            <InfoRow label={t("radio.spooler.modeLabel")}>{t("radio.spooler.modeDirect")}</InfoRow>
            <InfoRow label={t("radio.spooler.knownHashes")}>{String(knownCount)}</InfoRow>
            {cursor && cursor.covered.length > 0 ? (
              <InfoRow label={t("radio.spooler.coveredRanges")} mono>
                {cursor.covered.map(([lo, hi]) => `${lo}–${hi}`).join(", ")}
              </InfoRow>
            ) : null}
          </>
        ) : st ? (
          <>
            <InfoRow label={t("radio.spooler.received")}>{String(st.rxItems)}</InfoRow>
            <InfoRow label={t("radio.spooler.remaining")}>{String(st.remaining)}</InfoRow>
            <InfoRow label={t("radio.spooler.cursor")} mono>
              {st.ram} / {st.flash}
            </InfoRow>
            <InfoRow label={t("radio.spooler.deferred")}>{String(st.deferred)}</InfoRow>
          </>
        ) : null}
        {snap.catchup.active ? (
          <ActionRow
            label={t("radio.spooler.stopNow")}
            danger
            disabled={!online}
            onClick={() => void act(() => stopCatchup())}
          />
        ) : (
          <ActionRow
            label={t("radio.spooler.fetchNow")}
            air
            disabled={!online || !activeKey}
            onClick={() =>
              void act(
                () => startCatchup(activeKey ?? undefined),
                t("mesh.profile.catchupStarted", { name: (activeKey ? state.contacts[activeKey]?.name : null) || "Spooler" }),
              )
            }
          />
        )}
        {direct && !snap.catchup.active && cursor?.hasOlder && activeKey ? (
          <ActionRow
            label={t("radio.spooler.loadOlder")}
            air
            disabled={!online}
            onClick={() =>
              void act(
                () => startCatchup(activeKey, { older: true }),
                t("mesh.profile.catchupStarted", { name: state.contacts[activeKey]?.name || "Spooler" }),
              )
            }
          />
        ) : null}
        {direct && cursor && selfKey && activeKey ? (
          <ActionRow
            label={t("radio.spooler.resetCursor")}
            onClick={() => {
              clearSpoolerCursor(selfKey, activeKey);
              toast(t("radio.spooler.cursorReset"));
            }}
          />
        ) : null}
        {!direct && (st?.deferred ?? 0) > 0 ? (
          <ActionRow
            label={t("radio.spooler.retryDeferred")}
            disabled={!online}
            onClick={() =>
              void act(async () => {
                const n = await retryCatchupDeferred();
                toast(t("chats.catchup.recovered", { count: n }));
              })
            }
          />
        ) : null}
        {!direct ? (
          <ActionRow
            label={t("radio.spooler.refresh")}
            busy={busy}
            disabled={!online || busy}
            onClick={() => {
              setBusy(true);
              void pollCatchupStatus().finally(() => setBusy(false));
            }}
          />
        ) : null}
      </Group>
    </>
  );
}
