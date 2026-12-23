//! One radio, several clients, and the rules that let them share it: the same
//! rules as `RelayMux.java` and `MeshRelayMux.swift`, which this replaces.
//!
//! The firmware answers one command at a time, in order, and its answers do not
//! say which command they belong to. So commands wait in one queue and go to the
//! radio one at a time; every answer goes to whoever sent the command in flight,
//! and the next command goes when the answer is complete. Pushes (codes 0x80 and
//! up) go to every client.
//!
//! The mux reads the radio's message queue itself and keeps a copy of every
//! message for each client in an inbox; a client's "next message" is answered
//! from there. So a message is read off the radio even while no client is awake
//! to ask for it, and each client still gets all of them. A text or a channel
//! datagram (a reaction) the radio took from one client goes to the others as a
//! mirror push, kept in the inbox of a client that is away.
//!
//! The two apps also keep some things alike, what is read and the settings
//! they share, in frames of their own ([`PEER`]) that the mux passes from one to
//! the other and never writes to the radio. It tells each app that it shares
//! the radio right after the radio said who it is, which is the first thing an
//! app asks; a radio reached directly never says so, and the app sends none.
//! For an app that is away, only the latest frame of each key waits.
//!
//! An app that says so ([`PEER_KEEP`]) also tells when it has saved what it took
//! ([`PEER_SAVED`]). Until then the mux keeps each message it handed over, and
//! puts it back in front of the inbox when the app goes or connects again: a
//! page that died before it saved, as a phone's may, gets it once more rather
//! than never. The app sets aside a message it has already. One that counts
//! mirrors too ([`KEEP_MIRRORS`]) has them kept the same way: told to a link
//! that has just dropped, a mirror would otherwise be gone.

use std::collections::VecDeque;

use meshcore_protocol::mcrs::{SUB_TX_QUEUE, SUB_TX_QUEUE_SEND, TX_QUEUE_SENT, TX_QUEUE_WAITING};

use crate::codes::*;
use crate::frames::{entry_key, is_meta_entry};
use crate::{Client, Effect, Timer};

/// Messages kept per client at most; the oldest go first. A page asleep for a day in a busy
/// mesh misses no more than this (#105): five hundred ran out in a morning.
pub const INBOX_LIMIT: usize = 5000;
/// The other app's entries kept per client at most, one per key, beside the messages.
pub const ENTRY_LIMIT: usize = 2000;

/// What happened inside the mux that the rest of the core wants to know.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) enum Event {
    /// A message read off the radio's queue, now in every inbox.
    Kept(Vec<u8>),
    /// A client took this message from its inbox.
    Taken(Client, Vec<u8>),
    /// An MCRS v2 peer-data packet read off the radio's queue, now in every peer inbox.
    KeptPeerData(Vec<u8>),
    /// A client took this MCRS v2 peer-data packet from its peer inbox.
    TakenPeerData(Client, Vec<u8>),
    /// A client sent the other an entry ([`PEER_ENTRY`]).
    Entry(Client, Vec<u8>),
    /// A client's command went on the queue for the radio.
    Asked(Vec<u8>),
    /// The radio's answer to a command of the core's own ([`Mux::send_own`]).
    Answered(Vec<u8>),
    /// A command of the core's own got no answer.
    Unanswered,
    /// What the inboxes keep changed, and is to be saved ([`crate::store`]).
    InboxesChanged,
    /// A mirror or an entry was kept for a client, which has it nowhere else: saved at once.
    Added,
}

/// Whose command it is.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Source {
    Client(Client),
    /// The mux's own reading of the message queue.
    Queue,
    /// The mux's own reading of the MCRS v2 peer-data queue.
    PeerQueue,
    /// The core's own, as a survey's ask: its answer goes to no client.
    Core,
}

#[derive(Clone, Debug)]
struct Command {
    source: Source,
    frame: Vec<u8>,
    /// Told (`Effect::Written`) once the command is written to the radio, or dropped.
    write: Option<i64>,
}

/// Queue60 admission is not a transmission. Keep the legacy mirror until the sender's
/// status query (or an early DM confirmation) proves the text went on air.
struct QueuedMirror {
    sender: Client,
    token: [u8; 4],
    text: Vec<u8>,
    answer: Vec<u8>,
}

/// Bound abandoned requests even if the client stops polling. The companion tracks
/// eight queued transmissions plus the last 32 results.
const QUEUED_MIRROR_LIMIT: usize = 40;

/// Maximum automatic retries for a timed-out queue drain triggered by a push signal (#158).
const MAX_DRAIN_RETRIES: u8 = 3;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum HandedKind {
    Message,
    Mirror,
    Meta,
}

fn handed_kind(frame: &[u8]) -> HandedKind {
    if frame.first() == Some(&PUSH_MIRROR) {
        HandedKind::Mirror
    } else if is_meta_entry(frame) {
        HandedKind::Meta
    } else {
        HandedKind::Message
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum InboxBucket {
    Message,
    Entry,
    Meta,
}

fn inbox_bucket(frame: &[u8]) -> InboxBucket {
    if is_meta_entry(frame) {
        InboxBucket::Meta
    } else if entry_key(frame).is_some() {
        InboxBucket::Entry
    } else {
        InboxBucket::Message
    }
}

pub(crate) struct Mux {
    attached: [bool; Client::COUNT],
    queue: VecDeque<Command>,
    queued_mirrors: VecDeque<QueuedMirror>,
    in_flight: Option<Command>,
    /// Set once the contact list in flight has begun to come.
    streaming: bool,
    /// Bumped per command sent, so a timer for an answered command does nothing.
    flight: i32,
    radio_ready: bool,
    draining: bool,
    drain_again: bool,
    drain_from_push: bool,
    drain_retries: u8,
    draining_peer: bool,
    drain_peer_again: bool,
    drain_peer_from_push: bool,
    drain_peer_retries: u8,
    inboxes: [Vec<Vec<u8>>; Client::COUNT],
    /// Incoming MCRS v2 peer-data frames per client, separate from text inboxes.
    peer_inboxes: [VecDeque<Vec<u8>>; Client::COUNT],
    /// Whether each client tells when it has saved what it took ([`PEER_KEEP`]).
    keeping: [bool; Client::COUNT],
    /// Whether it counts the mirrors it is told as well ([`KEEP_MIRRORS`]).
    keeping_mirrors: [bool; Client::COUNT],
    /// Whether it counts per-message `e:`/`d:` meta entries as well ([`KEEP_META`]).
    keeping_meta: [bool; Client::COUNT],
    /// The messages, mirrors, and meta entries each client took and has not yet said it saved, oldest first.
    handed: [VecDeque<Vec<u8>>; Client::COUNT],
    /// How many messages each client has said it saved, or that went unsaved, since it said it keeps.
    saved: [u32; Client::COUNT],
    /// The same for mirrors.
    saved_mirrors: [u32; Client::COUNT],
    /// The same for per-message `e:`/`d:` meta entries.
    saved_meta: [u32; Client::COUNT],
    out: Vec<Effect>,
    events: Vec<Event>,
}

// `from_client` and `from_radio` as `RelayMux.java` names them: what came from where.
#[allow(clippy::wrong_self_convention)]
impl Mux {
    pub fn new(saved: Vec<(Client, Vec<Vec<u8>>)>) -> Self {
        let mut inboxes: [Vec<Vec<u8>>; Client::COUNT] = Default::default();
        for (client, frames) in saved {
            inboxes[client.index()] = frames;
        }
        Mux {
            attached: [false; Client::COUNT],
            queue: VecDeque::new(),
            queued_mirrors: VecDeque::new(),
            in_flight: None,
            streaming: false,
            flight: 0,
            radio_ready: false,
            draining: false,
            drain_again: false,
            drain_from_push: false,
            drain_retries: 0,
            draining_peer: false,
            drain_peer_again: false,
            drain_peer_from_push: false,
            drain_peer_retries: 0,
            inboxes,
            peer_inboxes: Default::default(),
            keeping: [false; Client::COUNT],
            keeping_mirrors: [false; Client::COUNT],
            keeping_meta: [false; Client::COUNT],
            handed: Default::default(),
            saved: [0; Client::COUNT],
            saved_mirrors: [0; Client::COUNT],
            saved_meta: [0; Client::COUNT],
            out: Vec::new(),
            events: Vec::new(),
        }
    }

    pub fn inbox(&self, client: Client) -> &[Vec<u8>] {
        &self.inboxes[client.index()]
    }

    /// Merges frames read during an unverified startup handshake into this verified node's
    /// per-client inboxes without discarding already-persisted rows (#160).
    pub fn import_inboxes(&mut self, extra: Vec<(Client, Vec<Vec<u8>>)>) {
        let mut any = false;
        for (client, frames) in extra {
            for frame in frames {
                self.add(frame, client);
                any = true;
            }
            if !self.inbox(client).is_empty() && self.is_attached(client) {
                self.tell(client, vec![PUSH_MSG_WAITING]);
            }
        }
        if any {
            self.events.push(Event::Added);
            self.events.push(Event::InboxesChanged);
        }
    }

    /// The inbox as it is saved: the messages taken and not yet saved by the client first, as
    /// they would go again once it came back.
    pub fn kept(&self, client: Client) -> Vec<Vec<u8>> {
        self.kept_frames(client).map(|f| f.to_vec()).collect()
    }

    /// The same, borrowed.
    pub fn kept_frames(&self, client: Client) -> impl Iterator<Item = &[u8]> {
        let i = client.index();
        self.handed[i]
            .iter()
            .chain(self.inboxes[i].iter())
            .map(|f| f.as_slice())
    }

    /// What the mux asks of its owner, and what happened, since the last call.
    pub fn take(&mut self) -> (Vec<Effect>, Vec<Event>) {
        (
            std::mem::take(&mut self.out),
            std::mem::take(&mut self.events),
        )
    }

    fn is_attached(&self, client: Client) -> bool {
        self.attached[client.index()]
    }

    fn tell(&mut self, client: Client, frame: Vec<u8>) {
        self.out.push(Effect::ToClient { client, frame });
    }

    // Clients

    pub fn attach(&mut self, client: Client) {
        self.attached[client.index()] = true;
        self.hand_back(client, false, false, false);
        // Messages kept while it was away.
        if !self.inbox(client).is_empty() {
            self.tell(client, vec![PUSH_MSG_WAITING]);
        }
        if !self.peer_inboxes[client.index()].is_empty() {
            self.tell(client, vec![PUSH_MCRS, MCRS_SUB_PEER_DATA_WAITING]);
        }
    }

    /// Its waiting commands are dropped; one in flight is still answered, to nobody.
    pub fn detach(&mut self, client: Client) {
        self.attached[client.index()] = false;
        self.queued_mirrors.retain(|m| m.sender != client);
        self.hand_back(client, false, false, false);
        let (dropped, kept): (VecDeque<Command>, VecDeque<Command>) =
            std::mem::take(&mut self.queue)
                .into_iter()
                .partition(|c| c.source == Source::Client(client));
        self.queue = kept;
        for command in dropped {
            if let Some(write) = command.write {
                self.out.push(Effect::Written { write });
            }
        }
    }

    /// A frame a client wrote; `write` is told when it reaches the radio, which for
    /// "next message" is at once, from the inbox.
    pub fn from_client(&mut self, client: Client, frame: Vec<u8>, write: Option<i64>) {
        if frame.first() == Some(&PEER) {
            if let Some(write) = write {
                self.out.push(Effect::Written { write });
            }
            match frame.get(1) {
                Some(&PEER_KEEP) => {
                    let flags = frame.get(2).copied().unwrap_or(0);
                    let mirrors = flags & KEEP_MIRRORS != 0;
                    let meta = flags & KEEP_META != 0;
                    self.hand_back(client, true, mirrors, meta);
                }
                Some(&PEER_SAVED) if frame.len() >= 6 => {
                    let n = u32::from_le_bytes([frame[2], frame[3], frame[4], frame[5]]);
                    // An app that does not count mirrors or meta entries says nothing of them.
                    let m = frame
                        .get(6..10)
                        .map(|b| u32::from_le_bytes([b[0], b[1], b[2], b[3]]));
                    let k = frame
                        .get(10..14)
                        .map(|b| u32::from_le_bytes([b[0], b[1], b[2], b[3]]));
                    self.mark_saved(client, n, m, k);
                }
                _ => self.pass(client, frame),
            }
            return;
        }
        if frame.is_empty() || frame[0] == CMD_SYNC_NEXT_MESSAGE {
            if let Some(write) = write {
                self.out.push(Effect::Written { write });
            }
            if !frame.is_empty() {
                self.answer_from_inbox(client);
            }
            return;
        }
        if frame.len() >= 2 && frame[0] == CMD_MCRS && frame[1] == MCRS_SUB_SYNC_PEER_DATA {
            if !self.peer_inboxes[client.index()].is_empty() {
                if let Some(write) = write {
                    self.out.push(Effect::Written { write });
                }
                if let Some(pkt) = self.peer_inboxes[client.index()].pop_front() {
                    self.events.push(Event::TakenPeerData(client, pkt.clone()));
                    self.tell(client, pkt);
                }
                return;
            }
            if self.draining_peer {
                // PeerQueue is already draining the radio and will push every received packet
                // into peer_inboxes plus notify attached clients. Answering empty locally avoids
                // queueing a competing client sync behind PeerQueue.
                if let Some(write) = write {
                    self.out.push(Effect::Written { write });
                }
                self.tell(client, vec![RESP_MCRS, MCRS_SUB_SYNC_PEER_DATA]);
                return;
            }
        }
        self.events.push(Event::Asked(frame.clone()));
        self.queue.push_back(Command {
            source: Source::Client(client),
            frame,
            write,
        });
        self.pump();
    }

    /// A command of the core's own, in its turn like a client's; [`Event::Answered`] brings its answer.
    pub fn send_own(&mut self, frame: Vec<u8>) {
        self.queue.push_back(Command {
            source: Source::Core,
            frame,
            write: None,
        });
        self.pump();
    }

    pub fn is_up(&self) -> bool {
        self.radio_ready
    }

    /// Mirrors and entries kept for it go out as pushes first; then the next message is the answer.
    fn answer_from_inbox(&mut self, client: Client) {
        let mut answer = vec![RESP_NO_MORE_MESSAGES];
        let mut pushes = Vec::new();
        let mut changed = false;
        while !self.inboxes[client.index()].is_empty() {
            let frame = self.inboxes[client.index()].remove(0);
            changed = true;
            if is_push(frame[0]) {
                if (frame[0] == PUSH_MIRROR && self.keeping_mirrors[client.index()])
                    || (is_meta_entry(&frame) && self.keeping_meta[client.index()])
                {
                    self.keep_handed(client, frame.clone());
                }
                pushes.push(frame);
            } else {
                self.events.push(Event::Taken(client, frame.clone()));
                if self.keeping[client.index()] {
                    self.keep_handed(client, frame.clone());
                }
                answer = frame;
                break;
            }
        }
        if changed {
            self.events.push(Event::InboxesChanged);
        }
        for push in pushes {
            self.tell(client, push);
        }
        self.tell(client, answer);
    }

    /// A message, mirror, or per-message meta entry handed to a client that tells when it saved
    /// it: kept until it does, up to the inbox's limit per kind, past which the oldest counts as gone.
    fn keep_handed(&mut self, client: Client, frame: Vec<u8>) {
        let i = client.index();
        let kind = handed_kind(&frame);
        self.handed[i].push_back(frame);
        let count = self.handed[i]
            .iter()
            .filter(|f| handed_kind(f) == kind)
            .count();
        if count > INBOX_LIMIT {
            if let Some(pos) = self.handed[i].iter().position(|f| handed_kind(f) == kind) {
                self.handed[i].remove(pos);
                let saved = match kind {
                    HandedKind::Mirror => &mut self.saved_mirrors[i],
                    HandedKind::Meta => &mut self.saved_meta[i],
                    HandedKind::Message => &mut self.saved[i],
                };
                *saved = saved.wrapping_add(1);
            }
        }
    }

    /// The client saved the first `n` messages it took since it said it keeps, the first
    /// `m` mirrors it was told, and the first `k` per-message meta entries. Each kind is
    /// counted apart, so they go each from its own front.
    fn mark_saved(&mut self, client: Client, n: u32, m: Option<u32>, k: Option<u32>) {
        let i = client.index();
        let mut messages = n.saturating_sub(self.saved[i]);
        let mut mirrors = m.map_or(0, |m| m.saturating_sub(self.saved_mirrors[i]));
        let mut metas = k.map_or(0, |k| k.saturating_sub(self.saved_meta[i]));
        let (mut took_messages, mut took_mirrors, mut took_metas) = (0, 0, 0);
        self.handed[i].retain(|frame| {
            let (left, took) = match handed_kind(frame) {
                HandedKind::Mirror => (&mut mirrors, &mut took_mirrors),
                HandedKind::Meta => (&mut metas, &mut took_metas),
                HandedKind::Message => (&mut messages, &mut took_messages),
            };
            if *left == 0 {
                return true;
            }
            *left -= 1;
            *took += 1;
            false
        });
        self.saved[i] += took_messages;
        self.saved_mirrors[i] += took_mirrors;
        self.saved_meta[i] += took_metas;
        if took_messages + took_mirrors + took_metas > 0 {
            self.events.push(Event::InboxesChanged);
        }
    }

    /// What a client took and did not say it saved goes back in front of its inbox, to be
    /// taken again; the count starts afresh, with `keeping` for whether it is to tell again,
    /// `mirrors` for whether it counts mirrors too, and `meta` for `e:`/`d:` peer entries.
    fn hand_back(&mut self, client: Client, keeping: bool, mirrors: bool, meta: bool) {
        let i = client.index();
        self.keeping[i] = keeping;
        self.keeping_mirrors[i] = keeping && mirrors;
        self.keeping_meta[i] = keeping && meta;
        self.saved[i] = 0;
        self.saved_mirrors[i] = 0;
        self.saved_meta[i] = 0;
        if self.handed[i].is_empty() {
            return;
        }
        let handed: Vec<Vec<u8>> = self.handed[i].drain(..).collect();
        let inbox = std::mem::take(&mut self.inboxes[i]);
        let mut combined: Vec<Vec<u8>> = handed.into_iter().chain(inbox).collect();
        // If a newer meta entry for the same message already follows, keep only the latest copy.
        let mut keep = vec![true; combined.len()];
        let mut seen_meta = std::collections::HashSet::new();
        for idx in (0..combined.len()).rev() {
            if is_meta_entry(&combined[idx]) {
                if let Some(key) = entry_key(&combined[idx]) {
                    if !seen_meta.insert(key.to_vec()) {
                        keep[idx] = false;
                    }
                }
            }
        }
        let mut idx = 0;
        combined.retain(|_| {
            let ok = keep[idx];
            idx += 1;
            ok
        });
        self.inboxes[i] = combined;
        // Over the limit, the oldest messages and meta entries go, as `add` lets them.
        let mut excess_msgs = self.inboxes[i]
            .iter()
            .filter(|f| !is_push(f[0]))
            .count()
            .saturating_sub(INBOX_LIMIT);
        let mut excess_meta = self.inboxes[i]
            .iter()
            .filter(|f| is_meta_entry(f))
            .count()
            .saturating_sub(INBOX_LIMIT);
        self.inboxes[i].retain(|f| {
            if excess_msgs > 0 && !is_push(f[0]) {
                excess_msgs -= 1;
                return false;
            }
            if excess_meta > 0 && is_meta_entry(f) {
                excess_meta -= 1;
                return false;
            }
            true
        });
        self.events.push(Event::InboxesChanged);
        // On attach, the inbox's own news says so.
        if keeping && self.is_attached(client) {
            self.tell(client, vec![PUSH_MSG_WAITING]);
        }
    }

    // The radio

    pub fn radio_up(&mut self) {
        self.radio_ready = true;
        self.drain_retries = 0;
        self.drain_peer_retries = 0;
        // Whatever arrived while nobody read the queue.
        self.drain();
        self.pump();
    }

    /// A command in flight is lost with the link; its sender times out on its own.
    /// The core's own do not wait for the radio's return: what they asked is stale by then.
    pub fn radio_down(&mut self) {
        self.radio_ready = false;
        self.queued_mirrors.clear();
        self.drain_retries = 0;
        self.drain_peer_retries = 0;
        if self
            .in_flight
            .as_ref()
            .is_some_and(|c| c.source == Source::Queue)
        {
            self.draining = false;
            self.drain_again = false;
            self.drain_from_push = false;
        }
        if self
            .in_flight
            .as_ref()
            .is_some_and(|c| c.source == Source::PeerQueue)
        {
            self.draining_peer = false;
            self.drain_peer_again = false;
            self.drain_peer_from_push = false;
        }
        self.queue.retain(|c| c.source != Source::Core);
        self.in_flight = None;
        self.streaming = false;
        self.flight = self.flight.wrapping_add(1);
    }

    pub fn from_radio(&mut self, frame: &[u8]) {
        let Some(&code) = frame.first() else { return };
        if is_push(code) {
            if code == PUSH_MSG_WAITING {
                if !self.draining {
                    self.drain_retries = 0;
                }
                self.drain_from_push = true;
                self.drain();
            } else if code == PUSH_MCRS && frame.get(1) == Some(&MCRS_SUB_PEER_DATA_WAITING) {
                if !self.draining_peer {
                    self.drain_peer_retries = 0;
                }
                self.drain_peer_from_push = true;
                self.drain_peer();
            } else {
                if code == PUSH_SEND_CONFIRMED && frame.len() >= 9 && frame[1..5] != [0; 4] {
                    // This ACK can end the sender's polling. Deliver the mirror first so
                    // the peer already has the text when it sees the same confirmation.
                    let mut matches = self.queued_mirrors.iter().enumerate().filter(|(_, m)| {
                        m.answer[0] == RESP_SENT && m.answer.get(2..6) == Some(&frame[1..5])
                    });
                    if let Some((i, _)) = matches.next() {
                        if matches.next().is_none() {
                            self.finish_mirror(i, true);
                        }
                    }
                }
                for client in Client::ALL {
                    if self.is_attached(client) {
                        self.tell(client, frame.to_vec());
                    }
                }
            }
            return;
        }
        // Only the mux's own read of the queue is answered with a message or its end: a
        // client's "next message" never reaches the radio. Any other is another app's read
        // (a radio on Bluetooth and Wi-Fi at once answers both links), or a late answer to
        // a read given up on. The radio gives each message out once, so it is kept here or
        // lost, and the queue is read on in case it holds more; the command in flight
        // still waits for its own answer.
        let reading = self
            .in_flight
            .as_ref()
            .is_some_and(|c| c.source == Source::Queue);
        if !reading && (is_message(code) || code == RESP_NO_MORE_MESSAGES) {
            if is_message(code) {
                self.keep(frame);
                self.drain();
            }
            return;
        }
        // Another app's answer: with nothing in flight, of a kind the command in flight is not
        // answered with, about another slot or contact, or an error once a stream is under way;
        // or a late one, for a command given up on. Every client sees it, as an app on a link of
        // its own would: a client waiting for another app's contact list to end hears it end.
        // The command in flight still waits for its own.
        let own = self
            .in_flight
            .as_ref()
            .is_some_and(|c| self.is_own_answer(&c.frame, frame));
        let Some(command) = self.in_flight.clone().filter(|_| own) else {
            for client in Client::ALL {
                if self.radio_ready && self.is_attached(client) {
                    self.tell(client, frame.to_vec());
                }
            }
            // Another app starting on the radio stops the contact list it was reading out.
            if self.streaming && code == RESP_SELF_INFO {
                self.finish();
            }
            return;
        };
        if code == RESP_CONTACTS_START {
            self.streaming = true;
        }
        match command.source {
            Source::Queue => {
                self.drain_retries = 0;
                if is_message(code) {
                    self.keep(frame);
                    self.queue.push_back(Command {
                        source: Source::Queue,
                        frame: vec![CMD_SYNC_NEXT_MESSAGE],
                        write: None,
                    });
                } else {
                    self.draining = false;
                    if self.drain_again {
                        self.drain_again = false;
                        self.drain();
                    } else {
                        self.drain_from_push = false;
                    }
                }
            }
            Source::PeerQueue => {
                self.drain_peer_retries = 0;
                if code == RESP_MCRS && frame.get(1) == Some(&MCRS_SUB_SYNC_PEER_DATA) && frame.len() > 2 {
                    self.keep_peer(frame);
                    self.queue.push_back(Command {
                        source: Source::PeerQueue,
                        frame: vec![CMD_MCRS, MCRS_SUB_SYNC_PEER_DATA],
                        write: None,
                    });
                } else {
                    self.draining_peer = false;
                    if self.drain_peer_again {
                        self.drain_peer_again = false;
                        self.drain_peer();
                    } else {
                        self.drain_peer_from_push = false;
                    }
                }
            }
            Source::Client(source) => {
                if self.is_attached(source) {
                    self.tell(source, frame.to_vec());
                    if command.frame[0] == CMD_APP_START && code == RESP_SELF_INFO {
                        let side = match source {
                            Client::Page => 0,
                            Client::Computer => 1,
                        };
                        self.tell(source, vec![PEER, PEER_HELLO, PEER_VERSION, side]);
                    }
                }
                self.mirror(&command.frame, frame, source);
            }
            Source::Core => self.events.push(Event::Answered(frame.to_vec())),
        }
        if is_complete(&command.frame, code) {
            self.finish();
        } else {
            self.arm(&command); // a stream: each frame restarts the wait
        }
    }

    /// A timer the mux asked for is due.
    pub fn timeout(&mut self, flight: i32) {
        if flight != self.flight {
            return;
        }
        let Some(command) = &self.in_flight else {
            return;
        };
        match command.source {
            Source::Queue => {
                self.draining = false;
                let should_retry = self.drain_again || self.drain_from_push;
                if self.radio_ready && should_retry && self.drain_retries < MAX_DRAIN_RETRIES {
                    self.drain_retries += 1;
                    self.drain_again = false;
                    self.draining = true;
                    self.queue.push_back(Command {
                        source: Source::Queue,
                        frame: vec![CMD_SYNC_NEXT_MESSAGE],
                        write: None,
                    });
                } else {
                    self.drain_again = false;
                    self.drain_from_push = false;
                }
            }
            Source::PeerQueue => {
                self.draining_peer = false;
                let should_retry = self.drain_peer_again || self.drain_peer_from_push;
                if self.radio_ready && should_retry && self.drain_peer_retries < MAX_DRAIN_RETRIES {
                    self.drain_peer_retries += 1;
                    self.drain_peer_again = false;
                    self.draining_peer = true;
                    self.queue.push_back(Command {
                        source: Source::PeerQueue,
                        frame: vec![CMD_MCRS, MCRS_SUB_SYNC_PEER_DATA],
                        write: None,
                    });
                } else {
                    self.drain_peer_again = false;
                    self.drain_peer_from_push = false;
                }
            }
            Source::Core => self.events.push(Event::Unanswered),
            Source::Client(_) => {}
        }
        let (_, silent) = patience(&command.frame);
        if !silent {
            self.out.push(Effect::Log {
                line: format!("command {} got no answer", command.frame[0]),
            });
        }
        self.finish();
    }

    // The queue

    fn drain(&mut self) {
        if self.draining {
            self.drain_again = true;
            return;
        }
        self.draining = true;
        self.queue.push_back(Command {
            source: Source::Queue,
            frame: vec![CMD_SYNC_NEXT_MESSAGE],
            write: None,
        });
        self.pump();
    }

    fn keep(&mut self, message: &[u8]) {
        for client in Client::ALL {
            self.add(message.to_vec(), client);
            if self.is_attached(client) {
                self.tell(client, vec![PUSH_MSG_WAITING]);
            }
        }
        self.events.push(Event::Kept(message.to_vec()));
        self.events.push(Event::InboxesChanged);
    }

    fn drain_peer(&mut self) {
        if self.draining_peer {
            self.drain_peer_again = true;
            return;
        }
        self.draining_peer = true;
        self.queue.push_back(Command {
            source: Source::PeerQueue,
            frame: vec![CMD_MCRS, MCRS_SUB_SYNC_PEER_DATA],
            write: None,
        });
        self.pump();
    }

    fn keep_peer(&mut self, frame: &[u8]) {
        for client in Client::ALL {
            let inbox = &mut self.peer_inboxes[client.index()];
            if inbox.len() >= 256 {
                inbox.pop_front();
            }
            inbox.push_back(frame.to_vec());
            if self.is_attached(client) {
                self.tell(client, vec![PUSH_MCRS, MCRS_SUB_PEER_DATA_WAITING]);
            }
        }
        self.events.push(Event::KeptPeerData(frame.to_vec()));
    }

    /// A text, channel datagram, or channel slot change the radio took from one client, told to the others.
    fn mirror(&mut self, command: &[u8], answer: &[u8], sender: Client) {
        if let Some(text) = tracked_text(command) {
            if self.is_attached(sender)
                && text.len() < 256
                && matches!(
                    (text[0], answer[0]),
                    (CMD_SEND_TXT_MSG, RESP_SENT) | (CMD_SEND_CHANNEL_TXT_MSG, RESP_OK)
                )
            {
                let token = [command[2], command[3], command[4], command[5]];
                self.queued_mirrors.retain(|m| m.token != token);
                if self.queued_mirrors.len() >= QUEUED_MIRROR_LIMIT {
                    self.queued_mirrors.pop_front();
                }
                self.queued_mirrors.push_back(QueuedMirror {
                    sender,
                    token,
                    text: text.to_vec(),
                    answer: answer.to_vec(),
                });
            }
            return;
        }
        if queue_poll(command) {
            if answer.len() == 9 && answer.starts_with(command) && answer[8] != TX_QUEUE_WAITING {
                if let Some(i) = self.queued_mirrors.iter().position(|m| {
                    m.sender == sender && m.token == command[4..8]
                }) {
                    self.finish_mirror(i, answer[8] == TX_QUEUE_SENT);
                }
            }
            return;
        }
        let taken = match command[0] {
            CMD_SEND_TXT_MSG => answer[0] == RESP_SENT,
            CMD_SEND_CHANNEL_TXT_MSG | CMD_SEND_CHANNEL_DATA | CMD_SET_CHANNEL => {
                answer[0] == RESP_OK
            }
            CMD_MCRS if command.get(1) == Some(&MCRS_SUB_SEND_PEER_DATA) => {
                answer[0] == RESP_MCRS && answer.get(1) == Some(&MCRS_SUB_SEND_PEER_DATA)
            }
            _ => false,
        };
        if !taken || command.len() >= 256 {
            return;
        }
        self.emit_mirror(command, answer, sender);
    }

    fn finish_mirror(&mut self, index: usize, sent: bool) {
        if let Some(m) = self.queued_mirrors.remove(index) {
            if sent {
                self.emit_mirror(&m.text, &m.answer, m.sender);
            }
        }
    }

    fn emit_mirror(&mut self, command: &[u8], answer: &[u8], sender: Client) {
        let frame = [&[PUSH_MIRROR, command.len() as u8][..], command, answer].concat();
        let mut kept = false;
        for client in Client::ALL {
            if client == sender {
                continue;
            }
            if self.is_attached(client) {
                self.tell(client, frame.clone());
                // Until it says it saved it: the link may drop with the mirror on it.
                if self.keeping_mirrors[client.index()] {
                    self.keep_handed(client, frame.clone());
                    kept = true;
                }
            } else {
                self.add(frame.clone(), client);
                kept = true;
            }
        }
        if kept {
            self.events.push(Event::Added);
        }
    }

    /// An entry one app sent, for the other: at once, or kept until it comes back.
    fn pass(&mut self, sender: Client, frame: Vec<u8>) {
        if entry_key(&frame).is_none() {
            self.out.push(Effect::Log {
                line: format!(
                    "an app's frame {:02x?} is not an entry",
                    &frame[..frame.len().min(3)]
                ),
            });
            return;
        }
        self.events.push(Event::Entry(sender, frame.clone()));
        let mut kept = false;
        for client in Client::ALL {
            if client == sender {
                continue;
            }
            if self.is_attached(client) {
                self.tell(client, frame.clone());
                if is_meta_entry(&frame) && self.keeping_meta[client.index()] {
                    self.keep_handed(client, frame.clone());
                    kept = true;
                }
            } else {
                self.add(frame.clone(), client);
                kept = true;
            }
        }
        if kept {
            self.events.push(Event::Added);
        }
    }

    /// Into a client's inbox: an entry in place of the one with its key, after what came before
    /// it; messages/mirrors, per-message meta entries (`e:`/`d:`), and settings/read-mark entries
    /// each up to their own limit so busy chats never crowd out settings or read marks.
    fn add(&mut self, frame: Vec<u8>, client: Client) {
        let inbox = &mut self.inboxes[client.index()];
        let bucket = inbox_bucket(&frame);
        if let Some(key) = entry_key(&frame) {
            inbox.retain(|kept| entry_key(kept) != Some(key));
        }
        inbox.push(frame);
        let limit = match bucket {
            InboxBucket::Entry => ENTRY_LIMIT,
            InboxBucket::Message | InboxBucket::Meta => INBOX_LIMIT,
        };
        let excess = inbox
            .iter()
            .filter(|kept| inbox_bucket(kept) == bucket)
            .count()
            .saturating_sub(limit);
        let mut left = excess;
        inbox.retain(|kept| {
            if left > 0 && inbox_bucket(kept) == bucket {
                left -= 1;
                return false;
            }
            true
        });
        if bucket == InboxBucket::Entry && excess > 0 {
            self.out.push(Effect::Log {
                line: format!(
                    "the {} app's inbox is full of entries: the oldest went",
                    client.key()
                ),
            });
        }
    }

    fn pump(&mut self) {
        while self.radio_ready && self.in_flight.is_none() {
            let Some(command) = self.queue.pop_front() else {
                return;
            };
            if let Source::Client(client) = command.source {
                if command.frame.len() >= 2
                    && command.frame[0] == CMD_MCRS
                    && command.frame[1] == MCRS_SUB_SYNC_PEER_DATA
                {
                    if let Some(pkt) = self.peer_inboxes[client.index()].pop_front() {
                        if let Some(write) = command.write {
                            self.out.push(Effect::Written { write });
                        }
                        self.events.push(Event::TakenPeerData(client, pkt.clone()));
                        self.tell(client, pkt);
                        continue;
                    }
                    if self.draining_peer {
                        if let Some(write) = command.write {
                            self.out.push(Effect::Written { write });
                        }
                        self.tell(client, vec![RESP_MCRS, MCRS_SUB_SYNC_PEER_DATA]);
                        continue;
                    }
                }
            }
            // Native asynchronous GATT adapters pair a following Written with *this*
            // physical write. Keep this group adjacent; locally answered commands have
            // standalone receipts. The Wait separates the next group when write is None.
            self.out.push(Effect::ToRadio {
                frame: command.frame.clone(),
            });
            if let Some(write) = command.write {
                self.out.push(Effect::Written { write });
            }
            self.arm(&command);
            self.in_flight = Some(command);
        }
    }

    /// Whether an answer is the command's own. A radio open in two apps writes every answer to
    /// both, so another app's may come while a client's command waits.
    fn is_own_answer(&self, command: &[u8], answer: &[u8]) -> bool {
        let code = answer[0];
        // The radio answers a command once, or opens a stream with its first frame: an error
        // after that is another app's command refused.
        if code == RESP_ERR {
            return !self.streaming;
        }
        // The end of another app's contact list, before this one's starts.
        if command[0] == CMD_GET_CONTACTS && !self.streaming && code != RESP_CONTACTS_START {
            return false;
        }
        // An answer this core does not know is still an answer, as the page takes it;
        // `RESP_MCRS` is known and must match `CMD_MCRS` and its subcommand byte.
        (code > RESP_LAST && code != RESP_MCRS) || takes(command, answer)
    }

    fn finish(&mut self) {
        self.streaming = false;
        self.in_flight = None;
        self.flight = self.flight.wrapping_add(1);
        self.pump();
    }

    fn arm(&mut self, command: &Command) {
        self.flight = self.flight.wrapping_add(1);
        let (millis, _) = patience(&command.frame);
        self.out.push(Effect::Wait {
            timer: Timer::Command {
                flight: self.flight,
            },
            millis,
        });
    }
}

/// How long a command may wait for its answer (ms), and whether the radio answers it at all.
pub fn patience(frame: &[u8]) -> (i64, bool) {
    match frame.first() {
        Some(&CMD_REBOOT) => (1500, true),
        Some(&CMD_FACTORY_RESET) => (3000, true),
        // About this radio (no key after the code and three zeros): only a push answers it.
        Some(&CMD_SEND_TELEMETRY_REQ) if frame.len() <= 4 => (300, true),
        Some(&CMD_GET_CONTACTS) => (20000, false),
        // Some firmware writes its whole contacts file to flash before it answers these; an
        // answer after the wait would go to the next command (#78). The page waits as long.
        Some(&CMD_ADD_UPDATE_CONTACT | &CMD_RESET_PATH | &CMD_REMOVE_CONTACT) => (30000, false),
        _ => (8000, false),
    }
}

fn tracked_text(command: &[u8]) -> Option<&[u8]> {
    if !command.starts_with(&[CMD_MCRS, SUB_TX_QUEUE_SEND]) {
        return None;
    }
    match command.get(6..)? {
        text @ [CMD_SEND_TXT_MSG | CMD_SEND_CHANNEL_TXT_MSG, TXT_TYPE_PLAIN, ..] => Some(text),
        _ => None,
    }
}

fn queue_poll(command: &[u8]) -> bool {
    // Older four-byte mailbox probes use this subcode too.
    command.len() == 8 && command.starts_with(&[CMD_MCRS, SUB_TX_QUEUE, 1, 0])
}

/// Whether a command takes an answer other than an error, as `expect` and `accepts` in
/// `client.ts` have it: one of the kinds it is answered with, and where the answer names what
/// it is about, what the command asked, so that another app's read of slot 3 does not pass for
/// a client's read of slot 1. A command not listed takes any.
pub fn takes(command: &[u8], answer: &[u8]) -> bool {
    if queue_poll(command) {
        return answer.len() == 9 && answer.starts_with(command);
    }
    // Tracked sends reply with the inner command's SENT/OK, not an MCRS frame.
    let command = tracked_text(command).unwrap_or(command);
    let code = answer[0];
    let kinds: &[u8] = match command[0] {
        CMD_GET_CHANNEL => return code == RESP_CHANNEL_INFO && command.get(1) == answer.get(1),
        CMD_GET_CONTACT_BY_KEY => {
            return code == RESP_CONTACT && command.get(1..33) == answer.get(1..33)
        }
        CMD_GET_STATS => return code == RESP_STATS && command.get(1) == answer.get(1),
        CMD_APP_START => &[RESP_SELF_INFO],
        CMD_DEVICE_QUERY => &[RESP_DEVICE_INFO],
        CMD_GET_CONTACTS => &[RESP_CONTACTS_START, RESP_CONTACT, RESP_END_OF_CONTACTS],
        CMD_SYNC_NEXT_MESSAGE => &[
            RESP_CONTACT_MSG_RECV,
            RESP_CHANNEL_MSG_RECV,
            RESP_CONTACT_MSG_RECV_V3,
            RESP_CHANNEL_MSG_RECV_V3,
            RESP_CHANNEL_DATA_RECV,
            RESP_NO_MORE_MESSAGES,
        ],
        CMD_GET_DEVICE_TIME => &[RESP_CURR_TIME],
        CMD_EXPORT_CONTACT => &[RESP_EXPORT_CONTACT],
        CMD_GET_BATT_AND_STORAGE => &[RESP_BATT_AND_STORAGE],
        CMD_GET_TUNING_PARAMS => &[RESP_TUNING_PARAMS],
        CMD_GET_CUSTOM_VARS => &[RESP_CUSTOM_VARS],
        CMD_GET_ADVERT_PATH => &[RESP_ADVERT_PATH],
        CMD_GET_AUTO_ADD_CONFIG => &[RESP_AUTO_ADD_CONFIG],
        CMD_GET_ALLOWED_REPEAT_FREQ => &[RESP_ALLOWED_REPEAT_FREQ],
        CMD_GET_DEFAULT_FLOOD_SCOPE => &[RESP_DEFAULT_FLOOD_SCOPE],
        CMD_RUN_CLI_COMMAND => &[RESP_CLI_REPLY],
        CMD_MCRS => return code == RESP_MCRS && command.get(1) == answer.get(1),
        CMD_EXPORT_PRIVATE_KEY => &[RESP_PRIVATE_KEY, RESP_DISABLED],
        CMD_IMPORT_PRIVATE_KEY => &[RESP_OK, RESP_DISABLED],
        CMD_SIGN_START => &[RESP_SIGN_START],
        CMD_SIGN_FINISH => &[RESP_SIGNATURE],
        CMD_SEND_TXT_MSG
        | CMD_SEND_LOGIN
        | CMD_SEND_STATUS_REQ
        | CMD_SEND_TELEMETRY_REQ
        | CMD_SEND_BINARY_REQ
        | CMD_SEND_ANON_REQ
        | CMD_SEND_TRACE_PATH
        | CMD_SEND_PATH_DISCOVERY_REQ => &[RESP_SENT],
        CMD_SEND_CHANNEL_TXT_MSG
        | CMD_SET_DEVICE_TIME
        | CMD_SEND_SELF_ADVERT
        | CMD_SET_ADVERT_NAME
        | CMD_ADD_UPDATE_CONTACT
        | CMD_SET_RADIO_PARAMS
        | CMD_SET_RADIO_TX_POWER
        | CMD_RESET_PATH
        | CMD_SET_ADVERT_LAT_LON
        | CMD_REMOVE_CONTACT
        | CMD_SHARE_CONTACT
        | CMD_IMPORT_CONTACT
        | CMD_SET_TUNING_PARAMS
        | CMD_SEND_RAW_DATA
        | CMD_HAS_CONNECTION
        | CMD_LOGOUT
        | CMD_SET_CHANNEL
        | CMD_SET_DEVICE_PIN
        | CMD_SET_OTHER_PARAMS
        | CMD_SET_CUSTOM_VAR
        | CMD_SET_FLOOD_SCOPE_KEY
        | CMD_SEND_CONTROL_DATA
        | CMD_SET_AUTO_ADD_CONFIG
        | CMD_SET_PATH_HASH_MODE
        | CMD_SEND_CHANNEL_DATA
        | CMD_SET_DEFAULT_FLOOD_SCOPE
        | CMD_SIGN_DATA => &[RESP_OK],
        _ => return true,
    };
    kinds.contains(&code)
}

/// Whether `answer` is a command's last frame: an error always is, and so is any
/// single answer; only the contact list comes as a stream.
pub fn is_complete(command: &[u8], answer: u8) -> bool {
    if answer == RESP_ERR {
        return true;
    }
    if command[0] == CMD_GET_CONTACTS {
        return answer == RESP_END_OF_CONTACTS;
    }
    true
}

/// The same checks as `RelayMuxCheck.java` and the iOS app's `tests/relay-mux/main.swift`.
#[cfg(test)]
mod tests {
    use super::*;
    use Client::{Computer, Page};

    const SYNC: &[u8] = &[10];
    const NO_MORE: &[u8] = &[10];
    const OK: &[u8] = &[0];
    const MESSAGE: &[u8] = &[16, 1, 2, 3];

    /// A mux with what it did split out, and its timers run by hand.
    struct Rig {
        mux: Mux,
        radio: Vec<Vec<u8>>,
        page: Vec<Vec<u8>>,
        computer: Vec<Vec<u8>>,
        written: Vec<i64>,
        timers: Vec<i32>,
    }

    impl Rig {
        fn new() -> Self {
            Rig::with(Vec::new())
        }

        fn with(saved: Vec<(Client, Vec<Vec<u8>>)>) -> Self {
            Rig {
                mux: Mux::new(saved),
                radio: vec![],
                page: vec![],
                computer: vec![],
                written: vec![],
                timers: vec![],
            }
        }

        /// Moves what the mux did into the lists.
        fn run(&mut self) -> &mut Self {
            let (effects, _) = self.mux.take();
            for effect in effects {
                match effect {
                    Effect::ToRadio { frame } => self.radio.push(frame),
                    Effect::ToClient {
                        client: Page,
                        frame,
                    } => self.page.push(frame),
                    Effect::ToClient {
                        client: Computer,
                        frame,
                    } => self.computer.push(frame),
                    Effect::Written { write } => self.written.push(write),
                    Effect::Wait {
                        timer: Timer::Command { flight },
                        ..
                    } => self.timers.push(flight),
                    _ => {}
                }
            }
            self
        }

        fn attach(&mut self, c: Client) -> &mut Self {
            self.mux.attach(c);
            self.run()
        }

        fn up(&mut self) -> &mut Self {
            self.mux.radio_up();
            self.run()
        }

        fn radio_says(&mut self, frame: &[u8]) -> &mut Self {
            self.mux.from_radio(frame);
            self.run()
        }

        fn client_says(&mut self, c: Client, frame: &[u8]) -> &mut Self {
            self.mux.from_client(c, frame.to_vec(), None);
            self.run()
        }

        /// Fires every timer set so far.
        fn timeout(&mut self) -> &mut Self {
            for flight in std::mem::take(&mut self.timers) {
                self.mux.timeout(flight);
            }
            self.run()
        }

        fn clear(&mut self) -> &mut Self {
            self.radio.clear();
            self.page.clear();
            self.computer.clear();
            self
        }
    }

    fn v(frames: &[&[u8]]) -> Vec<Vec<u8>> {
        frames.iter().map(|f| f.to_vec()).collect()
    }

    #[test]
    fn up_with_an_empty_queue_reads_it_once_and_forwards_nothing() {
        let mut rig = Rig::new();
        rig.attach(Page).up();
        assert_eq!(rig.radio, v(&[SYNC]), "reads the radio's queue on start");
        rig.radio_says(NO_MORE);
        assert!(rig.page.is_empty(), "the relay's own answer goes to nobody");
    }

    #[test]
    fn commands_go_one_at_a_time_and_each_answer_to_its_sender() {
        let mut rig = Rig::new();
        rig.attach(Page)
            .attach(Computer)
            .up()
            .radio_says(NO_MORE)
            .clear();
        rig.client_says(Page, &[22, 3]).client_says(Computer, &[5]);
        assert_eq!(rig.radio, v(&[&[22, 3]]), "only the first command goes out");
        rig.radio_says(&[13, 9]);
        assert_eq!(rig.page, v(&[&[13, 9]]), "the answer goes to the page");
        assert!(rig.computer.is_empty(), "not to the computer");
        assert_eq!(
            rig.radio,
            v(&[&[22, 3], &[5]]),
            "then the computer's command goes out"
        );
        rig.radio_says(&[9, 1, 2, 3, 4]);
        assert_eq!(
            rig.computer,
            v(&[&[9, 1, 2, 3, 4]]),
            "its answer goes to the computer"
        );
    }

    #[test]
    fn a_signature_goes_to_the_page_that_asked_for_it() {
        let mut rig = Rig::new();
        rig.attach(Page)
            .attach(Computer)
            .up()
            .radio_says(NO_MORE)
            .clear();
        rig.client_says(Page, &[CMD_SIGN_START]);
        rig.radio_says(&[RESP_SIGN_START, 0, 0, 32, 0, 0]);
        rig.client_says(Page, &[CMD_SIGN_DATA, 7, 7]);
        rig.radio_says(OK);
        rig.client_says(Page, &[CMD_SIGN_FINISH]);
        assert!(!takes(&[CMD_SIGN_FINISH], OK), "an ok is not the signature");
        rig.radio_says(&[RESP_SIGNATURE, 1, 2, 3]);
        assert_eq!(
            rig.page,
            v(&[
                &[RESP_SIGN_START, 0, 0, 32, 0, 0],
                OK,
                &[RESP_SIGNATURE, 1, 2, 3]
            ])
        );
        assert!(rig.computer.is_empty());
    }

    #[test]
    fn another_apps_read_of_another_channel_slot_is_not_the_answer() {
        let mut rig = Rig::new();
        rig.attach(Page)
            .attach(Computer)
            .up()
            .radio_says(NO_MORE)
            .clear();
        rig.client_says(Page, &[CMD_GET_CHANNEL, 1])
            .client_says(Computer, &[5]);
        // The app on the radio's other link read slot 0 just then, and the time.
        rig.radio_says(&[RESP_CHANNEL_INFO, 0, b'P'])
            .radio_says(&[RESP_CURR_TIME, 1, 2, 3, 4]);
        assert_eq!(rig.radio.len(), 1, "the page's read still waits");
        rig.radio_says(&[RESP_CHANNEL_INFO, 1, b'#']);
        assert_eq!(
            rig.page,
            v(&[
                &[RESP_CHANNEL_INFO, 0, b'P'],
                &[RESP_CURR_TIME, 1, 2, 3, 4],
                &[RESP_CHANNEL_INFO, 1, b'#']
            ]),
            "the page sees the other app's answers, as it would on a link of its own"
        );
        assert_eq!(
            rig.computer,
            v(&[&[RESP_CHANNEL_INFO, 0, b'P'], &[RESP_CURR_TIME, 1, 2, 3, 4]]),
            "and so does the computer, but not the page's own answer"
        );
        assert_eq!(
            rig.radio,
            v(&[&[CMD_GET_CHANNEL, 1], &[5]]),
            "then the computer's command goes out"
        );
    }

    #[test]
    fn another_apps_contact_list_does_not_end_a_clients() {
        let mut rig = Rig::new();
        rig.attach(Page)
            .attach(Computer)
            .up()
            .radio_says(NO_MORE)
            .clear();
        rig.client_says(Page, &[CMD_GET_CONTACTS])
            .client_says(Computer, &[5]);
        // The end of the other app's list, read just before.
        rig.radio_says(&[RESP_END_OF_CONTACTS, 1, 0, 0, 0]);
        assert_eq!(rig.radio.len(), 1, "the page's list has not begun");
        rig.radio_says(&[RESP_CONTACTS_START, 1, 0, 0, 0])
            .radio_says(&[RESP_CONTACT, 7]);
        // The other app asks for the list too, and the radio refuses it.
        rig.radio_says(&[RESP_ERR, 4]);
        assert_eq!(rig.radio.len(), 1, "the page's list goes on");
        rig.radio_says(&[RESP_END_OF_CONTACTS, 9, 0, 0, 0]);
        assert_eq!(rig.page.len(), 5, "every frame reaches the page");
        assert_eq!(
            rig.radio,
            v(&[&[CMD_GET_CONTACTS], &[5]]),
            "the list is done at its end"
        );
    }

    #[test]
    fn a_client_refused_the_contact_list_hears_the_other_apps_end() {
        let mut rig = Rig::new();
        rig.attach(Page).up().radio_says(NO_MORE).clear();
        // The other app's list is coming out, so the radio refuses the page's.
        rig.client_says(Page, &[CMD_GET_CONTACTS])
            .radio_says(&[RESP_ERR, 4])
            .radio_says(&[RESP_CONTACT, 7])
            .radio_says(&[RESP_END_OF_CONTACTS, 9, 0, 0, 0]);
        assert_eq!(
            rig.page,
            v(&[
                &[RESP_ERR, 4],
                &[RESP_CONTACT, 7],
                &[RESP_END_OF_CONTACTS, 9, 0, 0, 0]
            ]),
            "with nothing in flight, the rest of the other app's list still reaches the page"
        );
    }

    #[test]
    fn another_app_starting_cuts_a_clients_contact_list_short() {
        let mut rig = Rig::new();
        rig.attach(Page)
            .attach(Computer)
            .up()
            .radio_says(NO_MORE)
            .clear();
        rig.client_says(Page, &[CMD_GET_CONTACTS])
            .client_says(Computer, &[5]);
        rig.radio_says(&[RESP_CONTACTS_START, 1, 0, 0, 0])
            .radio_says(&[RESP_SELF_INFO, 1]);
        assert_eq!(
            rig.radio,
            v(&[&[CMD_GET_CONTACTS], &[5]]),
            "nothing more of the list comes, so the next command goes out"
        );
        assert_eq!(rig.page.len(), 2);
    }

    #[test]
    fn the_contact_list_is_a_stream() {
        let mut rig = Rig::new();
        rig.attach(Page)
            .attach(Computer)
            .up()
            .radio_says(NO_MORE)
            .clear();
        rig.client_says(Computer, &[4]).client_says(Page, &[20]);
        rig.radio_says(&[2, 2, 0, 0, 0]).radio_says(&[3, 0xaa]);
        assert_eq!(rig.radio, v(&[&[4]]), "waits while contacts arrive");
        rig.radio_says(&[3, 0xbb]).radio_says(&[4, 0, 0, 0, 0]);
        assert_eq!(rig.computer.len(), 4, "the computer gets the whole stream");
        assert_eq!(
            rig.radio,
            v(&[&[4], &[20]]),
            "the page's command goes after the end"
        );
    }

    #[test]
    fn an_error_ends_a_stream_too() {
        let mut rig = Rig::new();
        rig.attach(Computer).up().radio_says(NO_MORE).clear();
        rig.client_says(Computer, &[4])
            .client_says(Computer, &[5])
            .radio_says(&[1, 2]);
        assert_eq!(rig.radio, v(&[&[4], &[5]]), "an error is a whole answer");
    }

    #[test]
    fn pushes_go_to_both_and_message_waiting_to_neither() {
        let mut rig = Rig::new();
        rig.attach(Page)
            .attach(Computer)
            .up()
            .radio_says(NO_MORE)
            .clear();
        rig.radio_says(&[0x82, 1, 2, 3, 4]);
        assert_eq!(
            rig.page,
            v(&[&[0x82, 1, 2, 3, 4]]),
            "a push reaches the page"
        );
        assert_eq!(rig.computer, v(&[&[0x82, 1, 2, 3, 4]]), "and the computer");
        rig.radio_says(&[0x83]);
        assert_eq!(
            rig.radio,
            v(&[SYNC]),
            "message waiting makes the relay read the queue"
        );
        assert!(
            !rig.page.contains(&vec![0x83]),
            "and is not passed on as it is"
        );
    }

    #[test]
    fn a_message_lands_in_both_inboxes_and_each_reads_its_own_copy() {
        let mut rig = Rig::new();
        rig.attach(Page).attach(Computer).up().radio_says(MESSAGE);
        assert_eq!(rig.page, v(&[&[0x83]]), "the page is told a message waits");
        assert_eq!(rig.computer, v(&[&[0x83]]), "and so is the computer");
        assert_eq!(rig.radio, v(&[SYNC, SYNC]), "the relay reads on");
        rig.radio_says(NO_MORE).clear();
        rig.client_says(Page, SYNC);
        assert_eq!(rig.page, v(&[MESSAGE]), "the page reads its copy");
        rig.client_says(Page, SYNC);
        assert_eq!(rig.page, v(&[MESSAGE, NO_MORE]), "then nothing more");
        rig.client_says(Computer, SYNC);
        assert_eq!(
            rig.computer,
            v(&[MESSAGE]),
            "the computer still has its copy"
        );
        assert!(rig.radio.is_empty(), "none of that asks the radio");
    }

    const KEEP: &[u8] = &[PEER, PEER_KEEP];
    const OTHER: &[u8] = &[16, 4, 5, 6];

    fn saved(n: u32) -> Vec<u8> {
        [&[PEER, PEER_SAVED][..], &n.to_le_bytes()].concat()
    }

    #[test]
    fn a_message_a_page_took_and_did_not_save_comes_again_when_it_comes_back() {
        let mut rig = Rig::new();
        rig.attach(Page).client_says(Page, KEEP).up();
        rig.radio_says(MESSAGE)
            .radio_says(OTHER)
            .radio_says(NO_MORE)
            .clear();
        rig.client_says(Page, SYNC).client_says(Page, SYNC);
        assert_eq!(rig.page, v(&[MESSAGE, OTHER]));
        assert!(rig.mux.inbox(Page).is_empty(), "both were taken");
        assert_eq!(
            rig.mux.kept(Page),
            v(&[MESSAGE, OTHER]),
            "and are kept, as saved, until the page says"
        );

        // It saved the first; then it went, and a new page came.
        rig.client_says(Page, &saved(1));
        assert_eq!(rig.mux.kept(Page), v(&[OTHER]));
        rig.mux.detach(Page);
        rig.attach(Page).clear();
        rig.client_says(Page, KEEP)
            .client_says(Page, SYNC)
            .client_says(Page, SYNC);
        assert_eq!(
            rig.page,
            v(&[OTHER, NO_MORE]),
            "the one not saved comes again"
        );
        rig.client_says(Page, &saved(1));
        assert!(rig.mux.kept(Page).is_empty());
        assert!(
            rig.computer.is_empty() && rig.radio.is_empty(),
            "none of that goes elsewhere"
        );
    }

    #[test]
    fn a_page_that_connects_again_without_going_gets_again_what_it_did_not_save() {
        let mut rig = Rig::new();
        rig.attach(Page).client_says(Page, KEEP).up();
        rig.radio_says(MESSAGE).radio_says(NO_MORE).clear();
        rig.client_says(Page, SYNC);
        // A new connect says it keeps again: the count starts afresh, and what was not saved waits first.
        rig.clear().client_says(Page, KEEP);
        assert_eq!(rig.page, v(&[&[PUSH_MSG_WAITING]]));
        rig.radio_says(OTHER).radio_says(NO_MORE).clear();
        rig.client_says(Page, SYNC)
            .client_says(Page, SYNC)
            .client_says(Page, SYNC);
        assert_eq!(rig.page, v(&[MESSAGE, OTHER, NO_MORE]));
        rig.client_says(Page, &saved(2));
        assert!(rig.mux.kept(Page).is_empty());
    }

    const KEEP_ALL: &[u8] = &[PEER, PEER_KEEP, KEEP_MIRRORS];

    fn saved_both(n: u32, m: u32) -> Vec<u8> {
        [&[PEER, PEER_SAVED][..], &n.to_le_bytes(), &m.to_le_bytes()].concat()
    }

    /// The page's channel text, answered: the computer is told it as a mirror.
    fn page_sends(rig: &mut Rig, text: u8) -> Vec<u8> {
        let command = [3, 0, 0, 1, 2, 3, 4, text];
        rig.client_says(Page, &command).radio_says(OK);
        [&[PUSH_MIRROR, command.len() as u8][..], &command, OK].concat()
    }

    #[test]
    fn a_mirror_told_to_a_computer_that_went_before_it_saved_comes_again() {
        let mut rig = Rig::new();
        rig.attach(Page).attach(Computer).up().radio_says(NO_MORE);
        rig.client_says(Computer, KEEP_ALL).clear();
        let first = page_sends(&mut rig, 104);
        let second = page_sends(&mut rig, 105);
        assert_eq!(rig.computer, vec![first.clone(), second.clone()]);
        assert_eq!(
            rig.mux.kept(Computer),
            vec![first.clone(), second.clone()],
            "both kept until the computer says"
        );
        // It saved the first; then its link dropped with the second on it.
        rig.client_says(Computer, &saved_both(0, 1));
        assert_eq!(rig.mux.kept(Computer), vec![second.clone()]);
        rig.mux.detach(Computer);
        rig.attach(Computer).clear();
        rig.client_says(Computer, KEEP_ALL)
            .client_says(Computer, SYNC);
        assert_eq!(
            rig.computer,
            vec![second.clone(), NO_MORE.to_vec()],
            "the one not saved comes again, ahead of the next answer"
        );
        rig.client_says(Computer, &saved_both(0, 1));
        assert!(rig.mux.kept(Computer).is_empty());
    }

    #[test]
    fn messages_and_mirrors_are_let_go_each_by_their_own_count() {
        let mut rig = Rig::new();
        rig.attach(Page).attach(Computer).up().radio_says(NO_MORE);
        rig.client_says(Computer, KEEP_ALL);
        let mirror = page_sends(&mut rig, 104);
        rig.radio_says(MESSAGE).radio_says(NO_MORE).clear();
        rig.client_says(Computer, SYNC);
        assert_eq!(
            rig.mux.kept(Computer),
            vec![mirror.clone(), MESSAGE.to_vec()]
        );
        rig.client_says(Computer, &saved_both(1, 0));
        assert_eq!(
            rig.mux.kept(Computer),
            vec![mirror],
            "the message saved, the mirror not yet"
        );
        rig.client_says(Computer, &saved_both(1, 1));
        assert!(rig.mux.kept(Computer).is_empty());
    }

    #[test]
    fn mirrors_are_not_kept_for_an_app_that_does_not_count_them() {
        let mut rig = Rig::new();
        rig.attach(Page).attach(Computer).up().radio_says(NO_MORE);
        rig.client_says(Computer, KEEP).clear();
        page_sends(&mut rig, 104);
        assert_eq!(rig.computer.len(), 1, "told as before");
        assert!(rig.mux.kept(Computer).is_empty(), "and not kept");
        rig.client_says(Computer, &saved(0));
        assert!(rig.mux.kept(Computer).is_empty());
    }

    #[test]
    fn a_page_that_does_not_say_it_keeps_takes_as_before() {
        let mut rig = Rig::new();
        rig.attach(Page)
            .up()
            .radio_says(MESSAGE)
            .radio_says(NO_MORE)
            .clear();
        rig.client_says(Page, SYNC);
        assert_eq!(rig.page, v(&[MESSAGE]));
        assert!(rig.mux.kept(Page).is_empty(), "nothing is kept for it");
        rig.mux.detach(Page);
        rig.attach(Page).clear().client_says(Page, SYNC);
        assert_eq!(rig.page, v(&[NO_MORE]));
    }

    #[test]
    fn messages_not_yet_saved_are_kept_over_a_restart() {
        let mut rig = Rig::new();
        rig.attach(Page).client_says(Page, KEEP).up();
        rig.radio_says(MESSAGE)
            .radio_says(NO_MORE)
            .client_says(Page, SYNC);
        // The app stops before the page saved: what the owner saves holds the message.
        let mut again = Rig::with(vec![(Page, rig.mux.kept(Page))]);
        again.attach(Page).client_says(Page, SYNC);
        assert_eq!(again.page, v(&[&[PUSH_MSG_WAITING], MESSAGE]));
    }

    #[test]
    fn a_client_away_keeps_its_copies_and_is_told_when_it_comes_back() {
        let mut rig = Rig::new();
        rig.attach(Page)
            .up()
            .radio_says(MESSAGE)
            .radio_says(NO_MORE);
        assert!(
            rig.computer.is_empty(),
            "an absent computer is told nothing"
        );
        rig.attach(Computer);
        assert_eq!(rig.computer, v(&[&[0x83]]), "and is told when it attaches");
        let saved = Client::ALL
            .iter()
            .map(|&c| (c, rig.mux.inbox(c).to_vec()))
            .collect();
        let mut again = Rig::with(saved);
        again.attach(Computer);
        assert_eq!(
            again.computer,
            v(&[&[0x83]]),
            "the inboxes survive a restart"
        );
    }

    #[test]
    fn message_waiting_during_a_read_makes_one_more_pass() {
        let mut rig = Rig::new();
        rig.up().radio_says(&[0x83]).radio_says(NO_MORE);
        assert_eq!(
            rig.radio,
            v(&[SYNC, SYNC]),
            "reads again after a push mid-read"
        );
        rig.radio_says(NO_MORE);
        assert_eq!(rig.radio.len(), 2, "and then stops");
    }

    #[test]
    fn a_message_another_apps_read_brings_is_kept() {
        let mut rig = Rig::new();
        rig.attach(Page).up().radio_says(NO_MORE).clear();
        rig.radio_says(MESSAGE);
        assert_eq!(
            rig.mux.inbox(Page).to_vec(),
            v(&[MESSAGE]),
            "kept, though nothing here asked"
        );
        assert_eq!(rig.page, v(&[&[0x83]]), "the page is told a message waits");
        assert_eq!(rig.radio, v(&[SYNC]), "and the queue is read on");
    }

    #[test]
    fn a_message_while_a_clients_command_waits_is_not_its_answer() {
        let mut rig = Rig::new();
        rig.attach(Page).up().radio_says(NO_MORE).clear();
        rig.client_says(Page, &[22, 3])
            .radio_says(MESSAGE)
            .radio_says(NO_MORE);
        assert_eq!(
            rig.page,
            v(&[&[0x83]]),
            "neither the message nor the end of a read goes to the page as its answer"
        );
        assert_eq!(
            rig.radio,
            v(&[&[22, 3]]),
            "the command still waits for its own"
        );
        rig.radio_says(&[13, 9]);
        assert_eq!(rig.page, v(&[&[0x83], &[13, 9]]), "which goes to the page");
        assert_eq!(rig.radio, v(&[&[22, 3], SYNC]), "then the queue is read on");
        assert_eq!(rig.mux.inbox(Page).to_vec(), v(&[MESSAGE]));
    }

    #[test]
    fn a_late_answer_to_a_read_given_up_on_is_kept() {
        let mut rig = Rig::new();
        rig.attach(Page).up().timeout().clear();
        rig.radio_says(MESSAGE);
        assert_eq!(
            rig.mux.inbox(Page).to_vec(),
            v(&[MESSAGE]),
            "the message is not lost with the wait"
        );
        assert_eq!(rig.radio, v(&[SYNC]), "and the queue is read on");
    }

    #[test]
    fn a_command_never_answered_is_given_up_on() {
        let mut rig = Rig::new();
        rig.attach(Page).up().radio_says(NO_MORE).clear();
        rig.timers.clear();
        rig.client_says(Page, &[19]).client_says(Page, &[5]);
        assert!(patience(&[19]).0 < 2000, "a reboot is not waited on long");
        rig.timeout();
        assert_eq!(
            rig.radio,
            v(&[&[19], &[5]]),
            "the next command goes after the timeout"
        );
        rig.radio_says(&[9, 0, 0, 0, 0]);
        assert_eq!(rig.page, v(&[&[9, 0, 0, 0, 0]]), "and gets its answer");
    }

    #[test]
    fn a_stale_timer_does_nothing_to_the_next_command() {
        let mut rig = Rig::new();
        rig.attach(Page).up().radio_says(NO_MORE);
        rig.timers.clear();
        rig.clear();
        rig.client_says(Page, &[5]).radio_says(&[9, 0, 0, 0, 0]);
        rig.client_says(Page, &[20]).client_says(Page, &[22]);
        let first = rig.timers.remove(0);
        rig.mux.timeout(first);
        rig.run();
        assert_eq!(
            rig.radio,
            v(&[&[5], &[20]]),
            "the old command's timer leaves the new one waiting"
        );
    }

    #[test]
    fn commands_wait_while_the_radio_is_down() {
        let mut rig = Rig::new();
        rig.attach(Computer);
        rig.mux.from_client(Computer, vec![5], Some(7));
        rig.run();
        assert!(
            rig.radio.is_empty() && rig.written.is_empty(),
            "nothing goes before the radio is up"
        );
        rig.up();
        assert_eq!(rig.radio, v(&[&[5]]), "the command goes once it is up");
        assert_eq!(rig.written, vec![7], "and its sender hears it went");
        rig.radio_says(&[9, 0, 0, 0, 0]);
        assert_eq!(
            rig.radio,
            v(&[&[5], SYNC]),
            "then the relay reads the queue"
        );
        rig.radio_says(NO_MORE).client_says(Computer, &[20]).clear();
        rig.mux.radio_down();
        rig.radio_says(&[9, 0, 0, 0, 0]);
        assert!(
            rig.computer.is_empty(),
            "an answer after the drop belongs to nothing"
        );
    }

    #[test]
    fn a_detached_clients_waiting_commands_are_dropped() {
        let mut rig = Rig::new();
        rig.attach(Page)
            .attach(Computer)
            .up()
            .radio_says(NO_MORE)
            .clear();
        rig.client_says(Page, &[5])
            .client_says(Computer, &[20])
            .client_says(Page, &[22]);
        rig.mux.detach(Computer);
        rig.run().radio_says(&[9, 0, 0, 0, 0]);
        assert_eq!(
            rig.radio,
            v(&[&[5], &[22]]),
            "the computer's command never goes"
        );
    }

    #[test]
    fn a_text_one_sends_is_told_to_the_other() {
        let mut rig = Rig::new();
        rig.attach(Page)
            .attach(Computer)
            .up()
            .radio_says(NO_MORE)
            .clear();
        let dm: &[u8] = &[2, 0, 0, 1, 2, 3, 4, 9, 9, 9, 9, 9, 9, 104, 105];
        let sent: &[u8] = &[6, 0, 7, 7, 7, 7, 0xd0, 7, 0, 0];
        rig.client_says(Page, dm).radio_says(sent);
        assert_eq!(rig.page, v(&[sent]), "the sender gets the answer");
        assert_eq!(
            rig.computer,
            vec![[&[0xf0, dm.len() as u8][..], dm, sent].concat()],
            "the other gets the command and the answer"
        );
        rig.clear();
        let channel: &[u8] = &[3, 0, 1, 1, 2, 3, 4, 104, 105];
        rig.client_says(Computer, channel).radio_says(OK);
        assert_eq!(
            rig.page.first().map(|f| f[0]),
            Some(0xf0),
            "a channel text too, on OK"
        );
        rig.clear();
        let reaction: &[u8] = &[62, 0, 0xff, 0x0e, 0xff, 2, 1, 2, 3, 4, 5];
        rig.client_says(Computer, reaction).radio_says(OK);
        assert_eq!(
            rig.page,
            vec![[&[0xf0, reaction.len() as u8][..], reaction, OK].concat()],
            "and a channel datagram, which is how a reaction goes"
        );
        rig.clear();
        rig.client_says(Computer, channel).radio_says(&[1, 2]);
        assert!(rig.page.is_empty(), "not one the radio refused");
        rig.client_says(Computer, &[5]).radio_says(&[9, 0, 0, 0, 0]);
        assert!(rig.page.is_empty(), "nor any other command");
    }

    #[test]
    fn a_mirror_for_a_client_away_goes_ahead_of_its_next_message() {
        let mut rig = Rig::new();
        rig.attach(Page).up().radio_says(NO_MORE);
        rig.client_says(Page, &[3, 0, 0, 1, 2, 3, 4, 104])
            .radio_says(OK);
        rig.radio_says(&[0x83])
            .radio_says(MESSAGE)
            .radio_says(NO_MORE);
        rig.attach(Computer);
        assert_eq!(
            rig.computer,
            v(&[&[0x83]]),
            "the computer is told something waits"
        );
        rig.client_says(Computer, SYNC);
        assert_eq!(rig.computer.len(), 3);
        assert_eq!(rig.computer[1][0], 0xf0, "the mirror as a push");
        assert_eq!(rig.computer[2], MESSAGE, "then the message");
        rig.client_says(Computer, SYNC);
        assert_eq!(rig.computer.last().unwrap(), NO_MORE, "then nothing more");
    }

    #[test]
    fn only_mirrors_waiting_are_pushed_then_no_more() {
        let mut rig = Rig::new();
        rig.attach(Page).up().radio_says(NO_MORE);
        rig.client_says(Page, &[3, 0, 0, 1, 2, 3, 4, 104])
            .radio_says(OK);
        rig.attach(Computer).clear();
        rig.client_says(Computer, SYNC);
        assert_eq!(rig.computer.len(), 2);
        assert_eq!(rig.computer[0][0], 0xf0, "a mirror");
        assert_eq!(rig.computer[1], NO_MORE, "then no more");
    }

    #[test]
    fn a_command_that_saves_contacts_is_waited_on_longer() {
        for code in [9, 13, 15] {
            assert!(
                patience(&[code]).0 >= 30000,
                "command {code} rewrites the contacts file"
            );
        }
        assert_eq!(patience(&[27]).0, 8000, "a status request does not");
    }

    #[test]
    fn self_telemetry_is_answered_by_a_push_only() {
        assert!(
            patience(&[39, 0, 0, 0]).1,
            "self telemetry expects no answer"
        );
        assert!(
            !patience(&[39, 0, 0, 0, 1, 2, 3, 4, 5, 6]).1,
            "a contact's does"
        );
    }

    fn entry(key: &str, value: &[u8]) -> Vec<u8> {
        [
            &[PEER, PEER_ENTRY, key.len() as u8][..],
            key.as_bytes(),
            value,
        ]
        .concat()
    }

    #[test]
    fn each_app_hears_it_shares_the_radio_once_the_radio_says_who_it_is() {
        let mut rig = Rig::new();
        rig.attach(Page)
            .attach(Computer)
            .up()
            .radio_says(NO_MORE)
            .clear();
        let self_info: &[u8] = &[5, 1, 2, 3];
        rig.client_says(Computer, &[1, 0, 0, 0, 0, 0, 0, 0, 79])
            .radio_says(self_info);
        assert_eq!(
            rig.computer,
            v(&[self_info, &[PEER, PEER_HELLO, PEER_VERSION, 1]]),
            "the computer hears it is the computer"
        );
        assert!(rig.page.is_empty(), "the page hears nothing of it");
        rig.client_says(Page, &[1, 0, 0, 0, 0, 0, 0, 0, 79])
            .radio_says(self_info);
        assert_eq!(
            rig.page,
            v(&[self_info, &[PEER, PEER_HELLO, PEER_VERSION, 0]]),
            "the page hears it is the phone's own"
        );
        rig.clear();
        rig.client_says(Page, &[1, 0, 0, 0, 0, 0, 0, 0, 79])
            .radio_says(&[1, 1]);
        assert_eq!(rig.page, v(&[&[1, 1]]), "not after an error");
    }

    #[test]
    fn physical_receipt_follows_its_dispatch_but_local_receipts_are_standalone() {
        let mut rig = Rig::new();
        rig.attach(Page).up().radio_says(NO_MORE).clear();
        rig.mux.from_client(Page, vec![CMD_GET_CONTACTS], Some(120));
        let (effects, _) = rig.mux.take();
        assert!(matches!(
            effects.as_slice(),
            [
                Effect::ToRadio { .. },
                Effect::Written { write: 120 },
                Effect::Wait { .. }
            ]
        ));
        rig.mux.from_client(Page, SYNC.to_vec(), Some(121));
        let (local, _) = rig.mux.take();
        assert!(matches!(local.first(), Some(Effect::Written { write: 121 })));
        assert!(
            local
                .iter()
                .all(|effect| !matches!(effect, Effect::ToRadio { .. }))
        );
    }

    #[test]
    fn an_entry_goes_to_the_other_app_and_never_to_the_radio() {
        let mut rig = Rig::new();
        rig.attach(Page)
            .attach(Computer)
            .up()
            .radio_says(NO_MORE)
            .clear();
        let read = entry("r:ch:0", &[1, 2, 3, 4, 5, 6, 7, 8]);
        rig.mux.from_client(Page, read.clone(), Some(7));
        let (effects, events) = rig.mux.take();
        assert_eq!(
            events,
            vec![Event::Entry(Page, read.clone())],
            "the core hears of it"
        );
        assert_eq!(
            effects,
            vec![
                Effect::Written { write: 7 },
                Effect::ToClient {
                    client: Computer,
                    frame: read
                },
            ],
            "the write is done at once, and only the computer gets it"
        );
        rig.clear();
        rig.client_says(Computer, &[PEER, PEER_ENTRY, 9, 1]);
        assert!(
            rig.page.is_empty() && rig.radio.is_empty(),
            "one cut short goes nowhere"
        );
    }

    #[test]
    fn for_an_app_away_only_the_latest_entry_of_a_key_waits() {
        let mut rig = Rig::new();
        rig.attach(Page).up().radio_says(NO_MORE);
        rig.client_says(Page, &entry("r:ch:0", &[1]));
        rig.radio_says(&[0x83])
            .radio_says(MESSAGE)
            .radio_says(NO_MORE);
        rig.client_says(Page, &entry("s:theme", b"[1,\"amber\"]"))
            .client_says(Page, &entry("r:ch:0", &[2]));
        assert_eq!(
            rig.mux.inbox(Computer).to_vec(),
            vec![
                MESSAGE.to_vec(),
                entry("s:theme", b"[1,\"amber\"]"),
                entry("r:ch:0", &[2]),
            ],
            "the newer read mark stands for the older, after the message it may name"
        );
        rig.attach(Computer).clear();
        rig.client_says(Computer, SYNC);
        assert_eq!(rig.computer, v(&[MESSAGE]), "the message first");
        rig.client_says(Computer, SYNC);
        assert_eq!(
            rig.computer[1..],
            vec![
                entry("s:theme", b"[1,\"amber\"]"),
                entry("r:ch:0", &[2]),
                NO_MORE.to_vec(),
            ],
            "then the entries, as pushes"
        );
    }

    #[test]
    fn entries_waiting_do_not_crowd_out_messages() {
        let mut rig = Rig::new();
        rig.attach(Page).up();
        for i in 0..10 {
            rig.client_says(Page, &entry(&format!("r:c:{i}"), &[1]));
        }
        for i in 0..(INBOX_LIMIT + 2) {
            rig.radio_says(&[16, (i % 256) as u8, (i / 256) as u8]);
        }
        let inbox = rig.mux.inbox(Computer);
        assert_eq!(
            inbox.iter().filter(|f| entry_key(f).is_some()).count(),
            10,
            "every entry kept"
        );
        assert_eq!(
            inbox.len(),
            INBOX_LIMIT + 10,
            "and as many messages as ever"
        );
    }

    #[test]
    fn the_inbox_keeps_the_newest() {
        let mut rig = Rig::new();
        rig.up();
        for i in 0..(INBOX_LIMIT + 2) {
            rig.radio_says(&[16, (i % 256) as u8, (i / 256) as u8]);
        }
        assert_eq!(rig.mux.inbox(Page).len(), INBOX_LIMIT);
        assert_eq!(
            rig.mux.inbox(Page)[0],
            vec![16, 2, 0],
            "the oldest went first"
        );
    }

    #[test]
    fn mcrs_answers_match_only_their_own_command_and_subcommand() {
        assert!(takes(&[CMD_MCRS, 0], &[RESP_MCRS, 0, 1]));
        assert!(!takes(&[CMD_MCRS, 0], &[RESP_MCRS, 1, 1]));
        assert!(!takes(&[CMD_DEVICE_QUERY, 3], &[RESP_MCRS, 0, 1]));

        let mut rig = Rig::new();
        rig.attach(Page)
            .attach(Computer)
            .up()
            .radio_says(NO_MORE)
            .clear();
        rig.client_says(Page, &[CMD_MCRS, 0])
            .client_says(Computer, &[5]);
        assert_eq!(rig.radio, v(&[&[CMD_MCRS, 0]]));
        // A different subcommand from another app does not finish subcommand 0.
        rig.radio_says(&[RESP_MCRS, 1, 9]);
        assert_eq!(rig.radio.len(), 1, "subcommand 0 still waits");
        // The matching subcommand finishes the request and lets the queued command go.
        rig.radio_says(&[RESP_MCRS, 0, 1]);
        assert_eq!(rig.radio, v(&[&[CMD_MCRS, 0], &[5]]));
        assert_eq!(rig.page, v(&[&[RESP_MCRS, 1, 9], &[RESP_MCRS, 0, 1]]));
        assert_eq!(rig.computer, v(&[&[RESP_MCRS, 1, 9]]));
    }

    #[test]
    fn tracked_channel_releases_the_next_command_but_mirrors_only_after_tx() {
        let mut rig = Rig::new();
        rig.attach(Page).attach(Computer).up().radio_says(NO_MORE).clear();
        let text = [CMD_SEND_CHANNEL_TXT_MSG, TXT_TYPE_PLAIN, 0, 1, 2, 3, 4, b'a'];
        let send = [&[CMD_MCRS, SUB_TX_QUEUE_SEND, 9, 8, 7, 6][..], &text].concat();
        let poll = [CMD_MCRS, SUB_TX_QUEUE, 1, 0, 9, 8, 7, 6];
        let status = |state| [&poll[..], &[state]].concat();
        assert!(!takes(&send, &[RESP_SENT]));
        assert!(!takes(&send, &[RESP_MCRS, SUB_TX_QUEUE_SEND]));
        rig.client_says(Page, &send).client_says(Page, &poll).radio_says(OK);
        assert_eq!(rig.radio, v(&[&send, &poll]), "no command timeout");
        assert_eq!(rig.page, v(&[OK]));
        assert!(rig.computer.is_empty(), "admission is not TX");
        rig.radio_says(&status(TX_QUEUE_WAITING));
        assert!(rig.computer.is_empty());
        rig.client_says(Page, &poll).radio_says(&status(TX_QUEUE_SENT));
        let mirror = [&[PUSH_MIRROR, text.len() as u8][..], &text, OK].concat();
        assert_eq!(rig.computer, v(&[&mirror]), "legacy mirror with no envelope");
        rig.client_says(Page, &poll).radio_says(&status(TX_QUEUE_SENT));
        assert_eq!(rig.computer.len(), 1);
    }

    #[test]
    fn tracked_dm_mirrors_before_early_ack_and_only_once() {
        let mut rig = Rig::new();
        rig.attach(Page).attach(Computer).up().radio_says(NO_MORE).clear();
        let text = [CMD_SEND_TXT_MSG, TXT_TYPE_PLAIN, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, b'x'];
        let send = [&[CMD_MCRS, SUB_TX_QUEUE_SEND, 1, 2, 3, 4][..], &text].concat();
        let poll = [CMD_MCRS, SUB_TX_QUEUE, 1, 0, 1, 2, 3, 4];
        let sent = [RESP_SENT, 0, 10, 11, 12, 13, 0, 1, 0, 0];
        let mut ack = [PUSH_SEND_CONFIRMED, 9, 11, 12, 13, 8, 0, 0, 0];
        assert!(!takes(&send, OK));
        rig.client_says(Computer, &send).radio_says(&sent);
        assert!(rig.page.is_empty());
        assert_eq!(rig.computer, v(&[&sent]));
        rig.radio_says(&ack);
        assert_eq!(rig.page, v(&[&ack]), "unrelated ACK");
        ack[1] = 10;
        rig.clear().client_says(Computer, &poll).radio_says(&ack);
        let mirror = [&[PUSH_MIRROR, text.len() as u8][..], &text, &sent].concat();
        assert_eq!(rig.page, v(&[&mirror, &ack]));
        assert_eq!(rig.computer, v(&[&ack]));
        rig.radio_says(&[&poll[..], &[TX_QUEUE_SENT]].concat());
        assert_eq!(rig.page.len(), 2);
    }

    #[test]
    fn tracked_dm_never_uses_an_empty_or_ambiguous_ack_for_a_mirror() {
        let mut rig = Rig::new();
        rig.attach(Page).attach(Computer).up().radio_says(NO_MORE).clear();
        for (token, tag) in [(1, 0), (2, 11), (3, 11)] {
            let send = [
                CMD_MCRS, SUB_TX_QUEUE_SEND, token, 0, 0, 0,
                CMD_SEND_TXT_MSG, TXT_TYPE_PLAIN, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, token,
            ];
            rig.client_says(Page, &send)
                .radio_says(&[RESP_SENT, 0, tag, 0, 0, 0, 0, 1, 0, 0]);
        }
        for tag in [0, 11] {
            let ack = [PUSH_SEND_CONFIRMED, tag, 0, 0, 0, 8, 0, 0, 0];
            rig.clear().radio_says(&ack);
            assert_eq!(rig.computer, v(&[&ack]), "only the confirmation goes through");
        }
        rig.mux.radio_down();
        assert!(rig.mux.queued_mirrors.is_empty());
    }

    #[test]
    fn tracked_mirrors_ignore_other_tokens_and_drop_failed_sends() {
        use meshcore_protocol::mcrs::TX_QUEUE_EXPIRED;

        let mut rig = Rig::new();
        rig.attach(Page).up().radio_says(NO_MORE).clear();
        let send = [CMD_MCRS, SUB_TX_QUEUE_SEND, 1, 0, 0, 0, 3, 0, 0, 1, 2, 3, 4, b'x'];
        let poll = [CMD_MCRS, SUB_TX_QUEUE, 1, 0, 1, 0, 0, 0];
        let status = |token, state| [RESP_MCRS, SUB_TX_QUEUE, 1, 0, token, 0, 0, 0, state];
        assert!(!takes(&poll, &status(2, TX_QUEUE_SENT)));
        assert!(!takes(&poll, &poll));
        // The older four-byte mailbox command shares this subcode.
        assert!(takes(&poll[..4], &[RESP_MCRS, SUB_TX_QUEUE, 0]));
        rig.client_says(Page, &send).radio_says(OK).client_says(Page, &poll);
        rig.radio_says(&status(2, TX_QUEUE_SENT)).radio_says(&status(1, TX_QUEUE_EXPIRED));
        rig.client_says(Page, &poll).radio_says(&status(1, TX_QUEUE_SENT));
        assert!(rig.mux.kept(Computer).is_empty());
        rig.client_says(Page, &send).radio_says(&[RESP_ERR, ERR_TABLE_FULL]);
        rig.client_says(Page, &poll).radio_says(&status(1, TX_QUEUE_SENT));
        assert!(rig.mux.kept(Computer).is_empty());
        rig.client_says(Page, &send).radio_says(OK);
        rig.client_says(Page, &poll).radio_says(&status(1, TX_QUEUE_SENT));
        assert_eq!(rig.mux.kept(Computer).len(), 1, "kept for an offline peer");
    }

    #[test]
    fn companion_alert_focus_matches_mcep_subopcode_in_mux() {
        use meshcore_protocol::alerts::FOCUS_SUB;
        assert!(takes(&[CMD_MCRS, FOCUS_SUB], &[RESP_MCRS, FOCUS_SUB]));
        assert!(!takes(&[CMD_MCRS, FOCUS_SUB], &[RESP_MCRS, 0]));
    }

    #[test]
    fn set_channel_is_mirrored_to_the_other_client_when_accepted() {
        let mut rig = Rig::new();
        rig.attach(Page)
            .attach(Computer)
            .up()
            .radio_says(NO_MORE)
            .clear();

        let mut cmd = vec![CMD_SET_CHANNEL, 12];
        cmd.extend_from_slice(b"#test_test");
        cmd.resize(2 + 32, 0);
        cmd.extend_from_slice(&[0x42; 16]);
        let expected_mirror = [&[PUSH_MIRROR, cmd.len() as u8][..], &cmd, OK].concat();

        rig.client_says(Computer, &cmd).radio_says(OK);
        assert_eq!(rig.computer, vec![OK.to_vec()]);
        assert_eq!(
            rig.page,
            vec![expected_mirror],
            "phone learns about channel added by computer at once"
        );

        // A refused setChannel must not be mirrored.
        rig.clear();
        rig.client_says(Computer, &cmd).radio_says(&[RESP_ERR, 1]);
        assert!(rig.page.is_empty(), "error answers are never mirrored");
    }

    #[test]
    fn drain_retries_after_timeout_when_push_msg_waiting_arrived() {
        let mut rig = Rig::new();
        rig.attach(Page).up().radio_says(NO_MORE).clear();
        rig.timers.clear();

        // Radio signals PUSH_MSG_WAITING twice while the first CMD_SYNC_NEXT_MESSAGE is in flight.
        rig.radio_says(&[PUSH_MSG_WAITING]);
        rig.radio_says(&[PUSH_MSG_WAITING]);
        assert_eq!(rig.radio, v(&[SYNC]), "first read goes out");

        // First read times out -> mux must automatically retry CMD_SYNC_NEXT_MESSAGE (#158).
        rig.timeout();
        assert_eq!(
            rig.radio,
            v(&[SYNC, SYNC]),
            "drain retries after timeout instead of losing drain_again"
        );

        // Retry succeeds and delivers the queued message.
        rig.radio_says(MESSAGE);
        assert_eq!(rig.mux.inbox(Page).to_vec(), v(&[MESSAGE]));
        assert_eq!(rig.radio, v(&[SYNC, SYNC, SYNC]));
        rig.radio_says(NO_MORE);
    }

    #[test]
    fn drain_timeout_retries_are_bounded_and_reset_on_fresh_push() {
        let mut rig = Rig::new();
        rig.attach(Page).up().radio_says(NO_MORE).clear();
        rig.timers.clear();

        rig.radio_says(&[PUSH_MSG_WAITING]);
        assert_eq!(rig.radio.len(), 1);

        // Exhaust MAX_DRAIN_RETRIES timeouts; one extra timeout must not send another read.
        for expected in 2..=(usize::from(MAX_DRAIN_RETRIES) + 1) {
            rig.timeout();
            assert_eq!(rig.radio.len(), expected);
        }
        rig.timeout();
        assert_eq!(
            rig.radio.len(),
            usize::from(MAX_DRAIN_RETRIES) + 1,
            "retries stop after MAX_DRAIN_RETRIES"
        );

        // A fresh PUSH_MSG_WAITING later starts a fresh bounded retry cycle.
        rig.clear();
        rig.timers.clear();
        rig.radio_says(&[PUSH_MSG_WAITING]);
        assert_eq!(rig.radio, v(&[SYNC]));
        rig.timeout();
        assert_eq!(rig.radio, v(&[SYNC, SYNC]));
    }

    #[test]
    fn client_peer_data_sync_does_not_race_mux_peer_drain() {
        let mut rig = Rig::new();
        rig.attach(Page).up().radio_says(NO_MORE).clear();

        let sync_pd = [CMD_MCRS, MCRS_SUB_SYNC_PEER_DATA];
        let empty_pd = [RESP_MCRS, MCRS_SUB_SYNC_PEER_DATA];
        let push_pd = [PUSH_MCRS, MCRS_SUB_PEER_DATA_WAITING];
        let pkt = vec![
            RESP_MCRS,
            MCRS_SUB_SYNC_PEER_DATA,
            24,
            0xaa,
            0xbb,
            0xcc,
            0xdd,
            0xee,
            0xff,
            0xff,
            1,
            0,
            0,
            0,
            0x00,
            0x01,
            2,
            0x04,
            0x42,
        ];

        // Radio signals waiting peer data -> mux starts its own PeerQueue drain.
        rig.radio_says(&push_pd);
        assert_eq!(rig.radio, v(&[&sync_pd]));

        // Client also sends syncPeerData while PeerQueue is in flight and peer_inbox is empty.
        // Mux must answer empty locally rather than queueing a competing radio sync behind PeerQueue.
        rig.client_says(Page, &sync_pd);
        assert_eq!(rig.radio, v(&[&sync_pd]), "no competing radio sync queued");
        assert_eq!(rig.page, v(&[&empty_pd]));
        rig.clear();

        // Radio answers PeerQueue with a real packet -> mux keeps it, notifies Page, and continues drain.
        rig.radio_says(&pkt);
        assert_eq!(rig.page, v(&[&push_pd]));
        assert_eq!(rig.radio, v(&[&sync_pd]));
        rig.clear();

        // Page immediately pulls the packet out of mux.peer_inboxes while PeerQueue is still draining.
        rig.client_says(Page, &sync_pd);
        assert_eq!(rig.page, vec![pkt.clone()]);
        assert!(rig.radio.is_empty());

        // Page's follow-up sync sees empty peer_inbox while PeerQueue is in flight -> local empty reply.
        rig.clear();
        rig.client_says(Page, &sync_pd);
        assert_eq!(rig.page, v(&[&empty_pd]));
        assert!(rig.radio.is_empty());

        // PeerQueue finishes on radio empty reply.
        rig.radio_says(&empty_pd);
        assert!(!rig.mux.draining_peer);
    }

    #[test]
    fn meta_entries_use_their_own_bucket_and_never_crowd_out_settings_or_messages() {
        let mut rig = Rig::new();
        rig.attach(Page).up().radio_says(NO_MORE).clear();
        let setting = entry("s:theme", b"[1,\"nord\"]");
        let mark = entry("r:ch:0", &[1, 2, 3, 4, 5, 6, 7, 8]);
        rig.client_says(Page, &setting);
        rig.client_says(Page, &mark);
        rig.radio_says(MESSAGE);

        for i in 0..(INBOX_LIMIT + 5) {
            let key = format!("e:o:ch:0:{i:x}:1");
            rig.client_says(Page, &entry(&key, &[1, 24, 1, 0x79]));
        }

        let inbox = rig.mux.inbox(Computer);
        assert!(inbox.contains(&setting), "settings must survive echo flood");
        assert!(inbox.contains(&mark), "read marks must survive echo flood");
        assert!(inbox.contains(&MESSAGE.to_vec()), "messages must survive echo flood");
        assert_eq!(
            inbox.iter().filter(|f| is_meta_entry(f)).count(),
            INBOX_LIMIT,
            "meta bucket caps at INBOX_LIMIT"
        );
    }

    #[test]
    fn meta_entries_are_kept_until_saved_when_client_sets_keep_meta() {
        let mut rig = Rig::new();
        rig.attach(Page).up().radio_says(NO_MORE).clear();
        let echo_v1 = entry("e:o:ch:0:65000001:abcd", &[1, 20, 1, 0x79]);
        let echo_v2 = entry("e:o:ch:0:65000001:abcd", &[1, 20, 1, 0x79, 12, 1, 0x32]);
        let delivery = entry("d:c:010203040506:65000002:ef01", &[1, 5, 100, 0, 0, 0]);
        rig.client_says(Page, &echo_v1);
        rig.client_says(Page, &echo_v2);
        rig.client_says(Page, &delivery);
        // Coalesced by key in offline inbox: echo_v2 replaced echo_v1.
        assert_eq!(rig.mux.inbox(Computer), vec![echo_v2.clone(), delivery.clone()]);

        // Computer connects, advertises KEEP_MIRRORS | KEEP_META, reads inbox, then drops before saving.
        rig.attach(Computer).clear();
        rig.client_says(Computer, &[PEER, PEER_KEEP, KEEP_MIRRORS | KEEP_META]);
        rig.client_says(Computer, SYNC);
        assert_eq!(
            rig.computer,
            vec![echo_v2.clone(), delivery.clone(), NO_MORE.to_vec()]
        );
        assert!(rig.mux.inbox(Computer).is_empty());

        rig.mux.detach(Computer);
        rig.run().clear();
        assert_eq!(
            rig.mux.inbox(Computer),
            vec![echo_v2.clone(), delivery.clone()],
            "unsaved meta entries return to the inbox on disconnect"
        );

        // Reconnect, read again, and acknowledge with 14-byte PEER_SAVED(0, 0, 2).
        rig.attach(Computer).clear();
        rig.client_says(Computer, &[PEER, PEER_KEEP, KEEP_MIRRORS | KEEP_META]);
        rig.client_says(Computer, SYNC);
        let saved_meta = [
            &[PEER, PEER_SAVED][..],
            &0u32.to_le_bytes(),
            &0u32.to_le_bytes(),
            &2u32.to_le_bytes(),
        ]
        .concat();
        rig.client_says(Computer, &saved_meta);
        rig.mux.detach(Computer);
        rig.run();
        assert!(
            rig.mux.inbox(Computer).is_empty(),
            "acknowledged meta entries are dropped"
        );
    }
}
