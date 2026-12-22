/**
 * Companion-side Spooler (`MCSP` v2.1) UI pieces:
 * - `CatchUpButton`: header button in Chats to pick a Repeater · Spooler and pull missed messages.
 * - `CatchUpStrip`: compact live progress bar, summary, and >15 min offline catch-up suggestion.
 * - `SpoolerRadioPage`: Settings › Archive (Spooler) page for main spooler choice & live status.
 */

import { useEffect, useState } from "react";
import { hasSpoolerClientFeature, type ContactRecord } from "@meshnet/meshcore";
import { t } from "../i18n/index.js";
import {
  bindSpoolerPresence,
  catchupSuggestion,
  dismissCatchupSuggestion,
  dismissCatchupSummary,
  pollCatchupStatus,
  preferredSpoolerKey,
  retryCatchupDeferred,
  setMainSpooler,
  spoolerCandidates,
  startCatchup,
  stopCatchup,
  useSpoolerStore,
} from "../lib/spooler.js";
import { useSession } from "../lib/session.js";
import { act, toast } from "../lib/toast.js";
import { IconButton } from "../ui/Button.js";
import { ActionRow, ChoiceRow, Group, InfoRow, LinkRow } from "../ui/List.js";
import { Sheet } from "../ui/Sheet.js";
import { Avatar } from "./Avatar.js";
import { CloseIcon, SpoolerIcon } from "./Icons.js";

function awaySpan(ms: number): string {
  const mins = Math.max(1, Math.round(ms / 60_000));
  if (mins < 60) return t("chats.catchup.awayMins", { count: mins });
  const hours = Math.round(mins / 60);
  if (hours < 48) return t("chats.catchup.awayHours", { count: hours });
  return t("chats.catchup.awayDays", { count: Math.round(hours / 24) });
}

/** Header button in Chats to pick a Repeater · Spooler and trigger manual MCSP catch-up. */
export function CatchUpButton() {
  const state = useSession();
  const snap = useSpoolerStore();
  const [open, setOpen] = useState(false);

  useEffect(() => {
    bindSpoolerPresence();
  }, []);

  if (!hasSpoolerClientFeature(state.mcrs)) return null;
  const online = state.status === "ready";
  const { spoolers, others } = spoolerCandidates(state, snap);
  const mainKey = state.self ? snap.mainSpooler[state.self.key] : undefined;

  const pick = (c: ContactRecord) => {
    setOpen(false);
    void act(() => startCatchup(c.key), t("mesh.profile.catchupStarted", { name: c.name || c.prefix }));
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
        <p className="group-note">{t("chats.catchup.sheetHint")}</p>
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
 * 1. Live catch-up progress + Stop button (and deferred retry if present).
 * 2. Dismissible finished summary.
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

  if (run.active) {
    const rx = st?.rxItems ?? 0;
    const rem = st?.remaining ?? 0;
    const page = st?.page || 1;
    const total = rx + rem;
    const pct = total > 0 ? Math.max(8, Math.min(100, Math.round((rx / total) * 100))) : 25;
    const label = st
      ? rem > 0
        ? t("chats.catchup.activeRem", { name: run.peerName || "Spooler", page, rx, rem })
        : t("chats.catchup.active", { name: run.peerName || "Spooler", page, rx })
      : t("chats.catchup.starting", { name: run.peerName || "Spooler" });
    return (
      <div className="memory-strip busy" role="status">
        <span className="grow">
          {label}
          {st?.gap ? ` · ${t("chats.catchup.gap")}` : ""}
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
    const deferred = st?.deferred ?? 0;
    const text = count > 0 ? t("chats.catchup.done", { count, name: run.peerName || "Spooler" }) : t("chats.catchup.doneEmpty", { name: run.peerName || "Spooler" });
    return (
      <div className={["memory-strip", st?.gap || deferred > 0 ? "warn" : "news"].join(" ")} role="status">
        <span className="grow">
          {text}
          {st?.gap ? ` · ${t("chats.catchup.gap")}` : ""}
          {deferred > 0 ? ` · ${t("chats.catchup.deferred", { count: deferred })}` : ""}
        </span>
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

/** Settings › Archive (Spooler) page for selecting main spooler and managing companion catch-up. */
export function SpoolerRadioPage({ online }: { online: boolean }) {
  const state = useSession();
  const snap = useSpoolerStore();
  const [busy, setBusy] = useState(false);
  const selfKey = state.self?.key ?? "";
  const chosenMain = selfKey ? (snap.mainSpooler[selfKey] ?? "") : "";
  const { spoolers, others } = spoolerCandidates(state, snap);
  const allRepeaters = [...spoolers, ...others];
  const activeKey = preferredSpoolerKey(state, snap);
  const st = snap.catchup.status;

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

      <Group title={t("radio.spooler.statusGroup")}>
        <InfoRow label={t("radio.spooler.stateLabel")}>
          {st?.active ? t("radio.spooler.stateRunning", { page: st.page || 1 }) : t("radio.spooler.stateIdle")}
        </InfoRow>
        {st ? (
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
        {(st?.deferred ?? 0) > 0 ? (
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
        <ActionRow
          label={t("radio.spooler.refresh")}
          busy={busy}
          disabled={!online || busy}
          onClick={() => {
            setBusy(true);
            void pollCatchupStatus().finally(() => setBusy(false));
          }}
        />
      </Group>
    </>
  );
}
