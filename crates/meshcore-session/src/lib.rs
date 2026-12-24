//! Sans-IO MeshCore companion client and session state machine.
//!
//! No sockets, no threads, no system clock: the host drives the state machine
//! with incoming frames, write completions and timer expirations, and executes
//! the returned effects in order.

pub mod client;
pub mod peer_data_guard;
pub mod routing_engine;
pub mod session;

pub use client::{
    no_room, text_tag, AcceptRule, ClientConfig, ClientEffect, ClientError, FrameKind,
    MeshCoreClient, RequestId, RequestSpec,
};
pub use peer_data_guard::{
    peer_data_airtime_ms, PeerDataDeferReason, PeerDataDelayCheck, PeerDataGuard, PeerDataPolicy,
    PeerDataRouteStatus, PeerDataSendOptions, PeerDataSendResult, FALLBACK_AIRTIME_RADIO,
};
pub use routing_engine::{RoutingEngine, RoutingStats};
pub use session::{
    channel_conversation, contact_conversation, prefix_conversation, AccessEntryRecord,
    AccessListRecord, AdvertPathRecord, AirPacketRecord, AutoAddConfigRecord, BatteryInfo,
    BatterySampleRecord, ChannelRecord, ClockReading, ConsoleEntryRecord, ContactRecord,
    DiscoverHitRecord, KeptReadingsBackup, LoginRecord, McspPersistedState, McspSpoolerCursor,
    McspSyncStatus, MeshSession, MessageDirection,
    MessageEchoRecord, MessageRecord, MessageStatus, MetaSnapshot, NeighbourRecord,
    NodeMcrsRecord, NodeNeighboursMeta, NodeRawStatusRecord, NodeSettingRecord, NodeStatsRecord,
    OwnerInfoRecord, OwnStatsRecord, PathDiscoveryRecord, PeerDataDeliveryRecord,
    PeerDataPacketRecord, RadioWifiRecord, ReactionRecord, ReadingSampleRecord,
    RecordedFrameRecord, RegionSurveyEntry, RegionSurveySnapshot, RemoteJobRecord,
    RemovedContactRecord, ResyncProgressRecord, RoutePolicyRecord, RoutingConfigRecord,
    SelfInfoRecord, SensorSeriesRecord, SensorWatchRecord, SessionEffect, SessionSnapshot,
    SessionStatus, StatusSampleRecord, TelemetryRecord, TraceRecord, TuningParamsRecord,
    WhoHearsSnapshot,
};
