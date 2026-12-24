/**
 * The state of a radio and everything heard through it, kept in one immutable
 * snapshot the UI subscribes to: contacts, channels, conversations, what the
 * radio said about itself, and what the last push was.
 *
 * The radio holds contacts and channels and a short queue of unread messages;
 * it does not keep history. So the session does, through a `SessionStorage`
 * the shell supplies, keyed by the radio's public key so two radios on one
 * phone do not mix.
 */

import { MeshCoreClient, MeshCoreError, noRoom, TimeoutError, type TextSendResult, type TrackedText } from "./client.js";
import { ByteReader, bytesEqual, fromHex, pathByteLength, toHex, unixNow } from "./protocol/bytes.js";
import { neighbourSearchMs, replyBudgetMs, sealedBytes, traceBudgetMs, type AirtimeRadio, type ReplySize } from "./protocol/airtime.js";
import {
  FALLBACK_AIRTIME_RADIO,
  PeerDataGuard,
  peerDataAirtimeMs,
  type PeerDataDeferReason,
  type PeerDataPolicy,
  type PeerDataRouteStatus,
} from "./peerDataGuard.js";
import { CHANNEL_TEXT_LEN, groupDataPayload, groupTextPayload, heardGroupTextPayload, relaysAudible } from "./protocol/group.js";
import { publicKeyOf } from "./protocol/identity.js";
import { REACTION_DATA_TYPE, decodeReaction, directReactionText, encodeReaction, messageHash, parseDirectReaction, parseTextReaction } from "./protocol/reaction.js";
import { PayloadType, parseRawPacket, type RawPacket } from "./protocol/packet.js";
import { UNSCOPED, readRegionList, regionKey, regionsRequest } from "./protocol/region.js";
import { PUSH_MAX_SECS, readPushed, readSubscribeAnswer, subscribeRequest, unsubscribeRequest, type PushThreshold } from "./protocol/push.js";
import { AclRole, AdvType, Cmd, ContactFlag, ControlType, DIRECT_TEXT_LEN, ErrCode, MAX_FRAME_SIZE, MAX_TEXT_LEN, NeighbourOrder, OUT_PATH_UNKNOWN, PUB_KEY_PREFIX_SIZE, ROOM_TEXT_LEN, StatsType, TxtType } from "./protocol/codes.js";
import {
  accessListRequest,
  avgMinMaxRequest,
  mcrsNodeInfoRequest,
  neighboursRequest,
  nodeDiscoverRequest,
  ownerInfoRequest,
  type OtherParams,
  type RadioParams,
} from "./protocol/commands.js";
import {
  decodeFrame,
  readAccessList,
  readAvgMinMax,
  readNeighbours,
  readNodeStats,
  readOwnerInfo,
  type Contact,
  type DeviceInfo,
  type NodeStats,
  type PushFrame,
  type ResponseFrame,
  type SelfInfo,
  type SeriesSummary,
} from "./protocol/frames.js";
import type { LppReading } from "./protocol/lpp.js";
import {
  decodeMcepMcspPush,
  formatCliAlertPreview,
  formatCliSetAlert,
  hasMcrsCap,
  hasMcepFeature,
  isMeshCoreRsVersion,
  McepFeatureId,
  mcepFeatureVersion,
  McrsRole,
  TxQueueState,
  McrsCap,
  McrsSub,
  parseCatchupStatus,
  parseCliAlertStatus,
  readMcrsInfo,
  type CatchupStatus,
  type CompanionAlertStatus,
  type McepMcspDecryptDmReply,
  type McepMcspLiveHashesReply,
  type McepMcspPush,
  type McepMcspSendReply,
  type McrsInfo,
  type PeerDataFrame,
} from "./protocol/mcrs.js";
import {
  DELIVERY_PREFIX,
  ECHO_PREFIX,
  KEEP_VERSION,
  READ_MARK_PREFIX,
  TX_QUEUE_RELAY_VERSION,
  deliveryEntryKey,
  deliveryEntryValue,
  deliveryOf,
  echoEntryKey,
  echoEntryValue,
  echoesOf,
  isMetaEntryKey,
  parseDeliveryKey,
  parseEchoKey,
  peerEntry,
  peerKeep,
  peerSaved,
  readMarkOf,
  readMarkValue,
  textHash,
  type PeerDelivery,
  type PeerDeliveryKey,
  type PeerEcho,
  type PeerEchoKey,
  type PeerSide,
  type ReadMark,
} from "./protocol/peer.js";
import type { Transport } from "./transport.js";

export const TxQueueError = {
  Full: "Очередь радио заполнена",
  Expired: "Не передано: эфир не освободился за 60 секунд",
  Failed: "Радио не смогло передать сообщение",
  Unknown: "Статус передачи неизвестен",
  Disconnected: "Радио отключилось: статус передачи неизвестен",
} as const;

interface RadioText extends TrackedText {
  deadline: number;
  timer?: ReturnType<typeof setTimeout>;
}

// Records restored from storage or after deletion no longer have a live
// request. Retrying them without confirmation could put two copies on air.
function interruptedSend(m: MessageRecord): MessageRecord {
  return m.status === "sending" ? { ...m, status: "failed", error: TxQueueError.Unknown, retryPlan: null } : m;
}

export interface ContactRecord {
  /** Hex of the 32-byte key; the identity everywhere in this app. */
  key: string;
  /** Hex of the first six bytes, which is how messages name their sender. */
  prefix: string;
  type: number;
  flags: number;
  outPathLen: number;
  outPath: string;
  name: string;
  lastAdvert: number;
  lat: number;
  lon: number;
  lastMod: number;
  /** Local clock, ms: the last time the radio heard from this contact while we were listening. */
  lastHeardAt: number | null;
  /**
   * Local clock, ms: when the radio learned the route it holds, so it can be
   * dropped once stale. `lastMod` cannot say: adverts and messages move it too.
   * Null while there is no route.
   */
  pathSince: number | null;
  /**
   * Heard in an advert the radio did not keep: new contacts are added by
   * hand, the node was too many hops away, or the radio's memory was full.
   * Only this app knows it; absent for a contact the radio holds.
   */
  unsaved?: true;
}

/** Who took a contact off the radio: you, the tidy-up rule, or the radio itself (full, or another app). */
export type RemovedBy = "you" | "tidy" | "radio";

/** A contact taken off the radio, kept so it can be put back. */
export interface RemovedContact {
  contact: ContactRecord;
  /** Local ms. */
  at: number;
  by: RemovedBy;
}

export interface ChannelRecord {
  index: number;
  name: string;
  /** Hex of the 16-byte secret. */
  secret: string;
}

/** `queued`: written while the radio was away; it goes out, in order, once the radio is back. */
export type MessageStatus = "queued" | "sending" | "sent" | "delivered" | "unheard" | "unconfirmed" | "failed";

/**
 * A message being sent again on its own until a repeater is heard sending it
 * on. It lives on the message, so it outlives a dropped link and a restart.
 */
export interface RetryPlan {
  /** Sends made under the plan, the one that started it included. */
  made: number;
  /** How many sends the plan makes at most. */
  total: number;
  /** Local ms of the next send; null while the radio is away, and once the last send is made. */
  nextAt: number | null;
}

/**
 * A copy of a message the radio heard: for one of ours on a channel, a repeater
 * sending it on; for one that came in, each copy that reached us.
 */
export interface MessageEcho {
  /** The relays it had passed, first relay first, each as the hex hash it signs the path with. */
  path: string[];
  snr: number;
}

export interface MessageRecord {
  id: string;
  /** `c:<key>` for a contact, `ch:<index>` for a channel, `p:<prefix>` for a sender the radio did not name. */
  conversation: string;
  direction: "in" | "out";
  text: string;
  /** On a channel: the name before the colon. On a DM: the contact's name at the time. */
  sender: string | null;
  senderPrefix: string | null;
  /** Unix seconds, the sender's clock, which may be far off: a radio that lost its clock stamps a date years back. */
  timestamp: number;
  /** Local clock, ms: when it came in, or when ours was written. A chat files its messages by this, not by `timestamp`. */
  receivedAt: number;
  snr: number | null;
  hops: number | null;
  txtType: number;
  status: MessageStatus | null;
  ackTag: number | null;
  roundTripMs: number | null;
  flood: boolean | null;
  attempt: number;
  error: string | null;
  /**
   * Copies the radio heard, one per distinct path. For ours on a channel, the
   * repeaters sending it on; for an incoming flood, every copy that reached us,
   * the one delivered first. Empty when the radio heard none while we listened.
   */
  echoes: MessageEcho[];
  /**
   * Our direct message: the relays it went along, as hex hashes, first relay
   * first. A flood has none until its acknowledgement brings back the route it
   * took. Empty for a neighbour heard direct; null when not known.
   */
  route: string[] | null;
  /** What was typed, when the text sent was reworked to fit (lookalike letters packed). */
  original?: string;
  /**
   * Our message sent again: when the last send went, unix seconds. A direct
   * message keeps its stamp on a retry, but the chat shows and files it by
   * this, the moment it went.
   */
  sentAt?: number;
  /**
   * Our direct message sent more than once: the acknowledgements the earlier
   * tries wait for. Each try is its own packet with its own, and one that
   * comes late still says the text arrived.
   */
  pastAckTags?: number[];
  /**
   * Set while the message is being sent again and again; null when nothing is
   * being tried. A direct message keeps it once its tries are spent or stopped
   * (`made` equals `total`), so the chat can say how many went unanswered.
   */
  retryPlan: RetryPlan | null;
  /** Emoji put on a channel message, in the order they came. */
  reactions?: MessageReaction[];
  /**
   * Our channel message sent again: the stamps the earlier copies went with.
   * Each copy is a message of its own to whoever heard it, and a reaction to
   * one names it by its stamp.
   */
  pastStamps?: number[];
  /**
   * Our reply: the message it answers (#32). On the air a reply names it only by the
   * sender's name and the start of the text, which others match as best they can.
   */
  replyTo?: string;
}

/** An emoji someone put on a message. */
export interface MessageReaction {
  emoji: string;
  /** The name they go by on the channel; null for ours. */
  by: string | null;
  /** Local clock, ms. */
  at: number;
  /**
   * Someone else's reaction to one of our messages that the reader has not
   * seen yet: shown as a heart on the chat's row and a button inside it.
   */
  unread?: boolean;
  /**
   * Ours on a channel: no repeater was heard sending it on within the window,
   * so nobody may have it. Sending it again takes this back.
   */
  unheard?: boolean;
  /**
   * Ours on a channel, watched for repeaters: how many copies were heard sent
   * on, zero while it waits for the first. Absent where nothing is watched:
   * others', ours in a direct chat, and ours put before this was kept.
   */
  relays?: number;
}

/** A reaction heard, on its way to the message it names. */
interface IncomingReaction {
  conversation: string;
  /** The message's hash, hex. */
  target: string;
  /** Empty: taken back. */
  emoji: string;
  /** Null: ours, put by the other app sharing the radio. */
  by: string | null;
  /** Whose message it is on, when the reaction says. */
  to: string | null;
  /** Ommesh's stand for all the sender put on the message; MeshCore One's add up. */
  replaces: boolean;
}

/** One still looking for its message, since when (local ms). */
type PendingReaction = IncomingReaction & { at: number };

/** How long a reaction waits for its message, and how many wait at most. */
const REACTION_WAIT_MS = 60 * 60_000;
const MAX_PENDING_REACTIONS = 100;
/** How far back in a chat a reaction's message is looked for. */
const REACTION_REACH = 2000;

/** How direct messages to one contact are routed; unset fields follow the defaults. */
export interface RoutePolicy {
  /**
   * Every message, or every request to a node, floods: the learned route is
   * dropped before each send, and whenever the radio learns one.
   */
  flood?: boolean;
  /** Minutes a learned route is kept before it is dropped; null keeps it. Absent follows `RoutingSettings.resetAfterMin`. */
  resetAfterMin?: number | null;
  /**
   * The route last written by hand, as `routeKey` gives it. While the radio
   * still holds that route it is not dropped for its age; the radio replaces
   * it as soon as it learns another.
   */
  manual?: string;
}

export interface RoutingSettings {
  /** Minutes a route to a chat or a room is kept after the radio learned it; null keeps it until the radio replaces it. */
  resetAfterMin: number | null;
  /** Whether that limit holds for repeaters and sensors too; absent, theirs are kept unless a node has a limit of its own. */
  nodesToo?: boolean;
  contacts: Record<string, RoutePolicy>;
}

export interface LogEntry {
  at: number;
  kind: string;
  text: string;
}

/** What a repeater, room or sensor said the last time we signed in to it. */
export interface NodeLogin {
  ok: boolean;
  /** An `AclRole`, when the node said; a legacy "OK" does not. */
  role: number | null;
  /** The node's clock at sign-in, unix seconds. */
  serverTime: number | null;
  firmwareLevel: number | null;
  /** Local clock, ms. */
  at: number;
  /** The node's clock as read since the sign-in, from the stamp on a console reply. */
  clock?: ClockReading;
}

/** A node's clock against ours at one moment. */
export interface ClockReading {
  /** Seconds the node's clock was behind ours; negative when it ran ahead. */
  drift: number;
  /** Local clock, ms. */
  at: number;
  /** Not read but known: this client sent `clkreboot`, which puts the clock back to `CLOCK_RESET_TIME`. */
  reset?: true;
}

/** Where `clkreboot` puts a node's clock: 15 May 2024, as the firmware has it. */
export const CLOCK_RESET_TIME = 1_715_770_351;

export interface NodeStatus {
  stats: NodeStats | null;
  /** Hex of the body, for a shape this client does not read. */
  raw: string;
  at: number;
}

/**
 * One status answer, kept for the trend lines. A reading is left out when the answer's battery
 * read nothing, or when its line was started again after the answer (`restartLine`).
 */
export interface StatusSample {
  at: number;
  batteryMv?: number;
  noiseFloor?: number;
}

export interface NeighbourRecord {
  /** Hex of the six-byte key prefix. */
  prefix: string;
  heardSecsAgo: number;
  snr: number;
}

export interface NeighbourList {
  /** How many the node knows, of which `neighbours` is the part fetched so far. */
  total: number;
  /** A `NeighbourOrder`. */
  order: number;
  neighbours: NeighbourRecord[];
  at: number;
}

export interface AccessRecord {
  prefix: string;
  permissions: number;
}

export interface OwnerInfo {
  firmware: string;
  name: string;
  owner: string;
  at: number;
}

export interface SeriesWindow {
  /** How far back the window reaches, seconds. */
  windowSecs: number;
  /** The sensor's clock when it answered. */
  time: number;
  series: SeriesSummary[];
  at: number;
}

export type ConsoleStatus = "queued" | "waiting" | "done" | "timeout" | "failed";

/** A console command and what came back, or a line the node sent unasked. */
export interface ConsoleEntry {
  id: string;
  /** Empty for a line nobody here asked for. */
  command: string;
  /** The two characters before `|` the node echoes back. */
  tag: string;
  at: number;
  status: ConsoleStatus;
  reply: string | null;
  repliedAt: number | null;
  error: string | null;
}

/** A value read from a node with `get`, or confirmed by a `set`. */
export interface NodeSetting {
  value: string;
  at: number;
}

/** A request to a remote node, waiting its turn or on the air. */
export interface RemoteJobInfo {
  id: string;
  key: string;
  label: string;
  /** Local ms when it went out; null while queued. */
  startedAt: number | null;
  /** Local ms by which its reply is due, once it went out. */
  until: number | null;
}

export interface NodeMcrsInfo extends McrsInfo {
  at: number;
}

/** An incoming encrypted binary P2P datagram received over MCRS v2 (`TXT_TYPE_PEER_DATA`). */
export interface IncomingPeerData {
  appId: number;
  /** Hex of the 6-byte sender prefix (or recipient prefix when `mirrored` is true). */
  peerPrefix: string;
  /** Full 32-byte hex key of the peer when found in contacts, else null. */
  peerKey: string | null;
  payload: Uint8Array;
  /** Sender's unix seconds timestamp. */
  timestamp: number;
  snr: number;
  hops: number | null;
  /** True when the other app sharing this radio via the phone relay sent this datagram. */
  mirrored?: boolean;
}

export type PeerDataDeliveryStatus =
  | "queued"
  | "deferred"
  | "sent"
  | "retrying"
  | "delivered"
  | "unconfirmed"
  | "failed"
  | "replaced";

/** Delivery lifecycle update for an outbound MCRS v2 binary P2P datagram. */
export interface PeerDataDelivery {
  packetId: string;
  appId: number;
  contactKey: string;
  status: PeerDataDeliveryStatus;
  attempt: number;
  flood?: boolean;
  rttMs?: number;
  retryAfterMs?: number;
  reason?: PeerDataDeferReason;
  error?: string;
}

export interface PeerDataSendOptions {
  retry?: boolean;
  maxAttempts?: number;
  /** Replaces any queued (not yet transmitted) packet for the same `(contactKey, appId, replaceKey)`. */
  replaceKey?: string;
  /** When true, refuses to flood (never resets route and rejects if contact has no route). */
  directOnly?: boolean;
}

export interface PeerDataSendHandle {
  packetId: string;
  flood: boolean;
  ackTag: number;
  estTimeoutMs: number;
  queued?: boolean;
  coalesced?: boolean;
}

const PEER_DATA_REPLY_RECHECK_MS = 250;

interface OutboundPeerData {
  packetId: string;
  appId: number;
  contactKey: string;
  recipientPrefix: Uint8Array;
  payload: Uint8Array;
  payloadHex: string;
  replaceKey?: string;
  directOnly: boolean;
  timestamp: number;
  attempt: number;
  maxAttempts: number;
  ackTags: Set<number>;
  lastFlood: boolean;
  lastAckTag: number;
  lastEstTimeoutMs: number;
  lastDeferReason?: PeerDataDeferReason;
  deferCount: number;
  timer: ReturnType<typeof setTimeout> | null;
  done: boolean;
}

export interface SessionState {
  status: "idle" | "connecting" | "ready" | "closed";
  link: { kind: Transport["kind"]; label: string } | null;
  device: DeviceInfo | null;
  /** `meshcore-rs` extension info for the connected radio; null on upstream or older `-rs` builds. */
  mcrs: McrsInfo | null;
  self: (Omit<SelfInfo, "publicKey"> & { key: string; prefix: string }) | null;
  contacts: Record<string, ContactRecord>;
  /** The `lastMod` cursor the next incremental contact fetch starts from. */
  contactsCursor: number;
  /** Contacts taken off the radio in the last 90 days, by key. */
  removed: Record<string, RemovedContact>;
  /** Which new nodes the radio keeps by itself and how far away; null when its firmware does not say. */
  autoAdd: { config: number; maxHops: number } | null;
  /** Where the radio lets itself repeat for others, kHz ranges; null when its firmware does not say. */
  repeatFreqs: { lowerKhz: number; upperKhz: number }[] | null;
  /**
   * The region the radio keeps and marks every flood with, its name null when
   * it keeps none; null until it is read, and when the firmware keeps none.
   */
  region: { name: string | null } | null;
  /**
   * The channels that flood under a region of their own, by the channel's key:
   * a region's name, or `UNSCOPED` for none at all. The others go under the radio's.
   */
  channelRegions: Record<string, string>;
  /** The radio said its memory is full and it dropped a node; cleared once there is room. */
  contactsFull: boolean;
  /** Contacts being taken off the radio one by one, while that runs. */
  removing: { done: number; total: number } | null;
  channels: ChannelRecord[];
  /**
   * The key each channel chat's history was written under, by chat. A chat is
   * its channel's slot, and its history stays when the channel leaves the
   * radio, so this tells a channel put in that slot later whether the history
   * there is its own.
   */
  chatKeys: Record<string, string>;
  messages: MessageRecord[];
  unread: Record<string, number>;
  battery: { mv: number; at: number } | null;
  tuning: { rxDelayBase: number; airtimeFactor: number } | null;
  /** Keyed by contact key, like everything about remote nodes below. */
  logins: Record<string, NodeLogin>;
  telemetry: Record<string, { readings: LppReading[]; at: number }>;
  statuses: Record<string, NodeStatus>;
  /** A week of status answers per node, oldest first. */
  statusHistory: Record<string, StatusSample[]>;
  /**
   * A week of battery voltages per node from anything but a status answer: the voltage on a
   * telemetry's channel 1, keyed like `telemetry`, and this radio's own battery as "self".
   * One sample per ten minutes at most, oldest first.
   */
  batteryHistory: Record<string, BatterySample[]>;
  /**
   * A day of the voltages and currents a node reports off its own channel, a power monitor's
   * such as an INA219, keyed like `telemetry`, then by channel and type ("4:current"). One
   * sample per ten minutes at most, oldest first.
   */
  readingHistory: Record<string, Record<string, ReadingSample[]>>;
  neighbours: Record<string, NeighbourList>;
  accessLists: Record<string, { entries: AccessRecord[]; at: number }>;
  ownerInfo: Record<string, OwnerInfo>;
  /** `meshcore-rs` extension info read from remote repeaters and rooms, by contact key. */
  nodeMcrs: Record<string, NodeMcrsInfo>;
  series: Record<string, SeriesWindow>;
  nodeSettings: Record<string, Record<string, NodeSetting>>;
  consoles: Record<string, ConsoleEntry[]>;
  /** The radio carries one request to a remote node at a time; the rest wait here. */
  remote: { active: RemoteJobInfo | null; queued: RemoteJobInfo[] };
  /** How direct messages are routed: a flood pinned per contact, and how long a learned route is trusted. */
  routing: RoutingSettings;
  /** The most recent pushes and errors, newest last, for a log pane. */
  log: LogEntry[];
  error: string | null;
  syncing: boolean;
  /**
   * How far a connect has got, for a screen to show while it waits: `hello`
   * until the radio has said who it is, `history` while its stored chats are
   * read back; null otherwise.
   */
  connectStep: "hello" | "history" | null;
  /**
   * When the radio last answered something this app did not ask, ms: another
   * app is connected to it as well, over its other link (Bluetooth and Wi-Fi at
   * once, MeshCore 1.18). Null while nothing says so.
   */
  sharedAt: number | null;
  /**
   * Which app this is on a radio shared through a phone, as the phone's relay
   * says once the radio has said who it is: the phone's own, or a computer's
   * through it. The two keep alike what is read, and the app the settings it
   * shares (`onPeerEntry`). Null on a radio reached directly.
   */
  peer: PeerSide | null;
  /** The radio's Wi-Fi (MeshCore 1.18); null when it has none, or before it is read. */
  wifi: RadioWifi | null;
  /** Companion-local sound & light alerts (MCEP v4 `ALERTS` feature, via quiet CLI). */
  companionAlerts: RadioCompanionAlerts | null;
  /** The sensors asked to send their readings by themselves (MeshCore 1.18), by key. */
  pushes: Record<string, PushWatch>;
}

export interface RadioCompanionAlerts {
  piezoSupported: boolean;
  extLedSupported: boolean;
  focusSupported: boolean;
  reminderSupported: boolean;
  status: CompanionAlertStatus | null;
}

/** What survives a disconnect, per radio. */
export interface PersistedState {
  contacts: Record<string, ContactRecord>;
  contactsCursor: number;
  /** Absent in history saved before removed contacts were kept. */
  removed?: Record<string, RemovedContact>;
  channels: ChannelRecord[];
  /** Absent in history saved before a chat knew its channel's key. */
  chatKeys?: Record<string, string>;
  messages: MessageRecord[];
  unread: Record<string, number>;
  /** Absent in history saved before remote nodes were managed. */
  logins?: Record<string, NodeLogin>;
  statusHistory?: Record<string, StatusSample[]>;
  /** Absent in history saved before battery readings were kept outside a status. */
  batteryHistory?: Record<string, BatterySample[]>;
  /** Absent in history saved before a power monitor's readings were kept. */
  readingHistory?: Record<string, Record<string, ReadingSample[]>>;
  /** Absent in history saved before routes could be pinned or timed out. */
  routing?: RoutingSettings;
  /** Absent in history saved before a node's console was kept over a restart. */
  consoles?: Record<string, ConsoleEntry[]>;
  /** Absent in history saved before a channel could have a region of its own. */
  channelRegions?: Record<string, string>;
  /** Absent in history saved before sensors sent their readings by themselves. */
  pushes?: Record<string, PushWatch>;
}

/** History brought in from a file, as `importHistory` takes it. */
export interface ImportedHistory {
  messages: MessageRecord[];
  /** The contacts the radio held when the file was written; the radio's own list decides which of them still are. */
  contacts: ContactRecord[];
  /** Contacts that were already taken off the radio then. */
  removed: RemovedContact[];
  /** Nodes heard but not kept by the radio. */
  heard: ContactRecord[];
}

export interface ImportSummary {
  messages: number;
  /** Messages that were here already. */
  already: number;
  /** Contacts the radio does not hold, kept as removed. */
  removedContacts: number;
  heard: number;
}

export interface SessionStorage {
  /** Null when nothing is stored for the radio. A history that is there but cannot be read rejects: it is not the same as none. */
  load(radioKey: string): Promise<PersistedState | null>;
  save(radioKey: string, state: PersistedState): Promise<void>;
}

export interface SessionOptions {
  appName?: string;
  storage?: SessionStorage;
  /** Overrides the clock, for tests. Returns ms. */
  now?: () => number;
  /** How long to wait for a remote node, from the time worked out for its answer; for tests. */
  replyWaitMs?: (estimateMs: number) => number;
  trace?: ConstructorParameters<typeof MeshCoreClient>[1] extends infer O ? (O extends { trace?: infer T } ? T : never) : never;
  /** How long to wait for a trace to come back, from the time worked out for it; for tests. */
  traceWaitMs?: (estimateMs: number) => number;
  /** How long a neighbour search waits for the neighbours' answers, from the time worked out for it; for tests. */
  searchWaitMs?: (estimateMs: number) => number;
  /** How long to wait before giving a trace again to a radio that had no room for it; for tests. */
  busyWaitMs?: number;
  /** Minutes this device's clock is ahead of UTC; for tests. */
  zoneOffsetMin?: () => number;
  /** The pause between writes to the radio's flash while a copy is written back (`restoreRadio`); for tests. */
  writeGapMs?: number;
  /** Overrides for the MCRS v2 `peerData` queue, backoff, flood-cooldown and airtime guard. */
  peerData?: Partial<PeerDataPolicy>;
}

/** The radio's own settings as a copy of it carries them; each one left out stays as the radio has it. */
export interface RadioSettings {
  radio?: RadioParams;
  txPower?: number;
  location?: { lat: number; lon: number };
  other?: OtherParams;
  tuning?: { rxDelayBase: number; airtimeFactor: number };
  autoAdd?: { config: number; maxHops: number };
  pathHashMode?: number;
  /** The region it floods under, null for none. */
  region?: string | null;
  blePin?: number;
}

/** What `restoreRadio` writes onto the radio. */
export interface RadioCopy {
  privateKey?: Uint8Array;
  name?: string;
  settings?: RadioSettings;
  /** Each goes into its own slot while that is free. */
  channels?: ChannelRecord[];
  /** In the order they should go: the radio may fill up before the last. */
  contacts?: ContactRecord[];
}

export type RestoreStep = "key" | "settings" | "channels" | "contacts" | "reboot";

export interface RestoreProgress {
  step: RestoreStep;
  done: number;
  total: number;
}

export type RestoreResult =
  | {
      ok: true;
      /** The radio was rebooted to take its key or PIN; the link comes back to it. */
      rebooted: boolean;
      /** The settings the radio refused, by their name in `RadioSettings`. */
      failed: (keyof RadioSettings)[];
      /** Where each channel of the copy is now, by the slot it had in the copy; one left out for want of a slot is not here. */
      slots: Record<number, number>;
      /** Contacts written, and whether the radio filled up before the last. */
      contacts: number;
      full: boolean;
    }
  /** The firmware does not take a key; nothing else was written. */
  | { ok: false; reason: "keyRefused" };

/** The radio's Wi-Fi, as its console tells it (MeshCore 1.18). */
export interface RadioWifi {
  /** The network it joins; null when none is set. */
  ssid: string | null;
  /** Whether it starts Wi-Fi at all. */
  enabled: boolean;
  /** Whether it is on the network now. */
  connected: boolean;
  /** Its address on the network while connected. */
  ip: string | null;
  /** Written since the radio last started: what is shown takes effect at its next start. */
  pending: boolean;
}

/** A sensor asked to send its readings by itself when they move (MeshCore 1.18). */
export interface PushWatch {
  /** What the sensor sends them under, chosen here. */
  tag: number;
  thresholds: PushThreshold[];
  /** `asking` until it answers; `on` while it sends; `refused` when it said 0 (no region); `silent` when it said nothing. */
  state: "asking" | "on" | "refused" | "silent";
  /** When it stops sending unless asked again, ms; null until it agreed. */
  until: number | null;
  /** The region it sends under, as it said. */
  region: string | null;
  /** When it was last asked, ms. */
  askedAt: number;
}

/** A sensor said it will not send by itself: it has no region to send under. */
export class PushRefusedError extends Error {
  constructor() {
    super("the sensor has no region to send its readings under");
    this.name = "PushRefusedError";
  }
}

/** A sensor is asked again this long before it would stop sending, and not more often than `PUSH_RETRY_MS`. */
const PUSH_RENEW_MS = 2 * 3600 * 1000;
const PUSH_RETRY_MS = 30 * 60 * 1000;

/** The longest network name and password the firmware keeps (`wifi_ssid[33]`, `wifi_pwd[64]`). */
export const WIFI_SSID_MAX = 32;
export const WIFI_PASSWORD_MAX = 63;

/** The whole hours a radio's `tz.offset` takes for a zone so many minutes ahead of UTC: cut toward zero, −12 to +14. */
export function timeZoneHours(offsetMin: number): number {
  return Math.min(14, Math.max(-12, Math.trunc(offsetMin / 60)));
}

/** One trace that came back. */
export interface TraceResult {
  /** From the radio saying it sent the trace to the trace coming back, ms. */
  rttMs: number;
  /** The SNR at each node along the path, out and back, then ours of the last hop, dB. */
  snrs: number[];
}

/** What a path discovery found: the way to the node, and the way its answer came back. */
export interface PathFound {
  /** The relays from this radio to the node, first relay first, as hex hashes; none when heard direct. */
  out: string[];
  /** The relays its answer came back through, nearest to it first. */
  back: string[];
  /** Whether the route the radio held before was another one. */
  changed: boolean;
  /** Whether the way found is now the route: not while a flood is pinned, nor over a route set by hand. */
  kept: boolean;
}

/** A node in direct range that answered "who hears me". */
export interface DiscoverReply {
  /** Its whole key; only the hex it sent, when it sent a prefix. */
  key: string;
  /** Whether it is among the contacts. */
  known: boolean;
  /** Its `AdvType`. */
  type: number;
  /** How well it heard this radio, dB. */
  heardUs: number;
  /** How well this radio heard its answer, dB. */
  heardThem: number;
  rssi: number;
  /** Local clock, ms. */
  at: number;
}

/** What the repeaters in direct range said of their regions. */
export interface RegionSurvey {
  /** How many of them were asked. */
  asked: number;
  answered: number;
  /** Each region and how many carry it, the most carried first; `UNSCOPED` for floods without one. */
  regions: { name: string; repeaters: number }[];
}

/** How far `askRegions` has got: listening for the repeaters around, then asking them one by one. */
export type RegionSurveyStep = { step: "listening"; ms: number } | { step: "asking"; done: number; total: number };

/** What a repeater's neighbour search found. */
export interface NeighbourSearch {
  /** The list read after the neighbours had time to answer, newest first. */
  list: NeighbourList;
  /** The prefixes of the neighbours in `list` that answered. */
  answered: string[];
  /**
   * Those of them the list did not hold before. Null when that cannot be
   * told: the list had not been read, or only part of it, and more answered
   * from outside that part than it grew by.
   */
  fresh: string[] | null;
}

/** What a repeater's list of neighbours held once it was reset and they were called again. */
export interface NeighbourReset extends NeighbourSearch {
  /** The neighbours the list held before that did not answer; null when that cannot be told. */
  gone: number | null;
  /** False when the firmware forgot them but cannot call them (before 1.14): they come back with their adverts. */
  called: boolean;
}

/** One battery reading kept for a node's week, or the mean of those taken within ten minutes. */
export interface BatterySample {
  at: number;
  mv: number;
  /** How many readings the mean is of; one when absent. */
  n?: number;
}

/** One reading kept for a node's day, in the reading's own unit: volts, amperes. */
export interface ReadingSample {
  at: number;
  value: number;
}

/** One of a node's lines kept on this device: its battery, a repeater's noise, or a channel's voltage or current ("2:voltage"). */
export type ReadingLine = "battery" | "noise" | `${number}:voltage` | `${number}:current`;

/** What `restartLine` or `clearReadings` took from a node's readings, the lists as they were, for `restoreReadings`. */
export interface KeptReadings {
  key: string;
  battery?: BatterySample[];
  status?: StatusSample[];
  readings?: Record<string, ReadingSample[]>;
}

/** What the radio says about itself: its battery and how long it has been up. */
export interface CoreStats {
  batteryMv: number;
  uptimeSecs: number;
  /** Packets waiting to go out, of the sixteen a companion has for everything. */
  queueLen: number;
  /** What went wrong since it booted: `ERR_EVENT_*` in the firmware's Dispatcher.h. */
  errFlags: number;
  /** Local clock, ms. */
  at: number;
}

/** What the radio says about its own receiver. */
export interface RadioStats {
  /** dBm. */
  noiseFloor: number;
  lastRssi: number;
  lastSnr: number;
  /** Seconds on the air since it booted, sending and receiving. */
  txAirSecs: number;
  rxAirSecs: number;
  /** Local clock, ms. */
  at: number;
}

/** A packet the radio received, whoever it was for. */
export interface HeardPacket {
  /** Local clock, ms. */
  at: number;
  snr: number;
  rssi: number;
  /** The whole packet as it was on the air, bytes. */
  size: number;
  /** Null when the bytes are not a packet. */
  packet: RawPacket | null;
}

export function contactConversation(key: string): string {
  return `c:${key}`;
}

/** A message in a chat with one node, a person or a room, which acknowledges it; not one on a channel. */
export function isDirect(message: Pick<MessageRecord, "conversation">): boolean {
  return message.conversation.startsWith("c:");
}

export function channelConversation(index: number): string {
  return `ch:${index}`;
}

/**
 * The chat of messages sent without a key. A radio sends with the all-zero
 * key of an empty slot when somebody writes in a channel it no longer has,
 * and every radio with a free slot takes such a message in, since the
 * firmware matches empty slots too (`BaseChatMesh::searchChannelsByHash`).
 * Each radio names its own first free slot, so they all go to this one chat.
 */
export const KEYLESS_INDEX = -1;
export const KEYLESS_CONVERSATION = channelConversation(KEYLESS_INDEX);

/** A slot that holds no channel: no name and the all-zero key. */
function isEmptySlot(name: string, secret: string): boolean {
  return name === "" && /^0+$/.test(secret);
}

export function parseConversation(id: string): { kind: "contact"; key: string } | { kind: "channel"; index: number } | { kind: "prefix"; prefix: string } {
  if (id.startsWith("c:")) return { kind: "contact", key: id.slice(2) };
  if (id.startsWith("ch:")) return { kind: "channel", index: Number(id.slice(3)) };
  if (id.startsWith("p:")) return { kind: "prefix", prefix: id.slice(2) };
  throw new Error(`not a conversation id: ${id}`);
}

/** `<sender>: <text>`, as the firmware writes a channel message. */
export function splitChannelText(text: string): { sender: string | null; text: string } {
  const at = text.indexOf(": ");
  if (at <= 0) return { sender: null, text };
  return { sender: text.slice(0, at), text: text.slice(at + 2) };
}

export function isFavourite(contact: ContactRecord): boolean {
  return (contact.flags & ContactFlag.Favourite) !== 0;
}

/** The three bits that let a contact read what the radio opens to trusted contacts only. */
const TRUSTED = ContactFlag.TelemetryBase | ContactFlag.TelemetryLocation | ContactFlag.TelemetryEnvironment;

/**
 * Whether a contact may read what the radio opens to trusted contacts. Another
 * app may have set only some of the three bits; any one of them counts.
 */
export function isTrusted(contact: ContactRecord): boolean {
  return (contact.flags & TRUSTED) !== 0;
}

/** Whether this radio runs the console commands the contact sends over the air (MeshCore 1.18). */
export function canControl(contact: ContactRecord): boolean {
  return (contact.flags & ContactFlag.RemoteCli) !== 0;
}

export function contactHops(contact: ContactRecord): number | null {
  return contact.outPathLen === 0xff ? null : contact.outPathLen & 63;
}

/**
 * What the radio's firmware can do with regions, by its protocol version:
 * flood once under a region (8), keep a region of its own (11, firmware 1.15),
 * flood once under none whatever it keeps (12), and send a request to a node
 * that is not a contact (13), as when it asks a repeater for its regions.
 */
export function regionSupport(device: DeviceInfo | null): { channel: boolean; radio: boolean; unscoped: boolean; strangers: boolean } {
  const code = device?.firmwareVerCode ?? 0;
  return { channel: code >= 8, radio: code >= 11, unscoped: code >= 12, strangers: code >= 13 };
}

/** The hashes of a path as the firmware writes one: the low six bits of `pathLen` count them, the top two size them. */
export function pathHashes(pathLen: number, path: Uint8Array | string): string[] {
  const hex = typeof path === "string" ? path : toHex(path);
  const size = ((pathLen >> 6) + 1) * 2;
  const hashes: string[] = [];
  for (let i = 0; i < (pathLen & 63); i++) hashes.push(hex.slice(i * size, (i + 1) * size));
  return hashes;
}

/** The length byte and path the radio holds for a route of these hashes, which are all of one size. */
export function pathOf(hashes: string[]): { outPathLen: number; outPath: string } {
  const size = hashes[0] ? hashes[0].length / 2 : 1;
  // Kept at the radio's full width, as it hands contacts back.
  return { outPathLen: hashes.length | ((size - 1) << 6), outPath: hashes.join("").padEnd(128, "0") };
}

/** A route as one string, so two can be compared: its length byte and the hashes it holds. */
export function routeKey(outPathLen: number, outPath: string): string {
  if (outPathLen === 0xff) return "none";
  if ((outPathLen & 63) === 0) return "0:";
  return `${outPathLen}:${outPath.slice(0, pathByteLength(outPathLen) * 2)}`;
}

/**
 * A trace that went out through `relays` nodes and came back the same way,
 * leg by leg from this radio outwards: the SNR at the far end of each leg
 * going out, and at the near end coming back.
 */
export function traceLegs(snrs: number[], relays: number): [out: number, back: number][] {
  const legs: [number, number][] = [];
  for (let j = 0; j < relays; j++) {
    const out = snrs[j];
    const back = snrs[2 * relays - 1 - j];
    if (out === undefined || back === undefined) break;
    legs.push([out, back]);
  }
  return legs;
}

function randomU32(): number {
  const c = globalThis.crypto;
  if (c && typeof c.getRandomValues === "function") return c.getRandomValues(new Uint32Array(1))[0]!;
  return Math.floor(Math.random() * 0x1_0000_0000) >>> 0;
}

/** The relays of the route the radio holds for a contact, as hex hashes, first relay first; null with none. */
export function contactRoute(contact: Pick<ContactRecord, "outPathLen" | "outPath">): string[] | null {
  if (contact.outPathLen === 0xff) return null;
  const count = contact.outPathLen & 63;
  const size = ((contact.outPathLen >> 6) + 1) * 2;
  const hashes: string[] = [];
  for (let i = 0; i < count; i++) hashes.push(contact.outPath.slice(i * size, (i + 1) * size));
  return hashes;
}

/** The contacts one writes to, whose routes the time limit governs unless it is asked to govern all: chats and rooms. */
export function isConversationType(type: number): boolean {
  return type === AdvType.Chat || type === AdvType.Room;
}

export function contactTypeName(type: number): string {
  switch (type) {
    case AdvType.Chat:
      return "chat";
    case AdvType.Repeater:
      return "repeater";
    case AdvType.Room:
      return "room";
    case AdvType.Sensor:
      return "sensor";
    default:
      return "unknown";
  }
}

export function isNodeType(type: number): boolean {
  return type === AdvType.Repeater || type === AdvType.Room || type === AdvType.Sensor;
}

export function aclRoleName(role: number): string {
  switch (role & 3) {
    case AclRole.Admin:
      return "admin";
    case AclRole.ReadWrite:
      return "read-write";
    case AclRole.ReadOnly:
      return "read-only";
    default:
      return "guest";
  }
}

/** Nothing came back from a remote node within the time the radio said it would take. */
export class NoReplyError extends Error {
  constructor(label: string, ms: number) {
    super(`${label}: no reply in ${Math.round(ms / 1000)} s`);
    this.name = "NoReplyError";
  }
}

/** What `resync` asks the radio for, in the order it asks. */
export const RESYNC_STEPS = ["device", "self", "clock", "contacts", "channels", "autoAdd", "messages", "battery"] as const;
export type ResyncStep = (typeof RESYNC_STEPS)[number];

/** What a resync brought that was not here before it. */
export interface ResyncSummary {
  contacts: number;
  messages: number;
}

/** A resync stopped at `step`. */
export class ResyncError extends Error {
  constructor(readonly step: ResyncStep, message: string) {
    super(message);
    this.name = "ResyncError";
  }
}

/** A node answered a console command with an error of its own. */
export class NodeCommandError extends Error {
  constructor(readonly reply: string) {
    super(reply);
    this.name = "NodeCommandError";
  }
}

/** A node refused `clock sync` because its clock runs ahead of ours: it moves its clock only forward. */
export class ClockAheadError extends NodeCommandError {
  constructor(reply: string) {
    super(reply);
    this.name = "ClockAheadError";
  }
}

/**
 * Replies that mean the node refused: `Err - bad params`, `Error, …`,
 * `Unknown command`, `unknown config: key`, `??: key`, `Board not supported`.
 */
export function isCliError(reply: string): boolean {
  const text = reply.trim();
  return /^(err\b|error|unknown|\?\?)/i.test(text) || /\bnot supported$/i.test(text);
}

/** The value of a `get` reply, which the node writes as `> value`. */
export function cliValue(reply: string): string | null {
  const trimmed = reply.replace(/\s+$/, "");
  return trimmed.startsWith("> ") ? trimmed.slice(2) : trimmed === ">" ? "" : null;
}

/**
 * When a route the radio learned while nobody was listening came to be: the
 * contact's `lastMod`, if it is a time at all, and now otherwise, so a route
 * of unknown age is not dropped the moment it is seen.
 */
function guessPathSince(lastMod: number, now: number): number {
  const at = lastMod * 1000;
  return at > now - 7 * 24 * 3600 * 1000 && at <= now ? at : now;
}

/** The part of the state that is kept per radio. */
function historyOf(state: SessionState): PersistedState {
  const { contacts, contactsCursor, removed, channels, chatKeys, messages, unread, logins, statusHistory, batteryHistory, readingHistory, routing, consoles, channelRegions, pushes } = state;
  return { contacts, contactsCursor, removed, channels, chatKeys, messages, unread, logins, statusHistory, batteryHistory, readingHistory, routing, consoles, channelRegions, pushes };
}

/** Each key's list, the stored one first, then what came after it. */
function joinLists<T>(stored: Record<string, T[]> | undefined, later: Record<string, T[]> | undefined): Record<string, T[]> {
  const joined: Record<string, T[]> = { ...stored };
  for (const [key, list] of Object.entries(later ?? {})) joined[key] = [...(joined[key] ?? []), ...list];
  return joined;
}

/**
 * A stored history with what came in while it could not be read (`later`, gathered from an empty
 * start): the messages it lacks, the radio's contacts and channels as read since, the unread counts
 * of both, the readings and console lines after the stored ones.
 */
function mergeReactions(
  stored: readonly MessageReaction[] | undefined,
  later: readonly MessageReaction[] | undefined,
): MessageReaction[] | undefined {
  if (!later?.length) return stored ? [...stored] : undefined;
  if (!stored?.length) return [...later];
  const merged = [...stored];
  for (const r of later) {
    const idx = merged.findIndex((existing) => existing.by === r.by);
    if (idx < 0) {
      merged.push(r);
    } else if (r.at >= merged[idx]!.at) {
      merged[idx] = r;
    }
  }
  return merged;
}

export function mergeHistory(stored: PersistedState, later: PersistedState): PersistedState {
  const same = (m: MessageRecord) => [m.conversation, m.direction, m.timestamp, m.senderPrefix, m.text].join("\n");
  const byId = new Map<string, number>();
  const bySame = new Map<string, number>();
  const base = stored.messages.map((m, i) => {
    byId.set(m.id, i);
    bySame.set(same(m), i);
    return m;
  });
  const added: MessageRecord[] = [];
  let updated = false;
  for (const m of later.messages) {
    const idx = byId.get(m.id) ?? bySame.get(same(m));
    if (idx === undefined) {
      added.push(m);
    } else if (m.reactions?.length) {
      const existing = base[idx]!;
      const reactions = mergeReactions(existing.reactions, m.reactions);
      if (reactions) {
        base[idx] = { ...existing, reactions };
        updated = true;
      }
    }
  }
  const messages = added.length ? [...base, ...added].sort((a, b) => a.receivedAt - b.receivedAt) : updated ? base : stored.messages;

  const contacts = { ...stored.contacts };
  for (const [key, fresh] of Object.entries(later.contacts)) {
    const old = contacts[key];
    if (!old) {
      contacts[key] = fresh;
      continue;
    }
    // Read from an empty start, the radio's record knows nothing of when the node was heard or how old its route is.
    const sameRoute = old.outPathLen === fresh.outPathLen && old.outPath === fresh.outPath;
    contacts[key] = {
      ...fresh,
      lastHeardAt: Math.max(old.lastHeardAt ?? 0, fresh.lastHeardAt ?? 0) || null,
      pathSince: sameRoute && old.pathSince !== null ? old.pathSince : fresh.pathSince,
    };
  }
  const removed = { ...stored.removed, ...later.removed };
  for (const [key, contact] of Object.entries(contacts)) if (!contact.unsaved) delete removed[key];

  const unread = { ...stored.unread };
  for (const [conversation, count] of Object.entries(later.unread)) unread[conversation] = (unread[conversation] ?? 0) + count;

  const readingHistory: Record<string, Record<string, ReadingSample[]>> = { ...stored.readingHistory };
  for (const [key, readings] of Object.entries(later.readingHistory ?? {})) readingHistory[key] = joinLists(readingHistory[key], readings);

  return {
    contacts,
    contactsCursor: Math.max(stored.contactsCursor, later.contactsCursor),
    removed,
    channels: later.channels.length ? later.channels : stored.channels,
    chatKeys: { ...stored.chatKeys, ...later.chatKeys },
    messages,
    unread,
    logins: { ...stored.logins, ...later.logins },
    statusHistory: joinLists(stored.statusHistory, later.statusHistory),
    batteryHistory: joinLists(stored.batteryHistory, later.batteryHistory),
    readingHistory,
    ...(stored.routing ? { routing: stored.routing } : later.routing ? { routing: later.routing } : {}),
    consoles: joinLists(stored.consoles, later.consoles),
    channelRegions: { ...stored.channelRegions, ...later.channelRegions },
    pushes: { ...stored.pushes, ...later.pushes },
  };
}

/**
 * The consoles as they were kept. A command that was still in the queue or on the air when the
 * app closed will hear nothing now: it shows as gone unanswered, and can be sent again.
 */
function restoredConsoles(kept: Record<string, ConsoleEntry[]> | undefined): Record<string, ConsoleEntry[]> {
  const consoles: Record<string, ConsoleEntry[]> = {};
  for (const [key, list] of Object.entries(kept ?? {})) {
    consoles[key] = list.map((e) => (e.status === "queued" || e.status === "waiting" ? { ...e, status: "timeout" } : e));
  }
  return consoles;
}

/** How long a removed contact is kept to be put back. */
const REMOVED_KEEP_MS = 90 * 24 * 3600 * 1000;

/** How long a node the radio did not keep stays in the list after it was last heard. */
export const UNSAVED_KEEP_MS = 7 * 24 * 3600 * 1000;

/** A contact as the radio holds it, without what only this app knows. */
function saved(record: ContactRecord): ContactRecord {
  const { unsaved: _omit, ...rest } = record;
  return rest;
}

/**
 * `previous` is what was known of the contact: its route's age carries over
 * while the route is the same. `learnedAt` is set when the radio has just said
 * it learned this route.
 */
function toRecord(contact: Contact, lastHeardAt: number | null, previous: ContactRecord | undefined, now: number, learnedAt?: number): ContactRecord {
  const key = toHex(contact.publicKey);
  const outPath = toHex(contact.outPath);
  let pathSince: number | null = null;
  if (contact.outPathLen !== 0xff) {
    const same = previous !== undefined && previous.outPathLen === contact.outPathLen && previous.outPath === outPath && previous.pathSince !== null;
    pathSince = learnedAt ?? (same ? previous.pathSince : guessPathSince(contact.lastMod, now));
  }
  return {
    key,
    prefix: key.slice(0, PUB_KEY_PREFIX_SIZE * 2),
    type: contact.type,
    flags: contact.flags,
    outPathLen: contact.outPathLen,
    outPath,
    name: contact.name,
    lastAdvert: contact.lastAdvert,
    lat: contact.lat,
    lon: contact.lon,
    lastMod: contact.lastMod,
    lastHeardAt,
    pathSince,
  };
}

const LOG_LIMIT = 400;

/**
 * Pauses before a history that could not be read is read again, ms; the last one over and over.
 * A phone's web view can lose its database for a while, and an app restarted then found it whole.
 */
const HISTORY_RETRY_MS = [2_000, 5_000, 15_000, 60_000, 300_000];

/** How long a history may take to read before it counts as unreadable: a database can hang rather than fail. */
const HISTORY_READ_MS = 20_000;

let idCounter = 0;
function newId(now: number): string {
  const c = globalThis.crypto;
  if (c && typeof c.randomUUID === "function") return c.randomUUID();
  idCounter += 1;
  return `${now.toString(36)}-${idCounter.toString(36)}`;
}

const EMPTY: SessionState = {
  status: "idle",
  link: null,
  device: null,
  mcrs: null,
  self: null,
  contacts: {},
  contactsCursor: 0,
  removed: {},
  autoAdd: null,
  repeatFreqs: null,
  region: null,
  channelRegions: {},
  contactsFull: false,
  removing: null,
  channels: [],
  chatKeys: {},
  messages: [],
  unread: {},
  battery: null,
  tuning: null,
  logins: {},
  telemetry: {},
  statuses: {},
  statusHistory: {},
  batteryHistory: {},
  readingHistory: {},
  neighbours: {},
  accessLists: {},
  ownerInfo: {},
  nodeMcrs: {},
  series: {},
  nodeSettings: {},
  consoles: {},
  remote: { active: null, queued: [] },
  routing: { resetAfterMin: null, contacts: {} },
  log: [],
  error: null,
  syncing: false,
  connectStep: null,
  sharedAt: null,
  peer: null,
  wifi: null,
  companionAlerts: null,
  pushes: {},
};

/** How long after sending a channel message its echoes are still looked for. */
const ECHO_WINDOW_MS = 15 * 60 * 1000;

/**
 * How long a channel message waits for a repeater to send it on before it is
 * called unheard. A repeater holds a packet for a random moment before it
 * goes on, so the first echo is usually back within a few seconds; this leaves
 * room for that wait plus the airtime of a couple of hops.
 */
const SILENCE_MS = 20 * 1000;

/**
 * The gaps before each send of a retry loop. The first goes at once, and the
 * gaps grow: the air is shared, and a repeater that is down stays down for a
 * while. Each is jittered, so two radios with the same trouble do not fall
 * into step.
 */
const RETRY_LADDER_MS = [0, 45_000, 120_000, 300_000, 720_000];

/**
 * The gaps after each try of a direct message before the next, by the number
 * of tries made, counted from when the last went out; a try also waits out its
 * acknowledgement. The second goes as soon as the first is given up on, and by
 * flood: a route that broke is the likeliest reason. Then the gaps grow as on a
 * channel, since a node out of reach stays out of reach for a while and every
 * flood takes the whole mesh's air. Past the end the last gap repeats.
 */
const DIRECT_LADDER_MS = [0, 0, 45_000, 120_000, 300_000, 720_000];

/**
 * How long after one of ours went (s) the other app sharing the radio may send
 * the same text again as a retry of it. Its retry loop is done in under half an
 * hour; the same words later on are a new message.
 */
const MIRRORED_RETRY_S = 60 * 60;

/** How often messages with a retry plan are checked against their next send. */
const RETRY_SWEEP_MS = 5 * 1000;

/** How often learned routes are checked against their time limit while connected. */
const ROUTE_SWEEP_MS = 30 * 1000;

/** How long a packet the radio overheard is kept, to find the copies of a message that arrives after it. */
const HEARD_WINDOW_MS = 30 * 1000;
const HEARD_LIMIT = 64;

/** How often a node's adverts heard on the air move its last-heard time: each would be a write of the contacts. */
const ADVERT_HEARD_GAP_MS = 60 * 1000;

/** How long after an incoming message later copies of it are still looked for. */
const IN_ECHO_WINDOW_MS = 60 * 1000;

/** How far back a direct message's packet may have been heard before the radio handed the message up. */
const DM_MATCH_MS = 15 * 1000;

/**
 * A radio with no packet free for a send refuses it as "table full": a
 * companion has sixteen for everything, and they run out while a busy air or
 * packets it passes on keep them queued. Nothing went out, so a trace is given
 * again after a pause, this many times at most.
 */
const BUSY_TRIES = 2;
const BUSY_WAIT_MS = 2_500;

/**
 * The pause between two writes to the radio's flash while a copy is written
 * back: a XIAO C6 fell over once when about ten settings came back to back.
 */
const WRITE_GAP_MS = 250;

/** How often at most the radio's state goes in the log after a refusal, ms. */
const RADIO_NOTE_MS = 60_000;

/** How far back status answers are kept, and at most how many a node. */
/** The telemetry channel a node reports itself on: its battery, its board, its GPS (TELEM_CHANNEL_SELF). */
const TELEMETRY_SELF_CHANNEL = 1;
const HISTORY_MS = 7 * 24 * 3600 * 1000;
const HISTORY_LIMIT = 600;
/** Readings closer together than this keep one sample, the latest value at the first one's time. */
const SAMPLE_SPACING_MS = 10 * 60 * 1000;
/** How far back a power monitor's readings are kept: a day, to show how they swing through it (#55). */
const READINGS_MS = 24 * 3600 * 1000;

/** A sample onto the end of a series, taking the place of the last one when they are too close. */
function spaced<T extends { at: number }>(kept: T[], sample: T): T[] {
  const last = kept.at(-1);
  return last && sample.at - last.at < SAMPLE_SPACING_MS ? [...kept.slice(0, -1), { ...sample, at: last.at }] : [...kept, sample];
}

/** A status sample without one of its readings; null when it has none left. */
function stripped(sample: StatusSample, field: "batteryMv" | "noiseFloor"): StatusSample | null {
  const copy = { ...sample };
  delete copy[field];
  return copy.batteryMv === undefined && copy.noiseFloor === undefined ? null : copy;
}

/**
 * Stored readings as a history is read back. Samples past their window go: a series was trimmed
 * only as the node's next reading came, so the lines of a node that went quiet stayed for ever.
 * So do battery readings of nothing, kept before they were left out. A status list stays even
 * when it is empty, as it says the node is one of the reader's own.
 */
function freshReadings(persisted: PersistedState | null, now: number): Pick<SessionState, "statusHistory" | "batteryHistory" | "readingHistory"> {
  const statusHistory: Record<string, StatusSample[]> = {};
  for (const [key, list] of Object.entries(persisted?.statusHistory ?? {}))
    statusHistory[key] = list.filter((s) => now - s.at < HISTORY_MS).flatMap((s) => (s.batteryMv === undefined || s.batteryMv > 0 ? [s] : (stripped(s, "batteryMv") ?? [])));
  const batteryHistory: Record<string, BatterySample[]> = {};
  for (const [key, list] of Object.entries(persisted?.batteryHistory ?? {})) {
    const kept = list.filter((s) => now - s.at < HISTORY_MS && s.mv > 0);
    if (kept.length) batteryHistory[key] = kept;
  }
  const readingHistory: Record<string, Record<string, ReadingSample[]>> = {};
  for (const [key, record] of Object.entries(persisted?.readingHistory ?? {})) {
    const series: Record<string, ReadingSample[]> = {};
    for (const [id, list] of Object.entries(record)) {
      const kept = list.filter((s) => now - s.at < READINGS_MS);
      if (kept.length) series[id] = kept;
    }
    if (Object.keys(series).length) readingHistory[key] = series;
  }
  return { statusHistory, batteryHistory, readingHistory };
}

/** The last this many console lines a node are kept. */
const CONSOLE_LIMIT = 200;

/** What a remote node's reply is matched by. */
type RemoteEvent =
  | { kind: "login"; prefix: string; ok: boolean }
  | { kind: "status"; prefix: string }
  | { kind: "telemetry"; prefix: string; readings: LppReading[] }
  | { kind: "binary"; tag: number; data: Uint8Array }
  | { kind: "path"; prefix: string; outPathLen: number; outPath: string; inPathLen: number; inPath: string }
  | { kind: "cli"; prefix: string; tag: string | null; text: string; stamp: number };

interface RemoteJob {
  info: RemoteJobInfo;
  /** Sends the request; the radio answers with the tag and how long the reply may take. */
  start: (client: MeshCoreClient) => Promise<TextSendResult>;
  /** Whether this event is the reply, given what the radio said when it sent the request. */
  answers: (event: RemoteEvent, sent: TextSendResult | null) => boolean;
  /** What the request and its answer carry, for how long the answer should take. */
  size: ReplySize;
  /** Asked and answered zero hop (`RemoteOptions.nearby`). */
  nearby: boolean;
  /** Takes an answer that comes after the wait for it ran out. */
  late: ((event: RemoteEvent) => void) | null;
  /** What the radio said of the send, once it has. */
  sent: TextSendResult | null;
  /** Events that arrived before the radio had confirmed the send. */
  early: RemoteEvent[];
  timer: ReturnType<typeof setTimeout> | null;
  resolve: (event: RemoteEvent) => void;
  reject: (error: Error) => void;
}

interface RemoteOptions {
  size?: ReplySize;
  late?: (event: RemoteEvent) => void;
  onStart?: () => void;
  /** The node is in direct range and is asked zero hop, and answers so. */
  nearby?: boolean;
}

/**
 * What requests and their answers carry (`replyBudgetMs`). A request is 13
 * bytes sealed: its stamp, its type and eight more. A node holds an answer
 * 300 ms before it sends it, and a console reply 600 (`simple_repeater`).
 */
const ANSWER_HOLD_MS = 300;
const CONSOLE_HOLD_MS = 600;
const REQUEST_BYTES = sealedBytes(13);
const REPLY_SIZE = {
  // A sign-in carries this radio's whole key before the sealed stamp and password.
  login: { askBytes: 1 + 32 + 2 + 32, answerBytes: 13, holdMs: ANSWER_HOLD_MS },
  // The tag and a repeater's 56 bytes of counters.
  status: { askBytes: REQUEST_BYTES, answerBytes: 60, holdMs: ANSWER_HOLD_MS },
  // The tag and the readings in Cayenne LPP, a few bytes each.
  telemetry: { askBytes: REQUEST_BYTES, answerBytes: 64, holdMs: ANSWER_HOLD_MS },
  // A discovery asks for the battery reading alone.
  path: { askBytes: REQUEST_BYTES, answerBytes: 16, holdMs: ANSWER_HOLD_MS },
} as const;
// A page of a list: ten neighbours of eleven bytes, the access list or a sensor's series.
const BINARY_ANSWER_BYTES = 120;
// A repeater's clock and a few region names.
const REGION_ANSWER_BYTES = 48;
/** How long `askRegions` listens for the repeaters around, and how many of them it asks. */
const REGION_LISTEN_MS = 10_000;
const REGION_ASK_MAX = 6;
// Most console replies are a line; some run to a few.
const CONSOLE_ANSWER_BYTES = 100;

/** How far a flood is reckoned to go for an answer: as far as the farthest route this radio holds, within these. */
const FLOOD_REACH_MIN = 4;
const FLOOD_REACH_MAX = 8;

/** How long an answer that missed its wait is still taken. */
const LATE_ANSWER_MS = 60_000;
/** How long reading a chat must stop before the other app sharing the radio hears of it. */
const MARK_DELAY_MS = 500;
/** How long repeater echoes settle before being sent as one peer entry to the other app. */
const ECHO_SHARE_DELAY_MS = 1500;
/** How long a read mark or peer meta entry waits for the message it names. */
const PENDING_MARK_MS = 60 * 60 * 1000;
/** Upper bound on unmatched peer echo / delivery entries kept in memory. */
const PENDING_META_LIMIT = 256;

/** How long to wait for a remote node: the longer of the radio's estimate with room to spare and the time worked out for the answer, but not forever. */
function replyWaitMs(estimateMs: number, holdMs: number, budgetMs: number): number {
  return Math.min(60_000, Math.max(6_000, estimateMs * 1.25 + 1_500 + holdMs, budgetMs));
}

export class MeshSession {
  private state: SessionState = EMPTY;
  private listeners = new Set<() => void>();
  private discoveredListeners = new Set<(contact: ContactRecord) => void>();
  private receivedListeners = new Set<(message: MessageRecord) => void>();
  private mcspPushListeners = new Set<(push: McepMcspPush) => void>();
  private client: MeshCoreClient | null = null;
  private readonly appName: string;
  private storage: SessionStorage | null;
  private readonly now: () => number;
  private readonly replyWait: (estimateMs: number) => number;
  private readonly trace: SessionOptions["trace"];
  private saveTimer: ReturnType<typeof setTimeout> | null = null;
  private saveChain: Promise<void> = Promise.resolve();
  private wifiPendingRadioKey: string | null = null;
  private wifiPendingSinceMs: number | null = null;
  private wifiPendingUptime: { atMs: number; uptimeSecs: number } | null = null;
  private wifiPendingDisconnected = false;
  /** The radio whose stored history could not be read at connect: nothing is written over it until it can be. */
  private unreadHistory: string | null = null;
  /** The next read of a history that could not be read, and how many reads failed in a row. */
  private historyRetry: ReturnType<typeof setTimeout> | null = null;
  private historyTries = 0;
  private historyReading = false;
  /**
   * The history of the radio last connected, kept through failed attempts to connect again.
   * `unread`: its stored history could not be read, so this is only what came in since.
   */
  private held: { key: string; history: PersistedState; unread: boolean } | null = null;
  private syncQueued = false;
  private readonly zoneOffsetMin: () => number;
  /** Messages read out of another app's answers, one after another. */
  private strayReceived: Promise<void> = Promise.resolve();
  private contactsRefreshQueued = false;
  /**
   * The radio whose contacts this app knows already, stored or read whole once. Only against them
   * is a contact new: with none (a first connect, a history that could not be read), the radio's
   * whole list would be told as news, a notice for every node it holds.
   */
  private contactsKnown: string | null = null;
  private pendingAdvertHeard = new Map<string, number>();
  private focused: string | null = null;
  /** Messages the reader keeps out of sight, from a sender they blocked (`setHidden`). */
  private hidden: (message: MessageRecord) => boolean = () => false;
  /** Reactions from a blocked sender (`setHidden`): they never mark a chat unread. */
  private hiddenReaction: (conversation: string, by: string) => boolean = () => false;
  private readonly radioTexts = new Map<string, RadioText>();
  // Each link has its own sequence. A phone and a desktop may send in the same millisecond.
  private nextRadioToken = Math.floor(Math.random() * 0x80000000);
  private channelsChecked = false;
  private relayVersion: number | null = null;
  private ackTimers = new Map<string, ReturnType<typeof setTimeout>>();
  /** Reactions to messages not here yet: a mesh does not keep order, and the message may come next. */
  private pendingReactions: PendingReaction[] = [];
  /** Messages' hashes, by id and stamp: a reaction is matched by working them out. */
  private hashes = new Map<string, string>();
  /** Our reactions' packets as a repeater would send them on, hex, to the message and emoji, and the paths heard so far. */
  private reactionWatch = new Map<string, { id: string; emoji: string; at: number; paths: string[] }>();
  /** Our reactions waiting to hear a repeater send them on, by message id. */
  private reactionTimers = new Map<string, ReturnType<typeof setTimeout>>();
  private peerListeners = new Set<(key: string, value: Uint8Array) => void>();
  private peerReadyListeners = new Set<() => void>();
  /** What the other app sharing the radio sent before this one was ready to take it. */
  private peerBacklog: { key: string; value: Uint8Array }[] = [];
  /**
   * Behind a phone's relay that keeps what it hands over until told it is saved (`peerKeep`):
   * the link it was said on, how many messages were taken from the queue since, how many
   * mirrors were told and are in the state, and how many of each the relay was told are saved.
   */
  private keeping: { client: MeshCoreClient; taken: number; told: number; mirrors: number; mirrorsTold: number; meta: number; metaTold: number } | null = null;
  /** The mirrors counted so far, each once what it brought is in the state, in the order they came. */
  private mirrorCount: Promise<void> = Promise.resolve();
  /** Chats read here whose mark goes to the other app in a moment, so reading on goes as one. */
  private markTimers = new Map<string, ReturnType<typeof setTimeout>>();
  /** The mark each chat last had with the other app, either way, so the same one is not sent again. */
  private marksTold = new Map<string, string>();
  /** Marks from the other app naming a message not here yet: it read it first, and the copy here is on its way. */
  private pendingMarks = new Map<string, ReadMark & { until: number }>();
  /** Debounced per-message echo updates waiting to go to the other app sharing the radio. */
  private echoShareTimers = new Map<string, ReturnType<typeof setTimeout>>();
  /** Peer echo entries waiting for the message they name to arrive from the inbox. */
  private pendingEchoes = new Map<string, { key: PeerEchoKey; echoes: PeerEcho[]; until: number }>();
  /** Peer DM delivery confirmations waiting for the mirrored message they name. */
  private pendingDeliveries = new Map<string, { key: PeerDeliveryKey; delivery: PeerDelivery; until: number }>();
  /** The stamp our last reaction went with: each goes with a later one, so no two are the same packet. */
  private reactionStamp = 0;
  /** How many tries a direct message gets before it is given up on; 1 leaves the next to the user. */
  private sendTries = 1;
  /** Channel messages waiting to hear a repeater send them on, by message id. */
  private silenceTimers = new Map<string, ReturnType<typeof setTimeout>>();
  /** Drives the retry loops while the radio is here. */
  private retryTimer: ReturnType<typeof setInterval> | null = null;
  /** The queue of messages written while the radio was away is being sent. */
  private flushing = false;
  /**
   * What recent messages look like on the air (payload hex), to know their
   * copies by: ours on a channel, and incoming ones whose packet was found.
   */
  private echoWatch = new Map<string, { id: string; at: number; incoming: boolean }>();
  /** Packets the radio overheard lately, newest last; a message's packet is heard before the message is handed up. */
  private heard: { at: number; snr: number; packet: RawPacket; hex: string }[] = [];
  /** Payloads already matched to an incoming direct message, so a second one from the same sender takes the next. */
  private claimed = new Set<string>();
  /** The last route the radio said it learned: the acknowledgement of a flood rides in on it. */
  private lastPathUpdate: { key: string; at: number; record: Promise<ContactRecord | null> } | null = null;
  private routeTimer: ReturnType<typeof setInterval> | null = null;
  /** Contacts whose route is being dropped right now, so the sweep and a send do not both do it. */
  private droppingRoutes = new Set<string>();
  private remoteQueue: RemoteJob[] = [];
  private remoteActive: RemoteJob | null = null;
  /** Requests whose wait ran out, still taking their answer until `until`. */
  private lateJobs: { job: RemoteJob; until: number }[] = [];
  private jobCounter = 0;
  /** The next console tag; two hex digits, so the node's `XX|` rule holds. */
  private cliTag = Math.floor(Math.random() * 256);
  /** The last console stamp sent to each node. */
  private cliStamps = new Map<string, number>();
  /** Traces on the air, by tag, each waiting for its way back. */
  private traceWaiters = new Map<number, (frame: Extract<PushFrame, { kind: "traceData" }>) => void>();
  /** When the radio's state last went in the log (`noteRadioState`). */
  private radioNotedAt = -Infinity;
  private controlListeners = new Set<(frame: Extract<PushFrame, { kind: "controlData" }>) => void>();
  private heardListeners = new Set<(packet: HeardPacket) => void>();
  private peerDataListeners = new Set<(packet: IncomingPeerData) => void>();
  private peerDataDeliveryListeners = new Set<(event: PeerDataDelivery) => void>();
  /** Airtime budget, flood cooldown, RX→TX turnaround and channel-busy guard for `peerData`. */
  private readonly peerDataGuard: PeerDataGuard;
  /** At most one active in-flight MCRS v2 peer datagram per contact (`in-flight = 1`). */
  private peerDataInFlight = new Map<string, OutboundPeerData>();
  // The global airtime log only charges TX on the local radio reply.
  private peerDataSubmitting: OutboundPeerData | undefined;
  /** Per-contact FIFO queue of pending peer datagrams waiting their turn. */
  private peerDataQueues = new Map<string, OutboundPeerData[]>();
  /** Deferred wake-up timers for contacts waiting on turnaround, budget, busyness or flood cooldown. */
  private peerDataPumpTimers = new Map<string, ReturnType<typeof setTimeout>>();
  /** Recent incoming peer datagram keys for duplicate suppression across retries. */
  private seenPeerData = new Set<string>();
  private syncingPeerData = false;
  private syncPeerDataAgain = false;
  private readonly traceWait: (estimateMs: number) => number;
  private readonly searchWait: (estimateMs: number) => number;
  private readonly busyWait: number;
  private readonly writeGap: number;

  constructor(options: SessionOptions = {}) {
    this.appName = options.appName ?? "Meshnet";
    this.storage = options.storage ?? null;
    this.now = options.now ?? (() => Date.now());
    this.replyWait = options.replyWaitMs ?? ((budget) => budget);
    this.traceWait = options.traceWaitMs ?? ((budget) => Math.min(30_000, Math.max(2_500, budget)));
    this.searchWait = options.searchWaitMs ?? ((budget) => budget);
    this.busyWait = options.busyWaitMs ?? BUSY_WAIT_MS;
    this.writeGap = options.writeGapMs ?? WRITE_GAP_MS;
    this.zoneOffsetMin = options.zoneOffsetMin ?? (() => -new Date().getTimezoneOffset());
    this.trace = options.trace;
    this.peerDataGuard = new PeerDataGuard(options.peerData);
  }

  // ---- the store ----

  getState(): SessionState {
    return this.state;
  }

  subscribe(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  /**
   * A node the radio has just heard advertise for the first time: its
   * `NEW_ADVERT` push, which the firmware sends for a key it did not know,
   * whether or not it added the contact. The contacts read at connect are
   * not new and say nothing.
   */
  onDiscovered(listener: (contact: ContactRecord) => void): () => void {
    this.discoveredListeners.add(listener);
    return () => this.discoveredListeners.delete(listener);
  }

  /**
   * A message the radio has just handed over from its queue, once it is in
   * the state. The history read back from the storage at connect was handed
   * over on an earlier run and says nothing.
   */
  onReceived(listener: (message: MessageRecord) => void): () => void {
    this.receivedListeners.add(listener);
    return () => this.receivedListeners.delete(listener);
  }

  /** Subscribes to raw `MCEP 0xE0 0x0B` MCSP response pushes streamed directly from Companion. */
  subscribeMcspPush(listener: (push: McepMcspPush) => void): () => void {
    this.mcspPushListeners.add(listener);
    return () => this.mcspPushListeners.delete(listener);
  }

  /**
   * Which messages the reader keeps out of sight (a sender blocked). They count
   * toward no chat's unread, and the read marks told to the other app and taken
   * from it pass over them. One hidden now leaves its chat's unread; one shown
   * again counts as read, so unblocking never brings a pile of old messages back
   * as new. The state changes either way, for what is drawn from it to look again.
   */
  setHidden(
    hidden: ((message: MessageRecord) => boolean) | null,
    hiddenReaction?: ((conversation: string, by: string) => boolean) | null,
  ): void {
    const next = hidden ?? (() => false);
    const nextReaction = hiddenReaction ?? (() => false);
    const unread: Record<string, number> = {};
    for (const [conversation, count] of Object.entries(this.state.unread)) {
      if (count <= 0) continue;
      const left = this.counted(conversation)
        .slice(-count)
        .filter((m) => !next(m)).length;
      if (left) unread[conversation] = left;
    }
    let reactionsChanged = false;
    const messages = this.state.messages.map((m) => {
      if (!m.reactions?.some((r) => r.unread && r.by !== null && nextReaction(m.conversation, r.by))) return m;
      reactionsChanged = true;
      return {
        ...m,
        reactions: m.reactions.map((r) => {
          if (!r.unread || r.by === null || !nextReaction(m.conversation, r.by)) return r;
          const { unread: _omit, ...rest } = r;
          return rest;
        }),
      };
    });
    this.hidden = next;
    this.hiddenReaction = nextReaction;
    this.set(reactionsChanged ? { unread, messages } : { unread });
  }

  /** Every packet the radio receives, as it hands them up; kept out of the state, which would change with each. */
  onHeard(listener: (packet: HeardPacket) => void): () => void {
    this.heardListeners.add(listener);
    return () => this.heardListeners.delete(listener);
  }

  /**
   * What the other app sharing the radio keeps alike with this one, besides
   * the read marks, which the session takes itself: a key and its value, once
   * the radio is ready.
   */
  onPeerEntry(listener: (key: string, value: Uint8Array) => void): () => void {
    this.peerListeners.add(listener);
    return () => this.peerListeners.delete(listener);
  }

  /**
   * A radio shared through a phone is connected and has read what it reads at
   * connect: the time to tell the other app what changed here while apart.
   */
  onPeerReady(listener: () => void): () => void {
    this.peerReadyListeners.add(listener);
    return () => this.peerReadyListeners.delete(listener);
  }

  /**
   * Behind a relay that keeps what it hands over until told it is saved, says this app will
   * tell, once a connect; the relay then hands again whatever this app took and did not save.
   * Without storage nothing is saved, so nothing is said.
   */
  private startKeeping(version: number): void {
    const client = this.client;
    if (!client || !this.storage || version < KEEP_VERSION || this.keeping?.client === client) return;
    this.keeping = { client, taken: 0, told: 0, mirrors: 0, mirrorsTold: 0, meta: 0, metaTold: 0 };
    client.tell(peerKeep()).catch((e: Error) => this.log("error", `telling the relay this app keeps: ${e.message}`));
  }

  /**
   * Hands the other app sharing the radio an entry, through the phone's relay;
   * false when the radio is not shared so, or the entry is too long for a frame.
   */
  tellPeer(key: string, value: Uint8Array): boolean {
    const client = this.client;
    if (!client || !this.state.peer) return false;
    const frame = peerEntry(key, value);
    if (frame.length > MAX_FRAME_SIZE) {
      this.log("link", `"${key}" is ${frame.length} bytes, too long to hand the other app`);
      return false;
    }
    client.tell(frame).catch((e: Error) => this.log("error", `telling the other app "${key}": ${e.message}`));
    return true;
  }

  private set(patch: Partial<SessionState>): void {
    this.state = { ...this.state, ...patch };
    for (const listener of this.listeners) listener();
    if (
      "contacts" in patch ||
      "contactsCursor" in patch ||
      "removed" in patch ||
      "channels" in patch ||
      "chatKeys" in patch ||
      "messages" in patch ||
      "unread" in patch ||
      "logins" in patch ||
      "statusHistory" in patch ||
      "batteryHistory" in patch ||
      "readingHistory" in patch ||
      "routing" in patch ||
      "consoles" in patch ||
      "channelRegions" in patch ||
      "pushes" in patch
    ) {
      this.scheduleSave();
    }
  }

  private log(kind: string, text: string): void {
    const entry: LogEntry = { at: this.now(), kind, text };
    const log = this.state.log.length >= LOG_LIMIT ? this.state.log.slice(-LOG_LIMIT + 1) : this.state.log;
    this.set({ log: [...log, entry] });
  }

  /** A line of the app's own in the log, such as that it started. */
  note(kind: string, text: string): void {
    this.log(kind, text);
  }

  /** The log kept from before the app last started, put ahead of what this run logged. */
  restoreLog(earlier: LogEntry[]): void {
    this.set({ log: [...earlier, ...this.state.log].slice(-LOG_LIMIT) });
  }

  private scheduleSave(): void {
    if (!this.storage || !this.state.self) return;
    if (this.saveTimer) clearTimeout(this.saveTimer);
    this.saveTimer = setTimeout(() => {
      this.saveTimer = null;
      void this.saveNow();
    }, 400);
  }

  private async saveNow(strict = false): Promise<void> {
    if (!this.storage || !this.state.self) return;
    const storage = this.storage;
    const key = this.state.self.key;
    if (this.unreadHistory === key) return;
    const history = historyOf(this.state);
    // What was taken from the relay by now is in this save: once it is written, the relay may let it go.
    const keeping = this.keeping;
    const taken = keeping?.taken ?? 0;
    const mirrors = keeping?.mirrors ?? 0;
    const meta = keeping?.meta ?? 0;
    const saving = this.saveChain.catch(() => undefined).then(() => storage.save(key, history));
    this.saveChain = saving;
    try {
      await saving;
      if (keeping && this.keeping === keeping && (taken > keeping.told || mirrors > keeping.mirrorsTold || meta > keeping.metaTold)) {
        keeping.told = taken;
        keeping.mirrorsTold = mirrors;
        keeping.metaTold = meta;
        keeping.client.tell(peerSaved(taken, mirrors, meta)).catch((e: Error) => this.log("error", `telling the relay what is saved: ${e.message}`));
      }
    } catch (error) {
      this.log("error", `could not save: ${(error as Error).message}`);
      if (strict) throw error;
    }
  }

  /** Wait for the latest history to reach storage before an update exits the app. */
  async flush(): Promise<void> {
    if (this.saveTimer) clearTimeout(this.saveTimer);
    this.saveTimer = null;
    await this.saveNow(true);
  }

  // ---- connecting ----

  get isReady(): boolean {
    return this.state.status === "ready" && this.client !== null;
  }

  get hasPendingCommands(): boolean {
    return this.client?.isBusy ?? false;
  }

  private need(): MeshCoreClient {
    if (!this.client || this.client.isClosed) throw new Error("not connected");
    return this.client;
  }

  /**
   * Connects, and resolves once the radio's queue, contacts and channels have
   * been read. `onReady` is called earlier, once the link is usable and the
   * status is `ready`; a failure after it closes the link like a drop.
   */
  async connect(
    transport: Transport,
    onReady?: () => void,
    historyOwner?: (key: string) => MeshSession | undefined,
  ): Promise<void> {
    if (this.client) await this.disconnect();
    // What changed since the link dropped (a message queued meanwhile) is
    // saved before the history is read back from the storage.
    if (this.saveTimer) {
      clearTimeout(this.saveTimer);
      this.saveTimer = null;
      await this.saveNow();
    }
    // The history this session already holds. Back on the same radio it goes
    // on from there rather than from the stored copy, which is never newer and
    // is older when a save failed: a phone's web view can lose its database
    // while the app is in the background, and a reconnect then read nothing and
    // showed the chats empty. It is kept aside, since an attempt that fails
    // leaves the state empty and a weak link can take a few. A history that
    // could not be read at connect is read again, and what came in since is
    // put into it: the radio gives each message out once.
    if (this.state.self) {
      const key = this.state.self.key;
      this.held = { key, history: historyOf(this.state), unread: this.unreadHistory === key };
    }
    const client = new MeshCoreClient(transport, { ...(this.trace ? { trace: this.trace } : {}), now: () => this.now() });
    this.client = client;
    this.channelsChecked = false;
    this.relayVersion = null;
    // While it connects again, the radio and its history stay in sight, so the
    // chats stay on screen rather than giving way to the connect screen.
    const staying = this.held
      ? {
          self: this.state.self,
          device: this.state.device,
          mcrs: this.state.mcrs,
          ...(this.wifiPendingRadioKey === this.held.key && this.state.wifi ? { wifi: this.state.wifi } : {}),
          ...this.held.history,
        }
      : {};
    this.set({
      ...EMPTY,
      ...staying,
      status: "connecting",
      connectStep: "hello",
      link: { kind: transport.kind, label: transport.label },
      log: this.state.log,
    });
    client.onPush((frame) => this.onPush(frame));
    client.onStray((frame, late) => this.onStray(client, frame, late));
    client.onRefused((error) => {
      if (noRoom(error)) void this.noteRadioState(error.message);
    });
    client.onClose((reason) => {
      if (this.client !== client) return;
      this.client = null;
      this.closeRadioTexts();
      for (const timer of this.ackTimers.values()) clearTimeout(timer);
      this.ackTimers.clear();
      // A message whose window was still running is left as it was: with the
      // radio gone the app heard nothing, which says nothing about the air.
      for (const timer of this.silenceTimers.values()) clearTimeout(timer);
      this.silenceTimers.clear();
      if (this.routeTimer) clearInterval(this.routeTimer);
      this.routeTimer = null;
      if (this.retryTimer) clearInterval(this.retryTimer);
      this.retryTimer = null;
      this.holdRetryPlans();
      this.dropRemoteJobs(reason ? `link dropped: ${reason.message}` : "disconnected");
      this.dropPeerDataQueues(reason ? `link dropped: ${reason.message}` : "disconnected");
      // The marks still to go are told again, all of them, when the radio is shared once more.
      for (const timer of this.markTimers.values()) clearTimeout(timer);
      this.markTimers.clear();
      this.marksTold.clear();
      for (const timer of this.echoShareTimers.values()) clearTimeout(timer);
      this.echoShareTimers.clear();
      this.pendingEchoes.clear();
      this.pendingDeliveries.clear();
      this.peerBacklog = [];
      this.keeping = null;
      if (this.state.wifi?.pending) {
        this.wifiPendingDisconnected = true;
      }
      this.set({ status: "closed", syncing: false, connectStep: null, peer: null, error: reason ? reason.message : this.state.error });
      this.log("link", reason ? `link dropped: ${reason.message}` : "disconnected");
    });

    try {
      const device = await client.deviceQuery();
      const mcrs = await this.readMcrs(client, device);
      const selfInfo = await client.appStart(this.appName);
      const key = toHex(selfInfo.publicKey);
      const { publicKey: _omit, ...rest } = selfInfo;
      const self = { ...rest, key, prefix: key.slice(0, PUB_KEY_PREFIX_SIZE * 2) };

      this.set({ connectStep: "history" });
      const held = this.held?.key === key ? this.held : null;
      let persisted: PersistedState | null;
      if (held && !held.unread) {
        persisted = held.history;
      } else {
        const stored = await this.readHistory(key);
        persisted = stored && held ? mergeHistory(stored, held.history) : (stored ?? held?.history ?? null);
      }
      // The clock is the last fallible handshake step. Do not start a debounced
      // save of a stale read, or retire the working link, until it succeeds.
      await this.syncClock();
      if (this.client !== client || client.isClosed) throw new Error("not connected");
      const previous = historyOwner?.(key);
      if (previous && previous !== this && previous.state.self?.key === key) {
        // Transfer synchronously up to onReady, which disposes the old slot.
        // Its live history may be newer than IndexedDB even after a failed save.
        // Any send still in flight on the retiring transport will be interrupted
        // when that slot disconnects, so mark it failed just like readHistory() does.
        const rawLive = historyOf(previous.state);
        const live = rawLive.messages.some((m) => m.status === "sending")
          ? { ...rawLive, messages: rawLive.messages.map(interruptedSend) }
          : rawLive;
        if (previous.unreadHistory === key) {
          persisted = persisted ? mergeHistory(persisted, live) : live;
        } else {
          persisted = held ? mergeHistory(live, held.history) : live;
          this.unreadHistory = null;
        }
        // A write already in progress must finish before our first write. A
        // later disconnect, save timer or read retry must not write over us.
        previous.storage = null;
        previous.stopHistoryRetry();
        if (previous.saveTimer) clearTimeout(previous.saveTimer);
        previous.saveTimer = null;
        this.saveChain = Promise.allSettled([this.saveChain, previous.saveChain]).then(() => undefined);
      }
      this.held = null;
      if (this.unreadHistory === key) this.readHistoryLater(key);
      else this.stopHistoryRetry();
      this.contactsKnown = persisted && (persisted.contactsCursor > 0 || Object.keys(persisted.contacts).length > 0) ? key : null;
      const samePendingRadio = this.wifiPendingRadioKey === key && this.wifiPendingSinceMs !== null;
      if (!samePendingRadio) {
        this.wifiPendingRadioKey = null;
        this.wifiPendingSinceMs = null;
        this.wifiPendingUptime = null;
        this.wifiPendingDisconnected = false;
      }
      const restoredWifi = samePendingRadio
        ? (this.state.wifi ?? { ssid: null, enabled: true, connected: false, ip: null, pending: true })
        : null;
      this.set({ device, mcrs, self, ...this.restored(persisted), wifi: restoredWifi, autoAdd: null, repeatFreqs: null, region: null, contactsFull: false, removing: null, companionAlerts: null });
      const extLabel = mcrs ? `, ${mcrs.version >= 4 ? "MCEP" : "MCRS"} v${mcrs.version}` : "";
      this.log("link", `connected to ${self.name} (${device.firmwareVersion}${extLabel})`);

      // Ready once the radio has answered and its history is back: the link is
      // usable from here. What follows only catches up, and over BLE it is slow,
      // paced by the firmware at a frame per 60 ms or more: a hundred contacts
      // take 7–10 s and forty channel slots another 8. The chats are on screen
      // meanwhile, with the stored contacts and channels.
      this.set({ status: "ready", connectStep: null });
      for (const { key, value } of this.peerBacklog.splice(0)) this.takePeerEntry(key, value);
      onReady?.();
      this.routeTimer = setInterval(() => {
        void this.sweepRoutes();
        void this.renewPushes();
      }, ROUTE_SWEEP_MS);
      // Node keeps a process alive for an interval; a browser has no such notion.
      (this.routeTimer as { unref?: () => void }).unref?.();
      this.retryTimer = setInterval(() => void this.sweepRetries(), RETRY_SWEEP_MS);
      (this.retryTimer as { unref?: () => void }).unref?.();
      this.resumeRetryPlans();
      // A slot can have a different key after a disconnect. Verify the channel
      // list before releasing its outbox, including messages typed during sync.
      await this.syncMessages();
      if (hasMcrsCap(mcrs, McrsCap.PeerData)) await this.syncPeerData();
      if (!this.state.messages.some((m) => m.status === "queued" && parseConversation(m.conversation).kind === "channel")) {
        void this.flushQueue();
      }
      await this.refreshContacts();
      await this.refreshChannels();
      this.channelsChecked = true;
      void this.flushQueue();
      await this.readAutoAdd(client);
      await this.readRepeatFreqs(client);
      await this.readRegion(client);
      await this.readOwnConsole(client);
      // Each frame for the other app takes the link a moment, so the catching up waits for the rest.
      if (this.state.peer) {
        this.tellMarks();
        for (const listener of this.peerReadyListeners) listener();
      }
      void this.refreshBattery();
      void this.sweepRoutes();
    } catch (error) {
      const message = (error as Error).message;
      if (this.client === client) {
        this.set({ error: message });
        this.log("error", `connect failed: ${message}`);
      }
      await client.close().catch(() => undefined);
      throw error;
    }
  }

  /**
   * Shows the stored chats of `self`, the radio last connected, before it is
   * reached: the app opens on them rather than on the connect screen, and a
   * connect that follows goes on from them as it does after a drop. False
   * when nothing is stored for it, or a radio is already shown.
   */
  async resume(self: NonNullable<SessionState["self"]>, device: DeviceInfo | null): Promise<boolean> {
    if (this.client || this.state.self) return false;
    const persisted = await this.readHistory(self.key);
    if (!persisted || this.client || this.state.self) return false;
    this.set({ self, device, ...this.restored(persisted) });
    return true;
  }

  /** A stored history as the state holds it, brought up to date with what older saves lack. */
  private restored(persisted: PersistedState | null): Partial<SessionState> {
    const now = this.now();
    // Contacts saved before route ages were kept have none: a route of theirs
    // is dated as a route learned while nobody was listening.
    const contacts: Record<string, ContactRecord> = {};
    for (const [k, c] of Object.entries(persisted?.contacts ?? {})) {
      // A node the radio never kept goes once it has been quiet for a while.
      if (c.unsaved && (c.lastHeardAt ?? 0) < now - UNSAVED_KEEP_MS) continue;
      contacts[k] = c.pathSince !== undefined ? c : { ...c, pathSince: c.outPathLen === 0xff ? null : guessPathSince(c.lastMod, now) };
    }
    const removed: Record<string, RemovedContact> = {};
    for (const [k, r] of Object.entries(persisted?.removed ?? {})) if (r.at > now - REMOVED_KEEP_MS) removed[k] = r;
    return {
      contacts,
      contactsCursor: persisted?.contactsCursor ?? 0,
      removed,
      channels: persisted?.channels ?? [],
      // History saved before chats knew their keys takes each listed channel's
      // history for its own; a chat whose channel is gone stays unknown.
      chatKeys: persisted?.chatKeys ?? Object.fromEntries((persisted?.channels ?? []).map((c) => [channelConversation(c.index), c.secret])),
      // History saved before the hop count was masked holds the raw path_len
      // byte (the low six bits are the hops either way), and history saved
      // before echoes were kept has none.
      messages: (persisted?.messages ?? []).map((m) => ({
        ...m,
        hops: m.hops === null ? null : m.hops & 63,
        echoes: m.echoes ?? [],
        route: m.route ?? null,
        retryPlan: m.retryPlan ?? null,
      })),
      unread: persisted?.unread ?? {},
      logins: persisted?.logins ?? {},
      ...freshReadings(persisted, now),
      routing: persisted?.routing ?? EMPTY.routing,
      consoles: restoredConsoles(persisted?.consoles),
      channelRegions: persisted?.channelRegions ?? {},
      pushes: persisted?.pushes ?? {},
    };
  }

  /** The stored history of a radio, or null; one that cannot be read is logged, and kept from being written over. */
  private async readHistory(key: string): Promise<PersistedState | null> {
    if (!this.storage) return null;
    let timer: ReturnType<typeof setTimeout> | null = null;
    try {
      const late = new Promise<never>((_, reject) => {
        timer = setTimeout(() => reject(new Error(`no answer in ${HISTORY_READ_MS / 1000} s`)), HISTORY_READ_MS);
      });
      const history = await Promise.race([this.storage.load(key), late]);
      if (this.unreadHistory === key) this.unreadHistory = null;
      // Only a stored write is interrupted. Live sends may still be in progress
      // when a late history read succeeds and is merged with the current session.
      if (history?.messages?.some((m) => m.status === "sending")) {
        return { ...history, messages: history.messages.map(interruptedSend) };
      }
      return history;
    } catch (error) {
      this.unreadHistory = key;
      this.log("error", `history could not be read, and is not saved over: ${(error as Error).message}`);
      return null;
    } finally {
      if (timer) clearTimeout(timer);
    }
  }

  /** Reads the history that could not be read again after a pause, while its radio is the one here. */
  private readHistoryLater(key: string): void {
    if (this.historyRetry) clearTimeout(this.historyRetry);
    const pause = HISTORY_RETRY_MS[Math.min(this.historyTries, HISTORY_RETRY_MS.length - 1)]!;
    this.historyTries += 1;
    this.historyRetry = setTimeout(() => {
      this.historyRetry = null;
      void this.readHistoryAgain(key);
    }, pause);
    (this.historyRetry as { unref?: () => void }).unref?.();
  }

  private stopHistoryRetry(): void {
    if (this.historyRetry) clearTimeout(this.historyRetry);
    this.historyRetry = null;
    this.historyTries = 0;
  }

  /**
   * Reads again the stored history of the radio shown, if it could not be read, at once: the
   * page calls this when it comes back on screen, as a phone's web view gets its database back
   * then. What came in meanwhile goes into it, and saving resumes.
   */
  async readHistoryAgain(key = this.state.self?.key): Promise<void> {
    if (!key || this.unreadHistory !== key || this.state.self?.key !== key || this.historyReading) return;
    this.historyReading = true;
    // A connect begun meanwhile reads it itself, and puts in what came.
    const client = this.client;
    let stored: PersistedState | null;
    try {
      stored = await this.readHistory(key);
    } finally {
      this.historyReading = false;
    }
    if (this.state.self?.key !== key || this.client !== client) return;
    if (this.unreadHistory === key) {
      // A try asked for between two timed ones leaves the next one as it was.
      if (!this.historyRetry) this.readHistoryLater(key);
      return;
    }
    const tries = this.historyTries + 1;
    this.stopHistoryRetry();
    const later = historyOf(this.state);
    const merged = stored ? mergeHistory(stored, later) : later;
    this.set(this.restored(merged));
    if (stored && (stored.contactsCursor > 0 || Object.keys(stored.contacts).length > 0)) this.contactsKnown = key;
    this.rebindOrphans();
    const added = merged.messages.length - (stored?.messages.length ?? 0);
    this.log("link", `history read on try ${tries}; ${added} messages that came meanwhile put into it`);
    this.scheduleSave();
  }

  async disconnect(): Promise<void> {
    const client = this.client;
    if (!client) return;
    if (this.saveTimer) {
      clearTimeout(this.saveTimer);
      this.saveTimer = null;
      await this.saveNow();
    }
    await client.close();
  }

  /**
   * Asks the radio again for all it was asked at connect, on the link as it
   * is. A step that fails stops the rest, and the error names the step; what
   * came in before it is kept. Contacts are read in full, not from the cursor.
   */
  async resync(onStep?: (step: ResyncStep, index: number) => void): Promise<ResyncSummary> {
    const client = this.need();
    const contactsBefore = new Set(Object.keys(this.state.contacts));
    const messagesBefore = new Set(this.state.messages.filter((m) => m.direction === "in").map((m) => m.id));
    const run: Record<ResyncStep, () => Promise<unknown>> = {
      device: async () => {
        const device = await client.deviceQuery();
        const mcrs = await this.readMcrs(client, device);
        this.set({ device, mcrs });
        await this.readRepeatFreqs(client);
        await this.readRegion(client);
      },
      self: async () => {
        const { publicKey, ...rest } = await client.appStart(this.appName);
        const key = toHex(publicKey);
        this.set({ self: { ...rest, key, prefix: key.slice(0, PUB_KEY_PREFIX_SIZE * 2) } });
      },
      clock: () => this.syncClock(),
      contacts: () => this.refreshContacts(true),
      channels: () => this.refreshChannels(),
      autoAdd: () => this.readAutoAdd(client),
      messages: () => this.syncMessages(),
      battery: async () => {
        const { batteryMv } = await client.getBattAndStorage();
        this.set({ battery: { mv: batteryMv, at: this.now() }, ...this.noteBattery("self", batteryMv) });
      },
    };
    for (const [index, step] of RESYNC_STEPS.entries()) {
      onStep?.(step, index);
      try {
        await run[step]();
      } catch (error) {
        const message = (error as Error).message;
        this.log("error", `refresh stopped at ${step}: ${message}`);
        throw new ResyncError(step, message);
      }
    }
    const summary = {
      contacts: Object.keys(this.state.contacts).filter((k) => !contactsBefore.has(k)).length,
      messages: this.state.messages.filter((m) => m.direction === "in" && !messagesBefore.has(m.id)).length,
    };
    this.log("link", `refreshed from the radio: ${summary.contacts} new contacts, ${summary.messages} new messages`);
    return summary;
  }

  /**
   * The radio's clock is set from ours when it lags by more than `slack` seconds. It refuses to
   * go back, so a lead is left, and the lead is what this resolves with, seconds; 0 when the
   * radio is not ahead.
   */
  async syncClock(slack = 30): Promise<number> {
    const client = this.need();
    const radio = await client.getDeviceTime();
    const ours = Math.floor(this.now() / 1000);
    if (radio < ours - slack) {
      await client.setDeviceTime(ours);
      this.log("clock", `radio clock was ${ours - radio} s behind; set`);
    }
    return Math.max(0, radio - ours);
  }

  // ---- contacts ----

  /** `announce`: contacts new to this app were just added by the radio as it heard them, and are told to `onDiscovered`. */
  async refreshContacts(full = false, announce = false): Promise<void> {
    const client = this.need();
    const since = full || this.state.contactsCursor === 0 ? undefined : this.state.contactsCursor;
    const radio = this.state.self?.key ?? null;
    const { total, contacts: fresh, mostRecentLastMod } = await client.getContacts(since);
    const known = radio !== null && this.contactsKnown === radio;
    const contacts = { ...this.state.contacts };
    const now = this.now();
    const found: ContactRecord[] = [];
    for (const c of fresh) {
      const key = toHex(c.publicKey);
      const previous = contacts[key];
      const pendingHeard = this.pendingAdvertHeard.get(key) ?? null;
      if (pendingHeard !== null) this.pendingAdvertHeard.delete(key);
      const isNew = announce && known && !previous && !this.state.removed[key];
      const justHeard = announce && known && !previous ? now : null;
      const modAdvanced = previous && c.lastMod > previous.lastMod ? Math.min(c.lastMod * 1000, now) : null;
      const heardAt = Math.max(previous?.lastHeardAt ?? 0, pendingHeard ?? 0, justHeard ?? 0, modAdvanced ?? 0) || null;
      const record = toRecord(c, heardAt, previous, now);
      contacts[record.key] = record;
      if (isNew) found.push(record);
    }
    const cursor = Math.max(this.state.contactsCursor, mostRecentLastMod);
    this.set({ contacts, contactsCursor: cursor, removed: this.withoutRemoved(fresh.map((c) => toHex(c.publicKey))), ...this.fullAfter(total) });
    if (radio !== null && this.state.self?.key === radio) this.contactsKnown = radio;
    this.rebindOrphans();
    for (const record of found) this.announceDiscovered(record);
    // Fewer on the radio than we remember: it was reset, or contacts were
    // removed by another app. The cursor cannot say which, so ask for all.
    if (total < this.savedCount()) {
      await this.reconcileContacts(client, since === undefined ? fresh : undefined);
    }
    // A route set by hand that the radio replaced while this app was away (another app, a way
    // an answer came in) is written back.
    for (const c of fresh) {
      const key = toHex(c.publicKey);
      const manual = this.manualRoute(key);
      const record = this.state.contacts[key];
      if (manual && record && routeKey(record.outPathLen, record.outPath) !== routeKey(manual.outPathLen, manual.outPath)) {
        await this.writeContact({ ...record, ...manual }).catch((e: Error) => this.log("error", e.message));
        this.log("path", `${record.name || key.slice(0, 12)}: route set by hand put back over ${pathHashes(record.outPathLen, record.outPath).join(" ") || "none"}`);
      }
    }
  }

  /**
   * The contacts as the radio holds them now. One this app knew that the radio
   * no longer holds was taken off it while nobody was listening: it is kept as
   * removed. Nodes the radio never kept stay as they are.
   */
  private async reconcileContacts(client: MeshCoreClient, all?: Contact[]): Promise<void> {
    const got = all ? null : await client.getContacts();
    const fresh = all ?? got!.contacts;
    const contacts: Record<string, ContactRecord> = {};
    const now = this.now();
    for (const c of fresh) {
      const key = toHex(c.publicKey);
      const previous = this.state.contacts[key];
      contacts[key] = toRecord(c, previous?.lastHeardAt ?? null, previous, now);
    }
    const gone = Object.values(this.state.contacts).filter((c) => !c.unsaved && !contacts[c.key]);
    for (const c of Object.values(this.state.contacts)) if (c.unsaved && !contacts[c.key]) contacts[c.key] = c;
    const removed = this.withRemoved(gone, "radio");
    if (gone.length) this.log("contact", `${gone.length} ${gone.length === 1 ? "contact is" : "contacts are"} no longer on the radio`);
    this.set({ contacts, removed, ...(got ? { contactsCursor: got.mostRecentLastMod } : {}) });
  }

  /** How many contacts the radio holds, as far as this app knows. */
  private savedCount(): number {
    let n = 0;
    for (const c of Object.values(this.state.contacts)) if (!c.unsaved) n++;
    return n;
  }

  /** "Full" goes once the radio holds fewer than it can. */
  private fullAfter(total: number): Partial<SessionState> {
    const max = this.state.device?.maxContacts ?? 0;
    return this.state.contactsFull && max > 0 && total < max ? { contactsFull: false } : {};
  }

  /** The removed contacts with these added; the newest removal of a contact wins. */
  private withRemoved(contacts: ContactRecord[], by: RemovedBy): Record<string, RemovedContact> {
    if (contacts.length === 0) return this.state.removed;
    const removed = { ...this.state.removed };
    const at = this.now();
    for (const c of contacts) if (!c.unsaved) removed[c.key] = { contact: c, at, by };
    return removed;
  }

  /** The removed contacts without these, which are on the radio again. */
  private withoutRemoved(keys: string[]): Record<string, RemovedContact> {
    if (!keys.some((k) => this.state.removed[k])) return this.state.removed;
    const removed = { ...this.state.removed };
    for (const k of keys) delete removed[k];
    return removed;
  }

  private async readAutoAdd(client: MeshCoreClient): Promise<void> {
    try {
      const { config, maxHops } = await client.getAutoAddConfig();
      this.set({ autoAdd: { config, maxHops } });
    } catch (error) {
      // Firmware before 1.10 has no such setting.
      if (!(error instanceof MeshCoreError)) throw error;
      this.set({ autoAdd: null });
    }
  }

  /**
   * The frequencies on which the radio may repeat for others. The firmware
   * keeps client repeat to a few frequencies set aside for meshes away from the
   * public one, and refuses radio settings that turn it on anywhere else.
   */
  private async readRepeatFreqs(client: MeshCoreClient): Promise<void> {
    // Firmware that does not say whether it repeats has no such list either.
    if (this.state.device?.repeatEnabled == null) {
      this.set({ repeatFreqs: null });
      return;
    }
    try {
      this.set({ repeatFreqs: await client.getAllowedRepeatFreq() });
    } catch (error) {
      if (!(error instanceof MeshCoreError)) throw error;
      this.set({ repeatFreqs: null });
    }
  }

  // ---- regions ----
  //
  // The radio marks its floods with the region it keeps (see protocol/region.ts),
  // and with none when it keeps none. A channel with a region of its own floods
  // under it: the region is set on the radio for that one send and taken off
  // after it, the three commands queued back to back so that nothing else the
  // radio sends goes out under it.

  /**
   * Reads the region the radio keeps. A region set for one send stays on the
   * radio until it restarts, so one left behind by a link that dropped in the
   * middle of a send is taken off here.
   */
  private async readRegion(client: MeshCoreClient): Promise<void> {
    if (!regionSupport(this.state.device).radio) {
      this.set({ region: null });
      return;
    }
    let kept: { name: string } | null;
    try {
      kept = await client.getDefaultFloodScope();
    } catch (error) {
      if (!(error instanceof MeshCoreError)) throw error;
      this.set({ region: null });
      return;
    }
    this.set({ region: { name: kept?.name.replace(/^#/, "") || null } });
    await client.setFloodScope(null).catch((error: unknown) => {
      if (!(error instanceof MeshCoreError)) throw error;
    });
  }

  /** Has the radio keep `name` as its region, or none, and reads back what it kept. */
  async setRadioRegion(name: string | null): Promise<void> {
    const client = this.need();
    await client.setDefaultFloodScope(name ? { name, key: await regionKey(name) } : null);
    const kept = await client.getDefaultFloodScope();
    this.set({ region: { name: kept?.name.replace(/^#/, "") || null } });
    this.log("region", kept ? `the radio floods under ${kept.name}` : "the radio floods without a region");
  }

  /** A channel's own region, `UNSCOPED` for none at all; null when it goes under the radio's. */
  channelRegion(index: number): string | null {
    const channel = this.state.channels.find((c) => c.index === index);
    return channel ? (this.state.channelRegions[channel.secret] ?? null) : null;
  }

  /** Gives a channel a region of its own, `UNSCOPED` for none; null puts it back under the radio's. */
  setChannelRegion(index: number, region: string | null): void {
    const channel = this.state.channels.find((c) => c.index === index);
    if (!channel) throw new Error("this channel is not on the radio");
    const channelRegions = { ...this.state.channelRegions };
    if (region === null) delete channelRegions[channel.secret];
    else channelRegions[channel.secret] = region;
    this.set({ channelRegions });
  }

  /**
   * Sends to a channel under its own region, if it has one that is not the
   * radio's. `send` must queue its command at once, with no wait before it,
   * so that it sits between the region going on and coming off.
   */
  private async inChannelRegion<T>(client: MeshCoreClient, index: number, send: () => Promise<T>): Promise<T> {
    const own = this.channelRegion(index);
    const support = regionSupport(this.state.device);
    const radio = this.state.region?.name ?? null;
    const unscoped = own === UNSCOPED && support.unscoped && radio !== null;
    const scoped = own !== null && own !== UNSCOPED && own !== radio && support.channel;
    if (!unscoped && !scoped) return send();
    const key = scoped ? await regionKey(own) : null;
    const on = (key ? client.setFloodScope(key) : client.setFloodUnscoped()).catch((error: Error) => {
      this.log("error", `the channel's region was not set, so it went under the radio's: ${error.message}`);
    });
    const sent = send();
    // A link that drops fails all three at once, before `sent` is waited on.
    sent.catch(() => undefined);
    const off = client.setFloodScope(null).catch((error: Error) => {
      this.log("error", `the channel's region was not taken off: ${error.message}`);
    });
    await on;
    try {
      return await sent;
    } finally {
      await off;
    }
  }

  /**
   * Which new nodes the radio keeps by itself when new contacts are added by
   * hand (`AutoAdd` kind bits), whether it replaces its oldest contact when it
   * is full, and how far away a new node may be (0: any).
   */
  async setAutoAdd(config: number, maxHops: number): Promise<void> {
    await this.need().setAutoAddConfig(config, maxHops);
    this.set({ autoAdd: { config, maxHops } });
  }

  private queueContactsRefresh(): void {
    if (this.contactsRefreshQueued) return;
    this.contactsRefreshQueued = true;
    setTimeout(() => {
      this.contactsRefreshQueued = false;
      if (this.isReady) this.refreshContacts(false, true).catch((e: Error) => this.log("error", e.message));
    }, 500);
  }

  private announceDiscovered(record: ContactRecord): void {
    this.log("advert", `new: ${record.name || record.prefix} (${contactTypeName(record.type)})${record.unsaved ? ", not kept by the radio" : ""}`);
    for (const listener of this.discoveredListeners) {
      try {
        listener(record);
      } catch (error) {
        console.error("discovered listener threw", error);
      }
    }
  }

  /** Messages filed under a bare prefix are moved to the contact once one is known. */
  private rebindOrphans(): void {
    let changed = false;
    const byPrefix = new Map<string, ContactRecord>();
    for (const c of Object.values(this.state.contacts)) byPrefix.set(c.prefix, c);
    const messages = this.state.messages.map((m) => {
      if (!m.conversation.startsWith("p:")) return m;
      const contact = byPrefix.get(m.conversation.slice(2));
      if (!contact) return m;
      changed = true;
      // A room post keeps its author; only a direct message is named after its sender.
      const sender = m.txtType === TxtType.SignedPlain ? m.sender : contact.name;
      return { ...m, conversation: contactConversation(contact.key), sender };
    });
    if (!changed) return;
    const unread: Record<string, number> = {};
    for (const [conv, n] of Object.entries(this.state.unread)) {
      const contact = conv.startsWith("p:") ? byPrefix.get(conv.slice(2)) : null;
      const target = contact ? contactConversation(contact.key) : conv;
      unread[target] = (unread[target] ?? 0) + n;
    }
    this.set({ messages, unread });
  }

  /** `learnedAt` is set when the radio has just said it learned this contact's route. */
  private upsertContact(contact: Contact, heard: boolean, learnedAt?: number, unsaved = false): ContactRecord {
    const key = toHex(contact.publicKey);
    const previous = this.state.contacts[key];
    const fresh = toRecord(contact, heard ? this.now() : (previous?.lastHeardAt ?? null), previous, this.now(), learnedAt);
    const record: ContactRecord = unsaved ? { ...fresh, unsaved: true } : fresh;
    this.set({ contacts: { ...this.state.contacts, [key]: record }, ...(unsaved ? {} : { removed: this.withoutRemoved([key]) }) });
    this.rebindOrphans();
    return record;
  }

  /**
   * Notes that a contact was heard at `at`, local ms, from a packet only it could
   * have sent: its message, its acknowledgement, the route it sent back, its
   * answer, its advert. A channel message names its sender by a name anyone may
   * take, so it never counts.
   */
  private heardFrom(key: string, at: number): void {
    const contact = this.state.contacts[key];
    if (!contact || (contact.lastHeardAt ?? 0) >= at) return;
    this.set({ contacts: { ...this.state.contacts, [key]: { ...contact, lastHeardAt: at } } });
  }

  contactByPrefix(prefix: string): ContactRecord | null {
    for (const c of Object.values(this.state.contacts)) if (c.prefix === prefix) return c;
    return null;
  }

  /** A contact whose key starts with this hex, however short; ourselves included. */
  contactByKeyStart(hex: string): ContactRecord | { name: string } | null {
    if (this.state.self && this.state.self.key.startsWith(hex)) return { name: this.state.self.name };
    for (const c of Object.values(this.state.contacts)) if (c.key.startsWith(hex)) return c;
    return null;
  }

  private contactBytes(key: string): Uint8Array {
    if (!this.state.contacts[key]) throw new Error("unknown contact");
    return fromHex(key);
  }

  /**
   * Takes the contact off the radio and keeps it as removed, to be put back.
   * A node the radio never kept only leaves the list. One the radio has
   * already let go of counts as removed.
   */
  async removeContact(key: string, by: RemovedBy = "you"): Promise<void> {
    const contact = this.state.contacts[key];
    if (!contact) throw new Error("unknown contact");
    if (!contact.unsaved) {
      try {
        await this.need().removeContact(fromHex(key));
      } catch (error) {
        if (!(error instanceof MeshCoreError && error.code === ErrCode.NotFound)) throw error;
      }
    }
    const contacts = { ...this.state.contacts };
    delete contacts[key];
    this.set({ contacts, removed: this.withRemoved([contact], by), contactsFull: false });
  }

  private stopRemoval = false;

  /**
   * Takes these contacts off the radio one at a time, with `removing` counting
   * them. Stops when asked, or at the first failure, the link dropping
   * included; what was removed by then stays removed.
   */
  async removeContacts(keys: string[], by: RemovedBy): Promise<{ removed: string[]; error: Error | null }> {
    if (this.state.removing) throw new Error("already removing contacts");
    this.stopRemoval = false;
    const removed: string[] = [];
    let error: Error | null = null;
    this.set({ removing: { done: 0, total: keys.length } });
    try {
      for (const key of keys) {
        if (this.stopRemoval) break;
        if (!this.state.contacts[key]) continue;
        try {
          await this.removeContact(key, by);
        } catch (e) {
          error = e as Error;
          break;
        }
        removed.push(key);
        this.set({ removing: { done: removed.length, total: keys.length } });
      }
    } finally {
      this.set({ removing: null });
    }
    const who = by === "tidy" ? "tidy-up" : by === "radio" ? "radio" : "you";
    if (removed.length) this.log("contact", `${who} removed ${removed.length} ${removed.length === 1 ? "contact" : "contacts"}`);
    if (error) this.log("error", `removing contacts stopped: ${error.message}`);
    return { removed, error };
  }

  /** Stops `removeContacts` after the contact it is on. */
  stopRemoving(): void {
    this.stopRemoval = true;
  }

  /** A removed contact written back to the radio, or a node it did not keep, added to it. */
  async restoreContact(key: string): Promise<void> {
    const record = this.state.removed[key]?.contact ?? this.state.contacts[key];
    if (!record) throw new Error("unknown contact");
    try {
      await this.writeContact(saved(record));
    } catch (error) {
      if (error instanceof MeshCoreError && error.code === ErrCode.TableFull) throw new Error("The radio's memory is full. Remove a few contacts first.");
      throw error;
    }
    this.set({ removed: this.withoutRemoved([key]) });
  }

  /**
   * Adds a node that answered "who hears me" to the radio by the whole key it
   * answered with, before any advert of its was kept, so it can be signed in
   * to at once: the radio signs in to its contacts only. It answered from
   * direct range, so it is reached direct. It is written as the kind it said
   * it is, with no name, place or advert stamp: the radio takes a kindless
   * contact for a stand-in it clears when the advert comes, and one stamped
   * would refuse that advert as old. The advert fills them in when it comes;
   * signing in asks the node its name sooner (`learnName`). One taken off the
   * radio, or heard but not kept, goes back as it was known.
   */
  async addHeard(reply: DiscoverReply): Promise<void> {
    if (reply.key.length !== 64) throw new Error("The node sent only part of its key.");
    if (reply.type === AdvType.None) throw new Error("The node did not say what kind it is.");
    const known = this.state.contacts[reply.key];
    if (this.state.removed[reply.key] || known?.unsaved) return this.restoreContact(reply.key);
    if (known) return;
    const record: ContactRecord = {
      key: reply.key,
      prefix: reply.key.slice(0, 12),
      type: reply.type,
      flags: 0,
      outPathLen: 0,
      outPath: "",
      name: "",
      lastAdvert: 0,
      lat: 0,
      lon: 0,
      lastMod: 0,
      lastHeardAt: reply.at,
      pathSince: this.now(),
    };
    try {
      await this.writeContact(record);
    } catch (error) {
      if (error instanceof MeshCoreError && error.code === ErrCode.TableFull) throw new Error("The radio's memory is full. Remove a few contacts first.");
      throw error;
    }
    this.log("contact", `${reply.key.slice(0, 12)} added by its key, as it answered who hears this radio`);
  }

  /**
   * Adds a node by a key someone sent: typed in, or read off a link or a card.
   * Nothing heard on the air vouches for it, so it is written with the kind,
   * name and place it came with, no route and no advert stamp: the node's own
   * first advert then overwrites them, and the first message floods. One taken
   * off the radio, or heard but not kept, goes back as it was known.
   */
  async addByKey(node: { key: string; type: number; name: string; lat?: number | null | undefined; lon?: number | null | undefined }): Promise<void> {
    if (!/^[0-9a-f]{64}$/.test(node.key)) throw new Error("A node's key is 64 hex digits.");
    if (node.key === this.state.self?.key) throw new Error("This is this radio's own key.");
    const known = this.state.contacts[node.key];
    if (this.state.removed[node.key] || known?.unsaved) return this.restoreContact(node.key);
    if (known) return;
    const record: ContactRecord = {
      key: node.key,
      prefix: node.key.slice(0, 12),
      type: node.type,
      flags: 0,
      outPathLen: OUT_PATH_UNKNOWN,
      outPath: "",
      name: node.name,
      lastAdvert: 0,
      lat: node.lat ?? 0,
      lon: node.lon ?? 0,
      lastMod: 0,
      lastHeardAt: null,
      pathSince: null,
    };
    try {
      await this.writeContact(record);
    } catch (error) {
      if (error instanceof MeshCoreError && error.code === ErrCode.TableFull) throw new Error("The radio's memory is full. Remove a few contacts first.");
      throw error;
    }
    this.log("contact", `${node.name || record.prefix} added by its key`);
  }

  /** Drops these from the removed contacts for good, before their 90 days are up: they can no longer be put back. */
  forgetRemoved(keys: readonly string[]): void {
    if (!keys.some((k) => this.state.removed[k])) return;
    this.set({ removed: this.withoutRemoved([...keys]) });
  }

  /** Puts these back one at a time; stops at the first that fails. */
  async restoreContacts(keys: string[]): Promise<number> {
    let n = 0;
    for (const key of keys) {
      await this.restoreContact(key);
      n++;
    }
    return n;
  }

  async setFavourite(key: string, favourite: boolean): Promise<void> {
    const contact = this.state.contacts[key];
    if (!contact) throw new Error("unknown contact");
    const flags = favourite ? contact.flags | ContactFlag.Favourite : contact.flags & ~ContactFlag.Favourite;
    await this.writeContact({ ...contact, flags });
  }

  /** Trusts a contact with all three kinds at once; the radio's own settings say which of them it gets. */
  async setTrusted(key: string, trusted: boolean): Promise<void> {
    const contact = this.state.contacts[key];
    if (!contact) throw new Error("unknown contact");
    const flags = trusted ? contact.flags | TRUSTED : contact.flags & ~TRUSTED;
    await this.writeContact({ ...contact, flags });
  }

  /**
   * Lets a person run console commands on this radio over the air, or stops
   * it (MeshCore 1.18): reboot it, turn it off, change its name, PIN and
   * frequency, read its Wi-Fi password. The radio keeps it as a contact flag.
   */
  async setRemoteControl(key: string, allowed: boolean): Promise<void> {
    const contact = this.state.contacts[key];
    if (!contact) throw new Error("unknown contact");
    const flags = allowed ? contact.flags | ContactFlag.RemoteCli : contact.flags & ~ContactFlag.RemoteCli;
    await this.writeContact({ ...contact, flags });
    this.log("contact", `${contact.name || contact.prefix} ${allowed ? "may" : "may no longer"} run commands on this radio`);
  }

  async renameContact(key: string, name: string): Promise<void> {
    const contact = this.state.contacts[key];
    if (!contact) throw new Error("unknown contact");
    await this.writeContact({ ...contact, name });
  }

  /**
   * Moves a node to where its admin has just put it. The radio keeps the
   * position the node's last advert gave, and the next advert brings the new
   * one; until then the radio's contact is written here. A node the radio does
   * not keep is moved in this client only.
   */
  async placeContact(key: string, lat: number, lon: number): Promise<void> {
    const contact = this.state.contacts[key];
    if (!contact) throw new Error("unknown contact");
    if (contact.unsaved) {
      this.set({ contacts: { ...this.state.contacts, [key]: { ...contact, lat, lon } } });
      return;
    }
    await this.writeContact({ ...contact, lat, lon });
  }

  private async writeContact(record: ContactRecord): Promise<void> {
    const client = this.need();
    const lastMod = unixNow();
    await client.addUpdateContact({
      publicKey: fromHex(record.key),
      type: record.type,
      flags: record.flags,
      outPathLen: record.outPathLen,
      outPath: fromHex(record.outPath),
      name: record.name,
      lastAdvert: record.lastAdvert,
      lat: record.lat,
      lon: record.lon,
      lastMod,
    });
    this.set({ contacts: { ...this.state.contacts, [record.key]: { ...saved(record), lastMod } } });
  }

  async resetPath(key: string): Promise<void> {
    await this.dropRoute(this.need(), key, "forgotten by hand");
  }

  // ---- routes ----
  //
  // The radio sends a direct message along the route it last learned for the
  // contact, and floods only when it knows none. It keeps a route until a new
  // one replaces it, however long ago the contact moved away, or this radio
  // did. So the session drops routes: before every message or request to a
  // contact whose flood is pinned, and once a route is older than its time
  // limit. The limit governs chats and rooms, and repeaters and sensors only
  // when the reader asks for it, or gives one node a limit of its own (#100).
  // A dropped route costs nothing on the air; the next message floods and its
  // acknowledgement brings a fresh route back, as the answer to a request does.

  /** What governs this contact's route once the defaults are filled in. */
  routePolicy(key: string): { flood: boolean; resetAfterMin: number | null } {
    const own = this.state.routing.contacts[key] ?? {};
    return {
      flood: own.flood ?? false,
      resetAfterMin: own.resetAfterMin !== undefined ? own.resetAfterMin : this.defaultRouteReset(key),
    };
  }

  /** The time limit this contact follows when it has none of its own. */
  defaultRouteReset(key: string): number | null {
    const { resetAfterMin, nodesToo } = this.state.routing;
    const contact = this.state.contacts[key];
    return !contact || nodesToo || isConversationType(contact.type) ? resetAfterMin : null;
  }

  /** Local ms at which the route to this contact will be dropped for its age; null when it will not be. */
  routeExpiresAt(key: string): number | null {
    const contact = this.state.contacts[key];
    if (!contact || contact.outPathLen === 0xff || contact.pathSince === null || this.routeSetByHand(key)) return null;
    const { flood, resetAfterMin } = this.routePolicy(key);
    if (flood || resetAfterMin === null) return null;
    return contact.pathSince + resetAfterMin * 60_000;
  }

  /**
   * Pins every message or request to this contact to a flood, or lets it use
   * routes again. A route written by hand waits out the pin and comes back
   * with it; offline, the next read of the contacts writes it back.
   */
  async setFloodPinned(key: string, flood: boolean): Promise<void> {
    const contact = this.needContact(key);
    this.setPolicy(key, { flood });
    this.log("path", `${contact.name || key.slice(0, 12)}: ${flood ? "everything to it floods" : "routes are used again"}`);
    if (!this.isReady) return;
    if (flood) {
      if (contact.outPathLen !== 0xff) await this.dropRoute(this.need(), key, "flood pinned");
      return;
    }
    const manual = this.manualRoute(key);
    if (!manual) return;
    await this.writeContact({ ...(this.state.contacts[key] ?? contact), ...manual, pathSince: this.now() });
    this.log("path", `${contact.name || key.slice(0, 12)}: route set by hand put back, ${pathHashes(manual.outPathLen, manual.outPath).join(" ") || "direct"}`);
  }

  /**
   * Lets the radio find the route to this contact by itself again: a pinned
   * flood is let go, and a route written by hand stays as if it had just
   * been learned, to age and give way like one. The contact's own time limit
   * goes too, so it follows the default.
   */
  async useLearnedRoutes(key: string): Promise<void> {
    const contact = this.needContact(key);
    const flooding = this.routePolicy(key).flood;
    const byHand = this.routeSetByHand(key);
    this.setPolicy(key, { flood: false, manual: undefined, resetAfterMin: undefined });
    const held = this.state.contacts[key] ?? contact;
    if (byHand) this.set({ contacts: { ...this.state.contacts, [key]: { ...held, pathSince: this.now() } } });
    this.log("path", `${contact.name || key.slice(0, 12)}: routes are learned again${flooding ? ", flood let go" : ""}${byHand ? ", the route set by hand kept as learned" : ""}`);
    void this.sweepRoutes();
  }

  /** Minutes a learned route to this contact is kept; null keeps it; undefined follows the default. */
  setRouteReset(key: string, minutes: number | null | undefined): void {
    this.needContact(key);
    this.setPolicy(key, { resetAfterMin: minutes });
    void this.sweepRoutes();
  }

  /** Minutes a learned route to a chat or a room is kept unless the contact says otherwise; null keeps it. */
  setDefaultRouteReset(minutes: number | null): void {
    this.set({ routing: { ...this.state.routing, resetAfterMin: minutes } });
    void this.sweepRoutes();
  }

  /** Whether the default limit holds for repeaters and sensors too. */
  setNodesRouteReset(on: boolean): void {
    const { nodesToo: _omit, ...routing } = this.state.routing;
    this.set({ routing: on ? { ...routing, nodesToo: true } : routing });
    void this.sweepRoutes();
  }

  private setPolicy(key: string, patch: { flood?: boolean; resetAfterMin?: number | null | undefined; manual?: string | undefined }): void {
    const current = this.state.routing.contacts[key] ?? {};
    const flood = "flood" in patch ? patch.flood : current.flood;
    const resetAfterMin = "resetAfterMin" in patch ? patch.resetAfterMin : current.resetAfterMin;
    const manual = "manual" in patch ? patch.manual : current.manual;
    // What follows the default is stored as absence.
    const policy: RoutePolicy = {};
    if (flood) policy.flood = true;
    if (resetAfterMin !== undefined) policy.resetAfterMin = resetAfterMin;
    if (manual !== undefined) policy.manual = manual;
    const contacts = { ...this.state.routing.contacts };
    if (Object.keys(policy).length === 0) delete contacts[key];
    else contacts[key] = policy;
    this.set({ routing: { ...this.state.routing, contacts } });
  }

  /**
   * Writes the route to a contact by hand: the relays in order, as hex hashes
   * of one size, none for a neighbour heard direct. It unpins a flood, and is
   * kept past the time limit until the radio learns a route of its own.
   * `learnedAt` puts back a route the radio had learned then, as learned.
   */
  async setRoute(key: string, hashes: string[], options: { learnedAt?: number | null } = {}): Promise<void> {
    const contact = this.needContact(key);
    const size = hashes[0] ? hashes[0].length / 2 : (this.state.device?.pathHashMode ?? 0) + 1;
    if (!Number.isInteger(size) || size < 1 || size > 4 || hashes.some((h) => h.length !== size * 2 || !/^[0-9a-f]+$/.test(h)) || hashes.length > 63 || hashes.length * size > 64) {
      throw new Error("not a route the radio can hold");
    }
    // A direct 0-hop route has no hashes regardless of pathHashMode; encoding mode bits in a
    // 0-hop outPathLen (e.g. 0x40 in 2-byte hash mode) mismatches radio/Rust normalization (#139).
    const outPathLen = hashes.length === 0 ? 0 : hashes.length | ((size - 1) << 6);
    // Kept at the radio's full width, as it hands contacts back.
    const outPath = hashes.join("").padEnd(128, "0");
    if (options.learnedAt !== undefined) {
      await this.writeContact({ ...contact, outPathLen, outPath, pathSince: options.learnedAt });
      this.log("path", `${contact.name || key.slice(0, 12)}: route put back, ${hashes.length ? hashes.join(" ") : "direct"}`);
      return;
    }
    await this.writeContact({ ...contact, outPathLen, outPath, pathSince: this.now() });
    this.setPolicy(key, { flood: false, manual: routeKey(outPathLen, outPath) });
    this.log("path", `${contact.name || key.slice(0, 12)}: route set by hand, ${hashes.length ? hashes.join(" ") : "direct"}`);
  }

  /** The route last written by hand for this contact, whatever the radio holds now; none while its flood is pinned. */
  private manualRoute(key: string): { outPathLen: number; outPath: string } | null {
    const own = this.state.routing.contacts[key];
    const manual = own?.manual;
    if (own?.flood || !manual || manual === "none") return null;
    const [len, hex = ""] = manual.split(":");
    return { outPathLen: Number(len), outPath: hex.padEnd(128, "0") };
  }

  /** Whether the route the radio holds for this contact is the one last written by hand. */
  routeSetByHand(key: string): boolean {
    const contact = this.state.contacts[key];
    const manual = this.state.routing.contacts[key]?.manual;
    return !!contact && !!manual && contact.outPathLen !== 0xff && manual === routeKey(contact.outPathLen, contact.outPath);
  }

  /** Why the route to this contact should go now, or null if it may stay. */
  private staleReason(contact: ContactRecord): string | null {
    if (contact.outPathLen === 0xff) return null;
    const { flood, resetAfterMin } = this.routePolicy(contact.key);
    if (flood) return "flood pinned";
    // A route written by hand is kept past the limit, until the radio learns one of its own.
    if (this.routeSetByHand(contact.key)) return null;
    if (resetAfterMin === null || contact.pathSince === null) return null;
    return this.now() - contact.pathSince >= resetAfterMin * 60_000 ? `older than ${resetAfterMin} min` : null;
  }

  private async dropRoute(client: MeshCoreClient, key: string, reason: string): Promise<void> {
    if (this.droppingRoutes.has(key)) return;
    this.droppingRoutes.add(key);
    // The route goes from the state at once. The command waits its turn behind whatever the
    // radio is busy with, and the contacts it streams after a connect take seconds over BLE
    // (74 took 4.6 s on an Android phone). Nothing sent after it can overtake it, so what
    // goes next to this contact floods. Should the radio refuse, the route comes back.
    const held = this.state.contacts[key];
    if (held && held.outPathLen !== 0xff) {
      this.set({ contacts: { ...this.state.contacts, [key]: { ...held, outPathLen: 0xff, pathSince: null } } });
    }
    try {
      await client.resetPath(this.contactBytes(key));
      const contact = this.state.contacts[key];
      if (!contact) return;
      // Again: the radio may have learned a route meanwhile, before the command reached it.
      this.set({ contacts: { ...this.state.contacts, [key]: { ...contact, outPathLen: 0xff, pathSince: null } } });
      this.log("path", `route to ${contact.name || key.slice(0, 12)} dropped: ${reason}`);
    } catch (error) {
      const now = this.state.contacts[key];
      if (held && held.outPathLen !== 0xff && now && now.outPathLen === 0xff) {
        this.set({ contacts: { ...this.state.contacts, [key]: { ...now, outPathLen: held.outPathLen, outPath: held.outPath, pathSince: held.pathSince } } });
      }
      throw error;
    } finally {
      this.droppingRoutes.delete(key);
    }
  }

  /** Drops every route past its time or pinned to a flood. Runs on a timer while connected. */
  private async sweepRoutes(): Promise<void> {
    const client = this.client;
    if (!client || client.isClosed || this.state.status !== "ready") return;
    for (const contact of Object.values(this.state.contacts)) {
      const reason = this.staleReason(contact);
      if (!reason) continue;
      try {
        await this.dropRoute(client, contact.key, reason);
      } catch (error) {
        this.log("error", `could not drop the route to ${contact.name}: ${(error as Error).message}`);
      }
    }
  }

  async shareContact(key: string): Promise<void> {
    await this.need().shareContact(this.contactBytes(key));
  }

  /** The bytes of an advert, as `exportContact` gives them or a link carries them. */
  async importContact(advert: Uint8Array): Promise<void> {
    await this.need().importContact(advert);
    await this.refreshContacts();
  }

  exportContact(key?: string): Promise<Uint8Array> {
    return this.need().exportContact(key ? this.contactBytes(key) : undefined);
  }

  // ---- channels ----

  async refreshChannels(): Promise<void> {
    const client = this.need();
    const max = this.state.device?.maxChannels ?? 8;
    const channels: ChannelRecord[] = [];
    for (let i = 0; i < max; i++) {
      try {
        const ch = await client.getChannel(i);
        const secret = toHex(ch.secret);
        if (isEmptySlot(ch.name, secret)) continue;
        channels.push({ index: i, name: ch.name, secret });
      } catch (error) {
        if (error instanceof MeshCoreError) break;
        throw error;
      }
    }
    this.takeChannels(channels);
  }

  async setChannel(index: number, name: string, secret: Uint8Array): Promise<void> {
    await this.need().setChannel(index, name, secret);
    const record: ChannelRecord = { index, name, secret: toHex(secret) };
    const channels = this.state.channels.filter((c) => c.index !== index).concat(record);
    channels.sort((a, b) => a.index - b.index);
    this.takeChannels(channels);
  }

  async clearChannel(index: number): Promise<void> {
    await this.need().setChannel(index, "", new Uint8Array(16));
    this.set({ channels: this.state.channels.filter((c) => c.index !== index) });
  }

  /**
   * The radio's channels, as read or written. A slot that holds another key
   * than the one its chat's history was written under had its channel taken
   * off and another put in its place: that history is the old channel's, and
   * goes rather than show as the new one's (#104).
   */
  private takeChannels(channels: ChannelRecord[]): void {
    const chatKeys = { ...this.state.chatKeys };
    const stale = new Set<string>();
    for (const channel of channels) {
      const conversation = channelConversation(channel.index);
      const known = chatKeys[conversation];
      if (known !== undefined && known !== channel.secret) stale.add(conversation);
      chatKeys[conversation] = channel.secret;
    }
    const messages = stale.size ? this.state.messages.filter((m) => !stale.has(m.conversation)) : this.state.messages;
    if (messages.length === this.state.messages.length) {
      this.set({ channels, chatKeys });
      return;
    }
    const unread = { ...this.state.unread };
    for (const conversation of stale) {
      delete unread[conversation];
      this.marksTold.delete(conversation);
      this.pendingMarks.delete(conversation);
      this.dropPendingPeerMetaFor(conversation);
    }
    this.log("message", `dropped ${this.state.messages.length - messages.length} messages of channels no longer on the radio, from ${[...stale].join(", ")}`);
    this.set({ channels, chatKeys, messages, unread });
  }

  // ---- messages ----

  /** Subscribes to incoming MCRS v2 binary P2P datagrams (`TXT_TYPE_PEER_DATA`). */
  onPeerData(listener: (packet: IncomingPeerData) => void): () => void {
    this.peerDataListeners.add(listener);
    return () => this.peerDataListeners.delete(listener);
  }

  /** Subscribes to delivery / ACK status updates for outbound MCRS v2 binary P2P datagrams. */
  onPeerDataDelivery(listener: (event: PeerDataDelivery) => void): () => void {
    this.peerDataDeliveryListeners.add(listener);
    return () => this.peerDataDeliveryListeners.delete(listener);
  }

  private peerDataRadio(): AirtimeRadio {
    const self = this.state.self;
    if (self && self.bandwidthHz > 0 && self.spreadingFactor > 0 && self.codingRate > 0) {
      return self;
    }
    return FALLBACK_AIRTIME_RADIO;
  }

  private peerDataHashSize(contact: ContactRecord | undefined): number {
    if (!contact || contact.outPathLen === 0xff) return 2;
    return (contact.outPathLen >> 6) + 1;
  }

  private peerDataHops(contact: ContactRecord | undefined): number | null {
    if (!contact || contact.outPathLen === 0xff) return null;
    return contact.outPathLen & 63;
  }

  private estimatePeerDataAirtime(contact: ContactRecord | undefined, payloadLen: number): number {
    const hops = this.peerDataHops(contact) ?? 0;
    return peerDataAirtimeMs(payloadLen, hops, this.peerDataHashSize(contact), this.peerDataRadio());
  }

  private estimatePeerDataTimeout(contact: ContactRecord | undefined, payloadLen: number): number {
    const hops = this.peerDataHops(contact);
    const airtime = this.estimatePeerDataAirtime(contact, payloadLen);
    if (hops === null) {
      return this.peerDataGuard.ackTimeoutMs(500 + 16 * airtime, true);
    }
    return this.peerDataGuard.ackTimeoutMs(500 + (hops + 1) * 6 * airtime, false);
  }

  /** Returns the current route, queue, flood-cooldown and airtime status for a peer. */
  peerDataRouteStatus(contactKey: string): PeerDataRouteStatus | null {
    const contact = this.state.contacts[contactKey];
    if (!contact) return null;
    const now = this.now();
    const hops = this.peerDataHops(contact);
    const manual = this.routeSetByHand(contactKey);
    const mode: "direct" | "flood" = hops === null ? "flood" : "direct";
    const healthy = mode === "direct" && (manual || (hops ?? 0) <= this.peerDataGuard.policy.maxDirectHops);
    const queuedCount =
      (this.peerDataInFlight.has(contactKey) ? 1 : 0) + (this.peerDataQueues.get(contactKey)?.length ?? 0);
    const sampleAirtime = this.estimatePeerDataAirtime(contact, 24);
    const channelBusy = this.peerDataGuard.isChannelBusy(now);
    const airtimeWaitMs = Math.max(
      this.peerDataGuard.airtimeWaitMs(sampleAirtime, now),
      channelBusy ? this.peerDataGuard.policy.rxBusyDeferMs : 0,
    );
    return {
      contactKey,
      peerPrefix: contact.prefix.toLowerCase(),
      mode,
      hops,
      manual,
      healthy,
      floodCooldownRemainingMs: this.peerDataGuard.floodCooldownRemainingMs(contactKey, now),
      queuedCount,
      airtimeWaitMs,
      channelBusy,
    };
  }

  /** Cancels queued (not yet transmitted) peerData packets for `(contactKey, appId)`, optionally filtered by `replaceKey`. */
  cancelPeerData(contactKey: string, appId: number, replaceKey?: string): number {
    const queue = this.peerDataQueues.get(contactKey);
    if (!queue || queue.length === 0) return 0;
    const kept: OutboundPeerData[] = [];
    let removed = 0;
    for (const item of queue) {
      if (item.appId === appId && (replaceKey === undefined || item.replaceKey === replaceKey)) {
        item.done = true;
        removed += 1;
        this.emitPeerDataDelivery({
          packetId: item.packetId,
          appId: item.appId,
          contactKey: item.contactKey,
          status: "replaced",
          attempt: item.attempt,
        });
      } else {
        kept.push(item);
      }
    }
    if (kept.length === 0) {
      this.peerDataQueues.delete(contactKey);
      this.clearPeerDataPumpTimer(contactKey);
    } else {
      this.peerDataQueues.set(contactKey, kept);
    }
    return removed;
  }

  /**
   * Sends an encrypted, ACK-confirmed binary P2P datagram to a contact over MCRS v2.
   *
   * Enforces per-peer FIFO serialization (`in-flight = 1`), automatic RX→TX
   * turnaround pauses, global airtime/rate budgeting, channel-busy deferral,
   * flood-size limits, manual-route preservation, and per-peer flood cooldowns
   * so no caller (UI mini-app or background worker) can saturate the mesh.
   */
  async sendPeerData(
    contactKey: string,
    appId: number,
    payload: Uint8Array,
    options: PeerDataSendOptions = {},
  ): Promise<PeerDataSendHandle> {
    this.need();
    if (!hasMcrsCap(this.state.mcrs, McrsCap.PeerData)) {
      throw new Error("connected radio does not support MCRS v2 peer data");
    }
    const contact = this.state.contacts[contactKey];
    if (!contact) throw new Error("contact not found");
    const policy = this.peerDataGuard.policy;
    const isFloodRoute = contact.outPathLen === 0xff;
    const directOnly = options.directOnly === true;
    if (isFloodRoute && directOnly) {
      throw new Error("direct route required; no path to peer");
    }
    if (isFloodRoute && payload.length > policy.maxFloodPayloadBytes) {
      throw new Error(
        `payload too large for flood (${payload.length} B > ${policy.maxFloodPayloadBytes} B); direct route required`,
      );
    }

    const payloadCopy = payload.slice();
    const payloadHex = toHex(payloadCopy);

    // Coalesce identical payload already in-flight or queued for this peer.
    const inFlight = this.peerDataInFlight.get(contactKey);
    if (inFlight && !inFlight.done && inFlight.appId === appId && inFlight.payloadHex === payloadHex) {
      return {
        packetId: inFlight.packetId,
        flood: inFlight.lastFlood,
        ackTag: inFlight.lastAckTag,
        estTimeoutMs: inFlight.lastEstTimeoutMs,
        queued: false,
        coalesced: true,
      };
    }

    const queue = this.peerDataQueues.get(contactKey) ?? [];
    const dupQueued = queue.find((item) => item.appId === appId && item.payloadHex === payloadHex);
    if (dupQueued) {
      return {
        packetId: dupQueued.packetId,
        flood: isFloodRoute,
        ackTag: 0,
        estTimeoutMs: this.estimatePeerDataTimeout(contact, payloadCopy.length),
        queued: true,
        coalesced: true,
      };
    }

    const prefix = fromHex(contact.prefix);
    const timestamp = unixNow();
    const packetId = `pd:${newId(this.now())}`;
    const maxAttempts =
      options.retry === false ? 1 : Math.max(1, Math.min(policy.maxAttempts, options.maxAttempts ?? policy.maxAttempts));

    // Replace queued packet sharing the same replaceKey (e.g. repeated sync requests).
    if (options.replaceKey) {
      const idx = queue.findIndex((item) => item.appId === appId && item.replaceKey === options.replaceKey);
      if (idx !== -1) {
        const prev = queue[idx]!;
        prev.done = true;
        this.emitPeerDataDelivery({
          packetId: prev.packetId,
          appId: prev.appId,
          contactKey: prev.contactKey,
          status: "replaced",
          attempt: prev.attempt,
        });
        const replacement: OutboundPeerData = {
          packetId,
          appId,
          contactKey,
          recipientPrefix: prefix,
          payload: payloadCopy,
          payloadHex,
          replaceKey: options.replaceKey,
          directOnly,
          timestamp,
          attempt: 0,
          maxAttempts,
          ackTags: new Set(),
          lastFlood: isFloodRoute,
          lastAckTag: 0,
          lastEstTimeoutMs: this.estimatePeerDataTimeout(contact, payloadCopy.length),
          deferCount: 0,
          timer: null,
          done: false,
        };
        queue[idx] = replacement;
        this.emitPeerDataDelivery({
          packetId,
          appId,
          contactKey,
          status: "queued",
          attempt: 0,
          flood: isFloodRoute,
        });
        return {
          packetId,
          flood: isFloodRoute,
          ackTag: 0,
          estTimeoutMs: replacement.lastEstTimeoutMs,
          queued: true,
        };
      }
    }

    if (queue.length >= policy.maxQueuePerPeer) {
      throw new Error("peer data queue full; wait for pending packets");
    }

    const entry: OutboundPeerData = {
      packetId,
      appId,
      contactKey,
      recipientPrefix: prefix,
      payload: payloadCopy,
      payloadHex,
      ...(options.replaceKey ? { replaceKey: options.replaceKey } : {}),
      directOnly,
      timestamp,
      attempt: 0,
      maxAttempts,
      ackTags: new Set(),
      lastFlood: isFloodRoute,
      lastAckTag: 0,
      lastEstTimeoutMs: this.estimatePeerDataTimeout(contact, payloadCopy.length),
      deferCount: 0,
      timer: null,
      done: false,
    };

    const now = this.now();
    const airtimeMs = this.estimatePeerDataAirtime(contact, payloadCopy.length);
    const delay = this.peerDataGuard.checkTransmitDelay(
      contactKey, airtimeMs, isFloodRoute, now, entry.replaceKey ? undefined : appId,
    );

    // Fast path: nothing in flight, nothing queued, and guard permits immediate TX.
    if (!this.peerDataSubmitting && !this.peerDataInFlight.has(contactKey) && queue.length === 0 && delay.delayMs === 0) {
      this.peerDataInFlight.set(contactKey, entry);
      try {
        const sent = await this.transmitPeerDataInitial(entry);
        return { packetId, ...sent, queued: false };
      } catch (error) {
        entry.done = true;
        if (this.peerDataInFlight.get(contactKey) === entry) {
          this.peerDataInFlight.delete(contactKey);
        }
        this.emitPeerDataDelivery({
          packetId,
          appId,
          contactKey,
          status: "failed",
          attempt: 0,
          error: (error as Error).message,
        });
        void this.pumpPeerDataQueue(contactKey);
        throw error;
      }
    }

    // Serialized or deferred path: enqueue FIFO and wake when ready.
    queue.push(entry);
    this.peerDataQueues.set(contactKey, queue);
    if (!this.peerDataInFlight.has(contactKey) && queue.length === 1 && delay.delayMs > 0 && delay.reason) {
      entry.lastDeferReason = delay.reason;
      this.emitPeerDataDelivery({
        packetId,
        appId,
        contactKey,
        status: "deferred",
        attempt: 0,
        flood: isFloodRoute,
        retryAfterMs: delay.delayMs,
        reason: delay.reason,
      });
      this.schedulePeerDataPump(contactKey, delay.delayMs);
    } else {
      this.emitPeerDataDelivery({
        packetId,
        appId,
        contactKey,
        status: "queued",
        attempt: 0,
        flood: isFloodRoute,
      });
      if (!this.peerDataInFlight.has(contactKey)) {
        this.schedulePeerDataPump(contactKey, delay.delayMs || PEER_DATA_REPLY_RECHECK_MS);
      }
    }
    return {
      packetId,
      flood: isFloodRoute,
      ackTag: 0,
      estTimeoutMs: entry.lastEstTimeoutMs,
      queued: true,
    };
  }

  private async transmitPeerDataInitial(
    entry: OutboundPeerData,
  ): Promise<{ flood: boolean; ackTag: number; estTimeoutMs: number }> {
    const client = this.need();
    this.peerDataSubmitting = entry;
    let sent;
    try {
      sent = await client.sendPeerData(entry.recipientPrefix, entry.appId, entry.payload, {
        attempt: 0,
        timestamp: entry.timestamp,
      });
    } finally {
      if (this.peerDataSubmitting === entry) this.peerDataSubmitting = undefined;
    }
    const now = this.now();
    const contact = this.state.contacts[entry.contactKey];
    const airtimeMs = this.estimatePeerDataAirtime(sent.flood ? undefined : contact, entry.payload.length);
    this.peerDataGuard.recordTx(entry.contactKey, airtimeMs, sent.flood, now);
    entry.ackTags.add(sent.ackTag);
    entry.lastFlood = sent.flood;
    entry.lastAckTag = sent.ackTag;
    entry.lastEstTimeoutMs = sent.estTimeoutMs;
    if (!entry.done) {
      this.emitPeerDataDelivery({
        packetId: entry.packetId,
        appId: entry.appId,
        contactKey: entry.contactKey,
        status: "sent",
        attempt: 0,
        flood: sent.flood,
      });
      this.armPeerDataRetry(entry, sent.estTimeoutMs, sent.flood);
    }
    return sent;
  }

  private clearPeerDataPumpTimer(contactKey: string): void {
    const timer = this.peerDataPumpTimers.get(contactKey);
    if (timer) {
      clearTimeout(timer);
      this.peerDataPumpTimers.delete(contactKey);
    }
  }

  private schedulePeerDataPump(contactKey: string, delayMs: number): void {
    this.clearPeerDataPumpTimer(contactKey);
    const wait = Math.max(1, Math.ceil(delayMs));
    const timer = setTimeout(() => {
      this.peerDataPumpTimers.delete(contactKey);
      void this.pumpPeerDataQueue(contactKey);
    }, wait);
    (timer as { unref?: () => void }).unref?.();
    this.peerDataPumpTimers.set(contactKey, timer);
  }

  /** Re-evaluates a deferred queue immediately (e.g. when a direct route arrives during flood cooldown). */
  private wakePeerDataQueue(contactKey: string): void {
    if (this.peerDataInFlight.has(contactKey)) return;
    const queue = this.peerDataQueues.get(contactKey);
    if (!queue || queue.length === 0) return;
    this.clearPeerDataPumpTimer(contactKey);
    void this.pumpPeerDataQueue(contactKey);
  }

  private async pumpPeerDataQueue(contactKey: string): Promise<void> {
    if (!this.client || this.peerDataInFlight.has(contactKey)) return;
    const queue = this.peerDataQueues.get(contactKey);
    if (!queue || queue.length === 0) return;

    while (queue.length > 0 && !this.peerDataInFlight.has(contactKey) && this.client) {
      const next = queue[0]!;
      if (next.done) {
        queue.shift();
        continue;
      }
      const contact = this.state.contacts[contactKey];
      if (!contact) {
        queue.shift();
        next.done = true;
        this.emitPeerDataDelivery({
          packetId: next.packetId,
          appId: next.appId,
          contactKey,
          status: "failed",
          attempt: 0,
          error: "contact not found",
        });
        continue;
      }
      const isFloodRoute = contact.outPathLen === 0xff;
      if (isFloodRoute && next.directOnly) {
        queue.shift();
        next.done = true;
        this.emitPeerDataDelivery({
          packetId: next.packetId,
          appId: next.appId,
          contactKey,
          status: "failed",
          attempt: 0,
          error: "direct route required; no path to peer",
        });
        continue;
      }
      if (isFloodRoute && next.payload.length > this.peerDataGuard.policy.maxFloodPayloadBytes) {
        queue.shift();
        next.done = true;
        this.emitPeerDataDelivery({
          packetId: next.packetId,
          appId: next.appId,
          contactKey,
          status: "failed",
          attempt: 0,
          error: `payload too large for flood (${next.payload.length} B > ${this.peerDataGuard.policy.maxFloodPayloadBytes} B); direct route required`,
        });
        continue;
      }

      const now = this.now();
      const airtimeMs = this.estimatePeerDataAirtime(contact, next.payload.length);
      const delay = this.peerDataGuard.checkTransmitDelay(
        contactKey, airtimeMs, isFloodRoute, now, next.replaceKey ? undefined : next.appId,
      );
      if (delay.delayMs > 0) {
        if (delay.reason && next.lastDeferReason !== delay.reason) {
          next.lastDeferReason = delay.reason;
          this.emitPeerDataDelivery({
            packetId: next.packetId,
            appId: next.appId,
            contactKey,
            status: "deferred",
            attempt: 0,
            flood: isFloodRoute,
            retryAfterMs: delay.delayMs,
            reason: delay.reason,
          });
        }
        this.schedulePeerDataPump(contactKey, delay.delayMs);
        break;
      }

      if (this.peerDataSubmitting) {
        this.schedulePeerDataPump(contactKey, PEER_DATA_REPLY_RECHECK_MS);
        return;
      }
      queue.shift();
      if (queue.length === 0) this.peerDataQueues.delete(contactKey);
      next.timestamp = unixNow();
      this.peerDataInFlight.set(contactKey, next);
      try {
        await this.transmitPeerDataInitial(next);
      } catch (error) {
        next.done = true;
        if (this.peerDataInFlight.get(contactKey) === next) {
          this.peerDataInFlight.delete(contactKey);
        }
        this.emitPeerDataDelivery({
          packetId: next.packetId,
          appId: next.appId,
          contactKey,
          status: "failed",
          attempt: 0,
          error: (error as Error).message,
        });
        continue;
      }
      break;
    }

    if ((this.peerDataQueues.get(contactKey)?.length ?? 0) === 0) {
      this.peerDataQueues.delete(contactKey);
    }
  }

  private finishPeerDataInFlight(entry: OutboundPeerData): void {
    if (entry.timer) {
      clearTimeout(entry.timer);
      entry.timer = null;
    }
    entry.done = true;
    if (this.peerDataInFlight.get(entry.contactKey) === entry) {
      this.peerDataInFlight.delete(entry.contactKey);
    }
    void this.pumpPeerDataQueue(entry.contactKey);
  }

  private dropPeerDataQueues(reason: string): void {
    this.peerDataSubmitting = undefined;
    for (const timer of this.peerDataPumpTimers.values()) clearTimeout(timer);
    this.peerDataPumpTimers.clear();
    for (const entry of this.peerDataInFlight.values()) {
      if (entry.timer) clearTimeout(entry.timer);
      entry.timer = null;
      if (!entry.done) {
        entry.done = true;
        this.emitPeerDataDelivery({
          packetId: entry.packetId,
          appId: entry.appId,
          contactKey: entry.contactKey,
          status: "failed",
          attempt: entry.attempt,
          error: reason,
        });
      }
    }
    this.peerDataInFlight.clear();
    for (const queue of this.peerDataQueues.values()) {
      for (const entry of queue) {
        if (!entry.done) {
          entry.done = true;
          this.emitPeerDataDelivery({
            packetId: entry.packetId,
            appId: entry.appId,
            contactKey: entry.contactKey,
            status: "failed",
            attempt: entry.attempt,
            error: reason,
          });
        }
      }
    }
    this.peerDataQueues.clear();
    this.peerDataGuard.resetChannelState();
  }

  /** Drains the companion's MCRS v2 `peer_data_queue` until empty. */
  async syncPeerData(): Promise<void> {
    if (!this.client || !hasMcrsCap(this.state.mcrs, McrsCap.PeerData)) return;
    if (this.syncingPeerData) {
      this.syncPeerDataAgain = true;
      return;
    }
    this.syncingPeerData = true;
    try {
      const client = this.client;
      while (this.client === client) {
        const frame = await client.syncNextPeerData();
        if (!frame) break;
        this.deliverIncomingPeerData(frame, false);
      }
    } catch (error) {
      this.log("error", `syncPeerData: ${(error as Error).message}`);
    } finally {
      this.syncingPeerData = false;
      if (this.syncPeerDataAgain) {
        this.syncPeerDataAgain = false;
        void this.syncPeerData();
      }
    }
  }

  private armPeerDataRetry(entry: OutboundPeerData, estTimeoutMs: number, lastFlood: boolean): void {
    if (entry.timer) clearTimeout(entry.timer);
    // After a flood attempt, never fire a second back-to-back flood: wait the full flood ACK
    // window, then only retry if a direct route arrived meanwhile; otherwise stop unconfirmed.
    const canAttemptMore = entry.attempt + 1 < entry.maxAttempts;
    const waitMs = this.peerDataGuard.nextWaitMs(entry.attempt, canAttemptMore && !lastFlood, estTimeoutMs, lastFlood);
    entry.timer = setTimeout(() => {
      entry.timer = null;
      if (entry.done) return;
      const contact = this.state.contacts[entry.contactKey];
      const stillFlood = !contact || contact.outPathLen === 0xff;
      if (entry.attempt + 1 >= entry.maxAttempts || (lastFlood && stillFlood)) {
        this.finishPeerDataInFlight(entry);
        this.emitPeerDataDelivery({
          packetId: entry.packetId,
          appId: entry.appId,
          contactKey: entry.contactKey,
          status: "unconfirmed",
          attempt: entry.attempt,
          flood: lastFlood,
        });
        return;
      }
      void this.retryPeerData(entry, lastFlood);
    }, waitMs);
    (entry.timer as { unref?: () => void }).unref?.();
  }

  private async retryPeerData(entry: OutboundPeerData, lastFlood: boolean): Promise<void> {
    if (entry.done || !this.client) return;
    const client = this.client;
    const policy = this.peerDataGuard.policy;
    const now = this.now();
    const contact = this.state.contacts[entry.contactKey];
    const currentlyFlood = !contact || contact.outPathLen === 0xff;
    const nextAttempt = entry.attempt + 1;

    // Decide whether this retry should perform a rate-limited path discovery (resetPath + 1 flood).
    const wantPathDiscovery =
      !lastFlood &&
      !currentlyFlood &&
      nextAttempt === policy.directTriesBeforeBackoff &&
      !entry.directOnly &&
      !this.routeSetByHand(entry.contactKey) &&
      entry.payload.length <= policy.maxFloodPayloadBytes &&
      this.peerDataGuard.floodCooldownRemainingMs(entry.contactKey, now) === 0;

    const willFlood = currentlyFlood || wantPathDiscovery;

    // Never flood oversized payloads or violate directOnly even if the route was cleared mid-flight.
    if (willFlood && (entry.directOnly || entry.payload.length > policy.maxFloodPayloadBytes)) {
      this.finishPeerDataInFlight(entry);
      this.emitPeerDataDelivery({
        packetId: entry.packetId,
        appId: entry.appId,
        contactKey: entry.contactKey,
        status: "unconfirmed",
        attempt: entry.attempt,
        flood: lastFlood,
      });
      return;
    }

    // If the route disappeared externally while flood cooldown is active, stop rather than flooding.
    if (currentlyFlood && this.peerDataGuard.floodCooldownRemainingMs(entry.contactKey, now) > 0) {
      this.finishPeerDataInFlight(entry);
      this.emitPeerDataDelivery({
        packetId: entry.packetId,
        appId: entry.appId,
        contactKey: entry.contactKey,
        status: "unconfirmed",
        attempt: entry.attempt,
        flood: lastFlood,
      });
      return;
    }

    const airtimeMs = this.estimatePeerDataAirtime(willFlood ? undefined : contact, entry.payload.length);
    const delay = this.peerDataGuard.checkTransmitDelay(entry.contactKey, airtimeMs, willFlood, now);
    if (delay.delayMs > 0) {
      entry.deferCount += 1;
      if (entry.deferCount > 6) {
        this.finishPeerDataInFlight(entry);
        this.emitPeerDataDelivery({
          packetId: entry.packetId,
          appId: entry.appId,
          contactKey: entry.contactKey,
          status: "unconfirmed",
          attempt: entry.attempt,
          flood: lastFlood,
        });
        return;
      }
      this.emitPeerDataDelivery({
        packetId: entry.packetId,
        appId: entry.appId,
        contactKey: entry.contactKey,
        status: "deferred",
        attempt: entry.attempt,
        flood: willFlood,
        retryAfterMs: delay.delayMs,
        ...(delay.reason ? { reason: delay.reason } : {}),
      });
      entry.timer = setTimeout(() => {
        entry.timer = null;
        if (!entry.done) void this.retryPeerData(entry, lastFlood);
      }, delay.delayMs);
      (entry.timer as { unref?: () => void }).unref?.();
      return;
    }

    if (this.peerDataSubmitting) {
      entry.timer = setTimeout(() => {
        entry.timer = null;
        if (!entry.done) void this.retryPeerData(entry, lastFlood);
      }, PEER_DATA_REPLY_RECHECK_MS);
      (entry.timer as { unref?: () => void }).unref?.();
      return;
    }
    this.peerDataSubmitting = entry;
    try {
      entry.attempt = nextAttempt;
      this.emitPeerDataDelivery({
        packetId: entry.packetId,
        appId: entry.appId,
        contactKey: entry.contactKey,
        status: "retrying",
        attempt: entry.attempt,
        flood: willFlood,
      });
      if (wantPathDiscovery) {
        await this.dropRoute(client, entry.contactKey, "peer data path discovery").catch(() => undefined);
      }
      if (entry.done || this.client !== client) return;
      const sent = await client.sendPeerData(entry.recipientPrefix, entry.appId, entry.payload, {
        attempt: entry.attempt,
        timestamp: entry.timestamp,
      });
      const txNow = this.now();
      const txContact = this.state.contacts[entry.contactKey];
      const txAirtime = this.estimatePeerDataAirtime(sent.flood ? undefined : txContact, entry.payload.length);
      this.peerDataGuard.recordTx(entry.contactKey, txAirtime, sent.flood, txNow);
      if (entry.done) return;
      entry.ackTags.add(sent.ackTag);
      entry.lastFlood = sent.flood;
      entry.lastAckTag = sent.ackTag;
      entry.lastEstTimeoutMs = sent.estTimeoutMs;
      this.armPeerDataRetry(entry, sent.estTimeoutMs, sent.flood);
    } catch (error) {
      if (entry.done) return;
      this.finishPeerDataInFlight(entry);
      this.emitPeerDataDelivery({
        packetId: entry.packetId,
        appId: entry.appId,
        contactKey: entry.contactKey,
        status: "failed",
        attempt: entry.attempt,
        error: (error as Error).message,
      });
    } finally {
      if (this.peerDataSubmitting === entry) this.peerDataSubmitting = undefined;
    }
  }

  private confirmPeerDataAck(ackTag: number, roundTripMs: number): boolean {
    for (const entry of this.peerDataInFlight.values()) {
      if (!entry.ackTags.has(ackTag)) continue;
      const wasDone = entry.done;
      this.finishPeerDataInFlight(entry);
      if (!wasDone) {
        this.heardFrom(entry.contactKey, this.now());
        this.emitPeerDataDelivery({
          packetId: entry.packetId,
          appId: entry.appId,
          contactKey: entry.contactKey,
          status: "delivered",
          attempt: entry.attempt,
          rttMs: roundTripMs,
        });
      }
      return true;
    }
    return false;
  }

  private deliverIncomingPeerData(frame: PeerDataFrame, mirrored: boolean): void {
    const peerPrefix = toHex(frame.senderPrefix);
    const dedupeKey = `${mirrored ? "m" : "i"}:${peerPrefix}:${frame.timestamp}:${frame.appId}:${toHex(frame.payload)}`;
    if (this.seenPeerData.has(dedupeKey)) return;
    this.seenPeerData.add(dedupeKey);
    if (this.seenPeerData.size > 512) {
      const oldest = this.seenPeerData.values().next().value;
      if (oldest !== undefined) this.seenPeerData.delete(oldest);
    }
    const contact = this.contactByPrefix(peerPrefix);
    if (contact && !mirrored) {
      const now = this.now();
      this.heardFrom(contact.key, Math.min(frame.timestamp * 1000, now));
      // Enforce RX→TX turnaround so synchronous app/worker auto-replies never collide with firmware ACK/PATH+ACK.
      this.peerDataGuard.recordPeerRx(contact.key, now);
    }
    const packet: IncomingPeerData = {
      appId: frame.appId,
      peerPrefix,
      peerKey: contact?.key ?? null,
      payload: frame.payload,
      timestamp: frame.timestamp,
      snr: frame.snr,
      hops: frame.hops,
      ...(mirrored ? { mirrored: true } : {}),
    };
    for (const listener of this.peerDataListeners) {
      try {
        listener(packet);
      } catch (error) {
        console.error("peerData listener threw", error);
      }
    }
  }

  private emitPeerDataDelivery(event: PeerDataDelivery): void {
    for (const listener of this.peerDataDeliveryListeners) {
      try {
        listener(event);
      } catch (error) {
        console.error("peerDataDelivery listener threw", error);
      }
    }
  }

  /** The conversation on screen; its messages arrive read. Unread reactions clear as the view brings their messages into sight. */
  focus(conversation: string | null): void {
    this.focused = conversation;
    if (conversation) this.clearUnread(conversation);
  }

  private clearUnread(conversation: string): void {
    if (!this.state.unread[conversation]) return;
    const unread = { ...this.state.unread };
    delete unread[conversation];
    this.set({ unread });
    this.markLater(conversation);
  }

  /** Clears a chat's unread messages and unread reactions together. */
  markRead(conversation: string): void {
    const hadUnread = !!this.state.unread[conversation];
    const messages = this.withoutUnreadReactions(conversation);
    if (!hadUnread && !messages) return;
    const patch: Partial<SessionState> = {};
    if (hadUnread) {
      const unread = { ...this.state.unread };
      delete unread[conversation];
      patch.unread = unread;
    }
    if (messages) patch.messages = messages;
    this.set(patch);
    if (hadUnread) this.markLater(conversation);
  }

  /**
   * Marks unread reactions in a chat as seen; with `messageIds`, only those on
   * the named messages, as they scroll into sight.
   */
  markReactionsRead(conversation: string, messageIds?: readonly string[]): void {
    const messages = this.withoutUnreadReactions(conversation, messageIds);
    if (messages) this.set({ messages });
  }

  /** The message list with unread reaction flags stripped from `conversation` (or specific messages), or null if none had any. */
  private withoutUnreadReactions(conversation: string, messageIds?: readonly string[]): MessageRecord[] | null {
    const pick = messageIds ? new Set(messageIds) : null;
    if (pick && pick.size === 0) return null;
    let changed = false;
    const messages = this.state.messages.map((m) => {
      if (m.conversation !== conversation) return m;
      if (pick && !pick.has(m.id)) return m;
      if (!m.reactions?.some((r) => r.unread)) return m;
      changed = true;
      return {
        ...m,
        reactions: m.reactions.map((r) => {
          if (!r.unread) return r;
          const { unread: _omit, ...rest } = r;
          return rest;
        }),
      };
    });
    return changed ? messages : null;
  }

  deleteConversation(conversation: string): void {
    this.marksTold.delete(conversation);
    this.pendingMarks.delete(conversation);
    this.dropPendingPeerMetaFor(conversation);
    const unread = { ...this.state.unread };
    delete unread[conversation];
    this.set({ messages: this.state.messages.filter((m) => m.conversation !== conversation), unread });
  }

  /**
   * History kept for this radio elsewhere, brought in beside what is here. A
   * message already here (the same text, stamp and sender in the same chat)
   * is not added again, so bringing the same file in twice adds nothing; one
   * whose id is taken by another message gets an id of its own. A contact the
   * radio holds stays as the radio has it; one it does not hold is kept as
   * removed, to be put back. Old messages are not unread.
   */
  importHistory(history: ImportedHistory): ImportSummary {
    if (!this.state.self) throw new Error("no radio");
    const same = (m: MessageRecord) =>
      [m.conversation, m.direction, m.timestamp, m.direction === "in" && m.conversation.startsWith("ch:") ? m.sender : m.senderPrefix, m.text].join("\n");
    const ids = new Set(this.state.messages.map((m) => m.id));
    const seen = new Set(this.state.messages.map(same));
    const added: MessageRecord[] = [];
    for (const m of history.messages) {
      const key = same(m);
      if (seen.has(key)) continue;
      const id = ids.has(m.id) ? newId(this.now()) : m.id;
      ids.add(id);
      seen.add(key);
      const reactions = m.reactions?.some((r) => r.unread)
        ? m.reactions.map(({ unread: _omit, ...r }) => r)
        : m.reactions;
      added.push(id === m.id && reactions === m.reactions ? m : { ...m, id, ...(reactions ? { reactions } : {}) });
    }

    const contacts = { ...this.state.contacts };
    const removed = { ...this.state.removed };
    const at = this.now();
    let gone = 0;
    for (const contact of history.contacts) {
      if (contacts[contact.key] || removed[contact.key]) continue;
      removed[contact.key] = { contact, at, by: "radio" };
      gone++;
    }
    for (const entry of history.removed) {
      if (contacts[entry.contact.key] || removed[entry.contact.key]) continue;
      // Kept as long as one removed now, however long ago it went.
      removed[entry.contact.key] = { ...entry, at };
      gone++;
    }
    let heard = 0;
    for (const node of history.heard) {
      if (contacts[node.key] || removed[node.key]) continue;
      contacts[node.key] = { ...node, unsaved: true };
      heard++;
    }

    // Filed by when they arrived, as the radio's own come in.
    const messages = added.length ? [...this.state.messages, ...added].sort((a, b) => a.receivedAt - b.receivedAt) : this.state.messages;
    this.set({ messages, contacts, removed });
    this.rebindOrphans();
    this.log("import", `brought in ${added.length} messages, ${gone} contacts not on the radio and ${heard} nodes heard`);
    return { messages: added.length, already: history.messages.length - added.length, removedContacts: gone, heard };
  }

  /** Drains the radio's queue. Re-entrant calls collapse into one more pass. */
  async syncMessages(): Promise<void> {
    if (this.state.syncing) {
      this.syncQueued = true;
      return;
    }
    const client = this.need();
    this.set({ syncing: true });
    let retries = 0;
    try {
      do {
        this.syncQueued = false;
        for (;;) {
          let frame;
          try {
            frame = await client.syncNextMessage();
          } catch (error) {
            // A lost USB frame need not mean a lost link. Give the stream a
            // quiet interval to discard its partial frame, then resume draining.
            if (
              !(error instanceof TimeoutError) || client.transport.kind !== "serial" ||
              retries >= 2 || this.client !== client || client.isClosed
            ) throw error;
            retries += 1;
            this.log("error", `${error.message}; retrying message sync (${retries}/2)`);
            await new Promise((resolve) => setTimeout(resolve, 1000));
            if (this.client !== client || client.isClosed) throw error;
            continue;
          }
          retries = 0;
          if (!frame) break;
          await this.receive(frame);
          if (this.keeping?.client === client) this.keeping.taken++;
        }
      } while (this.syncQueued);
    } finally {
      if (this.client === client) this.set({ syncing: false });
    }
  }

  /**
   * An answer nobody here asked for. A radio on Bluetooth and Wi-Fi at once
   * answers both links, so another app's read of the queue hands us its
   * message too: the radio gives each message out once, so it is taken here or
   * not at all. Anything but a likely late answer of our own says another app
   * is on the radio.
   */
  private onStray(client: MeshCoreClient, frame: ResponseFrame, late: boolean): void {
    if (this.client !== client) return;
    if (frame.kind === "contactMessage" || frame.kind === "channelMessage" || frame.kind === "channelData") {
      this.strayReceived = this.strayReceived
        .then(async () => {
          await this.receive(frame);
        })
        .catch((error: unknown) => this.log("error", `a message from another app's answer: ${(error as Error).message}`));
    }
    if (late) return;
    if (this.state.sharedAt === null) this.log("link", `the radio answered something this app did not ask (${frame.kind}): another app is on it`);
    this.set({ sharedAt: this.now() });
  }

  /**
   * A console command this radio did not run, kept in the chat with its
   * sender as a line of `TxtType.CliCommand`: neither unread nor announced.
   * A sender that heard nothing back sends it again, so a copy is left out.
   */
  private keepRefused(conversation: string, prefix: string, frame: { timestamp: number; text: string; snr: number | null; pathLen: number | null }, now: number): void {
    const twin = this.state.messages.some((m) => m.conversation === conversation && m.txtType === TxtType.CliCommand && m.timestamp === frame.timestamp && m.text === frame.text);
    if (twin) return;
    const contact = this.contactByPrefix(prefix);
    const line: MessageRecord = {
      id: newId(now),
      conversation,
      direction: "in",
      text: frame.text,
      sender: contact?.name ?? null,
      senderPrefix: prefix,
      timestamp: frame.timestamp,
      receivedAt: now,
      snr: frame.snr,
      hops: frame.pathLen,
      txtType: TxtType.CliCommand,
      status: null,
      ackTag: null,
      roundTripMs: null,
      flood: null,
      attempt: 0,
      error: null,
      echoes: [],
      route: null,
      retryPlan: null,
    };
    this.set({ messages: [...this.state.messages, line] });
  }

  private async receive(
    frame: NonNullable<Awaited<ReturnType<MeshCoreClient["syncNextMessage"]>>>,
    receivedAtOverride?: number,
  ): Promise<boolean> {
    const now = this.now();
    const receivedAt = receivedAtOverride ?? now;
    let message: MessageRecord;
    if (frame.kind === "contactMessage") {
      const prefix = toHex(frame.senderPrefix);
      const contact = this.contactByPrefix(prefix);
      // It may have waited in the radio's queue while nobody listened: the sender's stamp says when it came, though never later than now.
      if (contact) this.heardFrom(contact.key, Math.min(frame.timestamp * 1000, now));
      if (frame.txtType === TxtType.CliData) {
        // A person sends no console replies: console data from one is a reaction (see `directReactionText`).
        const reaction = contact?.type === AdvType.Chat ? parseDirectReaction(frame.text) : null;
        if (contact && reaction) {
          const conversation = contactConversation(contact.key);
          await this.takeReaction({ conversation, target: toHex(reaction.target), emoji: reaction.emoji, by: contact.name, to: null, replaces: true });
          return false;
        }
        this.receiveCli(prefix, frame.text, frame.timestamp);
        return false;
      }
      if (frame.txtType === TxtType.CliCommand) {
        // Someone without the right asked this radio to run a console command (protocol 14).
        // The radio hands it up instead of running it: a quiet line in the chat, not a message.
        this.log("message", `${contact?.name ?? prefix} asked this radio to run "${frame.text}"; not run`);
        this.keepRefused(contact ? contactConversation(contact.key) : `p:${prefix}`, prefix, frame, now);
        return false;
      }
      if (!contact) this.queueContactsRefresh();
      // A room relays its members' posts signed with the author's key prefix.
      const signer = frame.signerPrefix ? toHex(frame.signerPrefix) : null;
      const author = signer ? this.contactByKeyStart(signer) : null;
      const conversation = contact ? contactConversation(contact.key) : `p:${prefix}`;
      // A sender that heard no acknowledgement sends the same message again,
      // stamp and all, and the radio hands up every copy that arrives.
      const twin = this.state.messages.some(
        (m) => m.timestamp === frame.timestamp && m.direction === "in" && m.conversation === conversation && m.senderPrefix === (signer ?? prefix) && m.text === frame.text,
      );
      if (twin) {
        this.log("message", `another copy of a message from ${contact?.name ?? prefix}, sent again`);
        return false;
      }
      message = {
        id: newId(now),
        conversation,
        direction: "in",
        text: frame.text,
        sender: signer ? (author?.name ?? signer) : (contact?.name ?? null),
        senderPrefix: signer ?? prefix,
        timestamp: frame.timestamp,
        receivedAt,
        snr: frame.snr,
        hops: frame.pathLen,
        txtType: frame.txtType,
        status: null,
        ackTag: null,
        roundTripMs: null,
        flood: null,
        attempt: 0,
        error: null,
        echoes: [],
        route: null,
        retryPlan: null,
      };
    } else if (frame.kind === "channelMessage") {
      const { sender, text } = splitChannelText(frame.text);
      const conversation = await this.channelMessageConversation(frame.channelIndex);
      // MeshCore One sends a reaction as text: shown on its message, not as a line of its own.
      const reaction = sender ? parseTextReaction(text) : null;
      if (reaction && sender) {
        await this.takeReaction({ conversation, target: toHex(reaction.target), emoji: reaction.emoji, by: sender, to: reaction.to, replaces: false });
        return false;
      }
      // A phone's relay hands a message again when it was not told it was saved; the radio
      // itself never hands one up twice, as it drops a packet it has heard before. The stamp
      // is asked first: after a day asleep thousands of messages are looked up in a long history.
      const twin = this.state.messages.some((m) => m.timestamp === frame.timestamp && m.direction === "in" && m.conversation === conversation && m.sender === sender && m.text === text);
      if (twin) {
        this.log("message", `another copy of a message from ${sender ?? "someone"} in ${conversation}, set aside`);
        return false;
      }
      message = {
        id: newId(now),
        conversation,
        direction: "in",
        text,
        sender,
        senderPrefix: null,
        timestamp: frame.timestamp,
        receivedAt,
        snr: frame.snr,
        hops: frame.pathLen,
        txtType: frame.txtType,
        status: null,
        ackTag: null,
        roundTripMs: null,
        flood: null,
        attempt: 0,
        error: null,
        echoes: [],
        route: null,
        retryPlan: null,
      };
    } else {
      const reaction = frame.dataType === REACTION_DATA_TYPE ? decodeReaction(frame.data) : null;
      if (reaction) {
        const conversation = await this.channelMessageConversation(frame.channelIndex);
        await this.takeReaction({ conversation, target: toHex(reaction.target), emoji: reaction.emoji, by: reaction.by, to: null, replaces: true });
      } else {
        this.log("channelData", `channel ${frame.channelIndex} type ${frame.dataType}: ${toHex(frame.data)}`);
      }
      return false;
    }
    const unread =
      this.focused === message.conversation || this.hidden(message)
        ? this.state.unread
        : { ...this.state.unread, [message.conversation]: (this.state.unread[message.conversation] ?? 0) + 1 };
    const nextMessages =
      receivedAtOverride !== undefined
        ? [...this.state.messages, message].sort((a, b) => a.receivedAt - b.receivedAt)
        : [...this.state.messages, message];
    this.set({ messages: nextMessages, unread });
    if (this.focused === message.conversation) this.markLater(message.conversation);
    const pending = this.pendingMarks.get(message.conversation);
    if (pending && (pending.until < now || (pending.timestamp === message.timestamp && pending.hash === textHash(message.text)))) {
      this.pendingMarks.delete(message.conversation);
      if (pending.until >= now) this.takeReadMark(message.conversation, pending);
    }
    for (const listener of this.receivedListeners) {
      try {
        listener(message);
      } catch (error) {
        console.error("received listener threw", error);
      }
    }
    if (receivedAtOverride === undefined) {
      if (frame.kind === "channelMessage") {
        void this.findChannelCopies(message.id, parseConversation(message.conversation), frame.timestamp, frame.txtType, frame.text);
      } else if (frame.pathLen !== null && message.senderPrefix) {
        this.findDirectCopies(message.id, toHex(frame.senderPrefix), frame.pathLen);
      }
    }
    this.adoptPendingPeerMeta(message.id);
    if (this.pendingReactions.length) await this.adoptReactions(message);
    return true;
  }

  // ---- read marks ----
  //
  // On a radio shared through a phone, each app keeps its own copy of every
  // message and counts what is unread in it by itself. What one reads, it
  // tells the other as the newest message read in the chat (`ReadMark`), and
  // the other counts the messages it has after that one as unread, if that is
  // fewer than it had. So a mark only ever takes unread away: an older one
  // changes nothing, and reading on in one app never makes a chat in the other
  // unread again.

  /** A chat's messages that count toward its unread: the ones that came in, but a console command this radio refused and one kept out of sight. */
  private counted(conversation: string): MessageRecord[] {
    return this.state.messages.filter((m) => m.conversation === conversation && m.direction === "in" && m.txtType !== TxtType.CliCommand && !this.hidden(m));
  }

  /** The newest message of a chat read here; null when none is. */
  private readThrough(conversation: string): ReadMark | null {
    const counted = this.counted(conversation);
    const read = counted[counted.length - 1 - (this.state.unread[conversation] ?? 0)];
    return read ? { timestamp: read.timestamp, hash: textHash(read.text) } : null;
  }

  /** The other app hears what was read in a chat here once the reading stops for a moment, so reading on goes as one. */
  private markLater(conversation: string): void {
    if (!this.state.peer) return;
    clearTimeout(this.markTimers.get(conversation));
    this.markTimers.set(
      conversation,
      setTimeout(() => {
        this.markTimers.delete(conversation);
        this.tellMark(conversation);
      }, MARK_DELAY_MS),
    );
  }

  private tellMark(conversation: string): void {
    const mark = this.readThrough(conversation);
    if (!mark) return;
    const said = `${mark.timestamp}:${mark.hash}`;
    if (this.marksTold.get(conversation) === said) return;
    if (this.tellPeer(READ_MARK_PREFIX + conversation, readMarkValue(mark))) this.marksTold.set(conversation, said);
  }

  /** Every chat's mark, for the other app to catch up on what was read here while it was away. */
  private tellMarks(): void {
    const chats = new Set(this.state.messages.filter((m) => m.direction === "in").map((m) => m.conversation));
    for (const conversation of chats) this.tellMark(conversation);
  }

  private takePeerEntry(key: string, value: Uint8Array): void {
    const isMeta = isMetaEntryKey(key);
    const keeping = this.keeping;
    if (isMeta && keeping) keeping.meta++;
    if (key.startsWith(READ_MARK_PREFIX)) {
      const mark = readMarkOf(value);
      if (mark) this.takeReadMark(key.slice(READ_MARK_PREFIX.length), mark);
      return;
    }
    if (key.startsWith(ECHO_PREFIX)) {
      const parsed = parseEchoKey(key);
      const echoes = parsed ? echoesOf(value) : null;
      const changed = parsed && echoes ? this.takePeerEchoes(key, parsed, echoes) : false;
      if (keeping && !changed) this.ackNoopMeta(keeping);
      return;
    }
    if (key.startsWith(DELIVERY_PREFIX)) {
      const parsed = parseDeliveryKey(key);
      const delivery = parsed ? deliveryOf(value) : null;
      const changed = parsed && delivery ? this.takePeerDelivery(key, parsed, delivery) : false;
      if (keeping && !changed) this.ackNoopMeta(keeping);
      return;
    }
    for (const listener of this.peerListeners) {
      try {
        listener(key, value);
      } catch (error) {
        console.error("peer listener threw", error);
      }
    }
  }

  /**
   * A duplicate or already-known `e:`/`d:` entry does not touch `state.messages` and
   * therefore does not schedule a history write; once any in-flight save settles, advance
   * only the meta counter so the relay drops it without rewriting storage.
   */
  private ackNoopMeta(keeping: NonNullable<MeshSession["keeping"]>): void {
    if (this.saveTimer) return;
    const meta = keeping.meta;
    void this.saveChain.catch(() => undefined).then(() => {
      if (this.keeping !== keeping || this.saveTimer || meta <= keeping.metaTold) return;
      keeping.metaTold = meta;
      keeping.client
        .tell(peerSaved(keeping.told, keeping.mirrorsTold, meta))
        .catch((e: Error) => this.log("error", `telling the relay what is saved: ${e.message}`));
    });
  }

  private scheduleEchoShare(id: string): void {
    if (!this.state.peer || !this.client) return;
    const prev = this.echoShareTimers.get(id);
    if (prev) clearTimeout(prev);
    const timer = setTimeout(() => {
      this.echoShareTimers.delete(id);
      this.tellEchoes(id);
    }, ECHO_SHARE_DELAY_MS);
    (timer as { unref?: () => void }).unref?.();
    this.echoShareTimers.set(id, timer);
  }

  private tellEchoes(id: string): void {
    if (!this.state.peer || !this.client) return;
    const message = this.state.messages.find((m) => m.id === id);
    if (!message || message.echoes.length === 0) return;
    const key = echoEntryKey(message.direction === "out", message.conversation, message.timestamp, textHash(message.text));
    const maxBytes = Math.max(0, MAX_FRAME_SIZE - 3 - new TextEncoder().encode(key).length);
    const value = echoEntryValue(message.echoes, maxBytes);
    if (value.length === 0) return;
    this.tellPeer(key, value);
  }

  private tellDelivery(id: string): void {
    if (!this.state.peer || !this.client) return;
    const message = this.state.messages.find((m) => m.id === id);
    if (!message || message.direction !== "out" || message.status !== "delivered" || !isDirect(message)) return;
    const key = deliveryEntryKey(message.conversation, message.timestamp, textHash(message.text));
    const value = deliveryEntryValue({
      delivered: true,
      flood: message.flood === true,
      roundTripMs: message.roundTripMs,
      route: message.route,
    });
    this.tellPeer(key, value);
  }

  private findMatchingMessage(convShort: string, outgoing: boolean, timestamp: number, hash: number): MessageRecord | undefined {
    const dir = outgoing ? "out" : "in";
    for (let i = this.state.messages.length - 1; i >= 0; i--) {
      const m = this.state.messages[i]!;
      if (m.direction !== dir) continue;
      if (!convMatchesShort(m.conversation, convShort)) continue;
      if (textHash(m.text) !== hash) continue;
      if (Math.abs(m.timestamp - timestamp) <= 2 || m.pastStamps?.includes(timestamp)) return m;
    }
    return undefined;
  }

  private takePeerEchoes(rawKey: string, key: PeerEchoKey, echoes: PeerEcho[]): boolean {
    const now = this.now();
    const message = this.findMatchingMessage(key.conversation, key.outgoing, key.timestamp, key.hash);
    if (!message) {
      for (const [k, p] of this.pendingEchoes) if (p.until < now) this.pendingEchoes.delete(k);
      const existing = this.pendingEchoes.get(rawKey);
      if (existing) {
        const merged = [...existing.echoes];
        for (const echo of echoes) {
          const dk = echo.path.join(",");
          if (!merged.some((e) => e.path.join(",") === dk)) merged.push(echo);
        }
        this.pendingEchoes.set(rawKey, { key, echoes: merged, until: now + PENDING_MARK_MS });
      } else {
        if (this.pendingEchoes.size >= PENDING_META_LIMIT) {
          const oldest = this.pendingEchoes.keys().next().value;
          if (oldest !== undefined) this.pendingEchoes.delete(oldest);
        }
        this.pendingEchoes.set(rawKey, { key, echoes, until: now + PENDING_MARK_MS });
      }
      return false;
    }
    this.pendingEchoes.delete(rawKey);
    return this.applyPeerEchoes(message.id, echoes);
  }

  private applyPeerEchoes(id: string, echoes: readonly PeerEcho[]): boolean {
    const message = this.state.messages.find((m) => m.id === id);
    if (!message) return false;
    const added: MessageEcho[] = [];
    for (const echo of echoes) {
      const dk = echo.path.join(",");
      if (!message.echoes.some((e) => e.path.join(",") === dk) && !added.some((e) => e.path.join(",") === dk)) {
        added.push({ path: [...echo.path], snr: echo.snr });
      }
    }
    const nextEchoes = added.length ? [...message.echoes, ...added] : message.echoes;
    // Avoid echoing the same set back if a local debounce timer is still running.
    const pendingShare = this.echoShareTimers.get(id);
    if (pendingShare && nextEchoes.every((mine) => echoes.some((theirs) => theirs.path.join(",") === mine.path.join(",")))) {
      clearTimeout(pendingShare);
      this.echoShareTimers.delete(id);
    }
    const patch: Partial<MessageRecord> = {};
    let changed = false;
    if (added.length > 0) {
      patch.echoes = nextEchoes;
      changed = true;
    }
    if (message.direction === "out" && nextEchoes.some((e) => e.path.length > 0)) {
      const timer = this.silenceTimers.get(id);
      if (timer) {
        clearTimeout(timer);
        this.silenceTimers.delete(id);
      }
      if (
        message.status === "unheard" ||
        (message.status === "sending" && this.radioTexts.get(id)?.started && parseConversation(message.conversation).kind === "channel")
      ) {
        patch.status = "sent";
        changed = true;
      }
      if (message.retryPlan) {
        patch.retryPlan = null;
        changed = true;
      }
    }
    if (changed) this.patchMessage(id, patch);
    return changed;
  }

  private takePeerDelivery(rawKey: string, key: PeerDeliveryKey, delivery: PeerDelivery): boolean {
    const now = this.now();
    const message = this.findMatchingMessage(key.conversation, true, key.timestamp, key.hash);
    if (!message) {
      for (const [k, p] of this.pendingDeliveries) if (p.until < now) this.pendingDeliveries.delete(k);
      if (!this.pendingDeliveries.has(rawKey) && this.pendingDeliveries.size >= PENDING_META_LIMIT) {
        const oldest = this.pendingDeliveries.keys().next().value;
        if (oldest !== undefined) this.pendingDeliveries.delete(oldest);
      }
      this.pendingDeliveries.set(rawKey, { key, delivery, until: now + PENDING_MARK_MS });
      return false;
    }
    this.pendingDeliveries.delete(rawKey);
    return this.applyPeerDelivery(message.id, delivery);
  }

  private applyPeerDelivery(id: string, delivery: PeerDelivery): boolean {
    const message = this.state.messages.find((m) => m.id === id);
    if (!message || message.direction !== "out") return false;
    const patch: Partial<MessageRecord> = {};
    let changed = false;
    if (delivery.delivered) {
      if (message.status !== "delivered") {
        patch.status = "delivered";
        patch.retryPlan = null;
        patch.error = null;
        changed = true;
        const timer = this.ackTimers.get(id);
        if (timer) {
          clearTimeout(timer);
          this.ackTimers.delete(id);
        }
      }
      if (message.roundTripMs === null && delivery.roundTripMs !== null) {
        patch.roundTripMs = delivery.roundTripMs;
        changed = true;
      }
    }
    if (message.flood === null && (delivery.delivered || delivery.flood)) {
      patch.flood = delivery.flood;
      changed = true;
    } else if (delivery.flood && !message.flood) {
      patch.flood = true;
      changed = true;
    }
    if (message.route === null && delivery.route !== null) {
      patch.route = [...delivery.route];
      changed = true;
    }
    if (changed) {
      this.patchMessage(id, patch);
      if (delivery.delivered) {
        const target = parseConversation(message.conversation);
        if (target.kind === "contact") this.heardFrom(target.key, Math.min(message.timestamp * 1000, this.now()));
      }
    }
    return changed;
  }

  private adoptPendingPeerMeta(id: string): void {
    if (this.pendingEchoes.size === 0 && this.pendingDeliveries.size === 0) return;
    const now = this.now();
    for (const [k, p] of this.pendingEchoes) if (p.until < now) this.pendingEchoes.delete(k);
    for (const [k, p] of this.pendingDeliveries) if (p.until < now) this.pendingDeliveries.delete(k);
    const message = this.state.messages.find((m) => m.id === id);
    if (!message) return;
    const outgoing = message.direction === "out";
    const hash = textHash(message.text);
    for (const [k, p] of [...this.pendingEchoes]) {
      if (
        p.key.outgoing === outgoing &&
        p.key.hash === hash &&
        convMatchesShort(message.conversation, p.key.conversation) &&
        (Math.abs(message.timestamp - p.key.timestamp) <= 2 || message.pastStamps?.includes(p.key.timestamp))
      ) {
        this.pendingEchoes.delete(k);
        this.applyPeerEchoes(id, p.echoes);
      }
    }
    if (outgoing) {
      for (const [k, p] of [...this.pendingDeliveries]) {
        if (
          p.key.hash === hash &&
          convMatchesShort(message.conversation, p.key.conversation) &&
          (Math.abs(message.timestamp - p.key.timestamp) <= 2 || message.pastStamps?.includes(p.key.timestamp))
        ) {
          this.pendingDeliveries.delete(k);
          this.applyPeerDelivery(id, p.delivery);
        }
      }
    }
  }

  private dropPendingPeerMetaFor(conversation: string): void {
    for (const [k, p] of this.pendingEchoes) {
      if (convMatchesShort(conversation, p.key.conversation)) this.pendingEchoes.delete(k);
    }
    for (const [k, p] of this.pendingDeliveries) {
      if (convMatchesShort(conversation, p.key.conversation)) this.pendingDeliveries.delete(k);
    }
  }

  /** The other app read a chat as far as this message: what came before it is read here too. */
  private takeReadMark(conversation: string, mark: ReadMark): void {
    const counted = this.counted(conversation);
    let at = counted.length - 1;
    while (at >= 0 && !(counted[at]!.timestamp === mark.timestamp && textHash(counted[at]!.text) === mark.hash)) at--;
    if (at < 0) {
      this.pendingMarks.set(conversation, { timestamp: mark.timestamp, hash: mark.hash, until: this.now() + PENDING_MARK_MS });
      return;
    }
    this.pendingMarks.delete(conversation);
    this.marksTold.set(conversation, `${mark.timestamp}:${mark.hash}`);
    const after = counted.length - 1 - at;
    if (after >= (this.state.unread[conversation] ?? 0)) return;
    const unread = { ...this.state.unread };
    if (after) unread[conversation] = after;
    else delete unread[conversation];
    this.set({ unread });
  }

  // ---- reactions ----
  //
  // An emoji on a channel message names the message by a hash of its text
  // and stamp (see protocol/reaction.ts), which is worked out here for each
  // message in the chat until one matches.

  /**
   * Whether an emoji can be put on this message: a channel's on the radio, or
   * one in a direct chat with a person (not a room or a repeater), and gone
   * out if it is ours.
   */
  canReact(message: MessageRecord): boolean {
    const target = parseConversation(message.conversation);
    const open =
      target.kind === "channel"
        ? this.state.channels.some((c) => c.index === target.index)
        : target.kind === "contact" && this.state.contacts[target.key]?.type === AdvType.Chat;
    if (!open) return false;
    return message.direction === "in" || (message.status !== "queued" && message.status !== "sending" && message.status !== "failed");
  }

  /**
   * Puts an emoji on a message, replacing ours; null takes ours back. On a
   * channel it is one flood, like a message; in a direct chat, one message of
   * console data, sent once (see `directReactionText`).
   */
  async react(id: string, emoji: string | null): Promise<void> {
    const message = this.state.messages.find((m) => m.id === id);
    if (!message || !this.canReact(message)) throw new Error("this message cannot take a reaction");
    const target = parseConversation(message.conversation);
    const client = this.need();
    const self = this.state.self;
    if (!self) throw new Error("not connected");
    const hash = await messageHash(message.text, message.timestamp);
    let watched = false;
    let watchKey: string | null = null;
    if (target.kind === "channel") {
      const stamp = Math.max(Math.floor(this.now() / 1000), this.reactionStamp + 1);
      this.reactionStamp = stamp;
      const data = encodeReaction({ target: hash, emoji: emoji ?? "", by: self.name, stamp });
      if (emoji) {
        watchKey = await this.watchReaction(id, target.index, emoji, data);
        watched = watchKey !== null;
      } else this.stopReactionWatch(id);
      await this.inChannelRegion(client, target.index, () => client.sendChannelData(target.index, REACTION_DATA_TYPE, data));
    } else if (target.kind === "contact") {
      const contact = this.state.contacts[target.key];
      if (!contact) throw new Error("unknown contact");
      const sent = await client.sendCliCommand(fromHex(contact.prefix), directReactionText(emoji ?? "", hash), Math.floor(this.now() / 1000));
      this.log("message", `a reaction to ${contact.name} went as console data${sent.flood ? ", flooded" : ""}`);
    } else {
      return;
    }
    const heard = watchKey ? (this.reactionWatch.get(watchKey)?.paths.length ?? 0) : 0;
    this.putReaction(id, emoji ?? "", null, true, watched, heard);
    if (heard > 0) this.stopReactionWatch(id);
  }

  /**
   * Works out the packet our reaction makes, as for a message (`watchEchoes`),
   * and gives a repeater the same window to be heard sending it on. Nothing
   * goes again by itself: ours goes faded, and a tap sends it once more.
   * Returns the watched payload hex, or null when the channel has no key here.
   */
  private async watchReaction(id: string, channelIndex: number, emoji: string, data: Uint8Array): Promise<string | null> {
    const secret = this.channelSecret(channelIndex);
    if (!secret) return null;
    let hex: string;
    try {
      const payload = await groupDataPayload(secret, REACTION_DATA_TYPE, data);
      const now = this.now();
      for (const [key, watch] of this.reactionWatch) if (now - watch.at > ECHO_WINDOW_MS) this.reactionWatch.delete(key);
      hex = toHex(payload);
      this.reactionWatch.set(hex, { id, emoji, at: now, paths: [] });
    } catch (error) {
      this.log("echo", `cannot work out the reaction's packet: ${(error as Error).message}`);
      return null;
    }
    // Ours already on the message, sent again or put by the other app, waits from now.
    this.patchOurReaction(id, emoji, { relays: 0, unheard: false });
    this.stopReactionWatch(id);
    const timer = setTimeout(() => {
      this.reactionTimers.delete(id);
      if (!this.ourReaction(id)?.relays) this.patchOurReaction(id, emoji, { unheard: true });
    }, SILENCE_MS);
    (timer as { unref?: () => void }).unref?.();
    this.reactionTimers.set(id, timer);
    return hex;
  }

  private stopReactionWatch(id: string): void {
    const timer = this.reactionTimers.get(id);
    if (timer) clearTimeout(timer);
    this.reactionTimers.delete(id);
  }

  /**
   * A repeater sent one of our reactions on: it is out there. Each way it came
   * back by counts once, as for a message (`addEcho`); a copy of an emoji we
   * have since swapped for another says nothing of the new one.
   */
  private reactionHeard(hex: string, path: string[]): void {
    const watch = this.reactionWatch.get(hex);
    if (!watch) return;
    const key = path.join(",");
    if (watch.paths.includes(key)) return;
    watch.paths.push(key);
    const ours = this.ourReaction(watch.id);
    if (ours?.emoji !== watch.emoji) return;
    this.stopReactionWatch(watch.id);
    this.patchOurReaction(watch.id, watch.emoji, { relays: (ours.relays ?? 0) + 1, unheard: false });
  }

  private ourReaction(id: string): MessageReaction | undefined {
    return this.state.messages.find((m) => m.id === id)?.reactions?.find((r) => r.by === null);
  }

  /** Changes ours on a message, while it is still this emoji; `unheard: false` takes the mark off. */
  private patchOurReaction(id: string, emoji: string, patch: { relays?: number; unheard?: boolean }): void {
    const message = this.state.messages.find((m) => m.id === id);
    const ours = message?.reactions?.find((r) => r.by === null);
    if (!message || !ours || ours.emoji !== emoji) return;
    const { unheard, ...rest } = { ...ours, ...patch };
    const next: MessageReaction = unheard ? { ...rest, unheard } : rest;
    if (next.relays === ours.relays && next.unheard === ours.unheard) return;
    this.patchMessage(id, { reactions: message.reactions!.map((r) => (r === ours ? next : r)) });
  }

  /**
   * A reaction heard: put on its message, or kept for a while in case the
   * message comes after it. Gives the message it went on.
   */
  private async takeReaction(reaction: IncomingReaction): Promise<string | null> {
    const found = await this.reactedMessage(reaction);
    if (found) {
      this.putReaction(found.id, reaction.emoji, reaction.by, reaction.replaces);
      return found.id;
    }
    const now = this.now();
    this.pendingReactions = [...this.pendingReactions.filter((p) => now - p.at < REACTION_WAIT_MS), { ...reaction, at: now }].slice(-MAX_PENDING_REACTIONS);
    this.log("message", `a reaction from ${reaction.by ?? "the other app"} to a message not here yet`);
    return null;
  }

  /**
   * Our reaction the other app sharing the radio put (see `mirrored`). One it
   * put just now is watched for a repeater sending it on, as if put here; one
   * from while this app was away is not, since its packet went long ago.
   */
  private async mirroredReaction(reaction: IncomingReaction, sent: { index: number; data: Uint8Array } | null): Promise<void> {
    const id = await this.takeReaction(reaction);
    if (!id) return;
    if (sent && reaction.emoji) await this.watchReaction(id, sent.index, reaction.emoji, sent.data);
    else this.stopReactionWatch(id);
  }

  /** The newest message in the chat a reaction names. */
  private async reactedMessage(reaction: IncomingReaction): Promise<MessageRecord | null> {
    let looked = 0;
    for (let i = this.state.messages.length - 1; i >= 0 && looked < REACTION_REACH; i--) {
      const m = this.state.messages[i]!;
      if (m.conversation !== reaction.conversation) continue;
      looked++;
      if (await this.names(m, reaction)) return m;
    }
    return null;
  }

  /** Whether a reaction is to this message, by any stamp it went out with. */
  private async names(message: MessageRecord, reaction: IncomingReaction): Promise<boolean> {
    if (reaction.to !== null && message.sender !== reaction.to) return false;
    for (const stamp of [message.timestamp, ...(message.pastStamps ?? [])]) {
      const key = `${message.id}:${stamp}`;
      let hash = this.hashes.get(key);
      if (hash === undefined) {
        hash = toHex(await messageHash(message.text, stamp));
        this.hashes.set(key, hash);
      }
      if (hash === reaction.target) return true;
    }
    return false;
  }

  /** Reactions that came before this message, put on it now. */
  private async adoptReactions(message: MessageRecord): Promise<void> {
    const now = this.now();
    const waiting = this.pendingReactions.filter((p) => p.conversation === message.conversation && now - p.at < REACTION_WAIT_MS);
    for (const reaction of waiting) {
      if (!(await this.names(message, reaction))) continue;
      this.pendingReactions = this.pendingReactions.filter((p) => p !== reaction);
      this.putReaction(message.id, reaction.emoji, reaction.by, reaction.replaces);
    }
  }

  /**
   * `replaces`: the sender's other emoji on the message go. An empty emoji only
   * takes theirs back. `watched`: ours waits to hear a repeater send it on.
   * Someone else's reaction to one of our messages arrives unread unless they
   * are hidden or only sent the same emoji again.
   */
  private putReaction(id: string, emoji: string, by: string | null, replaces: boolean, watched = false, initialRelays = 0): void {
    const message = this.state.messages.find((m) => m.id === id);
    if (!message) return;
    const prior = message.reactions ?? [];
    let reactions = prior;
    if (replaces) {
      if (by !== null && emoji && prior.find((r) => r.by === by)?.emoji === emoji) return;
      reactions = prior.filter((r) => r.by !== by);
    } else if (prior.some((r) => r.by === by && r.emoji === emoji)) {
      return;
    }
    if (emoji) {
      const unread = message.direction === "out" && by !== null && !this.hiddenReaction(message.conversation, by);
      reactions = [...reactions, { emoji, by, at: this.now(), ...(unread ? { unread: true } : {}), ...(watched ? { relays: initialRelays } : {}) }];
    } else if (reactions.length === prior.length) {
      return;
    }
    this.patchMessage(id, { reactions });
  }

  /**
   * The chat a channel message goes to. The radio names the channel by its
   * slot; a slot not in the list is read first, since a channel may have been
   * added while the app was away. An empty one means the message came without
   * a key (see KEYLESS_INDEX).
   */
  private async channelMessageConversation(index: number): Promise<string> {
    const client = this.client;
    if (!client || this.state.channels.some((c) => c.index === index)) return channelConversation(index);
    try {
      const ch = await client.getChannel(index);
      const secret = toHex(ch.secret);
      if (isEmptySlot(ch.name, secret)) return KEYLESS_CONVERSATION;
      const channels = this.state.channels.filter((c) => c.index !== index).concat({ index, name: ch.name, secret });
      channels.sort((a, b) => a.index - b.index);
      this.takeChannels(channels);
    } catch (error) {
      this.log("error", `cannot read channel slot ${index}: ${(error as Error).message}`);
    }
    return channelConversation(index);
  }

  /** The key a channel's messages are sealed with: its own, or the empty slot's zeros for the chat without one. */
  private channelSecret(index: number): Uint8Array | null {
    if (index === KEYLESS_INDEX) return new Uint8Array(16);
    const channel = this.state.channels.find((c) => c.index === index);
    return channel ? fromHex(channel.secret) : null;
  }

  // ---- the copies the radio heard ----
  //
  // The radio hands up a message with its hop count only; the path it took is
  // in the packet, which the radio also hands up whole (`logRxData`) as it
  // hears it, a moment before the message itself, and once more for every
  // other copy a repeater sends its way. Those packets are kept for a little
  // while and matched to messages: a channel message by its payload, which
  // can be worked out exactly; a direct message, sealed with a key this side
  // does not hold, by who it is to and from and how far it came.

  private async findChannelCopies(id: string, target: ReturnType<typeof parseConversation>, timestamp: number, txtType: number, text: string): Promise<void> {
    const secret = target.kind === "channel" ? this.channelSecret(target.index) : null;
    if (!secret) return;
    try {
      const payload = await heardGroupTextPayload(secret, timestamp, txtType, text);
      this.adoptCopies(id, toHex(payload));
    } catch (error) {
      this.log("echo", `cannot work out the payload: ${(error as Error).message}`);
    }
  }

  /** A flooded direct message: its packet names us and the sender by their first key byte, and came as many hops. */
  private findDirectCopies(id: string, senderPrefix: string, hops: number): void {
    const self = this.state.self;
    if (!self) return;
    const to = parseInt(self.key.slice(0, 2), 16);
    const from = parseInt(senderPrefix.slice(0, 2), 16);
    const now = this.now();
    const first = this.heard.find(
      (h) =>
        now - h.at <= DM_MATCH_MS &&
        h.packet.payloadType === PayloadType.TxtMsg &&
        h.packet.path.length === hops &&
        h.packet.payload[0] === to &&
        h.packet.payload[1] === from &&
        !this.claimed.has(h.hex),
    );
    if (!first) return;
    this.claimed.add(first.hex);
    this.adoptCopies(id, first.hex);
  }

  /** Every copy of this payload heard so far goes on the message, and later ones will. */
  private adoptCopies(id: string, hex: string): void {
    const now = this.now();
    this.pruneWatch(now);
    this.echoWatch.set(hex, { id, at: now, incoming: true });
    for (const h of this.heard) if (h.hex === hex) this.addEcho(id, h.packet.path, h.snr);
  }

  private pruneWatch(now: number): void {
    for (const [key, watch] of this.echoWatch) {
      if (now - watch.at > (watch.incoming ? IN_ECHO_WINDOW_MS : ECHO_WINDOW_MS)) this.echoWatch.delete(key);
    }
  }

  private addEcho(id: string, path: string[], snr: number): void {
    const message = this.state.messages.find((m) => m.id === id);
    if (!message) return;
    const key = path.join(",");
    if (message.echoes.some((e) => e.path.join(",") === key)) return;
    const patch: Partial<MessageRecord> = { echoes: [...message.echoes, { path, snr }] };
    if (message.direction === "out") {
      // Someone sent it on after all: the window is over, an alarm already
      // raised is taken back, and a loop has nothing left to try for.
      const timer = this.silenceTimers.get(id);
      if (timer) clearTimeout(timer);
      this.silenceTimers.delete(id);
      // The relay can be faster than our first TX status poll. Keep polling so
      // the phone can still mirror this send to the other app.
      if (message.status === "unheard" || (message.status === "sending" && this.radioTexts.get(id)?.started
          && parseConversation(message.conversation).kind === "channel")) patch.status = "sent";
      if (message.retryPlan) patch.retryPlan = null;
    }
    this.patchMessage(id, patch);
    this.scheduleEchoShare(id);
  }

  private patchMessage(id: string, patch: Partial<MessageRecord>): void {
    const messages = this.state.messages.map((m) => (m.id === id ? { ...m, ...patch } : m));
    this.set({ messages });
  }

  /**
   * Sends text to a conversation and records it; the record's status follows
   * the ack. `original` is what was typed, when `text` was reworked to fit.
   * `flood` drops a contact's route first, so that this message floods. With
   * the radio away the message is queued, and goes out once it is back.
   */
  async sendText(conversation: string, text: string, options: { original?: string; flood?: boolean; replyTo?: string } = {}): Promise<MessageRecord> {
    const target = parseConversation(conversation);
    if (target.kind === "prefix") throw new Error("this sender is not in the contacts yet");
    const client = this.isReady && (target.kind !== "channel" || this.channelsChecked) ? this.client : null;
    const now = this.now();
    const message: MessageRecord = {
      id: newId(now),
      conversation,
      direction: "out",
      text,
      sender: this.state.self?.name ?? null,
      senderPrefix: this.state.self?.prefix ?? null,
      timestamp: Math.floor(now / 1000),
      receivedAt: now,
      snr: null,
      hops: null,
      txtType: TxtType.Plain,
      status: client ? "sending" : "queued",
      ackTag: null,
      roundTripMs: null,
      // A queued message keeps the wish to flood here until it goes; the send then says how it went.
      flood: !client && options.flood ? true : null,
      attempt: 0,
      error: null,
      echoes: [],
      route: null,
      retryPlan: null,
      ...(options.original !== undefined && options.original !== text ? { original: options.original } : {}),
      ...(options.replyTo !== undefined ? { replyTo: options.replyTo } : {}),
    };
    this.set({ messages: [...this.state.messages, message] });
    if (!client) return message;
    await this.transmit(client, message, target, options.flood ? "flood asked for" : false);
    return this.state.messages.find((m) => m.id === message.id) ?? message;
  }

  /**
   * Sends what was written while the radio was away, oldest first. A new
   * message goes out stamped with the moment it is sent: the others sort by
   * the sender's clock, and an hour-old stamp would file it an hour back in
   * their chats. A retry keeps its stamp, being the same message again.
   */
  private async flushQueue(): Promise<void> {
    if (this.flushing) return;
    this.flushing = true;
    try {
      let last = 0;
      for (;;) {
        const client = this.isReady ? this.client : null;
        const next = this.state.messages.find((m) => m.status === "queued");
        if (!client || !next) return;
        if (!this.channelsChecked && parseConversation(next.conversation).kind === "channel") return;
        // A retry keeps its stamp, except on a channel, where the same stamp is the same packet (see `retry`).
        const keep = next.attempt > 0 && parseConversation(next.conversation).kind !== "channel";
        const timestamp = keep ? next.timestamp : Math.max(Math.floor(this.now() / 1000), last + 1, next.timestamp + (next.attempt > 0 ? 1 : 0));
        last = timestamp;
        // A copy that went before was stamped otherwise: a reaction to it names that stamp.
        const stamps = next.attempt > 0 && timestamp !== next.timestamp ? { pastStamps: [...(next.pastStamps ?? []), next.timestamp] } : {};
        this.patchMessage(next.id, { status: "sending", timestamp, ...(next.attempt > 0 ? { sentAt: Math.max(Math.floor(this.now() / 1000), timestamp) } : {}), ...stamps });
        try {
          await this.transmit(client, { ...next, timestamp }, parseConversation(next.conversation), next.flood === true ? "flood asked for" : false);
        } catch {
          // The record says it failed; the rest still go.
        }
      }
    } finally {
      this.flushing = false;
    }
  }

  /** Takes back a message still waiting for the radio. */
  discardQueued(id: string): void {
    const messages = this.state.messages.filter((m) => !(m.id === id && m.status === "queued"));
    if (messages.length !== this.state.messages.length) this.set({ messages });
  }

  /**
   * Forgets one of ours that failed, went unheard or unconfirmed, or is being
   * tried in a loop, which stops with it. Only here: a copy that did reach
   * someone stays with them.
   */
  discardFailed(id: string): void {
    const message = this.state.messages.find((m) => m.id === id);
    if (!message || message.direction !== "out") return;
    if (message.status !== "failed" && message.status !== "unheard" && message.status !== "unconfirmed" && !message.retryPlan) return;
    for (const timers of [this.ackTimers, this.silenceTimers]) {
      const timer = timers.get(id);
      if (timer) clearTimeout(timer);
      timers.delete(id);
    }
    this.set({ messages: this.state.messages.filter((m) => m.id !== id) });
  }

  /**
   * Forgets messages on this device only: what went over the air stays with
   * whoever heard it. One of ours still waiting for an answer, or tried in a
   * loop, stops with it. Returns what was taken out, for `restoreMessages`.
   */
  deleteMessages(ids: readonly string[]): MessageRecord[] {
    const drop = new Set(ids);
    const gone = this.state.messages.filter((m) => drop.has(m.id));
    if (!gone.length) return [];
    for (const message of gone) {
      this.forgetRadioText(message.id);
      for (const timers of [this.ackTimers, this.silenceTimers]) {
        const timer = timers.get(message.id);
        if (timer) clearTimeout(timer);
        timers.delete(message.id);
      }
    }
    this.set({ messages: this.state.messages.filter((m) => !drop.has(m.id)) });
    return gone;
  }

  /** Puts back what `deleteMessages` took out, as it was; one that is here again already stays as it is. */
  restoreMessages(messages: readonly MessageRecord[]): void {
    const here = new Set(this.state.messages.map((m) => m.id));
    const back = messages.filter((m) => !here.has(m.id)).map(interruptedSend);
    if (back.length) this.set({ messages: [...this.state.messages, ...back] });
  }

  /**
   * Sends an unheard, unconfirmed or failed message again, one attempt up. A direct
   * message that went unacknowledged along a learned route floods this time:
   * the route is the likeliest thing to have broken. One set by hand stays.
   */
  async retry(id: string): Promise<void> {
    const message = this.state.messages.find((m) => m.id === id);
    if (!message || message.direction !== "out") throw new Error("not an outgoing message");
    if (this.radioTexts.has(id)) return;
    const attempt = message.attempt + 1;
    const flood = this.retryFloods(message);
    const past = message.ackTag === null ? {} : { pastAckTags: [...(message.pastAckTags ?? []), message.ackTag] };
    if (!this.isReady || (!this.channelsChecked && parseConversation(message.conversation).kind === "channel")) {
      // It goes again with the queue, once the radio is back.
      this.patchMessage(id, { status: "queued", error: null, attempt, ackTag: null, roundTripMs: null, route: null, flood: flood ? true : null, ...past });
      return;
    }
    const client = this.need();
    const target = parseConversation(message.conversation);
    // A channel message goes out with a fresh stamp. Its packet is the text,
    // the sender and the stamp, and a repeater drops a packet it has carried
    // before: sent again to the byte, the copy would be thrown away by every
    // repeater that did hear the first one.
    const timestamp = target.kind === "channel" ? Math.max(Math.floor(this.now() / 1000), message.timestamp + 1) : message.timestamp;
    const sentAt = Math.max(Math.floor(this.now() / 1000), timestamp);
    const stamps = timestamp === message.timestamp ? {} : { pastStamps: [...(message.pastStamps ?? []), message.timestamp] };
    this.patchMessage(id, { status: "sending", error: null, attempt, timestamp, sentAt, ackTag: null, roundTripMs: null, route: null, ...past, ...stamps });
    await this.transmit(client, { ...message, attempt, timestamp }, target, flood ? "no acknowledgement" : false);
  }

  /**
   * Sends one of ours again as the user asks: a direct message whose tries
   * were spent or stopped starts a fresh run of them, the rest go once more.
   */
  async sendAgain(id: string): Promise<void> {
    const message = this.state.messages.find((m) => m.id === id);
    if (message?.retryPlan && message.retryPlan.made >= message.retryPlan.total) this.patchMessage(id, { retryPlan: null });
    await this.retry(id);
  }

  /** How many tries a direct message gets before it is given up on; 1 sends it once and leaves the rest to the user. */
  setSendTries(tries: number): void {
    this.sendTries = Math.max(1, Math.floor(tries));
  }

  /** The gaps between the tries of a direct message, so the app can say how long they take. */
  get directRetryLadder(): readonly number[] {
    return DIRECT_LADDER_MS;
  }

  /** Whether a retry of this message will drop the route and flood: not along a route set by hand, which is kept as it was chosen. */
  retryFloods(message: MessageRecord): boolean {
    if (message.direction !== "out" || message.status !== "unconfirmed" || message.flood !== false) return false;
    const target = parseConversation(message.conversation);
    return target.kind === "contact" && !this.routeSetByHand(target.key);
  }

  private trackRadioText(id: string): RadioText | undefined {
    if (this.relayVersion !== null && this.relayVersion < TX_QUEUE_RELAY_VERSION) return;
    const info = this.state.mcrs;
    if (!info || info.version < 4 || info.role !== McrsRole.Companion || mcepFeatureVersion(info, McepFeatureId.TxQueue) !== 1) return;
    const token = (this.nextRadioToken++ | 0x80000000) >>> 0;
    const wait = { token, started: false, deadline: this.now() + 70_000 };
    this.radioTexts.set(id, wait);
    return wait;
  }

  private forgetRadioText(id: string): void {
    const wait = this.radioTexts.get(id);
    if (wait?.timer !== undefined) clearTimeout(wait.timer);
    this.radioTexts.delete(id);
  }

  private closeRadioTexts(): void {
    for (const [id, wait] of this.radioTexts) {
      this.forgetRadioText(id);
      const m = this.state.messages.find((entry) => entry.id === id);
      if (!m || m.status !== "sending") continue;
      // Only a first attempt still entirely local may go out after checking the old key.
      if (!wait.started && m.attempt === 0 && !m.echoes.length && parseConversation(m.conversation).kind === "channel"
          && this.state.chatKeys[m.conversation] !== undefined) {
        for (const [payload, watch] of this.echoWatch) if (watch.id === id) this.echoWatch.delete(payload);
        this.patchMessage(id, { status: "queued", error: null });
      } else {
        this.patchMessage(id, { status: "failed", error: TxQueueError.Disconnected, retryPlan: null });
      }
    }
  }

  /** OK/SENT only admits a Queue60 send. No ACK or echo timeout runs until TX. */
  private awaitRadioTx(client: MeshCoreClient, id: string, wait: RadioText | undefined, sent: () => void): void {
    if (!wait) return sent();
    if (this.radioTexts.get(id) !== wait) return;
    const fail = (error: string) => {
      this.forgetRadioText(id);
      if (this.state.messages.find((m) => m.id === id)?.status === "sending") {
        this.patchMessage(id, { status: "failed", error, retryPlan: null });
      }
    };
    const poll = async () => {
      if (this.radioTexts.get(id) !== wait) return;
      if (this.now() >= wait.deadline) return fail(TxQueueError.Unknown);
      const state = await client.txQueueStatus(wait.token).catch(() => null);
      // A matching ACK, disconnect or removal may have won the race.
      if (this.radioTexts.get(id) !== wait) return;
      switch (state) {
        case null: // transient error or someone else's status
        case TxQueueState.Waiting:
          wait.timer = setTimeout(poll, 1000);
          return;
        case TxQueueState.Sent:
          this.forgetRadioText(id);
          return sent();
        case TxQueueState.Expired: return fail(TxQueueError.Expired);
        case TxQueueState.Failed: return fail(TxQueueError.Failed);
        default: return fail(TxQueueError.Unknown);
      }
    };
    wait.timer = setTimeout(poll, 600);
  }

  /** `dropRoute`, when given, is why a contact's route is dropped before the send, so that it floods. */
  private async transmit(
    client: MeshCoreClient,
    message: MessageRecord,
    target: ReturnType<typeof parseConversation>,
    dropRoute: string | false = false,
  ): Promise<void> {
    const wait = this.trackRadioText(message.id);
    try {
      if (target.kind === "channel") {
        // A slot with no channel sends with the all-zero key, for every radio around to read (see KEYLESS_INDEX).
        if (!this.state.channels.some((c) => c.index === target.index)) throw new Error("this channel is not on the radio");
        await this.watchEchoes(message, target.index);
        await this.inChannelRegion(client, target.index, () =>
          client.sendChannelTextMessage(target.index, message.text, {
            timestamp: message.timestamp,
            ...(this.state.self ? { senderName: this.state.self.name } : {}),
          }, wait),
        );
        return this.awaitRadioTx(client, message.id, wait, () => {
          // A message too long for relays cannot come back (#84).
          if (this.canHearRelays(message)) {
            this.patchMessage(message.id, { status: "sent" });
            this.armSilence(message.id);
          } else {
            this.patchMessage(message.id, { status: "sent", retryPlan: null });
          }
        });
      }
      if (target.kind !== "contact") throw new Error("unreachable");
      const contact = this.state.contacts[target.key];
      if (!contact) throw new Error("unknown contact");
      // The sweep runs every half minute and a phone may have slept through
      // it, so a route past its time is caught here too.
      const reason = contact.outPathLen === 0xff ? null : dropRoute || this.staleReason(contact);
      if (reason) {
        try {
          await this.dropRoute(client, contact.key, reason);
        } catch (error) {
          this.log("error", `could not drop the route to ${contact.name}: ${(error as Error).message}`);
        }
      }
      const route = contactRoute(this.state.contacts[target.key] ?? contact);
      // Past the fourth attempt the firmware hides the attempt number in two
      // bytes after the text, which a text this long has no room for, and
      // refuses the send; such a text goes round its four attempts again.
      const long = new TextEncoder().encode(message.text).length > MAX_TEXT_LEN - 2;
      const result = await client.sendTextMessage(fromHex(contact.prefix), message.text, {
        attempt: long && message.attempt > 3 ? message.attempt & 3 : message.attempt,
        timestamp: message.timestamp,
      }, wait);
      // An earlier try's acknowledgement came while this one was going out: the text is there already.
      if (this.state.messages.find((m) => m.id === message.id)?.status === "delivered") return;
      const path = result.flood ? null : route;
      if (wait && this.radioTexts.get(message.id) === wait) {
        this.patchMessage(message.id, { flood: result.flood, route: path, ackTag: result.ackTag || null });
      }
      this.awaitRadioTx(client, message.id, wait, () => this.armAck(message.id, result, path));
    } catch (error) {
      if (wait && this.radioTexts.get(message.id) !== wait) return;
      this.forgetRadioText(message.id);
      const reason = wait && noRoom(error) ? TxQueueError.Full : (error as Error).message;
      this.patchMessage(message.id, { status: "failed", error: reason, ...(wait ? { retryPlan: null } : {}) });
      if (wait && noRoom(error)) throw new Error(reason, { cause: error });
      throw error;
    }
  }

  /**
   * Works out what the radio will put on the air for this message, so that
   * the copies repeaters send back can be told from everyone else's packets.
   * Done before the send: the first echo can be back within a second.
   */
  private async watchEchoes(message: MessageRecord, channelIndex: number, mirrored = false): Promise<void> {
    const channel = this.state.channels.find((c) => c.index === channelIndex);
    if (!channel || !this.state.self) return;
    try {
      const payload = await groupTextPayload(fromHex(channel.secret), message.timestamp, this.state.self.name, message.text);
      const now = this.now();
      this.pruneWatch(now);
      const hex = toHex(payload);
      this.echoWatch.set(hex, { id: message.id, at: now, incoming: false });
      if (mirrored) {
        for (const h of this.heard) {
          if (h.hex === hex && h.packet.payloadType === PayloadType.GroupText &&
              h.packet.path.length > 0 && now - h.at <= HEARD_WINDOW_MS) {
            this.addEcho(message.id, h.packet.path, h.snr);
          }
        }
      }
    } catch (error) {
      this.log("echo", `cannot work out the payload: ${(error as Error).message}`);
    }
  }

  /**
   * A text packet the radio heard: kept a while for a message that has not been
   * handed up yet, and added to one already known, ours coming back from a
   * repeater or another copy of one that came in.
   */
  private noteHeard(snr: number, raw: Uint8Array): void {
    this.peerDataGuard.recordChannelRx(raw.length, this.now(), this.peerDataRadio());
    const packet = parseRawPacket(raw);
    // An advert names its sender by the whole key. The radio drops one stamped no later than the last it kept, as a
    // repeater restarted without its clock stamps them for a while, yet the node was heard, by our clock (#101).
    if (packet?.payloadType === PayloadType.Advert && packet.payload.length >= 32) {
      const key = toHex(packet.payload.subarray(0, 32));
      const now = this.now();
      if (now - (this.state.contacts[key]?.lastHeardAt ?? 0) >= ADVERT_HEARD_GAP_MS) this.heardFrom(key, now);
    }
    // A datagram is only looked at for our reactions coming back: ours is never heard from us, so a copy has relays in it.
    if (packet?.flood && packet.payloadType === PayloadType.GroupData && packet.path.length > 0) this.reactionHeard(toHex(packet.payload), packet.path);
    if (!packet || !packet.flood || (packet.payloadType !== PayloadType.GroupText && packet.payloadType !== PayloadType.TxtMsg)) return;
    const now = this.now();
    const hex = toHex(packet.payload);
    const kept = this.heard.filter((h) => now - h.at <= HEARD_WINDOW_MS);
    this.heard = [...kept.slice(-(HEARD_LIMIT - 1)), { at: now, snr, packet, hex }];
    for (const c of this.claimed) if (!this.heard.some((h) => h.hex === c)) this.claimed.delete(c);
    const watch = this.echoWatch.get(hex);
    if (!watch) return;
    // Ours is never heard from us: a copy with no relays in it is not an echo.
    if (!watch.incoming && packet.path.length === 0) return;
    this.addEcho(watch.id, packet.path, snr);
  }

  /**
   * A channel message has no acknowledgement, so the only word that it went
   * anywhere is a repeater sending it on. Nothing heard within the window and
   * the message is called unheard: not proof it was missed, since a neighbour
   * in direct range answers nothing, but the only sign the radio can give.
   */
  private armSilence(id: string): void {
    const previous = this.silenceTimers.get(id);
    if (previous) clearTimeout(previous);
    const timer = setTimeout(() => {
      this.silenceTimers.delete(id);
      const current = this.state.messages.find((m) => m.id === id);
      if (current?.status !== "sent" || current.echoes.length > 0) return;
      this.patchMessage(id, { status: "unheard" });
    }, SILENCE_MS);
    (timer as { unref?: () => void }).unref?.();
    this.silenceTimers.set(id, timer);
  }

  /**
   * Sends a message again and again until a repeater is heard sending it on.
   * The first send goes at once; the rest follow the ladder. One loop runs per
   * conversation: a second would only double what the air carries.
   */
  async keepTrying(id: string): Promise<void> {
    const message = this.state.messages.find((m) => m.id === id);
    if (!message || message.direction !== "out") throw new Error("not an outgoing message");
    for (const other of this.state.messages) {
      if (other.id !== id && other.retryPlan && other.conversation === message.conversation) this.patchMessage(other.id, { retryPlan: null });
    }
    this.patchMessage(id, { retryPlan: { made: 0, total: RETRY_LADDER_MS.length, nextAt: this.now() } });
    await this.sendUnderPlan(id);
  }

  /**
   * Stops a loop; what it has already sent stays as it is. A direct message
   * keeps its plan, cut to the tries made: with none, going unanswered would
   * start a fresh run of them.
   */
  stopTrying(id: string): void {
    const message = this.state.messages.find((m) => m.id === id);
    const plan = message?.retryPlan;
    if (!message || !plan) return;
    if (isDirect(message)) this.patchMessage(id, { retryPlan: { ...plan, total: plan.made, nextAt: null } });
    else this.patchMessage(id, { retryPlan: null });
  }

  /** How many sends a loop makes, so the app can say so before one is started. */
  get retryLadder(): readonly number[] {
    return RETRY_LADDER_MS;
  }

  /** One send of a loop, counted and dated before it goes. */
  private async sendUnderPlan(id: string): Promise<void> {
    const message = this.state.messages.find((m) => m.id === id);
    const plan = message?.retryPlan;
    if (!message || !plan || plan.made >= plan.total) return;
    if (!this.isReady) {
      // The radio is away: the attempt is not spent, and the loop goes on once it is back.
      if (plan.nextAt !== null) this.patchMessage(id, { retryPlan: { ...plan, nextAt: null } });
      return;
    }
    const made = plan.made + 1;
    const ladder = isDirect(message) ? DIRECT_LADDER_MS : RETRY_LADDER_MS;
    const gap = ladder[made] ?? ladder.at(-1) ?? 0;
    const jittered = this.now() + Math.round(gap * (0.8 + Math.random() * 0.4));
    this.patchMessage(id, { retryPlan: { ...plan, made, nextAt: made >= plan.total ? null : jittered } });
    try {
      await this.retry(id);
    } catch (error) {
      this.log("retry", `send ${made} of ${plan.total} failed: ${(error as Error).message}`);
    }
  }

  /**
   * Sends whatever loop is due; run from the sweep while the radio is here. A
   * direct message still waiting for its acknowledgement waits it out first.
   */
  private async sweepRetries(): Promise<void> {
    if (!this.isReady) return;
    // A room's tries are the reader's (tryAgainOnItsOwn): a run on one, kept from before they were, stops where it stands.
    for (const m of this.state.messages) {
      if (m.retryPlan && m.retryPlan.made < m.retryPlan.total && this.isRoom(m.conversation)) this.patchMessage(m.id, { retryPlan: { ...m.retryPlan, total: m.retryPlan.made, nextAt: null } });
    }
    const isDue = (m: MessageRecord | undefined): m is MessageRecord =>
      !!m &&
      !!m.retryPlan &&
      m.retryPlan.nextAt !== null &&
      m.retryPlan.nextAt <= this.now() &&
      m.retryPlan.made < m.retryPlan.total &&
      m.status !== "sending" &&
      m.status !== "queued" &&
      m.status !== "delivered" &&
      !this.ackTimers.has(m.id);
    const due = this.state.messages.filter(isDue).map((m) => m.id);
    // Asked again before each send: another sweep may have sent one while this one waited on the radio.
    for (const id of due) if (isDue(this.state.messages.find((m) => m.id === id))) await this.sendUnderPlan(id);
  }

  /**
   * A direct message that went unanswered goes again on its own, as many
   * times as the app allows; the first time it does, a plan is made for it.
   *
   * One to a room does not: it stands as given up, and each try more is the
   * reader's tap. A room drops a post stamped older than the newest of ours
   * it has taken, and says nothing, so a try behind a newer message could
   * never be answered, and every one of them flooded the mesh.
   */
  private tryAgainOnItsOwn(id: string): void {
    const message = this.state.messages.find((m) => m.id === id);
    if (!message || !isDirect(message)) return;
    if (this.isRoom(message.conversation)) {
      const made = message.attempt + 1;
      this.patchMessage(id, { retryPlan: { made, total: made, nextAt: null } });
      return;
    }
    if (!message.retryPlan) {
      if (this.sendTries < 2) return;
      this.patchMessage(id, { retryPlan: { made: 1, total: this.sendTries, nextAt: this.now() } });
    }
    void this.sweepRetries();
  }

  /** The link dropped: the loops stop counting down until it is back. */
  private holdRetryPlans(): void {
    const messages = this.state.messages.map((m) => (m.retryPlan && m.retryPlan.nextAt !== null ? { ...m, retryPlan: { ...m.retryPlan, nextAt: null } } : m));
    if (messages.some((m, i) => m !== this.state.messages[i])) this.set({ messages });
  }

  /** The radio is back: a loop with sends left goes on from where it stopped. */
  private resumeRetryPlans(): void {
    const now = this.now();
    const messages = this.state.messages.map((m) =>
      m.retryPlan && m.retryPlan.nextAt === null && m.retryPlan.made < m.retryPlan.total ? { ...m, retryPlan: { ...m.retryPlan, nextAt: now } } : m,
    );
    if (messages.some((m, i) => m !== this.state.messages[i])) this.set({ messages });
  }

  /** `route` is the path a direct message was sent along; a flood learns its own from the ack. */
  private armAck(id: string, result: TextSendResult, route: string[] | null = null): void {
    if (result.ackTag === 0) {
      this.patchMessage(id, { status: "sent", flood: result.flood, ackTag: null, route });
      return;
    }
    this.patchMessage(id, { status: "sent", flood: result.flood, ackTag: result.ackTag, route });
    const wait = Math.max(result.estTimeoutMs, 4000) * 1.5;
    const timer = setTimeout(() => {
      this.ackTimers.delete(id);
      const current = this.state.messages.find((m) => m.id === id);
      if (current?.status !== "sent") return;
      this.patchMessage(id, { status: "unconfirmed" });
      this.tryAgainOnItsOwn(id);
    }, wait);
    const previous = this.ackTimers.get(id);
    if (previous) clearTimeout(previous);
    this.ackTimers.set(id, timer);
  }

  /**
   * A text the other app sharing the radio sent (the phone's relay tells the
   * one what the other sent): kept as ours, as if sent from here, so both show
   * the whole conversation. Its acknowledgement reaches both, so a direct
   * message is marked delivered here too. The same text again, a retry, is
   * the same message.
   *
   * The relay keeps what was sent while this app was away, and hands it over
   * ahead of the next message this app reads: one that comes during a sync
   * went out long ago. What came of it only the other app saw, so it is kept
   * as sent, not waited on for an echo or an ack that will not come again.
   *
   * A reaction the other app put is ours here too: a channel datagram, or
   * console data to a person.
   */
  private mirrored(command: Uint8Array, answer: Uint8Array): Promise<void> | undefined {
    try {
      const r = new ByteReader(command);
      const code = r.u8();
      const late = this.state.syncing;
      if (code === Cmd.Mcrs) {
        const sub = r.u8();
        if (sub !== McrsSub.SendPeerData) return;
        r.skip(1); // attempt
        const timestamp = r.u32();
        const recipientPrefix = r.take(PUB_KEY_PREFIX_SIZE);
        const appId = r.u16();
        const payload = r.rest();
        if (appId === 0) return;
        this.deliverIncomingPeerData(
          { snr: 0, senderPrefix: recipientPrefix, hops: null, timestamp, appId, payload },
          true,
        );
        return;
      }
      if (code === Cmd.SetChannel) {
        const index = r.u8();
        const name = r.fixedString(32);
        const secret = toHex(r.take(16));
        if (isEmptySlot(name, secret)) {
          if (this.state.channels.some((c) => c.index === index)) {
            this.set({ channels: this.state.channels.filter((c) => c.index !== index) });
          }
        } else {
          const channels = this.state.channels.filter((c) => c.index !== index).concat({ index, name, secret });
          channels.sort((a, b) => a.index - b.index);
          this.takeChannels(channels);
        }
        return;
      }
      if (code === Cmd.SendChannelData) {
        const index = r.u8();
        const pathLen = r.u8();
        if (pathLen !== OUT_PATH_UNKNOWN) r.skip(pathByteLength(pathLen));
        if (r.u16() !== REACTION_DATA_TYPE) return;
        const data = r.rest();
        const reaction = decodeReaction(data);
        if (!reaction) return;
        const ours = { conversation: channelConversation(index), target: toHex(reaction.target), emoji: reaction.emoji, by: null, to: null, replaces: true };
        return this.mirroredReaction(ours, late ? null : { index, data });
      }
      if (code !== Cmd.SendTxtMsg && code !== Cmd.SendChannelTxtMsg) return;
      const txtType = r.u8();
      if (code === Cmd.SendTxtMsg && txtType === TxtType.CliData) {
        r.skip(5); // the attempt and the stamp
        const prefix = toHex(r.take(PUB_KEY_PREFIX_SIZE));
        const person = Object.values(this.state.contacts).find((c) => c.prefix === prefix);
        const reaction = person?.type === AdvType.Chat ? parseDirectReaction(r.restString()) : null;
        if (person && reaction) {
          const ours = { conversation: contactConversation(person.key), target: toHex(reaction.target), emoji: reaction.emoji, by: null, to: null, replaces: true };
          return this.mirroredReaction(ours, null);
        }
        return;
      }
      if (txtType !== TxtType.Plain) return;
      let conversation: string;
      let contact: ContactRecord | undefined;
      let attempt = 0;
      if (code === Cmd.SendTxtMsg) {
        attempt = r.u8();
        const timestamp = r.u32();
        const prefix = toHex(r.take(PUB_KEY_PREFIX_SIZE));
        contact = Object.values(this.state.contacts).find((c) => c.prefix === prefix);
        if (!contact) return;
        conversation = contactConversation(contact.key);
        this.keepMirrored(conversation, timestamp, r.restString(), attempt, late, (id) => {
          const sent = decodeFrame(answer);
          if (sent.kind === "sent") this.armAck(id, sent, sent.flood ? null : contactRoute(contact!));
          else this.patchMessage(id, { status: "sent" });
        });
      } else {
        const index = r.u8();
        const timestamp = r.u32();
        conversation = channelConversation(index);
        const text = r.restString();
        this.keepMirrored(conversation, timestamp, text, attempt, late, (id, fresh) => {
          this.patchMessage(id, { status: "sent" });
          if (fresh) {
            const message = this.state.messages.find((m) => m.id === id);
            if (message) void this.watchEchoes(message, index, true);
          }
          if (!this.state.messages.find((m) => m.id === id)?.echoes.length) this.armSilence(id);
        });
      }
    } catch (error) {
      this.log("error", `could not read what the other app sent: ${(error as Error).message}`);
    }
  }

  /**
   * `fresh` says the packet is new to us: a message we did not have, or a
   * channel retry, which goes with a new stamp and so is a different packet.
   */
  private keepMirrored(conversation: string, timestamp: number, text: string, attempt: number, late: boolean, sent: (id: string, fresh: boolean) => void): void {
    const same = (m: MessageRecord) => m.direction === "out" && m.conversation === conversation && m.text === text;
    // A direct retry keeps its stamp. A channel retry carries a new one and
    // no attempt count, so it is known by being the same text as ours that
    // nobody was heard sending on: the one the other app was offered to send again.
    // Only a recent one: a "Good morning" from yesterday would come to today,
    // with yesterday's reactions on it.
    const known =
      this.state.messages.find((m) => same(m) && Math.abs(m.timestamp - timestamp) <= 2) ??
      this.state.messages.findLast(
        (m) =>
          same(m) &&
          m.timestamp < timestamp &&
          timestamp - m.timestamp <= MIRRORED_RETRY_S &&
          m.echoes.length === 0 &&
          m.status !== "delivered" &&
          m.status !== "sending",
      );
    if (known) {
      const again = known.timestamp !== timestamp || attempt > known.attempt;
      // A reaction to the copy that went before names its stamp, as after `retry`.
      const stamps = known.timestamp === timestamp ? {} : { pastStamps: [...(known.pastStamps ?? []), known.timestamp] };
      if (late) {
        // Sent again while this app was away: moved to when it went, its outcome unknown here.
        if (again) {
          this.patchMessage(known.id, {
            timestamp,
            attempt: Math.max(known.attempt, attempt),
            error: null,
            ...(known.timestamp !== timestamp ? { sentAt: timestamp } : {}),
            ...(known.status === "delivered" ? {} : { status: "sent" as const }),
            ...stamps,
          });
        }
        this.adoptPendingPeerMeta(known.id);
        return;
      }
      this.patchMessage(known.id, {
        timestamp,
        attempt: Math.max(known.attempt, attempt),
        error: null,
        ackTag: null,
        roundTripMs: null,
        ...(again ? { sentAt: Math.max(Math.floor(this.now() / 1000), timestamp) } : {}),
        ...stamps,
      });
      sent(known.id, known.timestamp !== timestamp);
      this.adoptPendingPeerMeta(known.id);
      return;
    }
    const now = this.now();
    const message: MessageRecord = {
      id: newId(now),
      conversation,
      direction: "out",
      text,
      sender: this.state.self?.name ?? null,
      senderPrefix: this.state.self?.prefix ?? null,
      timestamp,
      receivedAt: now,
      snr: null,
      hops: null,
      txtType: TxtType.Plain,
      status: late ? "sent" : "sending",
      ackTag: null,
      roundTripMs: null,
      flood: null,
      attempt,
      error: null,
      echoes: [],
      route: null,
      retryPlan: null,
    };
    this.set({ messages: [...this.state.messages, message] });
    if (!late) sent(message.id, true);
    this.adoptPendingPeerMeta(message.id);
  }

  private isRoom(conversation: string): boolean {
    const target = parseConversation(conversation);
    return target.kind === "contact" && this.state.contacts[target.key]?.type === AdvType.Room;
  }

  /** How many bytes of text a message to this conversation may carry. */
  textBudget(conversation: string): number {
    const target = parseConversation(conversation);
    if (target.kind === "contact") return this.state.contacts[target.key]?.type === AdvType.Room ? ROOM_TEXT_LEN : DIRECT_TEXT_LEN;
    if (target.kind !== "channel") return DIRECT_TEXT_LEN;
    const name = this.state.self?.name ?? "";
    return CHANNEL_TEXT_LEN - new TextEncoder().encode(name).length - 2;
  }

  /** Whether a repeater's copy of this channel message of ours could be heard at all: not when it is too long (#84). */
  canHearRelays(message: MessageRecord): boolean {
    if (message.direction !== "out" || parseConversation(message.conversation).kind !== "channel") return true;
    return relaysAudible(this.state.self?.name ?? "", message.text);
  }

  // ---- the radio's own settings ----

  async setName(name: string): Promise<void> {
    await this.need().setAdvertName(name);
    if (this.state.self) this.set({ self: { ...this.state.self, name } });
  }

  async setLocation(lat: number, lon: number): Promise<void> {
    await this.need().setAdvertLatLon(lat, lon);
    if (this.state.self) this.set({ self: { ...this.state.self, lat, lon } });
  }

  async setRadioParams(params: RadioParams): Promise<void> {
    await this.need().setRadioParams(params);
    const device = this.state.device;
    if (device && params.repeat !== undefined) this.set({ device: { ...device, repeatEnabled: params.repeat } });
    if (this.state.self) {
      this.set({
        self: {
          ...this.state.self,
          frequencyKhz: params.frequencyKhz,
          bandwidthHz: params.bandwidthHz,
          spreadingFactor: params.spreadingFactor,
          codingRate: params.codingRate,
        },
      });
    }
  }

  /** How many bytes each repeater adds to the path of what this radio floods: the firmware's mode, 0 to 2, is one less. */
  async setPathHashMode(mode: number): Promise<void> {
    await this.need().setPathHashMode(mode);
    const device = this.state.device;
    if (device) this.set({ device: { ...device, pathHashMode: mode } });
  }

  /**
   * The Bluetooth PIN the radio asks a new phone or computer for: six digits
   * that do not start with 0, or 0 for the firmware's own, which is a new one
   * on every start where the radio has a screen to show it and 123456 where it
   * has none. The radio takes a PIN only when it starts, so it is rebooted.
   */
  async setBlePin(pin: number): Promise<void> {
    const client = this.need();
    await client.setDevicePin(pin);
    const device = this.state.device;
    if (device) this.set({ device: { ...device, blePin: pin } });
    this.log("link", "the radio took a new Bluetooth PIN; rebooting it");
    await this.flush().catch(() => undefined);
    await client.reboot();
  }

  async setTxPower(dbm: number): Promise<void> {
    await this.need().setRadioTxPower(dbm);
    if (this.state.self) this.set({ self: { ...this.state.self, txPower: dbm } });
  }

  async setOtherParams(params: OtherParams): Promise<void> {
    await this.need().setOtherParams(params);
    if (this.state.self) {
      this.set({
        self: {
          ...this.state.self,
          manualAddContacts: params.manualAddContacts,
          telemetryModeBase: params.telemetryModeBase,
          telemetryModeLocation: params.telemetryModeLocation,
          telemetryModeEnvironment: params.telemetryModeEnvironment,
          advertLocPolicy: params.advertLocPolicy,
          multiAcks: params.multiAcks,
        },
      });
    }
  }

  async refreshTuning(): Promise<void> {
    const tuning = await this.need().getTuningParams();
    this.set({ tuning });
  }

  async setTuning(rxDelayBase: number, airtimeFactor: number): Promise<void> {
    await this.need().setTuningParams(rxDelayBase, airtimeFactor);
    this.set({ tuning: { rxDelayBase, airtimeFactor } });
  }

  async sendAdvert(flood: boolean): Promise<void> {
    await this.need().sendSelfAdvert(flood);
    this.log("advert", flood ? "advert flooded" : "advert sent zero-hop");
  }

  async refreshBattery(): Promise<void> {
    try {
      const { batteryMv } = await this.need().getBattAndStorage();
      this.set({ battery: { mv: batteryMv, at: this.now() }, ...this.noteBattery("self", batteryMv) });
    } catch (error) {
      this.log("error", `battery: ${(error as Error).message}`);
    }
  }

  async reboot(): Promise<void> {
    await this.need().reboot();
  }

  async factoryReset(): Promise<void> {
    await this.need().factoryReset();
  }

  /** The radio's private key, 64 bytes; null when its firmware was built not to give it. */
  async exportKey(): Promise<Uint8Array | null> {
    return this.need().exportPrivateKey();
  }

  /** The radio's signature of `data` with its own key, 64 bytes. */
  async sign(data: Uint8Array): Promise<Uint8Array> {
    return this.need().sign(data);
  }

  /**
   * Gives the radio another private key, and with it another place in the
   * mesh: from here on it is the node that key belongs to. The name goes with
   * it when given. False when the firmware was built not to take a key.
   *
   * The radio is then rebooted. The link that comes back reads it anew, as any
   * dropped link does, and so the chats become that key's: the history held
   * now is saved under the old key first and stays there.
   */
  async importKey(privateKey: Uint8Array, name?: string): Promise<boolean> {
    const client = this.need();
    if (!(await client.importPrivateKey(privateKey))) return false;
    if (name && name !== this.state.self?.name) await client.setAdvertName(name);
    this.log("link", `the radio took key ${toHex(publicKeyOf(privateKey)).slice(0, PUB_KEY_PREFIX_SIZE * 2)}…; rebooting it`);
    await this.flush().catch(() => undefined);
    await client.reboot();
    return true;
  }

  /**
   * Writes a copy of a radio onto this one, to move to it from another. The
   * key goes first: a firmware that takes none says so before anything else
   * is written, and the radio reads its contacts anew when it takes one, so
   * those written before would be lost. Then the settings, the channels, the
   * contacts and last the name, with a pause between writes: each is a write
   * to the radio's flash. What the radio already has is not written again, so
   * a copy that stopped half way can be written once more. A channel takes
   * its own slot while that is free, else the first free one; contacts stop
   * once the radio is full. The radio is rebooted only when it took a key or
   * a PIN, which it takes at its start, and the link that comes back reads it
   * anew, as any dropped link does.
   */
  async restoreRadio(copy: RadioCopy, onStep: (progress: RestoreProgress) => void = () => undefined): Promise<RestoreResult> {
    const client = this.need();
    let rebooting = false;
    if (copy.privateKey && toHex(publicKeyOf(copy.privateKey)) !== this.state.self?.key) {
      onStep({ step: "key", done: 0, total: 1 });
      if (!(await client.importPrivateKey(copy.privateKey))) return { ok: false, reason: "keyRefused" };
      this.log("link", `the radio took key ${toHex(publicKeyOf(copy.privateKey)).slice(0, PUB_KEY_PREFIX_SIZE * 2)}… from a copy`);
      rebooting = true;
      await this.pause();
    }

    const failed: (keyof RadioSettings)[] = [];
    const writes = this.settingWrites(copy.settings ?? {});
    for (const [i, [name, write]] of writes.entries()) {
      onStep({ step: "settings", done: i, total: writes.length });
      try {
        await write();
        if (name === "blePin") rebooting = true;
      } catch (error) {
        if (!(error instanceof MeshCoreError)) throw error;
        failed.push(name);
        this.log("error", `the copy's ${name} was not taken: ${error.message}`);
      }
      await this.pause();
    }

    const slots: Record<number, number> = {};
    const channels = copy.channels ?? [];
    const max = this.state.device?.maxChannels ?? 8;
    for (const [i, channel] of channels.entries()) {
      onStep({ step: "channels", done: i, total: channels.length });
      const held = this.state.channels.find((c) => c.secret === channel.secret);
      if (held) {
        slots[channel.index] = held.index;
        continue;
      }
      const taken = new Set(this.state.channels.map((c) => c.index));
      const free = channel.index < max && !taken.has(channel.index) ? channel.index : Array.from({ length: max }, (_, n) => n).find((n) => !taken.has(n));
      if (free === undefined) continue;
      await this.setChannel(free, channel.name, fromHex(channel.secret));
      slots[channel.index] = free;
      await this.pause();
    }

    const contacts = (copy.contacts ?? []).filter((c) => !this.state.contacts[c.key] || this.state.contacts[c.key]!.unsaved);
    let written = 0;
    let full = false;
    for (const contact of contacts) {
      onStep({ step: "contacts", done: written, total: contacts.length });
      try {
        await this.writeContact(saved(contact));
      } catch (error) {
        if (error instanceof MeshCoreError && error.code === ErrCode.TableFull) {
          full = true;
          break;
        }
        throw error;
      }
      written++;
      if (this.state.removed[contact.key]) this.set({ removed: this.withoutRemoved([contact.key]) });
      await this.pause();
    }
    onStep({ step: "contacts", done: written, total: contacts.length });

    if (copy.name && copy.name !== this.state.self?.name) await this.setName(copy.name);
    this.log("contact", `a copy wrote ${written} contacts${full ? " before the radio was full" : ""}`);
    if (rebooting) {
      onStep({ step: "reboot", done: 0, total: 1 });
      await this.flush().catch(() => undefined);
      await client.reboot();
    }
    return { ok: true, rebooted: rebooting, failed, slots, contacts: written, full };
  }

  /** The writes a copy's settings need, each only where the radio has it otherwise or does not say. */
  private settingWrites(settings: RadioSettings): [keyof RadioSettings, () => Promise<void>][] {
    const { self, device, tuning, autoAdd, region } = this.state;
    const writes: [keyof RadioSettings, () => Promise<void>][] = [];
    const { radio, txPower, location, other, pathHashMode, blePin } = settings;
    if (radio) {
      // Repeating is a firmware 9 setting: an older one is not told of it, and a newer one keeps its own when the copy does not say.
      const repeats = device?.repeatEnabled ?? null;
      const { repeat: _given, ...tuned } = radio;
      const params: RadioParams = repeats === null ? tuned : { ...tuned, repeat: radio.repeat ?? repeats };
      const same =
        self?.frequencyKhz === radio.frequencyKhz && self.bandwidthHz === radio.bandwidthHz && self.spreadingFactor === radio.spreadingFactor && self.codingRate === radio.codingRate;
      if (!same || (params.repeat !== undefined && params.repeat !== device?.repeatEnabled)) writes.push(["radio", () => this.setRadioParams(params)]);
    }
    if (txPower !== undefined) {
      // A board with a weaker amplifier refuses more than it has.
      const dbm = self && self.maxTxPower > 0 ? Math.min(txPower, self.maxTxPower) : txPower;
      if (dbm !== self?.txPower) writes.push(["txPower", () => this.setTxPower(dbm)]);
    }
    if (location && (location.lat !== self?.lat || location.lon !== self.lon)) writes.push(["location", () => this.setLocation(location.lat, location.lon)]);
    if (other && (!self || (Object.keys(other) as (keyof OtherParams)[]).some((k) => other[k] !== self[k]))) writes.push(["other", () => this.setOtherParams(other)]);
    const tune = settings.tuning;
    if (tune && (tune.rxDelayBase !== tuning?.rxDelayBase || tune.airtimeFactor !== tuning.airtimeFactor)) writes.push(["tuning", () => this.setTuning(tune.rxDelayBase, tune.airtimeFactor)]);
    const add = settings.autoAdd;
    if (add && autoAdd && (add.config !== autoAdd.config || add.maxHops !== autoAdd.maxHops)) writes.push(["autoAdd", () => this.setAutoAdd(add.config, add.maxHops)]);
    if (pathHashMode !== undefined && device?.pathHashMode !== null && device?.pathHashMode !== undefined && pathHashMode !== device.pathHashMode) {
      writes.push(["pathHashMode", () => this.setPathHashMode(pathHashMode)]);
    }
    if (settings.region !== undefined && region && settings.region !== region.name) writes.push(["region", () => this.setRadioRegion(settings.region ?? null)]);
    if (blePin !== undefined && device && blePin !== device.blePin) {
      writes.push([
        "blePin",
        async () => {
          await this.need().setDevicePin(blePin);
          this.set({ device: { ...device, blePin } });
        },
      ]);
    }
    return writes;
  }

  private pause(): Promise<void> {
    return this.writeGap > 0 ? new Promise((resolve) => setTimeout(resolve, this.writeGap)) : Promise.resolve();
  }

  /**
   * What this app keeps for the radio beside its history, taken from a copy:
   * the routes pinned or set by hand, how long a route is trusted, and the
   * channels' own regions. A contact's route or a channel's region set here
   * already stays; how long a route is trusted is the copy's.
   */
  adoptLocal(local: { routing?: RoutingSettings; channelRegions?: Record<string, string> }): void {
    const routing = local.routing
      ? { resetAfterMin: local.routing.resetAfterMin, ...(local.routing.nodesToo ? { nodesToo: true } : {}), contacts: { ...local.routing.contacts, ...this.state.routing.contacts } }
      : this.state.routing;
    this.set({ routing, channelRegions: { ...local.channelRegions, ...this.state.channelRegions } });
  }

  // ---- diagnostics ----
  //
  // A trace goes out along a path of hashes, each repeater on it adding how
  // well it heard the one before, and the radio hands it up when it gets back.
  // It takes no place in the queue for remote nodes below: the radio keeps no
  // pending request for it, only its tag. Nothing here goes out unless asked.

  /**
   * What a trace to this contact goes along: the relays of its route, and the
   * contact itself when it relays too. A repeater nobody has written to has
   * no route, but its adverts came in along one. Null when neither is known.
   */
  async pingPath(key: string): Promise<{ relays: string[]; target: string | null } | null> {
    const contact = this.needContact(key);
    let relays = contactRoute(contact);
    if (relays === null && contact.type === AdvType.Repeater && this.isReady) {
      try {
        const advert = await this.need().getAdvertPath(fromHex(key));
        relays = pathHashes(advert.pathLen, advert.path).reverse();
      } catch {
        relays = null;
      }
    }
    if (relays === null) return null;
    const size = relays[0] ? relays[0].length / 2 : (this.state.device?.pathHashMode ?? 0) + 1;
    return { relays, target: contact.type === AdvType.Repeater ? key.slice(0, size * 2) : null };
  }

  /**
   * One trace out along `hashes` and back: the same way, or through
   * `homeVia`, the relays from the last of `hashes` home, nearest it first. The radio
   * does not care which way a trace comes back, only that it ends in range.
   * Resolves with how it came back, or null when it did not in time.
   *
   * The time is worked out from the radio's own settings (`traceBudgetMs`):
   * the radio's estimate allows six airtimes a hop where a hop takes at most
   * about two and a half, so a lost trace would be waited on three times as
   * long as it needs. Should one come back later all the same, up to the
   * radio's estimate, `onLate` hears it.
   */
  async traceRoute(hashes: string[], homeVia?: string[], onLate?: (result: TraceResult) => void): Promise<TraceResult | null> {
    if (hashes.length === 0) throw new Error("nothing to trace");
    const client = this.need();
    const home = homeVia ?? hashes.slice(0, -1).reverse();
    // A trace sizes its hashes in powers of two; a three-byte route is traced on two.
    const shortest = Math.min(...[...hashes, ...home].map((h) => h.length / 2));
    const size = shortest >= 4 ? 4 : shortest >= 2 ? 2 : 1;
    const path = [...hashes, ...home].map((h) => h.slice(0, size * 2));
    const tag = randomU32();
    let arrive: (frame: Extract<PushFrame, { kind: "traceData" }>) => void = () => undefined;
    const back = new Promise<Extract<PushFrame, { kind: "traceData" }>>((resolve) => (arrive = resolve));
    this.traceWaiters.set(tag, (frame) => arrive(frame));
    let timer: ReturnType<typeof setTimeout> | null = null;
    let listening = false;
    try {
      const sent = await this.whenRoom(() => client.sendTracePath(tag, 0, Math.log2(size), fromHex(path.join(""))));
      const started = this.now();
      const self = this.state.self;
      const budget = self && self.bandwidthHz > 0 ? Math.min(sent.estTimeoutMs, traceBudgetMs(path.length, size, self)) : sent.estTimeoutMs * 1.2 + 500;
      const wait = this.traceWait(budget);
      const frame = await Promise.race([back, new Promise<null>((resolve) => (timer = setTimeout(() => resolve(null), wait)))]);
      if (!frame) {
        this.log("trace", `${path.join(" ")}: no answer in ${(wait / 1000).toFixed(1)} s`);
        const lateFor = sent.estTimeoutMs * 1.2 + 500 - wait;
        if (onLate && lateFor > 0) {
          // Still listened for, up to the radio's own estimate.
          listening = true;
          const giveUp = setTimeout(() => this.traceWaiters.delete(tag), lateFor);
          this.traceWaiters.set(tag, (late) => {
            clearTimeout(giveUp);
            this.traceWaiters.delete(tag);
            const rttMs = Math.max(0, this.now() - started);
            this.log("trace", `${path.join(" ")}: back late, in ${rttMs} ms`);
            onLate({ rttMs, snrs: late.snrs });
          });
        }
        return null;
      }
      const rttMs = Math.max(0, this.now() - started);
      this.log("trace", `${path.join(" ")}: back in ${rttMs} ms, snr ${frame.snrs.map((x) => x.toFixed(2)).join(" / ")}`);
      return { rttMs, snrs: frame.snrs };
    } finally {
      if (timer) clearTimeout(timer);
      if (!listening) this.traceWaiters.delete(tag);
    }
  }

  /** A send given again while the radio has no room for it (`BUSY_TRIES`). */
  private async whenRoom<T>(send: () => Promise<T>): Promise<T> {
    for (let tries = 0; ; tries++) {
      try {
        return await send();
      } catch (error) {
        if (!noRoom(error) || tries >= BUSY_TRIES) throw error;
        this.log("trace", `${error.message}: the radio has no room, giving it again in ${this.busyWait / 1000} s`);
        await new Promise((resolve) => setTimeout(resolve, this.busyWait));
      }
    }
  }

  /**
   * Asks the repeaters in direct range how well they hear this radio, and
   * listens for `listenMs`. Each answers after a random pause, and no more
   * than four times in two minutes; `onReply` hears each answer as it comes.
   * With `prefixOnly` each names itself by the first eight bytes of its key,
   * which shortens every answer on the air by a third.
   */
  async discoverRepeaters(listenMs = 10_000, onReply?: (reply: DiscoverReply) => void, options: { prefixOnly?: boolean } = {}): Promise<DiscoverReply[]> {
    const client = this.need();
    const tag = randomU32();
    const replies = new Map<string, DiscoverReply>();
    const listener = (frame: Extract<PushFrame, { kind: "controlData" }>) => {
      const p = frame.payload;
      if (p.length < 14 || (p[0]! & 0xf0) !== ControlType.NodeDiscoverResp) return;
      if ((p[2]! | (p[3]! << 8) | (p[4]! << 16) | (p[5]! << 24)) >>> 0 !== tag) return;
      const hex = toHex(p.subarray(6));
      const contact = Object.values(this.state.contacts).find((c) => c.key.startsWith(hex)) ?? null;
      const reply: DiscoverReply = {
        key: contact?.key ?? hex,
        known: contact !== null,
        type: p[0]! & 0x0f,
        heardUs: ((p[1]! << 24) >> 24) / 4,
        heardThem: frame.snr,
        rssi: frame.rssi,
        at: this.now(),
      };
      replies.set(reply.key, reply);
      onReply?.(reply);
    };
    this.controlListeners.add(listener);
    try {
      await client.sendControlData(nodeDiscoverRequest(tag, 1 << AdvType.Repeater, { prefixOnly: options.prefixOnly === true }));
      this.log("discover", "asked who hears this radio");
      await new Promise((resolve) => setTimeout(resolve, listenMs));
    } finally {
      this.controlListeners.delete(listener);
    }
    this.log("discover", `${replies.size} repeater(s) answered`);
    return [...replies.values()];
  }

  /**
   * Finds the regions the repeaters around carry. Those in direct range are
   * found as `discoverRepeaters` finds them, and each is asked for its list,
   * the best heard first and no more than `REGION_ASK_MAX`. One that is not a
   * contact can be asked from protocol 13 only.
   */
  async askRegions(onStep?: (step: RegionSurveyStep) => void, listenMs = REGION_LISTEN_MS): Promise<RegionSurvey> {
    onStep?.({ step: "listening", ms: listenMs });
    const heard = await this.discoverRepeaters(listenMs);
    const strangers = regionSupport(this.state.device).strangers;
    const ask = heard
      .filter((r) => r.type === AdvType.Repeater && (r.known || (strangers && r.key.length === 64)))
      .sort((a, b) => b.heardThem - a.heardThem)
      .slice(0, REGION_ASK_MAX);
    const counts = new Map<string, number>();
    let answered = 0;
    for (const [done, repeater] of ask.entries()) {
      onStep?.({ step: "asking", done, total: ask.length });
      try {
        for (const name of await this.requestRegions(repeater.key)) counts.set(name, (counts.get(name) ?? 0) + 1);
        answered += 1;
      } catch (error) {
        if (!this.isReady) throw error;
        this.log("region", `${this.state.contacts[repeater.key]?.name || repeater.key.slice(0, 12)}: ${(error as Error).message}`);
      }
    }
    const regions = [...counts].map(([name, repeaters]) => ({ name, repeaters })).sort((a, b) => b.repeaters - a.repeaters || a.name.localeCompare(b.name));
    this.log("region", `${answered} of ${ask.length} repeater(s) said what they carry: ${regions.map((r) => `${r.name} ${r.repeaters}`).join(", ") || "nothing"}`);
    return { asked: ask.length, answered, regions };
  }

  /**
   * Asks a repeater in direct range which regions it carries. It answers only
   * a request that reached it direct, and the radio floods one to a contact it
   * holds no route for; such a contact is given the direct route for the
   * request, and has it taken off again once the request is out.
   */
  private async requestRegions(key: string): Promise<string[]> {
    const bytes = fromHex(key);
    const body = regionsRequest();
    // Along a route of several hops the request takes that long to get there; the answer comes back direct either way.
    const held = this.state.contacts[key];
    const nearby = !held || held.outPathLen === 0xff || (held.outPathLen & 63) === 0;
    const event = await this.remoteRequest(
      key,
      "regions",
      async (client) => {
        const contact = this.state.contacts[key];
        if (!contact || contact.outPathLen !== 0xff) return client.sendAnonReq(bytes, body);
        await client.addUpdateContact({ publicKey: bytes, type: contact.type, flags: contact.flags, outPathLen: 0, outPath: new Uint8Array(0), name: contact.name, lastAdvert: contact.lastAdvert, lat: contact.lat, lon: contact.lon, lastMod: contact.lastMod });
        try {
          return await client.sendAnonReq(bytes, body);
        } finally {
          await client.resetPath(bytes).catch((error: Error) => this.log("error", `the route given to ${contact.name} for a question was not taken off: ${error.message}`));
        }
      },
      (event, sent) => event.kind === "binary" && sent !== null && event.tag === sent.ackTag,
      { size: { askBytes: 1 + 32 + sealedBytes(4 + body.length), answerBytes: REGION_ANSWER_BYTES, holdMs: ANSWER_HOLD_MS }, nearby },
    );
    return event.kind === "binary" ? readRegionList(event.data) : [];
  }

  /** The radio's own uptime and battery. Asked of the radio, not of the air. */
  async coreStats(): Promise<CoreStats> {
    const frame = await this.need().getStats(StatsType.Core);
    if (frame.kind !== "statsCore") throw new Error(`core stats: the radio answered ${frame.kind}`);
    return { batteryMv: frame.batteryMv, uptimeSecs: frame.uptimeSecs, queueLen: frame.queueLen, errFlags: frame.errFlags, at: this.now() };
  }

  /**
   * What the radio says of itself in one line, for the log and a problem
   * report: its queue, what went wrong since it booted, its receiver and how
   * busy the air has been. Whatever it does not answer is left out.
   */
  async radioState(): Promise<string> {
    const client = this.need();
    const ask = async <K extends "statsCore" | "statsRadio" | "statsPackets">(type: number, kind: K) => {
      try {
        const frame = await client.getStats(type);
        return frame.kind === kind ? (frame as Extract<typeof frame, { kind: K }>) : null;
      } catch {
        return null;
      }
    };
    const core = await ask(StatsType.Core, "statsCore");
    const radio = await ask(StatsType.Radio, "statsRadio");
    const packets = await ask(StatsType.Packets, "statsPackets");
    const parts: string[] = [];
    if (core) {
      parts.push(`${core.queueLen} packet(s) waiting to go out`);
      const flags = [
        core.errFlags & 1 ? "its queue was full" : null,
        core.errFlags & 2 ? "it waited over 4 s for a quiet air" : null,
        core.errFlags & 4 ? "its receiver failed to start" : null,
      ].filter((f) => f !== null);
      if (flags.length) parts.push(`since it booted ${flags.join(", ")}`);
      parts.push(`up ${Math.round(core.uptimeSecs / 60)} min`);
    }
    if (radio) {
      parts.push(`noise floor ${radio.noiseFloor} dBm, last heard ${radio.lastRssi} dBm ${radio.lastSnr} dB`);
      const up = core?.uptimeSecs ?? 0;
      const share = (secs: number) => (up > 0 ? ` (${((secs / up) * 100).toFixed(1)} %)` : "");
      parts.push(`sent for ${radio.txAirSecs} s${share(radio.txAirSecs)}, heard for ${radio.rxAirSecs} s${share(radio.rxAirSecs)}`);
    }
    if (packets) {
      parts.push(`heard ${packets.recv} packet(s), ${packets.recvFlood} flooded, ${packets.recvErrors} broken; sent ${packets.sent}, ${packets.sentFlood} flooded`);
    }
    return parts.length ? parts.join("; ") : "it said nothing of itself";
  }

  /** The radio's state in the log after something went wrong, once a minute at most. */
  private async noteRadioState(why: string): Promise<void> {
    const now = this.now();
    if (now - this.radioNotedAt < RADIO_NOTE_MS) return;
    this.radioNotedAt = now;
    try {
      this.log("radio", `${why}; ${await this.radioState()}`);
    } catch {
      // Gone with the link: there is nothing to ask.
    }
  }

  /** The radio's own receiver: its noise floor, and how long it has been on the air. Asked of the radio, not of the air. */
  async radioStats(): Promise<RadioStats> {
    const frame = await this.need().getStats(StatsType.Radio);
    if (frame.kind !== "statsRadio") throw new Error(`radio stats: the radio answered ${frame.kind}`);
    const { noiseFloor, lastRssi, lastSnr, txAirSecs, rxAirSecs } = frame;
    return { noiseFloor, lastRssi, lastSnr, txAirSecs, rxAirSecs, at: this.now() };
  }

  /** The radio's settings for its sensors, such as whether its own GPS is on (`gps` is "1"). Asked of the radio, not of the air. */
  customVars(): Promise<Record<string, string>> {
    return this.need().getCustomVars();
  }

  /** Writes a radio custom variable (such as `gps` -> `"0"` or `"1"`). */
  setCustomVar(name: string, value: string): Promise<void> {
    return this.need().setCustomVar(name, value);
  }

  /**
   * Runs a console line on the connected radio itself (protocol 14, or a SmartUI radio that
   * answers the same command). It keeps the same log as a node's console, under the radio's own
   * key, so it outlives a restart. The `XX|` tag goes along as with a node: the radio reflects it
   * on a line long enough to carry one, and the tag is taken off again here.
   */
  async runOwnCli(command: string): Promise<string> {
    const self = this.state.self;
    if (!self) throw new Error("not connected");
    const key = self.key;
    const tag = (this.cliTag++ & 0xff).toString(16).padStart(2, "0");
    const entry: ConsoleEntry = { id: newId(this.now()), command, tag, at: this.now(), status: "waiting", reply: null, repliedAt: null, error: null };
    this.appendConsole(key, entry);
    try {
      const raw = await this.need().runCliCommand(`${tag}|${command}`);
      const reply = raw.startsWith(`${tag}|`) ? raw.slice(tag.length + 1) : raw;
      this.patchConsole(key, entry.id, { status: "done", reply, repliedAt: this.now() });
      return reply;
    } catch (error) {
      // An older radio refuses the command itself: it has no console, rather than this line failing.
      const unsupported = error instanceof MeshCoreError && error.code === ErrCode.UnsupportedCmd;
      this.patchConsole(key, entry.id, { status: "failed", error: unsupported ? "This radio has no console." : (error as Error).message });
      throw error;
    }
  }

  /**
   * A console line on the connected radio that the app runs for itself, kept
   * out of the console's log: the answer without the reflected tag or the
   * firmware's `> ` before a value. Null when the radio does not know the
   * command ("Unknown command"), as a build without Wi-Fi says for `wifi.*`.
   */
  private async quietCli(client: MeshCoreClient, command: string): Promise<string | null> {
    const tag = (this.cliTag++ & 0xff).toString(16).padStart(2, "0");
    const raw = await client.runCliCommand(`${tag}|${command}`);
    const reply = (raw.startsWith(`${tag}|`) ? raw.slice(tag.length + 1) : raw).trim();
    if (reply.startsWith("Unknown command")) return null;
    return reply.startsWith("> ") ? reply.slice(2) : reply;
  }

  /**
   * What the radio's own console tells at connect (MeshCore 1.18): its Wi-Fi,
   * and its time zone set to ours. Neither stops a connect when it fails.
   */
  private async readOwnConsole(client: MeshCoreClient): Promise<void> {
    if (!this.hasOwnCli()) return;
    try {
      await this.readWifi(client);
    } catch (error) {
      this.log("error", `Wi-Fi not read: ${(error as Error).message}`);
    }
    try {
      await this.readCompanionAlerts(client);
    } catch (error) {
      this.log("error", `companion alerts not read: ${(error as Error).message}`);
    }
    try {
      await this.syncTimeZone(client);
    } catch (error) {
      this.log("error", `time zone not set: ${(error as Error).message}`);
    }
  }

  /**
   * Queries `MCRS` extension info from a connected `meshcore-rs` companion.
   * Upstream C++ firmware is never sent `0x70`; older `-rs` builds that refuse
   * it as unsupported fall back cleanly to null.
   */
  private async readMcrs(client: MeshCoreClient, device: DeviceInfo): Promise<McrsInfo | null> {
    if (!isMeshCoreRsVersion(device.firmwareVersion)) return null;
    try {
      return await client.mcrsInfo();
    } catch (error) {
      if (!(error instanceof MeshCoreError && error.code === ErrCode.UnsupportedCmd)) {
        this.log("error", `MCRS info not read: ${(error as Error).message}`);
      }
      return null;
    }
  }

  /** Whether the connected radio runs console lines of its own (MeshCore 1.18, protocol 14). */
  private hasOwnCli(): boolean {
    return (this.state.device?.firmwareVerCode ?? 0) >= 14;
  }

  private async checkWifiRebootConfirmed(client: MeshCoreClient): Promise<boolean> {
    if (!this.state.wifi?.pending) return false;
    try {
      const frame = await client.getStats(StatsType.Core);
      if (frame.kind !== "statsCore") return false;
      const nowMs = this.now();
      const uptimeSecs = frame.uptimeSecs;
      const sinceMs = this.wifiPendingSinceMs ?? nowMs;
      const elapsedSinceChangeSecs = Math.max(0, Math.floor((nowMs - sinceMs) / 1000));
      let confirmed = false;
      if (this.wifiPendingUptime && nowMs >= this.wifiPendingUptime.atMs) {
        const elapsedSinceBaseSecs = Math.floor((nowMs - this.wifiPendingUptime.atMs) / 1000);
        const expected = this.wifiPendingUptime.uptimeSecs + elapsedSinceBaseSecs;
        const uptimeDropped = uptimeSecs < this.wifiPendingUptime.uptimeSecs || uptimeSecs + 5 < expected;
        confirmed = uptimeDropped && uptimeSecs <= elapsedSinceChangeSecs + 5;
      } else if (!this.wifiPendingUptime) {
        if (!this.wifiPendingDisconnected) {
          this.wifiPendingUptime = { atMs: nowMs, uptimeSecs };
        } else {
          confirmed = elapsedSinceChangeSecs >= 3 && uptimeSecs + 2 < elapsedSinceChangeSecs;
        }
      }
      if (confirmed) {
        this.wifiPendingRadioKey = null;
        this.wifiPendingSinceMs = null;
        this.wifiPendingUptime = null;
        this.wifiPendingDisconnected = false;
        const cur = this.state.wifi;
        if (cur?.pending) this.set({ wifi: { ...cur, pending: false } });
        return true;
      }
      if (!this.wifiPendingDisconnected) {
        this.wifiPendingUptime = { atMs: nowMs, uptimeSecs };
      }
    } catch {
      // Unconfirmed reboot: keep pending banner so the user can retry.
    }
    return false;
  }

  private async markWifiPending(client: MeshCoreClient): Promise<void> {
    this.wifiPendingRadioKey = this.state.self?.key ?? null;
    this.wifiPendingSinceMs = this.now();
    this.wifiPendingDisconnected = false;
    this.wifiPendingUptime = null;
    try {
      const frame = await client.getStats(StatsType.Core);
      if (frame.kind === "statsCore" && !this.wifiPendingDisconnected) {
        this.wifiPendingUptime = { atMs: this.now(), uptimeSecs: frame.uptimeSecs };
      }
    } catch {
      // Fall back to elapsed-since-change verification if core stats are unavailable now.
    }
  }

  /**
   * The radio's Wi-Fi as its console tells it (MeshCore 1.18), into `wifi`:
   * null when the radio has no console or was built without Wi-Fi. What was
   * written since the radio last started stays marked as waiting for a restart
   * until a confirmed reboot resets the radio's uptime (#194).
   */
  async readWifi(client = this.need()): Promise<RadioWifi | null> {
    if (!this.hasOwnCli() || (this.state.mcrs && !hasMcepFeature(this.state.mcrs, McepFeatureId.Wifi, 1))) {
      this.set({ wifi: null });
      return null;
    }
    if (this.state.wifi?.pending && this.wifiPendingDisconnected) {
      await this.checkWifiRebootConfirmed(client);
    }
    const ssid = await this.quietCli(client, "get wifi.ssid");
    if (ssid === null) {
      this.set({ wifi: null });
      return null;
    }
    const enabled = await this.quietCli(client, "get wifi.enabled");
    const status = await this.quietCli(client, "get wifi.status");
    const ip = await this.quietCli(client, "get wifi.ip");
    const connected = status === "connected";
    const wifi: RadioWifi = {
      ssid: ssid === "(not set)" || ssid === "" ? null : ssid,
      enabled: enabled !== "0",
      connected,
      ip: connected && ip && /^[0-9a-f.:]+$/i.test(ip) ? ip : null,
      pending: this.state.wifi?.pending ?? false,
    };
    this.set({ wifi });
    return wifi;
  }

  /** The Wi-Fi password the radio keeps, as its console gives it (`get wifi.pwd`, MeshCore 1.18). */
  async readWifiPassword(): Promise<string> {
    return (await this.quietCli(this.need(), "get wifi.pwd")) ?? "";
  }

  /**
   * The network the radio joins, and its password: both together, since the
   * firmware takes the password of the network it is given. They are used
   * from the radio's next start.
   */
  async setWifiNetwork(ssid: string, password: string): Promise<void> {
    const client = this.need();
    if (!ssid || ssid.length > WIFI_SSID_MAX) throw new Error(`a network name is 1 to ${WIFI_SSID_MAX} characters`);
    if (password.length > WIFI_PASSWORD_MAX) throw new Error(`a Wi-Fi password is at most ${WIFI_PASSWORD_MAX} characters`);
    await this.quietCli(client, `set wifi.ssid ${ssid}`);
    await this.quietCli(client, `set wifi.pwd ${password}`);
    this.log("wifi", `network set to ${ssid}; used from the radio's next start`);
    const wifi = this.state.wifi;
    this.set({ wifi: wifi ? { ...wifi, ssid, pending: true } : { ssid, enabled: true, connected: false, ip: null, pending: true } });
    await this.markWifiPending(client);
  }

  /** Turns the radio's Wi-Fi on or off from its next start. */
  async setWifiEnabled(on: boolean): Promise<void> {
    const client = this.need();
    await this.quietCli(client, `set wifi.enabled ${on ? 1 : 0}`);
    this.log("wifi", `Wi-Fi ${on ? "on" : "off"} from the radio's next start`);
    const wifi = this.state.wifi;
    if (wifi) this.set({ wifi: { ...wifi, enabled: on, pending: true } });
    await this.markWifiPending(client);
  }

  /**
   * Companion-local sound & light alert settings over quiet CLI (`get alert`),
   * gated by MCEP v4 `McepFeatureId.Alerts`.
   */
  async readCompanionAlerts(client = this.need()): Promise<RadioCompanionAlerts | null> {
    const mcrs = this.state.mcrs;
    if (!this.hasOwnCli() || !hasMcepFeature(mcrs, McepFeatureId.Alerts, 1)) {
      this.set({ companionAlerts: null });
      return null;
    }
    const base: RadioCompanionAlerts = {
      piezoSupported: hasMcepFeature(mcrs, McepFeatureId.AlertPiezo, 1),
      extLedSupported: hasMcepFeature(mcrs, McepFeatureId.AlertExtLed, 1),
      focusSupported: hasMcepFeature(mcrs, McepFeatureId.AlertFocus, 1),
      reminderSupported: hasMcepFeature(mcrs, McepFeatureId.AlertReminder, 1),
      status: this.state.companionAlerts?.status ?? null,
    };
    const reply = await this.quietCli(client, "get alert");
    const status = reply ? parseCliAlertStatus(reply) : null;
    const next: RadioCompanionAlerts = { ...base, status };
    this.set({ companionAlerts: next });
    return next;
  }

  /** Applies companion alert profile (+ optional reminder) via quiet CLI and reads back to verify. */
  async applyCompanionAlerts(draft: {
    led: number;
    tone: number;
    pattern: number;
    start: number;
    end: number;
    outputs: number;
    reminderMinutes?: number | null;
  }): Promise<CompanionAlertStatus> {
    const client = this.need();
    const cmd = formatCliSetAlert(
      draft.led,
      draft.tone,
      draft.pattern,
      draft.start,
      draft.end,
      draft.outputs,
      draft.reminderMinutes,
    );
    if (!cmd) throw new Error("invalid companion alert settings");
    const reply = await this.quietCli(client, cmd);
    if (reply === null) throw new Error("radio rejected alert settings");
    const refreshed = await this.readCompanionAlerts(client);
    if (!refreshed?.status) throw new Error("radio did not confirm alert settings");
    return refreshed.status;
  }

  /** Plays a one-shot preview of draft companion alert settings without saving. */
  async previewCompanionAlerts(draft: {
    led: number;
    tone: number;
    pattern: number;
    outputs: number;
  }): Promise<void> {
    const client = this.need();
    const cmd = formatCliAlertPreview(draft.led, draft.tone, draft.pattern, draft.outputs);
    if (!cmd) throw new Error("invalid companion alert preview");
    const reply = await this.quietCli(client, cmd);
    if (reply === null) throw new Error("radio rejected alert preview");
  }

  /** Silences any currently sounding/blinking companion alert immediately. */
  async stopCompanionAlerts(): Promise<void> {
    const client = this.need();
    await this.quietCli(client, "alert stop");
  }

  /** Starts an MCSP v2.1 catch-up session on the connected companion against a repeater-spooler. */
  async startCatchup(peerKeyOrPrefix?: string): Promise<string> {
    const client = this.need();
    const arg = peerKeyOrPrefix?.trim();
    const cmd = arg ? `catchup ${arg.slice(0, 64)}` : "catchup";
    const reply = await this.quietCli(client, cmd);
    if (reply === null) throw new Error("This radio does not support offline catch-up.");
    if (isCliError(reply)) throw new NodeCommandError(reply);
    return reply;
  }

  /** Stops the currently running MCSP catch-up session on the connected companion. */
  async stopCatchup(): Promise<void> {
    const client = this.need();
    await this.quietCli(client, "catchup stop");
  }

  /** Retries deferred catch-up messages on the connected companion and returns how many recovered. */
  async retryCatchupDeferred(): Promise<number> {
    const client = this.need();
    const reply = await this.quietCli(client, "catchup retry");
    if (reply === null) throw new Error("This radio does not support offline catch-up.");
    if (isCliError(reply)) throw new NodeCommandError(reply);
    const m = /recovered=(\d+)/.exec(reply);
    return m ? Number(m[1]) : 0;
  }

  /** Reads live MCSP catch-up status (`act`, `pg`, `rx`, `rem`, `gap`, `def`) from the companion. */
  async getCatchupStatus(): Promise<CatchupStatus | null> {
    const client = this.need();
    const reply = await this.quietCli(client, "catchup status");
    if (reply === null) return null;
    return parseCatchupStatus(reply);
  }

  /** Sends an MCSP v2.3 frame (`0x0A`/`0x0C`) through the Companion MCEP `0x0B` proxy (`OP 0x01`). */
  async mcspSendReq(
    peerPub32: Uint8Array,
    useAnon: boolean,
    forceFlood: boolean,
    mcspPlain: Uint8Array,
  ): Promise<McepMcspSendReply> {
    return this.need().mcspSendReq(peerPub32, useAnon, forceFlood, mcspPlain);
  }

  /** Read-only DM decrypt through Companion MCEP `0x0B` (`OP 0x02`). */
  async mcspDecryptDm(rawDm: Uint8Array): Promise<McepMcspDecryptDmReply> {
    return this.need().mcspDecryptDm(rawDm);
  }

  /** Drains Companion's live/own `pkt_hash5` ring (`OP 0x03 LIVE_HASHES`). */
  async mcspGetLiveHashes(sinceSeq: number): Promise<McepMcspLiveHashesReply> {
    return this.need().mcspGetLiveHashes(sinceSeq);
  }

  /** Directly ingests an archived channel message decrypted in the App (bypassing Companion `msgq`). */
  async ingestArchivedChannelMessage(
    channelIndex: number,
    timestamp: number,
    txtType: number,
    text: string,
  ): Promise<boolean> {
    const now = this.now();
    const nowSec = Math.floor(now / 1000);
    const receivedAt =
      timestamp >= 1_700_000_000 && timestamp <= nowSec + 600
        ? Math.min(now, timestamp * 1000)
        : now;
    return this.receive(
      { kind: "channelMessage", channelIndex, pathLen: null, txtType, timestamp, snr: null, text },
      receivedAt,
    );
  }

  /** Directly ingests an archived DM decrypted via Companion `OP 0x02 DECRYPT_DM` (bypassing `msgq`). */
  async ingestArchivedDirectMessage(
    senderPrefixHex: string,
    txtType: number,
    timestamp: number,
    text: string,
  ): Promise<boolean> {
    const now = this.now();
    const nowSec = Math.floor(now / 1000);
    const receivedAt =
      timestamp >= 1_700_000_000 && timestamp <= nowSec + 600
        ? Math.min(now, timestamp * 1000)
        : now;
    return this.receive(
      {
        kind: "contactMessage",
        senderPrefix: fromHex(senderPrefixHex),
        pathLen: null,
        txtType,
        timestamp,
        snr: null,
        signerPrefix: null,
        text,
      },
      receivedAt,
    );
  }

  /** Reports focused private chat pubkey (or null) over BLE MCEP `0x70 0x07` to mute active-chat beeps. */
  async setCompanionAlertFocus(publicKeyHex: string | null): Promise<void> {
    if (!this.client || this.state.link?.kind !== "ble") return;
    if (!hasMcepFeature(this.state.mcrs, McepFeatureId.AlertFocus, 1)) return;
    const payload = publicKeyHex && /^[0-9a-f]{64}$/i.test(publicKeyHex) ? fromHex(publicKeyHex) : undefined;
    try {
      await this.client.mcrs(McrsSub.AlertFocus, payload);
    } catch {
      // Best-effort focus hint; never break chat navigation.
    }
  }

  /**
   * The radio keeps the hours its screen adds to UTC (MeshCore 1.18,
   * `tz.offset`, whole hours from −12 to +14); it is set to this device's
   * when it differs. A radio without its own console is left alone.
   */
  async syncTimeZone(client = this.need()): Promise<void> {
    if (!this.hasOwnCli()) return;
    const ours = timeZoneHours(this.zoneOffsetMin());
    const theirs = await this.quietCli(client, "get tz.offset");
    if (theirs === null || Number(theirs) === ours) return;
    await this.quietCli(client, `set tz.offset ${ours}`);
    this.log("clock", `radio time zone was ${theirs} h; set to ${ours} h`);
  }

  /**
   * Turns the radio off (MeshCore 1.18, `poweroff`). It answers nothing and
   * leaves every link; only its own button brings it back.
   */
  async powerOff(): Promise<void> {
    await this.need().runCliCommandUnanswered("poweroff");
  }

  /**
   * Asks a sensor to send its readings by itself whenever one moves past its
   * threshold (MeshCore 1.18), for as long as it takes: the app asks again
   * before that runs out while this stays on. It needs a sign-in that may read,
   * and a region on the sensor to send under; without one it says so with a
   * `PushRefusedError`. One that says nothing throws `NoReplyError`.
   */
  async watchSensor(key: string, thresholds: PushThreshold[]): Promise<PushWatch> {
    this.needContact(key);
    const kept = this.state.pushes[key];
    // A tag of its own, kept over a renewal, so what the sensor sends is known by it alone.
    const tag = kept?.tag || (Math.floor(Math.random() * 0xfffffffe) + 1) >>> 0;
    const body = subscribeRequest(tag, PUSH_MAX_SECS, thresholds);
    this.setPush(key, { tag, thresholds, state: kept?.state === "on" ? "on" : "asking", until: kept?.until ?? null, region: kept?.region ?? null, askedAt: this.now() });
    try {
      return await this.binaryRequest(key, "readings by itself", body, (data) => this.tookSubscribe(key, tag, data));
    } catch (error) {
      const now = this.state.pushes[key];
      if (now?.tag === tag && now.state === "asking") this.setPush(key, { ...now, state: error instanceof PushRefusedError ? "refused" : "silent" });
      throw error;
    }
  }

  private tookSubscribe(key: string, tag: number, data: Uint8Array): PushWatch {
    const { secs, region } = readSubscribeAnswer(data);
    const kept = this.state.pushes[key];
    if (!kept || kept.tag !== tag) throw new Error("no longer asked for");
    if (secs === 0) {
      this.setPush(key, { ...kept, state: "refused", until: null });
      throw new PushRefusedError();
    }
    const watch: PushWatch = { ...kept, state: "on", until: this.now() + secs * 1000, region };
    this.setPush(key, watch);
    this.log("telemetry", `${this.state.contacts[key]?.name ?? key} sends its readings by itself for ${Math.round(secs / 60)} min${region ? ` under ${region}` : ""}`);
    return watch;
  }

  /** Stops a sensor sending by itself. It is forgotten here at once; the sensor is told once, and stops when its time runs out if it does not hear. */
  async unwatchSensor(key: string): Promise<void> {
    const pushes = { ...this.state.pushes };
    delete pushes[key];
    this.set({ pushes });
    try {
      await this.binaryRequest(key, "readings by itself, no more", unsubscribeRequest(), () => undefined);
    } catch (error) {
      this.log("telemetry", `stop not heard: ${(error as Error).message}`);
    }
  }

  private setPush(key: string, watch: PushWatch): void {
    this.set({ pushes: { ...this.state.pushes, [key]: watch } });
  }

  /** Readings a sensor sent by itself, known by their tag: kept as an answer to a telemetry request is. */
  private takePushed(tag: number, data: Uint8Array): boolean {
    const entry = Object.entries(this.state.pushes).find(([, w]) => w.tag === tag);
    if (!entry) return false;
    const [key] = entry;
    let readings: LppReading[];
    try {
      readings = readPushed(data).readings;
    } catch (error) {
      this.log("error", `readings sent by ${key}: ${(error as Error).message}`);
      return true;
    }
    const battery = readings.find((r) => r.channel === TELEMETRY_SELF_CHANNEL && r.type === "voltage");
    this.set({
      telemetry: { ...this.state.telemetry, [key]: { readings, at: this.now() } },
      ...(battery?.type === "voltage" ? this.noteBattery(key, Math.round(battery.volts * 1000)) : {}),
      ...this.noteReadings(key, readings),
    });
    this.heardFrom(key, this.now());
    this.log("telemetry", `${this.state.contacts[key]?.name ?? key} sent ${readings.length} reading(s) by itself`);
    return true;
  }

  /**
   * Asks each sensor that sends by itself again before its time runs out:
   * once, and again no sooner than half an hour after. Ones whose time ran out
   * are left alone.
   */
  private async renewPushes(): Promise<void> {
    if (this.state.status !== "ready") return;
    const now = this.now();
    for (const [key, w] of Object.entries(this.state.pushes)) {
      if (w.state !== "on" || w.until === null || w.until < now || w.until - now > PUSH_RENEW_MS || now - w.askedAt < PUSH_RETRY_MS) continue;
      if (!this.state.contacts[key]) continue;
      await this.watchSensor(key, w.thresholds).catch((error: unknown) => this.log("telemetry", `asking ${key} again: ${(error as Error).message}`));
    }
  }

  // ---- repeaters, rooms and sensors ----
  //
  // The radio keeps one request to a remote node pending at a time: each new
  // login, status, telemetry, path or binary request makes it forget the
  // last (`clearPendingReqs`), and a reply nobody is waiting for is dropped.
  // So they go through one queue here, each waiting for its reply or for the
  // time the radio estimated before the next is sent. Console commands do not
  // take the radio's slot, but they share the air and queue here all the same.
  // Each goes once: the reader sends it again.

  private needContact(key: string): ContactRecord {
    const contact = this.state.contacts[key];
    if (!contact) throw new Error("unknown contact");
    return contact;
  }

  /** Signs in. Resolves with what the node said, `ok: false` when it refused the password. */
  async login(key: string, password: string): Promise<NodeLogin> {
    const contact = this.needContact(key);
    const bytes = fromHex(key);
    await this.remoteRequest(
      key,
      "sign in",
      (client) => client.sendLogin(bytes, password),
      (event) => event.kind === "login" && event.prefix === contact.prefix,
      { size: REPLY_SIZE.login },
    );
    const login = this.state.logins[key]!;
    if (login.ok) void this.learnName(key);
    return login;
  }

  /**
   * Asks a node just signed in to for its name, when the radio holds none: one
   * added by its key (`addHeard`) before its advert came. Its owner info, which
   * any role may ask, names it; a node too old for that tells an admin by
   * `get name`. The name is written with no advert stamp, so the advert still
   * takes when it comes. It runs after the sign-in has resolved, and a node
   * that does not answer leaves the name to its advert.
   */
  private async learnName(key: string): Promise<void> {
    const contact = this.state.contacts[key];
    const login = this.state.logins[key];
    if (!contact || contact.name || contact.unsaved || contact.type !== AdvType.Repeater || !login?.ok) return;
    try {
      const name =
        (login.firmwareLevel ?? 0) >= 2
          ? (await this.requestOwnerInfo(key)).name.trim()
          : login.role === AclRole.Admin
            ? await this.readNodeSetting(key, "name")
            : "";
      const now = this.state.contacts[key];
      if (!name || !now || now.name) return;
      await this.writeContact({ ...now, name });
      this.log("contact", `${key.slice(0, 12)} is called ${name}, as it said once signed in`);
    } catch (error) {
      this.log("contact", `${key.slice(0, 12)} did not say its name: ${(error as Error).message}`);
    }
  }

  /**
   * Makes a node learn the way back to this radio anew, and signs in. A node
   * answers along a route it holds for us, learned from a path packet our radio
   * once sent it, and keeps it however stale it gets: then every request of
   * ours reaches it and every answer is lost, while a check of the route, which
   * comes back the way we choose, still passes. A sign-in that reaches it as a
   * flood makes it forget that route and answer by flood. So the sign-in goes
   * as a flood, and our own route to the node is put back the moment it has
   * gone: when the flooded answer reaches us, our radio, holding a route to the
   * node, sends it the way that answer came, directly along ours. Resolves like
   * `login`. With the node's flood pinned no route is put back.
   */
  async relearnReturnPath(key: string, password: string): Promise<NodeLogin> {
    const contact = this.needContact(key);
    const bytes = fromHex(key);
    const held = this.routePolicy(key).flood ? null : (this.manualRoute(key) ?? (contact.outPathLen === 0xff ? null : { outPathLen: contact.outPathLen, outPath: contact.outPath }));
    await this.remoteRequest(
      key,
      "sign in by flood",
      async (client) => {
        await client.resetPath(bytes);
        const sent = await client.sendLogin(bytes, password);
        const now = this.state.contacts[key] ?? contact;
        if (held) await this.writeContact({ ...now, ...held, pathSince: now.pathSince });
        return sent;
      },
      (event) => event.kind === "login" && event.prefix === contact.prefix,
      { size: REPLY_SIZE.login },
    );
    const login = this.state.logins[key]!;
    this.log("path", `${contact.name || key.slice(0, 12)}: ${login.ok ? "signed in by flood; it now learns the way back" : "sign-in by flood refused"}`);
    if (login.ok) void this.learnName(key);
    return login;
  }

  /** Ends a room's keep-alive and forgets the role; the node keeps its own record of us. */
  async logout(key: string): Promise<void> {
    await this.need().logout(this.contactBytes(key));
    const logins = { ...this.state.logins };
    delete logins[key];
    this.set({ logins });
  }

  async requestStatus(key: string): Promise<NodeStatus> {
    const contact = this.needContact(key);
    const bytes = fromHex(key);
    await this.remoteRequest(
      key,
      "status",
      (client) => client.sendStatusReq(bytes),
      (event) => event.kind === "status" && event.prefix === contact.prefix,
      { size: REPLY_SIZE.status },
    );
    return this.state.statuses[key]!;
  }

  /** Without a key, the radio's own sensors, answered at once and outside the queue. */
  async requestTelemetry(key?: string): Promise<LppReading[] | null> {
    if (!key) {
      await this.need().sendTelemetryReq();
      return null;
    }
    const contact = this.needContact(key);
    const bytes = fromHex(key);
    const event = await this.remoteRequest(
      key,
      "telemetry",
      (client) => client.sendTelemetryReq(bytes).then((sent) => sent!),
      (event) => event.kind === "telemetry" && event.prefix === contact.prefix,
      { size: REPLY_SIZE.telemetry },
    );
    return event.kind === "telemetry" ? event.readings : null;
  }

  /**
   * Floods a request to the node and resolves with the way it went there and
   * the way its answer came back. The radio keeps no route from a discovery,
   * so the way there, which has just worked, is written as the contact's
   * route here; not for a contact pinned to flood, nor over a route set by
   * hand. A repeater or a room answers only a radio signed in to it.
   */
  async discoverPath(key: string): Promise<PathFound> {
    const contact = this.needContact(key);
    const bytes = fromHex(key);
    const event = await this.remoteRequest(
      key,
      "path discovery",
      (client) => client.sendPathDiscoveryReq(bytes),
      (event) => event.kind === "path" && event.prefix === contact.prefix,
      { size: REPLY_SIZE.path },
    );
    if (event.kind !== "path") throw new Error("unreachable");
    const held = this.state.contacts[key] ?? contact;
    const outPath = event.outPath.padEnd(128, "0");
    const changed = routeKey(held.outPathLen, held.outPath) !== routeKey(event.outPathLen, outPath);
    const writes = !this.routePolicy(key).flood && !this.routeSetByHand(key) && this.isReady;
    if (writes) {
      if (changed) {
        await this.writeContact({ ...held, outPathLen: event.outPathLen, outPath, pathSince: this.now() });
        this.log("path", `${held.name || key.slice(0, 12)}: route set from discovery, ${pathHashes(event.outPathLen, event.outPath).join(" ") || "direct"}`);
      } else {
        this.set({ contacts: { ...this.state.contacts, [key]: { ...held, pathSince: this.now() } } });
      }
    }
    return { out: pathHashes(event.outPathLen, event.outPath), back: pathHashes(event.inPathLen, event.inPath), changed, kept: !changed || writes };
  }

  /** A page of the repeaters a repeater hears direct. A page past the first is added to what was fetched. */
  async requestNeighbours(key: string, options: { order?: number; offset?: number; count?: number } = {}): Promise<NeighbourList> {
    const order = options.order ?? 0;
    const offset = options.offset ?? 0;
    return this.binaryRequest(key, offset > 0 ? "more neighbours" : "neighbours", neighboursRequest({ order, offset, count: options.count ?? 10 }), (data) => {
      const { total, neighbours } = readNeighbours(data);
      const page = neighbours.map((n) => ({ prefix: toHex(n.prefix), heardSecsAgo: n.heardSecsAgo, snr: n.snr }));
      const prior = this.state.neighbours[key];
      const list = offset > 0 && prior && prior.order === order ? [...prior.neighbours.slice(0, offset), ...page] : page;
      const record: NeighbourList = { total, order, neighbours: list, at: this.now() };
      this.set({ neighbours: { ...this.state.neighbours, [key]: record } });
      return record;
    });
  }

  /**
   * Has a repeater call the repeaters it hears direct (`discover.neighbors`),
   * then reads its list once they have had time to answer. The repeater asks
   * zero hop, and each neighbour answers after a random pause; every one
   * that answers goes into the list as heard now, so the list is read newest
   * first. A neighbour with relaying off stays silent, and so does one that
   * has answered four searches in two minutes. `onCalled` hears how long the
   * wait for the answers is, once the repeater says it has called them.
   */
  async searchNeighbours(key: string, onCalled?: (waitMs: number) => void): Promise<NeighbourSearch> {
    const prior = this.state.neighbours[key];
    const { list, calledAt } = await this.callNeighbours(key, onCalled);
    // The repeater says how long ago it heard each, by its own clock. It called them a
    // moment before its reply reached us, however long that reply took on the way back.
    const since = Math.ceil((this.now() - calledAt) / 1000) + 3;
    const answered = list.neighbours.filter((n) => n.heardSecsAgo <= since).map((n) => n.prefix);
    const known = new Set(prior?.neighbours.map((n) => n.prefix));
    const outside = answered.filter((prefix) => !known.has(prefix));
    // Of a list read only in part, an answer from outside that part may be an old neighbour
    // not fetched; they are new for certain only when the list grew by as many.
    const whole = prior !== undefined && prior.neighbours.length >= prior.total;
    const fresh = prior && (whole || outside.length <= list.total - prior.total) ? outside : null;
    this.log("neighbours", `${this.state.contacts[key]?.name || key.slice(0, 12)}: ${answered.length} answered a search, ${fresh ? fresh.length : "unknown how many"} new`);
    return { list, answered, fresh };
  }

  /**
   * Has a repeater forget all its neighbours, then call them again. It keeps
   * them in memory only, and `neighbor.remove` forgets those whose key starts
   * with what follows it: with nothing after it, every key does. The space
   * after the command is what the firmware matches, so it is sent as is.
   * Those that answer the call come back with a fresh signal, and the rest
   * with their next zero-hop advert.
   */
  async resetNeighbours(key: string, onCalled?: (waitMs: number) => void): Promise<NeighbourReset> {
    const prior = this.state.neighbours[key];
    const reply = (await this.runCli(key, "neighbor.remove ")).trim();
    if (!/^ok\b/i.test(reply)) throw new NodeCommandError(reply);
    const empty: NeighbourList = { total: 0, order: prior?.order ?? NeighbourOrder.Newest, neighbours: [], at: this.now() };
    this.set({ neighbours: { ...this.state.neighbours, [key]: empty } });
    const name = this.state.contacts[key]?.name || key.slice(0, 12);
    let list: NeighbourList;
    try {
      ({ list } = await this.callNeighbours(key, onCalled));
    } catch (error) {
      // Firmware from 1.10 forgets neighbours, but only 1.14 can call them.
      if (!(error instanceof NodeCommandError && /^unknown/i.test(error.reply))) throw error;
      this.log("neighbours", `${name}: list reset; the firmware cannot call the neighbours`);
      return { list: empty, answered: [], fresh: null, gone: null, called: false };
    }
    // Everything in the list was heard since the reset.
    const answered = list.neighbours.map((n) => n.prefix);
    // Who is new and who went quiet can be told only between whole lists.
    const before = prior !== undefined && prior.neighbours.length >= prior.total;
    const after = list.neighbours.length >= list.total;
    const was = new Set(prior?.neighbours.map((n) => n.prefix));
    const heard = new Set(answered);
    const fresh = before ? answered.filter((prefix) => !was.has(prefix)) : null;
    const gone = before && after ? prior.neighbours.filter((n) => !heard.has(n.prefix)).length : null;
    this.log("neighbours", `${name}: list reset, ${list.total} answered, ${gone ?? "unknown how many"} gone quiet`);
    return { list, answered, fresh, gone, called: true };
  }

  /** Sends `discover.neighbors`, waits for the answers and reads the list newest first. */
  private async callNeighbours(key: string, onCalled?: (waitMs: number) => void): Promise<{ list: NeighbourList; calledAt: number }> {
    const reply = (await this.runCli(key, "discover.neighbors")).trim();
    if (!/^ok\b/i.test(reply)) throw new NodeCommandError(reply);
    const calledAt = this.now();
    const self = this.state.self;
    const wait = this.searchWait(self && self.bandwidthHz > 0 ? neighbourSearchMs(self) : 12_000);
    onCalled?.(wait);
    await new Promise((resolve) => setTimeout(resolve, wait));
    const list = await this.requestNeighbours(key, { order: NeighbourOrder.Newest });
    return { list, calledAt };
  }

  async requestAccessList(key: string): Promise<AccessRecord[]> {
    return this.binaryRequest(key, "access list", accessListRequest(), (data) => {
      const entries = readAccessList(data).map((e) => ({ prefix: toHex(e.prefix), permissions: e.permissions }));
      this.set({ accessLists: { ...this.state.accessLists, [key]: { entries, at: this.now() } } });
      return entries;
    });
  }

  async requestOwnerInfo(key: string): Promise<OwnerInfo> {
    return this.binaryRequest(key, "owner info", ownerInfoRequest(), (data) => {
      const info: OwnerInfo = { ...readOwnerInfo(data), at: this.now() };
      this.set({ ownerInfo: { ...this.state.ownerInfo, [key]: info } });
      return info;
    });
  }

  /** Queries a remote `meshcore-rs` repeater or room for its `MCRS` version, build and capabilities. */
  async requestNodeMcrs(key: string): Promise<NodeMcrsInfo> {
    return this.binaryRequest(key, "meshcore-rs info", mcrsNodeInfoRequest(), (data) => {
      const parsed = readMcrsInfo(data);
      if (!parsed) throw new Error("malformed meshcore-rs info reply");
      const info: NodeMcrsInfo = { ...parsed, at: this.now() };
      this.set({ nodeMcrs: { ...this.state.nodeMcrs, [key]: info } });
      return info;
    });
  }

  /** A sensor's min, max and mean of each series over the last `windowSecs`. */
  async requestSeries(key: string, windowSecs: number): Promise<SeriesWindow> {
    return this.binaryRequest(key, "min/max/avg", avgMinMaxRequest(windowSecs, 0), (data) => {
      const { time, series } = readAvgMinMax(data);
      const record: SeriesWindow = { windowSecs, time, series, at: this.now() };
      this.set({ series: { ...this.state.series, [key]: record } });
      return record;
    });
  }

  /**
   * Sends a binary request and keeps what its answer says with `take`. The
   * answer is known by its tag alone, so one that comes after the wait for it
   * ran out is still kept, and shows up where the reader looks.
   */
  private async binaryRequest<T>(key: string, label: string, body: Uint8Array, take: (data: Uint8Array) => T): Promise<T> {
    this.needContact(key);
    const bytes = fromHex(key);
    const event = await this.remoteRequest(
      key,
      label,
      (client) => client.sendBinaryReq(bytes, body),
      (event, sent) => event.kind === "binary" && sent !== null && event.tag === sent.ackTag,
      {
        size: { askBytes: sealedBytes(4 + body.length), answerBytes: BINARY_ANSWER_BYTES, holdMs: ANSWER_HOLD_MS },
        late: (event) => {
          if (event.kind !== "binary") return;
          try {
            take(event.data);
          } catch (error) {
            this.log("error", `${label}: ${(error as Error).message}`);
          }
        },
      },
    );
    if (event.kind !== "binary") throw new Error("unreachable");
    return take(event.data);
  }

  /**
   * Runs a console command on a node and resolves with its reply. The node
   * answers admins only, and says nothing to a command whose stamp is not past
   * the last it had from us. `mask` is what the console shows in place of the
   * command and its reply, for a command that carries a password.
   */
  async runCli(key: string, command: string, options: { mask?: string } = {}): Promise<string> {
    const contact = this.needContact(key);
    const prefix = fromHex(contact.prefix);
    const tag = (this.cliTag++ & 0xff).toString(16).padStart(2, "0");
    if (options.mask) this.maskedTags.add(`${contact.prefix}:${tag}`);
    const entry: ConsoleEntry = {
      id: newId(this.now()),
      command: options.mask ?? command,
      tag,
      at: this.now(),
      status: "queued",
      reply: null,
      repliedAt: null,
      error: null,
    };
    this.appendConsole(key, entry);
    let sentAt = this.now();
    try {
      const event = await this.remoteRequest(
        key,
        options.mask ?? command,
        // A person's radio takes a console command as one of its own kind (MeshCore 1.18), with no sign-in:
        // it runs it if we may control it, and answers as console data either way it runs.
        (client) =>
          contact.type === AdvType.Chat
            ? client.sendTextMessage(prefix, `${tag}|${command}`, { txtType: TxtType.CliCommand, timestamp: this.cliStamp(key) })
            : client.sendCliCommand(prefix, `${tag}|${command}`, this.cliStamp(key)),
        (event) => event.kind === "cli" && event.prefix === contact.prefix && event.tag === tag,
        {
          // A text: its stamp, a byte of flags, then the tagged command.
          size: { askBytes: sealedBytes(5 + new TextEncoder().encode(`${tag}|${command}`).length), answerBytes: CONSOLE_ANSWER_BYTES, holdMs: CONSOLE_HOLD_MS },
          onStart: () => {
            sentAt = this.now();
            this.patchConsole(key, entry.id, { status: "waiting", at: sentAt });
          },
        },
      );
      if (event.kind !== "cli") throw new Error("unreachable");
      this.noteClock(key, sentAt, event.stamp);
      const reply = event.text;
      this.patchConsole(key, entry.id, { status: "done", reply: options.mask ? maskReply(reply) : reply, repliedAt: this.now() });
      return reply;
    } catch (error) {
      this.patchConsole(key, entry.id, { status: error instanceof NoReplyError ? "timeout" : "failed", error: (error as Error).message });
      throw error;
    }
  }

  /** The stamp for a console command: this clock's second, but past any the node has had from us, which it would take for a repeat. */
  private cliStamp(key: string): number {
    const stamp = Math.max(Math.floor(this.now() / 1000), (this.cliStamps.get(key) ?? 0) + 1);
    this.cliStamps.set(key, stamp);
    return stamp;
  }

  /**
   * A node stamps each console reply with its own clock, to the second, as it answers. That
   * moment is taken as the middle of the round trip, so the way there and the way back mostly
   * cancel out and the reading is good to a second or two. It is kept on the sign-in, and only
   * for a node we are signed in to, since no other answers the console.
   */
  private noteClock(key: string, sentAt: number, stamp: number): void {
    const now = this.now();
    this.keepClock(key, { drift: Math.round((sentAt + now) / 2000 - stamp), at: now });
  }

  private keepClock(key: string, clock: ClockReading): void {
    const login = this.state.logins[key];
    if (login?.ok) this.set({ logins: { ...this.state.logins, [key]: { ...login, clock } } });
  }

  /** Reads a node's clock with `clock`: its reply's stamp is the reading, kept on the sign-in. */
  async checkNodeClock(key: string): Promise<void> {
    const reply = await this.runCli(key, "clock");
    if (isCliError(reply)) throw new NodeCommandError(reply);
  }

  /**
   * Sets a node's clock from ours with `clock sync`. The node moves its clock only forward, so
   * one that runs ahead answers "ERR: clock cannot go backwards", which throws a
   * `ClockAheadError`. The reply is stamped after the command, so it tells whether the clock took.
   */
  async syncNodeClock(key: string): Promise<void> {
    const reply = await this.runCli(key, "clock sync");
    if (/cannot go backwards/i.test(reply)) throw new ClockAheadError(reply);
    if (isCliError(reply)) throw new NodeCommandError(reply);
  }

  /**
   * `clkreboot`: the node puts its clock back to 15 May 2024 and restarts, the one way back for
   * a clock that runs ahead. It restarts before it can answer; once it is up, its clock can be
   * set from ours. Until then its clock is where the reset put it.
   */
  async resetNodeClock(key: string): Promise<void> {
    try {
      await this.runCli(key, "clkreboot");
    } catch (error) {
      if (!(error instanceof NoReplyError)) throw error;
    }
    const now = this.now();
    this.keepClock(key, { drift: Math.round(now / 1000) - CLOCK_RESET_TIME, at: now, reset: true });
  }

  /** `get <name>`, or another command whose reply is the value; remembered per node. */
  async readNodeSetting(key: string, name: string, command = `get ${name}`): Promise<string> {
    const reply = await this.runCli(key, command);
    if (isCliError(reply)) throw new NodeCommandError(reply);
    // `get` answers "> value"; a few commands (powersaving) answer the bare value.
    const value = cliValue(reply) ?? reply.trim();
    this.storeSetting(key, name, value);
    return value;
  }

  /** `set <name> <value>`, or the command given; the value is remembered when the node says OK. */
  async writeNodeSetting(key: string, name: string, value: string, command = `set ${name} ${value}`, options: { mask?: string } = {}): Promise<string> {
    const reply = await this.runCli(key, command, options);
    if (isCliError(reply)) throw new NodeCommandError(reply);
    if (!options.mask) this.storeSetting(key, name, value);
    return reply;
  }

  private storeSetting(key: string, name: string, value: string): void {
    const settings = { ...this.state.nodeSettings[key], [name]: { value, at: this.now() } };
    this.set({ nodeSettings: { ...this.state.nodeSettings, [key]: settings } });
  }

  /** Drops what this client remembers about a node: its role, its status trend, the console. */
  forgetNode(key: string): void {
    const without = <T,>(record: Record<string, T>): Record<string, T> => {
      const copy = { ...record };
      delete copy[key];
      return copy;
    };
    this.set({
      logins: without(this.state.logins),
      statusHistory: without(this.state.statusHistory),
      batteryHistory: without(this.state.batteryHistory),
      readingHistory: without(this.state.readingHistory),
      statuses: without(this.state.statuses),
      neighbours: without(this.state.neighbours),
      accessLists: without(this.state.accessLists),
      ownerInfo: without(this.state.ownerInfo),
      nodeMcrs: without(this.state.nodeMcrs),
      nodeSettings: without(this.state.nodeSettings),
      consoles: without(this.state.consoles),
      series: without(this.state.series),
    });
  }

  /**
   * Starts one of a node's lines again from its latest reading, on this device only, as after a
   * new battery went in: the rest of the line goes. A status answer carries the battery and the
   * noise both, so the answers before lose only this line's reading. Returns what was there, for
   * `restoreReadings`, or null when the line held no more than its latest reading.
   */
  restartLine(key: string, line: ReadingLine): KeptReadings | null {
    const s = this.state;
    const kept: KeptReadings = { key };
    const patch: Partial<SessionState> = {};
    if (line === "battery") {
      const battery = s.batteryHistory[key];
      if (battery && battery.length > 1) {
        kept.battery = battery;
        patch.batteryHistory = { ...s.batteryHistory, [key]: battery.slice(-1) };
      }
    }
    if (line === "battery" || line === "noise") {
      const field = line === "battery" ? "batteryMv" : "noiseFloor";
      const status = s.statusHistory[key] ?? [];
      const last = status.findLastIndex((x) => x[field] !== undefined);
      if (status.some((x, i) => i !== last && x[field] !== undefined)) {
        kept.status = status;
        patch.statusHistory = { ...s.statusHistory, [key]: status.flatMap((x, i) => (i === last || x[field] === undefined ? [x] : (stripped(x, field) ?? []))) };
      }
    } else {
      const record = s.readingHistory[key];
      const series = record?.[line];
      if (record && series && series.length > 1) {
        kept.readings = { [line]: series };
        patch.readingHistory = { ...s.readingHistory, [key]: { ...record, [line]: series.slice(-1) } };
      }
    }
    if (!kept.battery && !kept.status && !kept.readings) return null;
    this.set(patch);
    return kept;
  }

  /**
   * Starts every line of a node again from its latest reading, on this device only. The node stays
   * as it was otherwise, one of the reader's own among them. Returns what was there, for
   * `restoreReadings`, or null when there was nothing past the latest readings.
   */
  clearReadings(key: string): KeptReadings | null {
    const s = this.state;
    const kept: KeptReadings = { key };
    const patch: Partial<SessionState> = {};
    const battery = s.batteryHistory[key];
    if (battery && battery.length > 1) {
      kept.battery = battery;
      patch.batteryHistory = { ...s.batteryHistory, [key]: battery.slice(-1) };
    }
    const status = s.statusHistory[key];
    if (status && status.length > 1) {
      kept.status = status;
      patch.statusHistory = { ...s.statusHistory, [key]: status.slice(-1) };
    }
    const record = s.readingHistory[key];
    const long = Object.entries(record ?? {}).filter(([, series]) => series.length > 1);
    if (record && long.length) {
      kept.readings = Object.fromEntries(long);
      patch.readingHistory = { ...s.readingHistory, [key]: { ...record, ...Object.fromEntries(long.map(([id, series]) => [id, series.slice(-1)])) } };
    }
    if (!kept.battery && !kept.status && !kept.readings) return null;
    this.set(patch);
    return kept;
  }

  /** Puts back what `restartLine` or `clearReadings` took, followed by whatever came in since. */
  restoreReadings(kept: KeptReadings): void {
    const s = this.state;
    const rejoin = <T extends { at: number }>(was: T[], now: T[] | undefined): T[] => {
      const end = was.at(-1)?.at ?? -Infinity;
      return [...was, ...(now ?? []).filter((x) => x.at > end)];
    };
    const patch: Partial<SessionState> = {};
    if (kept.battery) patch.batteryHistory = { ...s.batteryHistory, [kept.key]: rejoin(kept.battery, s.batteryHistory[kept.key]) };
    if (kept.status) patch.statusHistory = { ...s.statusHistory, [kept.key]: rejoin(kept.status, s.statusHistory[kept.key]) };
    if (kept.readings) {
      const record = { ...s.readingHistory[kept.key] };
      for (const [id, was] of Object.entries(kept.readings)) record[id] = rejoin(was, record[id]);
      patch.readingHistory = { ...s.readingHistory, [kept.key]: record };
    }
    this.set(patch);
  }

  /** Drops the readings of every node and of this radio on this device; a node of the reader's own stays so by its empty status list. */
  clearAllReadings(): void {
    this.set({
      batteryHistory: {},
      readingHistory: {},
      statusHistory: Object.fromEntries(Object.keys(this.state.statusHistory).map((key) => [key, []])),
    });
  }

  clearConsole(key: string): void {
    const consoles = { ...this.state.consoles };
    delete consoles[key];
    this.set({ consoles });
  }

  /** Takes a request out of the queue before it goes on the air. One already out cannot be called back. */
  cancelRemote(id: string): void {
    const index = this.remoteQueue.findIndex((j) => j.info.id === id);
    if (index < 0) return;
    const [job] = this.remoteQueue.splice(index, 1);
    job!.reject(new Error("cancelled"));
    this.publishRemote();
  }

  private maskedTags = new Set<string>();

  private appendConsole(key: string, entry: ConsoleEntry): void {
    const prior = this.state.consoles[key] ?? [];
    const list = prior.length >= CONSOLE_LIMIT ? prior.slice(-CONSOLE_LIMIT + 1) : prior;
    this.set({ consoles: { ...this.state.consoles, [key]: [...list, entry] } });
  }

  private patchConsole(key: string, id: string, patch: Partial<ConsoleEntry>): void {
    const list = this.state.consoles[key];
    if (!list) return;
    this.set({ consoles: { ...this.state.consoles, [key]: list.map((e) => (e.id === id ? { ...e, ...patch } : e)) } });
  }

  /** A console reply: to the command waiting for it, to one that gave up on it, or a line of its own. */
  private receiveCli(prefix: string, text: string, stamp: number): void {
    const match = /^([0-9a-fA-F]{2})\|/.exec(text);
    const tag = match ? match[1]!.toLowerCase() : null;
    const body = match ? text.slice(3) : text;
    if (this.remoteEvent({ kind: "cli", prefix, tag, text: body, stamp })) return;
    const contact = this.contactByPrefix(prefix);
    const key = contact?.key ?? prefix;
    // Tags are drawn afresh each time the app starts, so a tag kept from before can be in the
    // console twice: a late reply is for the newest.
    const late = tag === null ? undefined : this.state.consoles[key]?.findLast((e) => e.tag === tag && e.status !== "done");
    // The masked tags go when the app closes; a command kept from before shows by its text that it was masked.
    const masked = tag !== null && (this.maskedTags.has(`${prefix}:${tag}`) || !!late?.command.includes("••"));
    const reply = masked ? maskReply(body) : body;
    if (late) {
      this.patchConsole(key, late.id, { status: "done", reply, repliedAt: this.now(), error: null });
      return;
    }
    this.appendConsole(key, { id: newId(this.now()), command: "", tag: tag ?? "", at: this.now(), status: "done", reply, repliedAt: this.now(), error: null });
  }

  /**
   * A request to a node, sent once when its turn in the queue comes. Nothing
   * goes again by itself: every repeater that hears a flood sends it on, and a
   * request repeated or flooded on silence, times every node an admin asks,
   * once filled the air (28 September 2026). The reader sends again.
   */
  private remoteRequest(
    key: string,
    label: string,
    start: RemoteJob["start"],
    answers: (event: RemoteEvent, sent: TextSendResult | null) => boolean,
    options: RemoteOptions = {},
  ): Promise<RemoteEvent> {
    if (!this.client || this.client.isClosed) return Promise.reject(new Error("not connected"));
    const { size = REPLY_SIZE.status, late, onStart, nearby = false } = options;
    return new Promise((resolve, reject) => {
      this.jobCounter += 1;
      this.remoteQueue.push({
        info: { id: `r${this.jobCounter}`, key, label, startedAt: null, until: null },
        start: async (client) => {
          onStart?.();
          return start(client);
        },
        answers,
        size,
        nearby,
        late: late ?? null,
        sent: null,
        early: [],
        timer: null,
        resolve,
        reject,
      });
      this.publishRemote();
      void this.pumpRemote();
    });
  }

  private async pumpRemote(): Promise<void> {
    if (this.remoteActive) return;
    const job = this.remoteQueue.shift();
    if (!job) return;
    this.remoteActive = job;
    job.info = { ...job.info, startedAt: this.now() };
    this.publishRemote();
    await this.launchRemote(job);
  }

  /**
   * Sends the request in the radio's slot and waits for its reply. Along a
   * route it goes that way, with none the radio floods it; silence drops
   * nothing, since a lost round trip on a weak route says nothing about it.
   * To a node whose flood is pinned a route the radio holds is dropped first.
   */
  private async launchRemote(job: RemoteJob): Promise<void> {
    const client = this.client;
    if (!client || client.isClosed) {
      this.finishRemote(job, new Error("not connected"));
      return;
    }
    const key = job.info.key;
    const name = this.state.contacts[key]?.name || key.slice(0, 12);
    try {
      // A pinned flood, or a route past its time that the sweep has not reached: a phone may have slept through it.
      const held = this.state.contacts[key];
      const reason = held ? this.staleReason(held) : null;
      if (reason) {
        try {
          await this.dropRoute(client, key, reason);
        } catch (error) {
          this.log("error", `could not drop the route to ${name}: ${(error as Error).message}`);
        }
        if (this.remoteActive !== job) return;
      }
      const sent = await job.start(client);
      if (this.remoteActive !== job) return;
      job.sent = sent;
      const wait = this.replyWait(this.answerWait(job, sent));
      job.info = { ...job.info, until: this.now() + wait };
      this.publishRemote();
      this.log("remote", `${job.info.label} to ${name}: ${sent.flood ? "as a flood" : "along its route"}, waiting ${Math.round(wait / 1000)} s`);
      job.timer = setTimeout(() => {
        job.timer = null;
        this.log("remote", `${job.info.label} to ${name}: no reply`);
        if (job.late) this.lateJobs = [...this.liveLateJobs(), { job, until: this.now() + LATE_ANSWER_MS }];
        this.finishRemote(job, new NoReplyError(job.info.label, wait));
      }, wait);
      for (const event of job.early.splice(0)) this.remoteEvent(event);
    } catch (error) {
      this.finishRemote(job, error instanceof Error ? error : new Error(String(error)));
    }
  }

  private finishRemote(job: RemoteJob, error: Error | null, event?: RemoteEvent): void {
    if (this.remoteActive !== job) return;
    this.remoteActive = null;
    if (job.timer) clearTimeout(job.timer);
    if (error) job.reject(error);
    else job.resolve(event!);
    this.publishRemote();
    void this.pumpRemote();
  }

  /**
   * How long to wait for the answer to a request the radio has sent. Along a
   * route the reach is the route's; a flood's is not known, and is taken as
   * the farthest route this radio holds, since the mesh reaches that far.
   */
  private answerWait(job: RemoteJob, sent: TextSendResult): number {
    const self = this.state.self;
    if (!self || self.bandwidthHz <= 0) return replyWaitMs(sent.estTimeoutMs, job.size.holdMs, 0);
    if (job.nearby) return replyWaitMs(sent.estTimeoutMs, job.size.holdMs, replyBudgetMs({ hops: 0, hashSize: 1, flood: false }, job.size, self));
    const contact = this.state.contacts[job.info.key];
    const routed = !sent.flood && contact !== undefined && contact.outPathLen !== 0xff;
    const hops = routed ? contact.outPathLen & 63 : this.floodReach();
    const hashSize = routed ? (contact.outPathLen >> 6) + 1 : (this.state.device?.pathHashMode ?? 0) + 1;
    return replyWaitMs(sent.estTimeoutMs, job.size.holdMs, replyBudgetMs({ hops, hashSize, flood: sent.flood }, job.size, self));
  }

  private floodReach(): number {
    let farthest = 0;
    for (const c of Object.values(this.state.contacts)) if (c.outPathLen !== 0xff) farthest = Math.max(farthest, c.outPathLen & 63);
    return Math.min(FLOOD_REACH_MAX, Math.max(FLOOD_REACH_MIN, farthest));
  }

  private liveLateJobs(): { job: RemoteJob; until: number }[] {
    const now = this.now();
    return this.lateJobs.filter((l) => l.until > now);
  }

  /** Hands a reply from a remote node to the request waiting for it; says whether one was. */
  private remoteEvent(event: RemoteEvent): boolean {
    const job = this.remoteActive;
    // A binary reply is known by the tag the radio gave when it sent the
    // request; one that overtakes that answer waits for it.
    if (job && event.kind === "binary" && !job.sent) {
      job.early.push(event);
      return true;
    }
    // An answer comes from the node that was asked, a binary one too, though it names the node only by the request's tag.
    if (job && job.answers(event, job.sent)) {
      this.heardFrom(job.info.key, this.now());
      this.finishRemote(job, null, event);
      return true;
    }
    // An answer that took longer than its wait is still what was asked for.
    this.lateJobs = this.liveLateJobs();
    const late = this.lateJobs.find((l) => l.job.answers(event, l.job.sent));
    if (!late) return false;
    this.lateJobs = this.lateJobs.filter((l) => l !== late);
    this.heardFrom(late.job.info.key, this.now());
    const name = this.state.contacts[late.job.info.key]?.name || late.job.info.key.slice(0, 12);
    this.log("remote", `${late.job.info.label} to ${name}: answered late`);
    late.job.late?.(event);
    return true;
  }

  private publishRemote(): void {
    this.set({ remote: { active: this.remoteActive?.info ?? null, queued: this.remoteQueue.map((j) => j.info) } });
  }

  private dropRemoteJobs(reason: string): void {
    const jobs = [...(this.remoteActive ? [this.remoteActive] : []), ...this.remoteQueue];
    this.remoteActive = null;
    this.remoteQueue = [];
    this.lateJobs = [];
    for (const job of jobs) {
      if (job.timer) clearTimeout(job.timer);
      job.reject(new Error(reason));
    }
    this.publishRemote();
  }

  /**
   * A battery reading into its node's week: one sample per ten minutes, the mean of the readings
   * in them. A radio's reading of its own battery can wander a tenth of a volt from one to the
   * next, and the latest alone would draw that wander as the battery's line.
   */
  private noteBattery(key: string, mv: number): Partial<SessionState> {
    // A reading of nothing is a divider not read, not a flat battery, and would pull the week's low down to it.
    if (!(mv > 0)) return {};
    const at = this.now();
    const kept = (this.state.batteryHistory[key] ?? []).filter((s) => at - s.at < HISTORY_MS);
    const last = kept.at(-1);
    const n = last?.n ?? 1;
    const history = last && at - last.at < SAMPLE_SPACING_MS ? [...kept.slice(0, -1), { at: last.at, mv: Math.round((last.mv * n + mv) / (n + 1)), n: n + 1 }] : [...kept, { at, mv }];
    return { batteryHistory: { ...this.state.batteryHistory, [key]: history.slice(-HISTORY_LIMIT) } };
  }

  /**
   * A telemetry answer's voltages and currents off the node's own channel into its day, spaced
   * like the battery; the first of each type a channel reports, as the supply it makes. Every
   * series of the node is trimmed to the day on the way, so one that stopped coming goes.
   */
  private noteReadings(key: string, readings: LppReading[]): Partial<SessionState> {
    const at = this.now();
    const fresh = new Map<string, number>();
    for (const r of readings) {
      if (r.channel === TELEMETRY_SELF_CHANNEL) continue;
      const value = r.type === "voltage" ? r.volts : r.type === "current" ? r.amps : null;
      const id = `${r.channel}:${r.type}`;
      if (value !== null && !fresh.has(id)) fresh.set(id, value);
    }
    const before = this.state.readingHistory[key];
    if (fresh.size === 0 && !before) return {};
    const series: Record<string, ReadingSample[]> = {};
    for (const [id, samples] of Object.entries(before ?? {})) {
      const kept = samples.filter((s) => at - s.at < READINGS_MS);
      if (kept.length) series[id] = kept;
    }
    for (const [id, value] of fresh) series[id] = spaced(series[id] ?? [], { at, value });
    const readingHistory = { ...this.state.readingHistory };
    if (Object.keys(series).length) readingHistory[key] = series;
    else delete readingHistory[key];
    return { readingHistory };
  }

  private noteStatus(key: string, contact: ContactRecord | null, raw: Uint8Array): void {
    // The tail differs between a repeater and a room, and only the contact says which answered.
    const stats = contact ? readNodeStats(raw, contact.type === AdvType.Room ? "room" : "repeater") : null;
    const at = this.now();
    const patch: Partial<SessionState> = { statuses: { ...this.state.statuses, [key]: { stats, raw: toHex(raw), at } } };
    if (stats) {
      const kept = (this.state.statusHistory[key] ?? []).filter((s) => at - s.at < HISTORY_MS);
      // A battery that read nothing stays out of its line, as in noteBattery; the noise still goes in.
      const sample: StatusSample = stats.batteryMv > 0 ? { at, batteryMv: stats.batteryMv, noiseFloor: stats.noiseFloor } : { at, noiseFloor: stats.noiseFloor };
      const history = [...kept, sample].slice(-HISTORY_LIMIT);
      patch.statusHistory = { ...this.state.statusHistory, [key]: history };
    }
    this.set(patch);
  }

  // ---- pushes ----

  private onPush(frame: PushFrame): void {
    switch (frame.kind) {
      case "msgWaiting":
        if (this.isReady) this.syncMessages().catch((e: Error) => this.log("error", e.message));
        return;
      case "mcrsPush":
        if (frame.sub === McrsSub.PeerDataWaiting && this.isReady) {
          void this.syncPeerData();
        } else if (frame.sub === McrsSub.Mcsp) {
          const push = decodeMcepMcspPush(frame.payload);
          if (push) {
            for (const listener of this.mcspPushListeners) {
              try {
                listener(push);
              } catch (error) {
                console.error("mcsp push listener threw", error);
              }
            }
          }
        }
        return;
      case "mirror": {
        const keeping = this.keeping;
        const done = this.mirrored(frame.command, frame.answer);
        // The relay keeps each mirror until told it is saved: counted once what it brought is
        // in the state, after the ones before it, so a save never claims one it does not hold.
        if (keeping) this.mirrorCount = this.mirrorCount.then(() => done).catch(() => undefined).then(() => void keeping.mirrors++);
        return;
      }
      case "peerHello":
        this.relayVersion = frame.version;
        this.startKeeping(frame.version);
        if (this.state.peer !== frame.side) {
          this.set({ peer: frame.side });
          this.log("link", `the radio is shared through the phone, with this app as the ${frame.side}`);
        }
        return;
      case "peerEntry":
        if (this.state.status === "ready") this.takePeerEntry(frame.key, frame.value);
        else this.peerBacklog.push({ key: frame.key, value: frame.value });
        return;
      case "sendConfirmed": {
        // The latest try's acknowledgement, or a late one of an earlier try: either way the text arrived.
        // The confirmation carries no recipient. As in the native client, never
        // assign a zero tag or choose arbitrarily between two matching texts.
        if (!frame.ackTag) return;
        const matches = this.state.messages.filter((m) => m.direction === "out" &&
          (m.ackTag === frame.ackTag || m.pastAckTags?.includes(frame.ackTag) ||
            this.radioTexts.get(m.id)?.ackTag === frame.ackTag));
        if (matches.length > 1) return;
        const message = matches[0];
        if (message) {
          const wait = this.radioTexts.get(message.id);
          if (wait) {
            this.forgetRadioText(message.id);
            // An early ACK proves both transmission and delivery.
            this.patchMessage(message.id, { status: "sent", ackTag: message.ackTag ?? frame.ackTag });
          }
          const timer = this.ackTimers.get(message.id);
          if (timer) clearTimeout(timer);
          this.ackTimers.delete(message.id);
          this.patchMessage(message.id, { status: "delivered", roundTripMs: frame.roundTripMs, retryPlan: null, error: null });
          this.tellDelivery(message.id);
          // Only the one it went to could read it and acknowledge it.
          const target = parseConversation(message.conversation);
          if (target.kind === "contact") this.heardFrom(target.key, this.now());
          // A flood's ack comes back inside the path the message took, and the
          // radio says it learned that path just before it says the ack came.
          const update = this.lastPathUpdate;
          if (message.flood && update && message.conversation === contactConversation(update.key) && this.now() - update.at < 5000) {
            void update.record.then((record) => {
              if (record) {
                this.patchMessage(message.id, { route: contactRoute(record) });
                this.tellDelivery(message.id);
              }
            });
          }
        } else {
          this.confirmPeerDataAck(frame.ackTag, frame.roundTripMs);
        }
        return;
      }
      case "advert": {
        const key = toHex(frame.publicKey);
        const contact = this.state.contacts[key];
        const now = this.now();
        // Only a contact the radio holds is announced this way: one it did not keep before has been added now.
        if (contact && !contact.unsaved) {
          this.set({
            contacts: {
              ...this.state.contacts,
              [key]: { ...contact, lastHeardAt: now, lastAdvert: Math.floor(now / 1000) },
            },
          });
        } else {
          // Remember the local hear timestamp even when a previously removed contact reappears.
          this.pendingAdvertHeard.set(key, now);
        }
        // The radio has taken the advert's name, place and kind into its contact and says only whose
        // it heard: a renamed or moved node is read back, with any other heard in the same half second.
        this.queueContactsRefresh();
        return;
      }
      case "newAdvert": {
        // The radio sends the whole contact only for a node it did not keep;
        // one it keeps comes as a plain advert (firmware `onDiscoveredContact`).
        const known = this.state.contacts[toHex(frame.contact.publicKey)];
        const record = this.upsertContact(frame.contact, true, undefined, true);
        if (!known && this.contactsKnown === this.state.self?.key) this.announceDiscovered(record);
        return;
      }
      case "pathUpdated": {
        const key = toHex(frame.publicKey);
        const client = this.client;
        if (!client) return;
        const at = this.now();
        // The radio learns a route from a packet the contact sent back itself (firmware `onContactPathRecv`).
        const record = client
          .getContactByKey(frame.publicKey)
          .then((c) => this.upsertContact(c, true, at))
          .catch(() => {
            this.queueContactsRefresh();
            return null;
          });
        this.lastPathUpdate = { key, at, record };
        // A contact pinned to flood keeps no route, not even for the acks the
        // radio sends back to its messages.
        void record.then((r) => {
          if (r && r.outPathLen !== 0xff && this.routePolicy(key).flood && this.client === client) {
            this.dropRoute(client, key, "flood pinned").catch((e: Error) => this.log("error", e.message));
          }
          // The radio takes the way an answer came in as its route to the sender; a route set
          // by hand is put back, since it was chosen over what the radio learns.
          const manual = this.manualRoute(key);
          if (r && manual && routeKey(r.outPathLen, r.outPath) !== routeKey(manual.outPathLen, manual.outPath) && this.client === client) {
            this.writeContact({ ...r, ...manual })
              .then(() => this.log("path", `${r.name || key.slice(0, 12)}: route set by hand put back over ${pathHashes(r.outPathLen, r.outPath).join(" ") || "direct"}`))
              .catch((e: Error) => this.log("error", e.message));
          }
          if (r && r.outPathLen !== 0xff && this.client === client) {
            this.wakePeerDataQueue(key);
          }
        });
        this.log("path", `route to ${this.state.contacts[key]?.name ?? key.slice(0, 12)} updated`);
        return;
      }
      case "contactDeleted": {
        // The radio replaced its oldest contact with a new node.
        const key = toHex(frame.publicKey);
        const gone = this.state.contacts[key];
        const contacts = { ...this.state.contacts };
        delete contacts[key];
        this.set({ contacts, removed: gone ? this.withRemoved([gone], "radio") : this.state.removed });
        this.log("contact", `radio replaced ${gone?.name || key.slice(0, 12)}: its memory is full`);
        return;
      }
      case "contactsFull":
        this.set({ contactsFull: true });
        this.log("contact", "the radio's memory is full: a new node was not kept");
        return;
      case "loginSuccess":
      case "loginFail": {
        const prefix = toHex(frame.prefix);
        const contact = this.contactByPrefix(prefix);
        const key = contact?.key ?? prefix;
        const ok = frame.kind === "loginSuccess";
        const login: NodeLogin = ok
          ? {
              ok,
              role: frame.permissions === null ? null : frame.permissions & 3,
              serverTime: frame.serverTime,
              firmwareLevel: frame.firmwareLevel,
              at: this.now(),
            }
          : { ok, role: null, serverTime: null, firmwareLevel: null, at: this.now() };
        this.set({ logins: { ...this.state.logins, [key]: login } });
        this.log("login", `${contact?.name ?? prefix}: ${ok ? `signed in${login.role === null ? "" : ` as ${aclRoleName(login.role)}`}` : "password refused"}`);
        this.remoteEvent({ kind: "login", prefix, ok });
        return;
      }
      case "statusResponse": {
        const prefix = toHex(frame.prefix);
        const contact = this.contactByPrefix(prefix);
        this.noteStatus(contact?.key ?? prefix, contact, frame.raw);
        this.log("status", `${contact?.name ?? prefix}: status received`);
        this.remoteEvent({ kind: "status", prefix });
        return;
      }
      case "telemetryResponse": {
        const prefix = toHex(frame.prefix);
        const contact = this.contactByPrefix(prefix);
        const key = this.state.self?.prefix === prefix ? "self" : (contact?.key ?? prefix);
        const battery = frame.readings.find((r) => r.channel === TELEMETRY_SELF_CHANNEL && r.type === "voltage");
        this.set({
          telemetry: { ...this.state.telemetry, [key]: { readings: frame.readings, at: this.now() } },
          ...(battery?.type === "voltage" ? this.noteBattery(key, Math.round(battery.volts * 1000)) : {}),
          ...this.noteReadings(key, frame.readings),
        });
        this.log("telemetry", `${key === "self" ? "this radio" : (contact?.name ?? prefix)}: ${frame.readings.length} reading(s)`);
        if (key !== "self") this.remoteEvent({ kind: "telemetry", prefix, readings: frame.readings });
        return;
      }
      case "pathDiscoveryResponse": {
        const prefix = toHex(frame.prefix);
        const contact = this.contactByPrefix(prefix);
        this.log(
          "path",
          `${contact?.name ?? prefix}: out ${frame.outPathLen & 63} hop(s) ${toHex(frame.outPath)}, in ${frame.inPathLen & 63} hop(s) ${toHex(frame.inPath)}`,
        );
        this.remoteEvent({ kind: "path", prefix, outPathLen: frame.outPathLen, outPath: toHex(frame.outPath), inPathLen: frame.inPathLen, inPath: toHex(frame.inPath) });
        return;
      }
      case "traceData": {
        const waiter = this.traceWaiters.get(frame.tag);
        if (waiter) waiter(frame);
        else this.log("trace", `tag ${frame.tag.toString(16)}: ${toHex(frame.hashes)} snr ${frame.snrs.map((s) => s.toFixed(1)).join("/")}`);
        return;
      }
      case "binaryResponse":
        if (this.takePushed(frame.tag, frame.data)) return;
        this.log("binary", `tag ${frame.tag.toString(16)}: ${frame.data.length} byte(s)`);
        this.remoteEvent({ kind: "binary", tag: frame.tag, data: frame.data });
        return;
      case "rawData":
        this.log("raw", `snr ${frame.snr} rssi ${frame.rssi}: ${toHex(frame.payload)}`);
        return;
      case "logRxData": {
        // Not logged: a packet is heard every few seconds, and its hex would push every event out of the log. On the air shows them in words.
        this.noteHeard(frame.snr, frame.raw);
        if (this.heardListeners.size === 0) return;
        const heard: HeardPacket = { at: this.now(), snr: frame.snr, rssi: frame.rssi, size: frame.raw.length, packet: parseRawPacket(frame.raw) };
        for (const listener of this.heardListeners) {
          try {
            listener(heard);
          } catch (error) {
            console.error("heard listener threw", error);
          }
        }
        return;
      }
      case "controlData":
        this.log("control", `snr ${frame.snr} rssi ${frame.rssi}: ${toHex(frame.payload)}`);
        for (const listener of this.controlListeners) listener(frame);
        return;
    }
  }
}

/** A console reply with a password in it, as the console shows it. */
function maskReply(reply: string): string {
  return reply.replace(/^(password now:\s*).*$/is, "$1••••••");
}

/** Whether `a` and `b` name the same radio. */
export function sameKey(a: Uint8Array, b: Uint8Array): boolean {
  return bytesEqual(a, b);
}

/** Matches a full conversation id (`ch:0`, `c:<64hex>`, `p:<12hex>`) against a compacted peer key. */
function convMatchesShort(conversation: string, short: string): boolean {
  if (short.startsWith("ch:")) return conversation === short;
  const prefix = short.startsWith("c:") || short.startsWith("p:") ? short.slice(2).toLowerCase() : "";
  if (!prefix) return conversation === short;
  const lower = conversation.toLowerCase();
  if (lower.startsWith("c:")) return lower.slice(2).startsWith(prefix);
  if (lower.startsWith("p:")) return lower.slice(2) === prefix;
  return false;
}
