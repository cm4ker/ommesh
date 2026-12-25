import { useState } from "react";
import { AclRole, AdvType, contactConversation, hasSpoolerClientFeature, isConversationType, isFavourite, isMeshCoreRsVersion, isNodeType, NoReplyError } from "@meshnet/meshcore";
import { t, type Key } from "../i18n/index.js";
import { agoPhrase } from "../lib/format.js";
import { bearingDeg, compass, distanceKm, formatDistance, hasPosition } from "../lib/geo.js";
import { useWide } from "../lib/layout.js";
import { openConversation, openNodePage, showOnMap, useNav, type NodePage } from "../lib/nav.js";
import { heardAt, isAdmin, kindLabel } from "../lib/nodes.js";
import { isNodeSpooler, nodeRoleLabel, startCatchup, useSpoolerStore } from "../lib/spooler.js";
import { forgetPassword, hasSavedPassword, useSavedPasswords } from "../lib/secrets.js";
import { session, useSession } from "../lib/session.js";
import { act, toast } from "../lib/toast.js";
import { openSpan } from "../lib/toolActions.js";
import { IconButton } from "../ui/Button.js";
import { Confirm, Prompt } from "../ui/Dialog.js";
import { Group, InfoRow, LinkRow } from "../ui/List.js";
import { showMenu, type MenuItem } from "../ui/Menu.js";
import { Avatar } from "./Avatar.js";
import { ChatNotices } from "./ChatNotices.js";
import { HeroName } from "./HeroName.js";
import { AirIcon, ChartIcon, ChatIcon, CheckIcon, CopyIcon, EditIcon, LockIcon, MapIcon, MoreIcon, NodesIcon, PowerIcon, ShieldIcon, SlidersIcon, SpoolerIcon, StarFilledIcon, StarIcon, TerminalIcon, TrashIcon, UsersIcon, CloseIcon } from "./Icons.js";
import { NodeReadings } from "./NodeReadings.js";
import { ClockRow } from "./node/Clock.js";
import { QueuePill } from "./node/QueuePill.js";
import { SignIn } from "./node/SignIn.js";
import { NotOnRadio } from "./ContactsPages.js";
import { Gone, ScreenHead, type Chrome } from "./ScreenHead.js";
import { RouteRow } from "./tools/RoutePing.js";

const PAGES: Record<NodePage, { label: Key; icon: React.ReactNode; admin: boolean }> = {
  neighbours: { label: "mesh.tab.neighbours", icon: <UsersIcon size={17} />, admin: false },
  history: { label: "mesh.tab.history", icon: <ChartIcon size={17} />, admin: false },
  settings: { label: "mesh.tab.settings", icon: <SlidersIcon size={17} />, admin: true },
  access: { label: "mesh.tab.access", icon: <ShieldIcon size={17} />, admin: true },
  console: { label: "mesh.tab.console", icon: <TerminalIcon size={17} />, admin: true },
  // Opened from the readings, not listed with the others.
  push: { label: "node.page.push", icon: <ChartIcon size={17} />, admin: false },
};

/** A sign-in's role, as the firmware's ACL has it (`aclRoleName`), in the reader's words. */
function roleName(role: number): string {
  switch (role & 3) {
    case AclRole.Admin:
      return t("mesh.role.admin");
    case AclRole.ReadWrite:
      return t("mesh.role.readWrite");
    case AclRole.ReadOnly:
      return t("mesh.role.readOnly");
    default:
      return t("mesh.role.guest");
  }
}

export function nodePages(type: number): NodePage[] {
  if (type === AdvType.Repeater) return ["neighbours", "settings", "access", "console"];
  if (type === AdvType.Room) return ["settings", "access", "console"];
  return ["history", "settings", "access", "console"];
}

/**
 * One node, whoever it is: a person, a repeater, a room, a sensor. What is
 * done most sits in the buttons at the top; what is done rarely is in More.
 * A repeater, room or sensor you have signed in to also shows how it is
 * doing, and opens its own screens.
 */
export function Profile({ contactKey, chrome, sheet = false }: { contactKey: string; chrome: Chrome; sheet?: boolean | undefined }) {
  const state = useSession();
  const spoolerSnap = useSpoolerStore();
  const saved = useSavedPasswords();
  // Beside the map, or in a phone's sheet under it, the node is on it already; beside a node's page, which a
  // neighbour's profile opens from, it is not.
  const wide = useWide();
  const nav = useNav();
  const mapBeside = sheet || (wide && nav.section === "mesh" && nav.stacks.mesh.at(-2)?.kind !== "node");
  const contact = state.contacts[contactKey];
  const [ask, setAsk] = useState<"rename" | "remove" | "forget" | "reboot" | "signin" | null>(null);
  const online = state.status === "ready";

  if (!contact) {
    const removed = state.removed[contactKey]?.contact;
    if (!removed) return sheet ? <div className="empty muted">{t("mesh.profile.gone")}</div> : <Gone chrome={chrome} title={t("mesh.profile.contact")} text={t("mesh.profile.gone")} />;
    const name = removed.name || removed.prefix;
    return (
      <Frame sheet={sheet} head={<ScreenHead chrome={chrome} />}>
        <Hero sheet={sheet} name={name} type={removed.type} lines={[t("mesh.profile.kindHeard", { kind: kindLabel(removed.type), time: agoPhrase(heardAt(removed) || null) })]} />
        <NotOnRadio contactKey={contactKey} />
        {isConversationType(removed.type) && state.messages.some((m) => m.conversation === contactConversation(contactKey)) ? (
          <Group>
            <LinkRow icon={<ChatIcon size={17} />} label={t("mesh.profile.openChat")} onClick={() => openConversation(contactConversation(contactKey))} />
          </Group>
        ) : null}
      </Frame>
    );
  }

  const key = contact.key;
  const name = contact.name || contact.prefix;
  const node = isNodeType(contact.type);
  const routed = isConversationType(contact.type);
  const login = state.logins[key];
  const signedIn = !!login?.ok;
  const admin = isAdmin(login);
  const managed = login !== undefined || state.statusHistory[key] !== undefined || saved.includes(key);
  const self = state.self;
  const placed = hasPosition(contact.lat, contact.lon);
  const where =
    self && placed && hasPosition(self.lat, self.lon)
      ? t("mesh.profile.whereOfYou", { distance: formatDistance(distanceKm(self.lat, self.lon, contact.lat, contact.lon)), direction: compass(bearingDeg(self.lat, self.lon, contact.lat, contact.lon)) })
      : placed
        ? ""
        : t("mesh.profile.noPosition");
  const heard = heardAt(contact) || null;
  const owner = state.ownerInfo[key];
  const nodeMcrs = state.nodeMcrs[key];
  const spooler = isNodeSpooler(state, key, spoolerSnap);
  const canCatchup = spooler && hasSpoolerClientFeature(state.mcrs);

  const cli = (command: string, done: string) => () =>
    void act(async () => {
      try {
        await session.runCli(key, command);
      } catch (e) {
        // A reboot sends no reply.
        if (!(command === "reboot" && e instanceof NoReplyError)) throw e;
      }
    }, done);

  const more = () => {
    const items: MenuItem[] = [
      { label: t("common.rename"), icon: <EditIcon size={17} />, onSelect: () => setAsk("rename"), disabled: !online },
      { label: t("mesh.profile.shareOnAir"), icon: <AirIcon size={17} />, air: true, disabled: !online, onSelect: () => void act(() => session.shareContact(key), t("mesh.profile.shared", { name })) },
      { label: t("mesh.profile.copyKey"), icon: <CopyIcon size={17} />, onSelect: () => void navigator.clipboard?.writeText(key).then(() => toast(t("common.copied"))) },
    ];
    // A person's radio on MeshCore 1.18 runs console commands from those it lets; only a radio on 1.18 sends them.
    if (contact.type === AdvType.Chat && (state.device?.firmwareVerCode ?? 0) >= 14) items.push({ label: t("mesh.profile.console"), icon: <TerminalIcon size={17} />, onSelect: () => openNodePage(key, "console") });
    // How this repeater and another hear each other, the other tapped on the map next.
    if (contact.type === AdvType.Repeater) items.push({ label: t("tools.route.checkFrom"), icon: <NodesIcon size={17} />, hint: t("tools.route.checkFromHint"), disabled: !online, onSelect: () => openSpan(key) });
    if (signedIn && (contact.type === AdvType.Repeater || contact.type === AdvType.Room) && (!owner || isMeshCoreRsVersion(owner.firmware))) {
      items.push({ label: nodeMcrs ? t("mesh.profile.askMcrsAgain") : t("mesh.profile.askMcrs"), icon: <AirIcon size={17} />, air: true, disabled: !online, onSelect: () => void act(() => session.requestNodeMcrs(key)) });
    }
    if (admin) {
      items.push(
        { label: t("mesh.profile.advertMesh"), icon: <AirIcon size={17} />, air: true, disabled: !online, onSelect: cli("advert", t("mesh.profile.advertised", { name })) },
        { label: t("mesh.profile.advertNear"), icon: <AirIcon size={17} />, air: true, disabled: !online, onSelect: cli("advert.zerohop", t("mesh.profile.advertisedNearby", { name })) },
      );
      if (contact.type !== AdvType.Sensor) items.push({ label: t("mesh.profile.clearStats"), icon: <AirIcon size={17} />, air: true, disabled: !online, onSelect: cli("clear stats", t("mesh.profile.statsCleared")) });
      if (contact.type === AdvType.Repeater) items.push({ label: owner ? t("mesh.profile.askOwnerAgain") : t("mesh.profile.askOwner"), icon: <AirIcon size={17} />, air: true, disabled: !online, onSelect: () => void act(() => session.requestOwnerInfo(key)) });
      items.push({ label: t("mesh.profile.rebootName", { name }), icon: <PowerIcon size={17} />, danger: true, disabled: !online, onSelect: () => setAsk("reboot") });
    }
    // Every line of the node starts again from its latest reading, on this device only, with the way back in the note.
    const lines = [state.batteryHistory[key], state.statusHistory[key], ...Object.values(state.readingHistory[key] ?? {})];
    if (lines.some((line) => (line?.length ?? 0) > 1))
      items.push({
        label: t("mesh.profile.clearReadings"),
        hint: t("mesh.profile.clearReadingsHint"),
        icon: <ChartIcon size={17} />,
        onSelect: () => {
          const kept = session.clearReadings(key);
          if (kept) toast(t("mesh.profile.readingsCleared"), "", { label: t("common.undo"), run: () => session.restoreReadings(kept) });
        },
      });
    if (node && managed) items.push({ label: t("mesh.profile.forgetNode"), icon: <CloseIcon size={17} />, danger: true, onSelect: () => setAsk("forget") });
    items.push({ label: contact.unsaved ? t("mesh.profile.removeFromList") : t("mesh.profile.removeContact"), icon: <TrashIcon size={17} />, danger: true, disabled: !online && !contact.unsaved, onSelect: () => setAsk("remove") });
    showMenu(items, { title: name });
  };

  const signedMenu = () =>
    showMenu(
      [
        { label: admin ? t("mesh.profile.signInAgain") : t("mesh.profile.signInAdmin"), icon: <LockIcon size={17} />, air: true, disabled: !online, onSelect: () => setAsk("signin") },
        { label: t("mesh.profile.signOut"), icon: <CloseIcon size={17} />, air: true, disabled: !online, onSelect: () => void act(() => session.logout(key), t("mesh.profile.signedOut")) },
      ],
      { title: login?.role === null || login?.role === undefined ? t("mesh.profile.signedInTitle", { name }) : t("mesh.profile.signedInAsTitle", { name, role: roleName(login.role) }) },
    );

  const star = (
    <IconButton label={isFavourite(contact) ? t("mesh.profile.unfavourite") : t("mesh.profile.favourite")} disabled={!online} onClick={() => void act(() => session.setFavourite(key, !isFavourite(contact)))}>
      {isFavourite(contact) ? <StarFilledIcon size={19} className="star" /> : <StarIcon size={19} />}
    </IconButton>
  );
  // In a sheet the line of what is on air goes under the name, where it would push the page down, so it shows only while there is something.
  const queue = node && (!sheet || state.remote.active) ? <QueuePill nodeKey={key} /> : null;

  return (
    <Frame
      sheet={sheet}
      head={
        <ScreenHead
          chrome={chrome}
          actions={
            <>
              {queue}
              {star}
            </>
          }
        />
      }
    >
      <Hero sheet={sheet} name={name} type={contact.type} spooler={spooler} lines={[t("mesh.profile.kindHeard", { kind: nodeRoleLabel(state, contact, spoolerSnap), time: agoPhrase(heard) }), where]} tools={sheet ? star : null} status={sheet ? queue : null} />

      {contact.unsaved ? <NotOnRadio contactKey={key} /> : null}

      <div className="hero-actions">
        {routed ? (
          <button type="button" className="hero-act primary" onClick={() => openConversation(contactConversation(key))}>
            <ChatIcon size={18} />
            {t("mesh.message")}
          </button>
        ) : null}
        {canCatchup ? (
          <button type="button" className="hero-act primary" disabled={!online} onClick={() => void act(() => startCatchup(key), t("mesh.profile.catchupStarted", { name }))}>
            <SpoolerIcon size={18} />
            {t("mesh.profile.catchup")}
          </button>
        ) : null}
        {node ? (
          signedIn ? (
            <button type="button" className="hero-act" onClick={signedMenu}>
              <CheckIcon size={18} />
              {admin ? t("mesh.profile.admin") : t("mesh.profile.signedIn")}
            </button>
          ) : (
            <button type="button" className={["hero-act", routed || canCatchup ? "" : "primary"].join(" ")} disabled={!online} onClick={() => setAsk("signin")}>
              <LockIcon size={18} />
              {t("mesh.profile.signIn")}
            </button>
          )
        ) : null}
        {mapBeside ? null : (
          <button type="button" className="hero-act" disabled={!placed} onClick={() => showOnMap(key, true)}>
            <MapIcon size={18} />
            {t("mesh.profile.onMap")}
          </button>
        )}
        <button type="button" className="hero-act" onClick={more}>
          <MoreIcon size={18} />
          {t("common.more")}
        </button>
      </div>

      <Group>
        <RouteRow contactKey={key} />
      </Group>

      {isConversationType(contact.type) ? <ChatNotices conversation={contactConversation(key)} direct={contact.type !== AdvType.Room} /> : null}

      {!node || managed || signedIn ? <NodeReadings contact={contact} /> : null}

      {node ? (
        <Group title={t("mesh.profile.manage")} note={signedIn ? (admin ? undefined : t("mesh.profile.needAdmin")) : t("mesh.profile.signInToSee")}>
          <ClockRow contact={contact} />
          {nodePages(contact.type).map((page) => {
            const locked = !signedIn || (PAGES[page].admin && !admin);
            return (
              <LinkRow
                key={page}
                icon={PAGES[page].icon}
                label={t(PAGES[page].label)}
                disabled={locked}
                trailing={locked ? <LockIcon size={14} className="line-chev" /> : undefined}
                onClick={() => openNodePage(key, page)}
              />
            );
          })}
        </Group>
      ) : null}

      <Group title={t("mesh.profile.details")}>
        <LinkRow label={t("mesh.profile.publicKey")} value={<span className="mono">{key.slice(0, 16)}…</span>} trailing={<CopyIcon size={14} className="line-chev" />} onClick={() => void navigator.clipboard?.writeText(key).then(() => toast(t("common.copied")))} />
        {placed ? (
          <InfoRow label={t("mesh.profile.position")} mono>
            {contact.lat.toFixed(5)}, {contact.lon.toFixed(5)}
          </InfoRow>
        ) : null}
        {owner ? (
          <>
            <InfoRow label={t("mesh.profile.firmware")} mono>
              {owner.firmware}
            </InfoRow>
            <InfoRow label={t("mesh.profile.owner")}>{owner.owner ? <span className="multiline">{owner.owner}</span> : t("mesh.profile.notSet")}</InfoRow>
          </>
        ) : null}
        {nodeMcrs ? (
          <InfoRow label={t("mesh.profile.mcrs")}>
            {nodeMcrs.version >= 4
              ? nodeMcrs.counter > 0
                ? t("radio.advanced.mcepBuild", { product: nodeMcrs.productVersion, counter: nodeMcrs.counter, version: nodeMcrs.version, features: nodeMcrs.features?.length ?? 0 })
                : t("radio.advanced.mcepLocal", { product: nodeMcrs.productVersion, version: nodeMcrs.version, features: nodeMcrs.features?.length ?? 0 })
              : nodeMcrs.counter > 0
                ? t("radio.advanced.mcrsBuild", { product: nodeMcrs.productVersion, counter: nodeMcrs.counter, version: nodeMcrs.version })
                : t("radio.advanced.mcrsLocal", { product: nodeMcrs.productVersion, version: nodeMcrs.version })}
          </InfoRow>
        ) : null}
        {login?.firmwareLevel != null ? <InfoRow label={t("mesh.profile.firmwareLevel")}>{login.firmwareLevel}</InfoRow> : null}
      </Group>

      <SignIn open={ask === "signin"} nodeKey={key} onClose={() => setAsk(null)} onSignedIn={() => { setAsk(null); toast(t("mesh.profile.signedInTo", { name })); }} />
      <Prompt
        open={ask === "rename"}
        title={t("common.rename")}
        label={t("mesh.profile.renameLabel")}
        initial={contact.name}
        submitLabel={t("common.save")}
        onCancel={() => setAsk(null)}
        onSubmit={async (value) => {
          if (value.trim()) await act(() => session.renameContact(key, value.trim()));
          setAsk(null);
        }}
      />
      <Confirm
        open={ask === "remove"}
        title={t("mesh.profile.removeTitle", { name })}
        body={contact.unsaved ? <p>{t("mesh.profile.removeUnsaved")}</p> : <p>{t("mesh.profile.removeBody")}</p>}
        confirmLabel={t("mesh.profile.remove")}
        danger
        onCancel={() => setAsk(null)}
        onConfirm={async () => {
          setAsk(null);
          if (await act(() => session.removeContact(key), t("mesh.profile.removed"))) (chrome.onClose ?? chrome.onBack)?.();
        }}
      />
      <Confirm
        open={ask === "forget"}
        title={t("mesh.profile.forgetTitle", { name })}
        body={<p>{hasSavedPassword(key) ? t("mesh.profile.forgetBodyPassword") : t("mesh.profile.forgetBody")}</p>}
        confirmLabel={t("mesh.profile.forget")}
        danger
        onCancel={() => setAsk(null)}
        onConfirm={async () => {
          setAsk(null);
          await forgetPassword(key).catch(() => undefined);
          await session.logout(key).catch(() => undefined);
          session.forgetNode(key);
          toast(t("mesh.profile.forgotten"));
        }}
      />
      <Confirm
        open={ask === "reboot"}
        title={t("mesh.profile.rebootTitle", { name })}
        body={<p>{t("mesh.profile.rebootBody")}</p>}
        confirmLabel={t("mesh.profile.reboot")}
        danger
        onCancel={() => setAsk(null)}
        onConfirm={() => {
          setAsk(null);
          cli("reboot", t("mesh.profile.rebootSent", { name }))();
        }}
      />
    </Frame>
  );
}

/** A profile's screen, with its header and a scroll of its own; in a phone's sheet, which scrolls it, the content alone. */
function Frame({ sheet, head, children }: { sheet: boolean; head: React.ReactNode; children: React.ReactNode }) {
  if (sheet) return <div className="profile-sheet">{children}</div>;
  return (
    <div className="screen">
      {head}
      <div className="screen-scroll">{children}</div>
    </div>
  );
}

/**
 * The picture, the name and a line or two under it: in the middle on a
 * screen; beside the picture in a sheet, where half the screen has to hold
 * the buttons and the route too. The sheet has no Back of its own: it goes
 * with a pull down, a tap on the map, a swipe from the edge or the phone's
 * Back, and the name has the room instead. What is on air
 * goes under the lines there, not beside the name: a phone has room for
 * the name or for the pill, not for both in one row.
 */
function Hero({ sheet, name, type, spooler = false, lines, tools, status }: { sheet: boolean; name: string; type: number; spooler?: boolean | undefined; lines: string[]; tools?: React.ReactNode; status?: React.ReactNode }) {
  const text = lines.filter(Boolean).map((line) => (
    <span key={line} className="muted">
      {line}
    </span>
  ));
  if (!sheet)
    return (
      <div className="hero">
        <Avatar name={name} type={type} size={68} spooler={spooler} />
        <HeroName name={name} label={t("common.copyName")} />
        {text}
      </div>
    );
  return (
    <div className="hero side">
      <Avatar name={name} type={type} size={44} spooler={spooler} />
      <div className="hero-text">
        <HeroName name={name} label={t("common.copyName")} />
        {text}
        {status}
      </div>
      {tools ? <div className="hero-tools">{tools}</div> : null}
    </div>
  );
}
