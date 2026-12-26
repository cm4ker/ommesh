import { Fragment, useEffect } from "react";
import { AdvType, type ContactRecord, type SessionState } from "@meshnet/meshcore";
import { ConnectView } from "./components/connect/ConnectView.js";
import { Workspace } from "./components/Workspace.js";
import { UpdatesDialog } from "./components/Updates.js";
import { NoticeBanner } from "./components/NoticeBanner.js";
import { TitleBar } from "./components/TitleBar.js";
import { HolidaySnow } from "./components/HolidaySnow.js";
import { NewYearOverlay } from "./components/NewYearOverlay.js";
import { startNewYearScheduler } from "./lib/newYear.js";
import { bearingDeg, compass, distanceKm, formatDistance, hasPosition } from "./lib/geo.js";
import { useLink } from "./lib/link.js";
import { t, useLanguage, type Key } from "./i18n/index.js";
import { errorText } from "./i18n/errors.js";
import { ALL_CHATS, createAnnouncer } from "./lib/announce.js";
import { isHidden } from "./lib/blocked.js";
import { getNoticePrefs, messageWanted, nodeWanted, subscribeNoticePrefs } from "./lib/noticePrefs.js";
import { noteUnread } from "./lib/firstUnread.js";
import { quietAt, ringsThrough, startQuiet } from "./lib/quiet.js";
import { askPermissionOnce, notify, onCardAction, onNotificationClick, pageOnScreen, tellChannels, withdraw } from "./lib/notify.js";
import { actOnCard } from "./lib/quickReply.js";
import { noticeTarget, radioNoticeTag } from "./lib/noticeTag.js";
import { isTauri } from "./lib/platform.js";
import { toast } from "./lib/toast.js";
import { session, useSelector } from "./lib/session.js";
import {
  flushAllRadios,
  getActiveSlot,
  getSlots,
  readAllHistoriesAgain,
  subscribeRadios,
  switchToRadioMatch,
  syncAllReadyRadios,
  useRadios,
  type RadioSlot,
} from "./lib/radios.js";
import { startTray } from "./lib/tray.js";
import { startCoreWatch } from "./lib/coreWatch.js";
import { startTidyRule } from "./lib/cleanUp.js";
import { startFollowPhone } from "./lib/followPhone.js";
import { startSharedSettings } from "./lib/sharedSettings.js";
import { startShareIn } from "./lib/shareIn.js";
import { startWifiAddress } from "./lib/radioWifi.js";
import { MINI_APPS_ENABLED } from "./lib/miniapps/feature.js";
import { startMiniAppsRuntime } from "./lib/miniapps/runtime.js";
import { findInstalledByAppId } from "./lib/miniapps/store.js";
import { isWide, subscribeWide } from "./lib/layout.js";
import { getNav, openConversation, openMiniApp, openMiniAppStore, openProfile, shownConversation, subscribeNav } from "./lib/nav.js";

const NEW: Record<number, Key> = {
  [AdvType.Chat]: "notices.newContact",
  [AdvType.Repeater]: "notices.newRepeater",
  [AdvType.Room]: "notices.newRoom",
  [AdvType.Sensor]: "notices.newSensor",
};

/** "Heard for the first time", and how far and which way when both positions are known. */
function discoveredBody(state: SessionState, contact: ContactRecord): string {
  const self = state.self;
  if (self && hasPosition(self.lat, self.lon) && hasPosition(contact.lat, contact.lon)) {
    const km = distanceKm(self.lat, self.lon, contact.lat, contact.lon);
    const heading = compass(bearingDeg(self.lat, self.lon, contact.lat, contact.lon));
    return t("notices.heardFirstAt", { distance: formatDistance(km), direction: heading });
  }
  return t("notices.heardFirst");
}

function scopedNoticeTag(slot: RadioSlot, tag: string): string {
  const key = slot.session.getState().self?.key;
  if (key && isTauri()) return radioNoticeTag(key, tag);
  return getSlots().length > 1 ? `r:${slot.id}|${tag}` : tag;
}

function prefixedTitle(slot: RadioSlot, title: string): string {
  if (getSlots().length <= 1) return title;
  const radioName = slot.session.getState().self?.name;
  return radioName ? `${radioName} · ${title}` : title;
}

export function App() {
  // Two facts, not the whole state: the root re-rendering would re-render every screen.
  const status = useSelector((state) => state.status);
  const known = useSelector((state) => state.self !== null);
  const link = useLink();
  const radios = useRadios();
  const language = useLanguage();

  // Only the active radio's visible conversation is focused; background radios stay
  // unfocused so their incoming messages always count as unread and raise notifications.
  useEffect(() => {
    const update = () => {
      const visible = pageOnScreen();
      const conversation = visible ? shownConversation(getNav(), isWide()) : null;
      const activeSlot = getActiveSlot();
      noteUnread(activeSlot.id, conversation, conversation ? (activeSlot.session.getState().unread[conversation] ?? 0) : 0);
      for (const slot of getSlots()) {
        slot.session.focus(slot.id === activeSlot.id ? conversation : null);
      }
    };
    update();
    const stopNav = subscribeNav(update);
    const stopWide = subscribeWide(update);
    const stopRadios = subscribeRadios(update);
    document.addEventListener("visibilitychange", update);
    window.addEventListener("focus", update);
    window.addEventListener("blur", update);
    return () => {
      stopNav();
      stopWide();
      stopRadios();
      document.removeEventListener("visibilitychange", update);
      window.removeEventListener("focus", update);
      window.removeEventListener("blur", update);
    };
  }, []);

  // Per-slot background pipelines: message announcer, node discovery, phone radio core watch,
  // and mini-app peer-data runtime. Runs for every connected radio, active or background.
  useEffect(() => {
    const bound = new Map<string, () => void>();
    const bindSlot = (slot: RadioSlot): (() => void) => {
      const announcer = createAnnouncer({
        state: () => slot.session.getState(),
        wanted: (message) => !isHidden(message) && messageWanted(getNoticePrefs(), slot.session.getState(), message),
        loud: (message) => {
          const { quiet } = getNoticePrefs();
          return !quietAt(quiet, Date.now()) || ringsThrough(quiet, slot.session.getState(), message);
        },
        show: (notice) =>
          void notify({
            ...notice,
            title: prefixedTitle(slot, notice.title),
            tag: scopedNoticeTag(slot, notice.tag),
          }, slot.link.getState().target?.device?.id),
        withdraw: (tag) => {
          const key = slot.session.getState().self?.key;
          if (key && isTauri()) void withdraw(radioNoticeTag(key, tag));
          void withdraw(tag);
          void withdraw(`r:${slot.id}|${tag}`, slot.link.getState().target?.device?.id);
        },
      });
      const stopReceived = slot.session.onReceived((message) => announcer.received(message));
      const stopChanged = slot.session.subscribe(() => announcer.changed());
      const front = () => {
        if (pageOnScreen() && getActiveSlot().id === slot.id) announcer.opened();
      };
      document.addEventListener("visibilitychange", front);
      window.addEventListener("focus", front);

      const stopDiscovered = slot.session.onDiscovered((contact) => {
        if (!nodeWanted(getNoticePrefs(), contact.type) || quietAt(getNoticePrefs().quiet, Date.now())) return;
        const name = contact.name || contact.prefix;
        void notify({
          title: prefixedTitle(slot, t(NEW[contact.type] ?? "notices.newNode", { name })),
          body: discoveredBody(slot.session.getState(), contact),
          tag: scopedNoticeTag(slot, `n:${contact.key}`),
          kind: "nodes",
          face: { name, type: contact.type },
        }, slot.link.getState().target?.device?.id);
      });

      const stopCore = startCoreWatch(
        () => slot.session.getState(),
        (listener) => slot.session.subscribe(listener),
        () => (slot.session.getState().link?.kind === "ble" ? slot.link.getState().target?.device?.id : undefined),
      );

      const stopMiniApps = MINI_APPS_ENABLED
        ? startMiniAppsRuntime(slot.session, () => getActiveSlot().id === slot.id)
        : () => undefined;

      return () => {
        stopReceived();
        stopChanged();
        stopDiscovered();
        stopCore();
        stopMiniApps();
        document.removeEventListener("visibilitychange", front);
        window.removeEventListener("focus", front);
      };
    };

    const syncSlots = () => {
      const liveIds = new Set(getSlots().map((s) => s.id));
      for (const [id, stop] of bound) {
        if (!liveIds.has(id)) {
          stop();
          bound.delete(id);
        }
      }
      for (const slot of getSlots()) {
        if (!bound.has(slot.id)) bound.set(slot.id, bindSlot(slot));
      }
    };
    syncSlots();
    const stopRadios = subscribeRadios(syncSlots);
    return () => {
      stopRadios();
      for (const stop of bound.values()) stop();
      bound.clear();
    };
  }, []);

  // Do not disturb turns on and off by the clock, and a chat silenced for a while rings again in time.
  useEffect(() => startQuiet(), []);

  // Watches the local clock for 00:00 on January 1 and reads ?newyear / ?snow preview flags.
  useEffect(() => startNewYearScheduler(), []);

  // The desktop's tray icon shows whether anything is unread, and from whom.
  useEffect(() => startTray(() => getSlots().map((slot) => slot.session.getState()), subscribeRadios), []);

  // The tidy-up rule, when it is on for the radio: it runs while the radio is connected, whatever is on screen.
  useEffect(() => startTidyRule(), []);

  // Following the phone (#34), when it is on for the radio: its position moves after the phone while the app is open.
  useEffect(() => startFollowPhone(), []);

  // On a radio shared through a phone, the settings both apps keep alike.
  useEffect(() => startSharedSettings(), []);

  // What other apps share to this one (#88), waiting over the chat list for a chat.
  useEffect(() => startShareIn(), []);
  useEffect(() => startWifiAddress(), []);

  // A click on a notice switches to its radio (if multi-radio) and opens what it was about.
  useEffect(() => {
    onNotificationClick((rawTag) => {
      const { radio, tag } = noticeTarget(rawTag);
      if (radio && !switchToRadioMatch(radio)) {
        toast(t("notices.radioUnavailable"), "error");
        return;
      }
      if (tag === ALL_CHATS) openConversation(null);
      else if (tag.startsWith("c:")) openConversation(tag.slice(2));
      else if (tag.startsWith("n:")) openProfile(tag.slice(2), true);
      else if (MINI_APPS_ENABLED && tag.startsWith("app:")) {
        const rest = tag.slice(4);
        const colon = rest.indexOf(":");
        const appId = Number(colon >= 0 ? rest.slice(0, colon) : rest);
        const activityId = colon >= 0 ? rest.slice(colon + 1) : undefined;
        const installed = Number.isFinite(appId) ? findInstalledByAppId(appId) : null;
        if (installed) openMiniApp(installed.pkg.manifest.id, activityId);
        else openMiniAppStore();
      }
    });
  }, []);

  // A reply typed into one of the desktop's own cards, or "Mark read" there.
  useEffect(
    () =>
      onCardAction((act) => {
        void actOnCard(act, getSlots().map((slot) => slot.session)).then((result) => {
          if (result === "draft") toast(t("notices.replyDraft"));
          if (result === "unavailable") toast(t("notices.radioUnavailable"), "error");
        }).catch((error: Error) => toast(errorText(error), "error"));
      }),
    [],
  );

  // Android's notification channels ring with the reader's sounds, from the start; a chat's kind is known once its contact is.
  useEffect(() => {
    const tell = () => void tellChannels(session.getState());
    tell();
    const stopPrefs = subscribeNoticePrefs(tell);
    const stopSession = session.subscribe(tell);
    return () => {
      stopPrefs();
      stopSession();
    };
  }, []);

  // Flush every radio's history on background; re-read histories and sync queues on foreground.
  useEffect(() => {
    const away = () => {
      if (document.visibilityState === "hidden") void flushAllRadios();
      else void readAllHistoriesAgain();
    };
    document.addEventListener("visibilitychange", away);
    return () => document.removeEventListener("visibilitychange", away);
  }, []);

  useEffect(() => {
    const resume = () => {
      if (document.visibilityState !== "visible") return;
      syncAllReadyRadios(MINI_APPS_ENABLED);
    };
    document.addEventListener("visibilitychange", resume);
    return () => document.removeEventListener("visibilitychange", resume);
  }, []);

  // The phone asks for permission the first time a radio is connected.
  const ready = status === "ready";
  useEffect(() => {
    if (ready) void askPermissionOnce();
  }, [ready]);

  const showWorkspace = !radios.adding && (status === "ready" || (link.dropped && known && link.phase !== "idle") || radios.slots.length > 1);
  // A new language redraws every screen: a word made before the change would stay in the old one.
  return (
    <Fragment key={language}>
      <TitleBar />
      {showWorkspace ? <Workspace /> : <ConnectView addMode={radios.adding} />}
      <UpdatesDialog />
      <NoticeBanner />
      <HolidaySnow />
      <NewYearOverlay />
    </Fragment>
  );
}
