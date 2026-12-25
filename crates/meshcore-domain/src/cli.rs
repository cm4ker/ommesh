//! Shared MeshCore CLI command catalog, autocomplete, history stepping, and command preparation.
//!
//! Matched 1-to-1 with `apps/web/src/lib/cli.ts` (upstream `CommonCLI.cpp`, `simple_repeater`,
//! MeshCoreTel, companion `handleCommand`, and `ommesh-fw` MCEP / legacy `meshcore-rs` extensions).

use std::collections::HashSet;

use meshcore_protocol::mcrs::{
    has_feature, has_mcrs_cap, has_mcrs_version, McrsInfo, CAP_ADC_MULT, CAP_BLE_OTA, CAP_BUZZER,
    CAP_GPS, CAP_LED, CAP_MQTT, CAP_OTA, CAP_POWERSAVING, CAP_ROOM, CAP_SCREEN, CAP_TIME_SYNC,
    CAP_WIFI, CAP_WIFI_OTA, FEAT_ALERTS, FEAT_ALERT_PIEZO, FEAT_ALERT_REMINDER, FEAT_SPOOLER,
};
use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum CliGroup {
    Node,
    Updates,
    Advert,
    Where,
    Radio,
    Repeat,
    Access,
    Power,
    Net,
    Sensors,
}

pub const CLI_GROUPS: &[CliGroup] = &[
    CliGroup::Node,
    CliGroup::Updates,
    CliGroup::Advert,
    CliGroup::Where,
    CliGroup::Radio,
    CliGroup::Repeat,
    CliGroup::Access,
    CliGroup::Power,
    CliGroup::Net,
    CliGroup::Sensors,
];

pub fn cli_group_title_key(group: CliGroup) -> &'static str {
    match group {
        CliGroup::Node => "cli.group.node",
        CliGroup::Updates => "cli.group.updates",
        CliGroup::Advert => "cli.group.advert",
        CliGroup::Where => "cli.group.where",
        CliGroup::Radio => "cli.group.radio",
        CliGroup::Repeat => "cli.group.repeat",
        CliGroup::Access => "cli.group.access",
        CliGroup::Power => "cli.group.power",
        CliGroup::Net => "cli.group.net",
        CliGroup::Sensors => "cli.group.sensors",
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum CliTarget {
    Node,
    Radio,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CliCommand {
    pub text: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub arg: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub values: Option<Vec<String>>,
    pub about: String,
    pub group: CliGroup,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub mcrs: Option<u8>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub cap: Option<u32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub feat: Option<u8>,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CliContext {
    pub mcrs: Option<McrsInfo>,
    #[serde(default)]
    pub is_rs: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Suggestion {
    pub label: String,
    pub fill: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub about: Option<String>,
    /// i18n key for the argument hint (or already-translated hint in `console_assist`).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub hint: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Suggestions {
    pub chips: Vec<Suggestion>,
    /// i18n key for the argument hint (or already-translated hint in `console_assist`).
    pub hint: Option<String>,
    pub total: usize,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub enum ArrowKey {
    ArrowUp,
    ArrowDown,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConsoleAssistInput {
    pub draft: String,
    pub suggestions: Suggestions,
    pub focused: bool,
    pub recall: Option<usize>,
    pub picked: Option<usize>,
    pub dismissed: bool,
    pub dismissed_hint: Option<String>,
    pub limit: usize,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConsoleAssist {
    pub shown: Vec<Suggestion>,
    pub active_pick: Option<usize>,
    pub active_hint: Option<String>,
    pub show_list: bool,
    pub show_hint_bar: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HistoryWalk {
    pub index: Option<usize>,
    pub draft: String,
    pub saved: String,
}

struct SettingDef {
    key: &'static str,
    group: CliGroup,
    read: Option<&'static str>,
    write: Option<&'static str>,
    arg: Option<&'static str>,
    values: Option<&'static [&'static str]>,
    mcrs: Option<u8>,
    cap: Option<u32>,
    feat: Option<u8>,
}

struct PlainDef {
    text: &'static str,
    about: &'static str,
    group: CliGroup,
    arg: Option<&'static str>,
    values: Option<&'static [&'static str]>,
    mcrs: Option<u8>,
    cap: Option<u32>,
    feat: Option<u8>,
}

const ONOFF: &[&str] = &["on", "off"];
const ZERO_ONE: &[&str] = &["0", "1"];
const ZERO_ONE_TWO: &[&str] = &["0", "1", "2"];
const LOOP_DETECT_VALS: &[&str] = &["off", "minimal", "moderate", "strict"];
const FAN_VALS: &[&str] = &["auto", "on", "off", "timeout "];
const BRIDGE_SRC_VALS: &[&str] = &["rx", "tx"];
const WIFI_PS_VALS: &[&str] = &["none", "min", "max"];
const GPS_VALS: &[&str] = &["on", "off", "sync", "setloc", "advert", "diag"];
const GPS_ADVERT_VALS: &[&str] = &["none", "share", "prefs"];
const REGION_VALS: &[&str] = &[
    "load", "save", "home", "default", "get ", "put ", "remove ", "allowf ", "denyf ", "list ",
    "def ",
];
const REGION_LIST_VALS: &[&str] = &["allowed", "denied"];
const FW_AUTO_VALS: &[&str] = &["off", "download", "install"];
const FW_CHANNEL_VALS: &[&str] = &["stable", "dev"];
const AUTO_ONLY: &[&str] = &["auto"];
const TIME_SYNC_VALS: &[&str] = &["off", "listen", "auto"];
const SCREEN_VALS: &[&str] = &["auto", "manual", "off"];
const SCREEN_ACTION_VALS: &[&str] = &["wake", "next", "prev", "clear", "page "];
const SCREEN_HOME_NODE_VALS: &[&str] = &["home", "nodes", "stats", "radio", "power", "archive"];
const SCREEN_HOME_RADIO_VALS: &[&str] = &["home", "msgs", "nodes", "radio", "gps", "ota", "advert"];
const DEFAULT_ONLY: &[&str] = &["default"];
const OFF_ONLY: &[&str] = &["off"];
const OFF_DEFAULT: &[&str] = &["off", "default"];
const BLE_VALS: &[&str] = &["on", "off", "status", "diag", "log"];
const MAX_RESEND_VALS: &[&str] = &["0", "1", "2", "3"];
const WIFI_RATE_VALS: &[&str] = &["1", "6"];
const ALERT_LED_VALS: &[&str] = &["off", "stock", "ext"];
const ALERT_TONE_VALS: &[&str] = &["off", "single", "bridge"];
const ALERT_PATTERN_VALS: &[&str] = &["tiny", "two", "three"];
const SPOOLER_VALS: &[&str] = &["on", "off", "mode public", "mode acl"];

const fn s(
    key: &'static str,
    group: CliGroup,
    read: Option<&'static str>,
    write: Option<&'static str>,
    arg: Option<&'static str>,
    values: Option<&'static [&'static str]>,
    mcrs: Option<u8>,
    cap: Option<u32>,
) -> SettingDef {
    SettingDef {
        key,
        group,
        read,
        write,
        arg,
        values,
        mcrs,
        cap,
        feat: None,
    }
}

const fn sf(
    key: &'static str,
    group: CliGroup,
    read: Option<&'static str>,
    write: Option<&'static str>,
    arg: Option<&'static str>,
    values: Option<&'static [&'static str]>,
    mcrs: Option<u8>,
    cap: Option<u32>,
    feat: u8,
) -> SettingDef {
    SettingDef {
        key,
        group,
        read,
        write,
        arg,
        values,
        mcrs,
        cap,
        feat: Some(feat),
    }
}

const fn p(
    text: &'static str,
    about: &'static str,
    group: CliGroup,
    arg: Option<&'static str>,
    values: Option<&'static [&'static str]>,
    mcrs: Option<u8>,
    cap: Option<u32>,
) -> PlainDef {
    PlainDef {
        text,
        about,
        group,
        arg,
        values,
        mcrs,
        cap,
        feat: None,
    }
}

const fn pf(
    text: &'static str,
    about: &'static str,
    group: CliGroup,
    arg: Option<&'static str>,
    values: Option<&'static [&'static str]>,
    mcrs: Option<u8>,
    cap: Option<u32>,
    feat: u8,
) -> PlainDef {
    PlainDef {
        text,
        about,
        group,
        arg,
        values,
        mcrs,
        cap,
        feat: Some(feat),
    }
}

const SETTINGS: &[SettingDef] = &[
    // Radio and airtime.
    s("radio", CliGroup::Radio, Some("cli.about.radio"), Some("cli.about.radio.set"), Some("node.cli.radio"), None, None, None),
    s("freq", CliGroup::Radio, Some("cli.about.freq"), None, None, None, None, None),
    s("tx", CliGroup::Radio, Some("cli.about.tx"), Some("cli.about.tx.set"), Some("node.cli.dbm"), None, None, None),
    s("dutycycle", CliGroup::Radio, Some("cli.about.dutycycle"), Some("cli.about.dutycycle.set"), Some("node.cli.dutycycle"), None, None, None),
    s("af", CliGroup::Radio, Some("cli.about.af"), Some("cli.about.af.set"), Some("node.cli.af"), None, None, None),
    s("radio.rxgain", CliGroup::Radio, Some("cli.about.radio.rxgain"), Some("cli.about.radio.rxgain.set"), None, Some(ONOFF), None, None),
    s("int.thresh", CliGroup::Radio, Some("cli.about.int.thresh"), Some("cli.about.int.thresh.set"), Some("node.cli.intThresh"), None, None, None),
    s("agc.reset.interval", CliGroup::Radio, Some("cli.about.agc.reset.interval"), Some("cli.about.agc.reset.interval.set"), Some("node.cli.agcReset"), None, None, None),
    s("cad", CliGroup::Radio, Some("cli.about.cad"), Some("cli.about.cad.set"), None, Some(ONOFF), None, None),
    s("extra.sf", CliGroup::Radio, Some("cli.about.extra.sf"), Some("cli.about.extra.sf.set"), Some("node.cli.extraSf"), None, None, None),
    s("radio.fem.rxgain", CliGroup::Radio, Some("cli.about.radio.fem.rxgain"), Some("cli.about.radio.fem.rxgain.set"), None, Some(ONOFF), None, None),
    s("radio.fem.txgain", CliGroup::Radio, Some("cli.about.radio.fem.txgain"), Some("cli.about.radio.fem.txgain.set"), None, Some(ONOFF), None, None),
    s("path.hash.mode", CliGroup::Radio, Some("cli.about.path.hash.mode"), Some("cli.about.path.hash.mode.set"), Some("node.cli.pathHash"), Some(ZERO_ONE_TWO), None, None),
    // Repeating.
    s("repeat", CliGroup::Repeat, Some("cli.about.repeat"), Some("cli.about.repeat.set"), None, Some(ONOFF), None, None),
    s("flood.max", CliGroup::Repeat, Some("cli.about.flood.max"), Some("cli.about.flood.max.set"), Some("node.cli.hops"), None, None, None),
    s("flood.max.advert", CliGroup::Repeat, Some("cli.about.flood.max.advert"), Some("cli.about.flood.max.advert.set"), Some("node.cli.hops"), None, None, None),
    s("flood.max.unscoped", CliGroup::Repeat, Some("cli.about.flood.max.unscoped"), Some("cli.about.flood.max.unscoped.set"), Some("node.cli.hops"), None, None, None),
    s("loop.detect", CliGroup::Repeat, Some("cli.about.loop.detect"), Some("cli.about.loop.detect.set"), None, Some(LOOP_DETECT_VALS), None, None),
    s("txdelay", CliGroup::Repeat, Some("cli.about.txdelay"), Some("cli.about.txdelay.set"), Some("node.cli.txdelay"), None, None, None),
    s("direct.txdelay", CliGroup::Repeat, Some("cli.about.direct.txdelay"), Some("cli.about.direct.txdelay.set"), Some("node.cli.txdelay"), None, None, None),
    s("rxdelay", CliGroup::Repeat, Some("cli.about.rxdelay"), Some("cli.about.rxdelay.set"), Some("node.cli.rxdelay"), None, None, None),
    s("multi.acks", CliGroup::Repeat, Some("cli.about.multi.acks"), Some("cli.about.multi.acks.set"), None, Some(ZERO_ONE), None, None),
    // Adverts and identity.
    s("advert.interval", CliGroup::Where, Some("cli.about.advert.interval"), Some("cli.about.advert.interval.set"), Some("node.cli.advertInterval"), None, None, None),
    s("flood.advert.interval", CliGroup::Where, Some("cli.about.flood.advert.interval"), Some("cli.about.flood.advert.interval.set"), Some("node.cli.floodAdvertInterval"), None, None, None),
    s("name", CliGroup::Where, Some("cli.about.name"), Some("cli.about.name.set"), Some("node.cli.name"), None, None, None),
    s("lat", CliGroup::Where, Some("cli.about.lat"), Some("cli.about.lat.set"), Some("node.cli.degrees"), None, None, None),
    s("lon", CliGroup::Where, Some("cli.about.lon"), Some("cli.about.lon.set"), Some("node.cli.degrees"), None, None, None),
    s("owner.info", CliGroup::Where, Some("cli.about.owner.info"), Some("cli.about.owner.info.set"), Some("node.cli.ownerInfo"), None, None, None),
    s("public.key", CliGroup::Where, Some("cli.about.public.key"), None, None, None, None, None),
    s("role", CliGroup::Where, Some("cli.about.role"), None, None, None, None, None),
    // Access.
    s("prv.key", CliGroup::Access, None, Some("cli.about.prv.key.set"), Some("node.cli.privateKey"), None, None, None),
    s("guest.password", CliGroup::Access, Some("cli.about.guest.password"), Some("cli.about.guest.password.set"), Some("node.cli.guestPassword"), None, None, None),
    s("allow.read.only", CliGroup::Access, Some("cli.about.allow.read.only"), Some("cli.about.allow.read.only.set"), None, Some(ONOFF), None, None),
    // Power and board.
    s("adc.multiplier", CliGroup::Power, Some("cli.about.adc.multiplier"), Some("cli.about.adc.multiplier.set"), Some("node.cli.adcMultiplier"), None, None, None),
    s("bootloader.ver", CliGroup::Power, Some("cli.about.bootloader.ver"), None, None, None, None, None),
    s("pwrmgt.support", CliGroup::Power, Some("cli.about.pwrmgt.support"), None, None, None, None, None),
    s("pwrmgt.source", CliGroup::Power, Some("cli.about.pwrmgt.source"), None, None, None, None, None),
    s("pwrmgt.bootreason", CliGroup::Power, Some("cli.about.pwrmgt.bootreason"), None, None, None, None, None),
    s("pwrmgt.bootmv", CliGroup::Power, Some("cli.about.pwrmgt.bootmv"), None, None, None, None, None),
    s("fan", CliGroup::Power, Some("cli.about.fan"), Some("cli.about.fan.set"), None, Some(FAN_VALS), None, None),
    // Bridge builds.
    s("bridge.type", CliGroup::Net, Some("cli.about.bridge.type"), None, None, None, None, None),
    s("bridge.enabled", CliGroup::Net, Some("cli.about.bridge.enabled"), Some("cli.about.bridge.enabled.set"), None, Some(ONOFF), None, None),
    s("bridge.delay", CliGroup::Net, Some("cli.about.bridge.delay"), Some("cli.about.bridge.delay.set"), Some("node.cli.bridgeDelay"), None, None, None),
    s("bridge.source", CliGroup::Net, Some("cli.about.bridge.source"), Some("cli.about.bridge.source.set"), None, Some(BRIDGE_SRC_VALS), None, None),
    s("bridge.baud", CliGroup::Net, Some("cli.about.bridge.baud"), Some("cli.about.bridge.baud.set"), Some("node.cli.bridgeBaud"), None, None, None),
    s("bridge.channel", CliGroup::Net, Some("cli.about.bridge.channel"), Some("cli.about.bridge.channel.set"), Some("node.cli.bridgeChannel"), None, None, None),
    s("bridge.secret", CliGroup::Net, Some("cli.about.bridge.secret"), Some("cli.about.bridge.secret.set"), Some("node.cli.secret"), None, None, None),
    // MeshCoreTel.
    s("web", CliGroup::Net, Some("cli.about.web"), Some("cli.about.web.set"), None, Some(ONOFF), None, None),
    s("web.stats", CliGroup::Net, None, Some("cli.about.web.stats.set"), None, Some(ONOFF), None, None),
    s("web.status", CliGroup::Net, Some("cli.about.web.status"), None, None, None, None, None),
    s("web.stats.status", CliGroup::Net, Some("cli.about.web.stats.status"), None, None, None, None, None),
    s("wifi.ssid", CliGroup::Net, Some("cli.about.wifi.ssid"), Some("cli.about.wifi.ssid.set"), Some("node.cli.ssid"), None, None, None),
    s("wifi.pwd", CliGroup::Net, None, Some("cli.about.wifi.pwd.set"), Some("node.cli.password"), None, None, None),
    s("wifi.powersaving", CliGroup::Net, Some("cli.about.wifi.powersaving"), Some("cli.about.wifi.powersaving.set"), None, Some(WIFI_PS_VALS), None, None),
    s("wifi.status", CliGroup::Net, Some("cli.about.wifi.status"), None, None, None, None, None),
    s("mqtt.status", CliGroup::Net, None, Some("cli.about.mqtt.status.set"), None, Some(ONOFF), None, None),
    s("mqtt.statuscfg", CliGroup::Net, Some("cli.about.mqtt.statuscfg"), None, None, None, None, None),
    s("mqtt.client_version", CliGroup::Net, Some("cli.about.mqtt.client_version"), None, None, None, None, None),
    s("mqtt.iata", CliGroup::Net, Some("cli.about.mqtt.iata"), Some("cli.about.mqtt.iata.set"), Some("node.cli.iata"), None, None, None),
    s("mqtt.owner", CliGroup::Net, Some("cli.about.mqtt.owner"), Some("cli.about.mqtt.owner.set"), Some("node.cli.mqttOwner"), None, None, None),
    s("mqtt.email", CliGroup::Net, Some("cli.about.mqtt.email"), Some("cli.about.mqtt.email.set"), Some("node.cli.email"), None, None, None),
    s("mqtt.packets", CliGroup::Net, Some("cli.about.mqtt.packets"), Some("cli.about.mqtt.packets.set"), None, Some(ONOFF), None, None),
    s("mqtt.raw", CliGroup::Net, Some("cli.about.mqtt.raw"), Some("cli.about.mqtt.raw.set"), None, Some(ONOFF), None, None),
    s("mqtt.tx", CliGroup::Net, Some("cli.about.mqtt.tx"), Some("cli.about.mqtt.tx.set"), Some("node.cli.value"), None, None, None),
    s("mqtt.meshcoretel", CliGroup::Net, Some("cli.about.mqtt.meshcoretel"), Some("cli.about.mqtt.meshcoretel.set"), None, Some(ONOFF), None, None),
    s("mqtt.letsmesh-eu", CliGroup::Net, Some("cli.about.mqtt.letsmesh-eu"), Some("cli.about.mqtt.letsmesh-eu.set"), None, Some(ONOFF), None, None),
    s("mqtt.letsmesh-us", CliGroup::Net, Some("cli.about.mqtt.letsmesh-us"), Some("cli.about.mqtt.letsmesh-us.set"), None, Some(ONOFF), None, None),
];

const PLAIN: &[PlainDef] = &[
    p("ver", "cli.about.ver", CliGroup::Node, None, None, None, None),
    p("board", "cli.about.board", CliGroup::Node, None, None, None, None),
    p("memory", "cli.about.memory", CliGroup::Node, None, None, None, None),
    p("clock", "cli.about.clock", CliGroup::Node, None, None, None, None),
    p("clock sync", "cli.about.clockSync", CliGroup::Node, None, None, None, None),
    p("time ", "cli.about.time", CliGroup::Node, Some("node.cli.time"), None, None, None),
    p("power", "cli.about.power", CliGroup::Node, None, None, None, None),
    p("powersaving", "cli.about.powersaving", CliGroup::Node, None, None, None, None),
    p("powersaving ", "cli.about.powersaving.set", CliGroup::Node, None, Some(ONOFF), None, None),
    p("reboot", "cli.about.reboot", CliGroup::Node, None, None, None, None),
    p("clkreboot", "cli.about.clkreboot", CliGroup::Node, None, None, None, None),
    p("poweroff", "cli.about.poweroff", CliGroup::Node, None, None, None, None),
    p("shutdown", "cli.about.shutdown", CliGroup::Node, None, None, None, None),
    p("start ota", "cli.about.startOta", CliGroup::Node, None, None, None, None),
    p("log start", "cli.about.logStart", CliGroup::Node, None, None, None, None),
    p("log stop", "cli.about.logStop", CliGroup::Node, None, None, None, None),
    p("log erase", "cli.about.logErase", CliGroup::Node, None, None, None, None),
    p("clear stats", "cli.about.clearStats", CliGroup::Node, None, None, None, None),
    p("advert", "cli.about.advert", CliGroup::Advert, None, None, None, None),
    p("advert.zerohop", "cli.about.advertZeroHop", CliGroup::Advert, None, None, None, None),
    p("discover.neighbors", "cli.about.discoverNeighbors", CliGroup::Advert, None, None, None, None),
    p("neighbors", "cli.about.neighbors", CliGroup::Advert, None, None, None, None),
    p("neighbor.remove ", "cli.about.neighborRemove", CliGroup::Advert, Some("node.cli.publicKey"), None, None, None),
    p("gps", "cli.about.gps", CliGroup::Where, None, None, None, None),
    p("gps ", "cli.about.gps.set", CliGroup::Where, None, Some(GPS_VALS), None, None),
    p("gps advert ", "cli.about.gpsAdvert", CliGroup::Where, None, Some(GPS_ADVERT_VALS), None, None),
    p("region", "cli.about.region", CliGroup::Where, None, None, None, None),
    p("region ", "cli.about.region.set", CliGroup::Where, None, Some(REGION_VALS), None, None),
    p("region home ", "cli.about.regionHome", CliGroup::Where, Some("node.cli.region"), None, None, None),
    p("region default ", "cli.about.regionDefault", CliGroup::Where, Some("node.cli.regionDefault"), None, None, None),
    p("region get ", "cli.about.regionGet", CliGroup::Where, Some("node.cli.region"), None, None, None),
    p("region put ", "cli.about.regionPut", CliGroup::Where, Some("node.cli.regionPut"), None, None, None),
    p("region remove ", "cli.about.regionRemove", CliGroup::Where, Some("node.cli.region"), None, None, None),
    p("region allowf ", "cli.about.regionAllow", CliGroup::Where, Some("node.cli.region"), None, None, None),
    p("region denyf ", "cli.about.regionDeny", CliGroup::Where, Some("node.cli.region"), None, None, None),
    p("region list ", "cli.about.regionList", CliGroup::Where, None, Some(REGION_LIST_VALS), None, None),
    p("region def ", "cli.about.regionDef", CliGroup::Where, Some("node.cli.regionTree"), None, None, None),
    p("time.force ", "cli.about.timeForce", CliGroup::Where, Some("node.cli.epochSeconds"), None, None, None),
    p("tempradio ", "cli.about.tempradio", CliGroup::Power, Some("node.cli.tempradio"), None, None, None),
    p("password ", "cli.about.password", CliGroup::Access, Some("node.cli.newPassword"), None, None, None),
    p("setperm ", "cli.about.setperm", CliGroup::Access, Some("node.cli.setperm"), None, None, None),
    p("eth.status", "cli.about.ethStatus", CliGroup::Net, None, None, None, None),
    p("send mqtt.status", "cli.about.sendMqttStatus", CliGroup::Net, None, None, None, None),
    p("sensor list", "cli.about.sensorList", CliGroup::Sensors, None, None, None, None),
    p("sensor get ", "cli.about.sensorGet", CliGroup::Sensors, Some("node.cli.key"), None, None, None),
    p("sensor set ", "cli.about.sensorSet", CliGroup::Sensors, Some("node.cli.keyValue"), None, None, None),
];

const RADIO_SETTINGS: &[SettingDef] = &[
    s("radio", CliGroup::Radio, Some("cli.about.radio"), Some("cli.about.radio.set"), Some("node.cli.radio"), None, None, None),
    s("freq", CliGroup::Radio, Some("cli.about.freq"), None, None, None, None, None),
    s("tx", CliGroup::Radio, Some("cli.about.tx"), Some("cli.about.tx.set"), Some("node.cli.dbm"), None, None, None),
    s("dutycycle", CliGroup::Radio, Some("cli.about.dutycycle"), Some("cli.about.dutycycle.set"), Some("node.cli.dutycycle"), None, None, None),
    s("af", CliGroup::Radio, Some("cli.about.af"), Some("cli.about.af.set"), Some("node.cli.af"), None, None, None),
    s("radio.rxgain", CliGroup::Radio, Some("cli.about.radio.rxgain"), Some("cli.about.radio.rxgain.set"), None, Some(ONOFF), None, None),
    s("int.thresh", CliGroup::Radio, Some("cli.about.int.thresh"), Some("cli.about.int.thresh.set"), Some("node.cli.intThresh"), None, None, None),
    s("cad", CliGroup::Radio, Some("cli.about.cad"), Some("cli.about.cad.set"), None, Some(ONOFF), None, None),
    s("radio.fem.rxgain", CliGroup::Radio, Some("cli.about.radio.fem.rxgain"), Some("cli.about.radio.fem.rxgain.set"), None, Some(ONOFF), None, None),
    s("agc.reset.interval", CliGroup::Radio, Some("cli.about.agc.reset.interval"), Some("cli.about.agc.reset.interval.set"), Some("node.cli.agcReset"), None, None, None),
    s("path.hash.mode", CliGroup::Radio, Some("cli.about.path.hash.mode"), Some("cli.about.path.hash.mode.set"), Some("node.cli.pathHash"), Some(ZERO_ONE_TWO), None, None),
    s("txdelay", CliGroup::Repeat, Some("cli.about.txdelay"), Some("cli.about.txdelay.set"), Some("node.cli.txdelay"), None, None, None),
    s("direct.txdelay", CliGroup::Repeat, Some("cli.about.direct.txdelay"), Some("cli.about.direct.txdelay.set"), Some("node.cli.txdelay"), None, None, None),
    s("rxdelay", CliGroup::Repeat, Some("cli.about.rxdelay"), Some("cli.about.rxdelay.set"), Some("node.cli.rxdelay"), None, None, None),
    s("multi.acks", CliGroup::Repeat, Some("cli.about.multi.acks"), Some("cli.about.multi.acks.set"), None, Some(ZERO_ONE), None, None),
    s("name", CliGroup::Where, Some("cli.about.name"), Some("cli.about.name.set"), Some("node.cli.name"), None, None, None),
    s("pin", CliGroup::Access, None, Some("cli.about.pin"), Some("node.cli.pin"), None, None, None),
    s("tz.offset", CliGroup::Where, Some("cli.about.tz.offset"), Some("cli.about.tz.offset.set"), Some("node.cli.tzOffset"), None, None, None),
    s("wifi.ssid", CliGroup::Net, Some("cli.about.wifi.ssid"), Some("cli.about.wifi.ssid.set"), Some("node.cli.ssid"), None, None, None),
    s("wifi.pwd", CliGroup::Net, None, Some("cli.about.wifi.pwd.set"), Some("node.cli.password"), None, None, None),
    s("wifi.enabled", CliGroup::Net, None, Some("cli.about.wifi.enabled"), None, Some(ZERO_ONE), None, None),
    s("wifi.status", CliGroup::Net, Some("cli.about.wifi.status"), None, None, None, None, None),
    s("wifi.ip", CliGroup::Net, Some("cli.about.wifi.ip"), None, None, None, None, None),
];

const RADIO_PLAIN: &[PlainDef] = &[
    p("ver", "cli.about.ver", CliGroup::Node, None, None, None, None),
    p("board", "cli.about.board", CliGroup::Node, None, None, None, None),
    p("set wifi.clear", "cli.about.wifiClear", CliGroup::Net, None, None, None, None),
    p("reboot", "cli.about.reboot", CliGroup::Node, None, None, None, None),
    p("poweroff", "cli.about.poweroff", CliGroup::Node, None, None, None, None),
    p("shutdown", "cli.about.shutdown", CliGroup::Node, None, None, None, None),
];

const MCRS_SHARED_SETTINGS: &[SettingDef] = &[
    s("features", CliGroup::Node, Some("cli.about.features"), None, None, None, Some(4), None),
    s("freq", CliGroup::Radio, None, Some("cli.about.freq.set"), Some("node.cli.freq"), None, Some(1), None),
    s("max.resend", CliGroup::Repeat, Some("cli.about.max.resend"), Some("cli.about.max.resend.set"), Some("node.cli.maxResend"), Some(MAX_RESEND_VALS), Some(1), None),
    s("advert.loc", CliGroup::Where, Some("cli.about.advert.loc"), Some("cli.about.advert.loc.set"), None, Some(GPS_ADVERT_VALS), Some(1), None),
    s("fw.auto", CliGroup::Updates, Some("cli.about.fw.auto"), Some("cli.about.fw.auto.set"), None, Some(FW_AUTO_VALS), Some(1), None),
    s("fw.channel", CliGroup::Updates, Some("cli.about.fw.channel"), Some("cli.about.fw.channel.set"), None, Some(FW_CHANNEL_VALS), Some(1), None),
    s("fw.source", CliGroup::Updates, Some("cli.about.fw.source"), Some("cli.about.fw.source.set"), Some("node.cli.fwSource"), Some(AUTO_ONLY), Some(1), None),
    s("fw.server", CliGroup::Updates, Some("cli.about.fw.server"), Some("cli.about.fw.server.set"), Some("node.cli.fwServer"), None, Some(1), Some(CAP_WIFI)),
    s("fw.root", CliGroup::Updates, Some("cli.about.fw.root"), Some("cli.about.fw.root.set"), Some("node.cli.fwKeys"), None, Some(1), None),
    s("fw.owner", CliGroup::Updates, Some("cli.about.fw.owner"), Some("cli.about.fw.owner.set"), Some("node.cli.fwKeys"), None, Some(1), None),
    s("wifi.ps", CliGroup::Net, Some("cli.about.wifi.ps"), Some("cli.about.wifi.ps.set"), None, Some(ONOFF), Some(1), Some(CAP_WIFI)),
    s("ble.name", CliGroup::Net, Some("cli.about.ble.name"), Some("cli.about.ble.name.set"), Some("node.cli.bleName"), None, Some(1), None),
    s("ble.enabled", CliGroup::Net, Some("cli.about.ble.enabled"), Some("cli.about.ble.enabled.set"), None, Some(ONOFF), Some(1), None),
    s("time.status", CliGroup::Node, Some("cli.about.time.status"), None, None, None, Some(1), Some(CAP_TIME_SYNC)),
    s("time.sync", CliGroup::Node, Some("cli.about.time.sync"), Some("cli.about.time.sync.set"), None, Some(TIME_SYNC_VALS), Some(1), Some(CAP_TIME_SYNC)),
    s("batt.cutoff", CliGroup::Power, Some("cli.about.batt.cutoff"), Some("cli.about.batt.cutoff.set"), Some("node.cli.battCutoff"), Some(OFF_DEFAULT), Some(1), Some(CAP_ADC_MULT)),
    s("batt.resume", CliGroup::Power, Some("cli.about.batt.resume"), Some("cli.about.batt.resume.set"), Some("node.cli.battResume"), Some(OFF_DEFAULT), Some(1), Some(CAP_ADC_MULT)),
    s("batt.sleep", CliGroup::Power, Some("cli.about.batt.sleep"), Some("cli.about.batt.sleep.set"), Some("node.cli.battSleep"), Some(DEFAULT_ONLY), Some(1), Some(CAP_ADC_MULT)),
    s("adc.multiplier.unit", CliGroup::Power, Some("cli.about.adc.multiplier.unit"), None, None, None, Some(1), Some(CAP_ADC_MULT)),
    s("adc.multiplier.lsb", CliGroup::Power, None, Some("cli.about.adc.multiplier.lsb.set"), Some("node.cli.adcMultiplierLsb"), None, Some(1), Some(CAP_ADC_MULT)),
    s("screen", CliGroup::Power, Some("cli.about.screen"), Some("cli.about.screen.set"), None, Some(SCREEN_VALS), Some(1), Some(CAP_SCREEN)),
    s("screen.timeout", CliGroup::Power, Some("cli.about.screen.timeout"), Some("cli.about.screen.timeout.set"), Some("node.cli.screenTimeout"), None, Some(1), Some(CAP_SCREEN)),
    s("led", CliGroup::Power, Some("cli.about.led"), Some("cli.about.led.set"), None, Some(ONOFF), Some(1), Some(CAP_LED)),
];

const MCRS_SHARED_PLAIN: &[PlainDef] = &[
    p("mcep", "cli.about.mcep", CliGroup::Node, None, None, Some(4), None),
    p("mcep features", "cli.about.mcepFeatures", CliGroup::Node, None, None, Some(4), None),
    p("mcrs", "cli.about.mcrs", CliGroup::Node, None, None, Some(1), None),
    p("fw", "cli.about.fw", CliGroup::Updates, None, None, Some(1), None),
    p("fw info", "cli.about.fwInfo", CliGroup::Updates, None, None, Some(1), None),
    p("fw help", "cli.about.fwHelp", CliGroup::Updates, None, None, Some(1), None),
    p("fw check", "cli.about.fwCheck", CliGroup::Updates, None, None, Some(1), None),
    p("fw update", "cli.about.fwUpdate", CliGroup::Updates, None, None, Some(1), Some(CAP_OTA)),
    p("fw install", "cli.about.fwInstall", CliGroup::Updates, None, None, Some(1), Some(CAP_OTA)),
    p("fw cancel", "cli.about.fwCancel", CliGroup::Updates, None, None, Some(1), None),
    p("fw rollback", "cli.about.fwRollback", CliGroup::Updates, None, None, Some(1), Some(CAP_OTA)),
    p("fw tcp", "cli.about.fwTcp", CliGroup::Updates, None, None, Some(1), Some(CAP_WIFI)),
    p("wifi status", "cli.about.wifiStatus", CliGroup::Net, None, None, Some(1), Some(CAP_WIFI)),
    p("wifi sta ", "cli.about.wifiSta", CliGroup::Net, Some("node.cli.wifiSta"), None, Some(1), Some(CAP_WIFI)),
    p("wifi stop", "cli.about.wifiStop", CliGroup::Net, None, None, Some(1), Some(CAP_WIFI)),
    p("wifi ps ", "cli.about.wifiPs", CliGroup::Net, None, Some(ZERO_ONE), Some(1), Some(CAP_WIFI)),
    p("wifi diag", "cli.about.wifiDiag", CliGroup::Net, None, None, Some(1), Some(CAP_WIFI)),
    p("wifi rate ", "cli.about.wifiRate", CliGroup::Net, None, Some(WIFI_RATE_VALS), Some(1), Some(CAP_WIFI)),
    p("ble ", "cli.about.ble", CliGroup::Net, None, Some(BLE_VALS), Some(1), None),
    p("screen ", "cli.about.screenAction", CliGroup::Power, Some("node.cli.screenAction"), Some(SCREEN_ACTION_VALS), Some(1), Some(CAP_SCREEN)),
    p("gps period", "cli.about.gpsPeriod", CliGroup::Where, None, None, Some(1), Some(CAP_GPS)),
    p("gps period ", "cli.about.gpsPeriod.set", CliGroup::Where, Some("node.cli.gpsPeriod"), None, Some(1), Some(CAP_GPS)),
    p("gps firstfix", "cli.about.gpsFirstfix", CliGroup::Where, None, None, Some(1), Some(CAP_GPS)),
    p("gps firstfix ", "cli.about.gpsFirstfix.set", CliGroup::Where, Some("node.cli.gpsFirstfix"), None, Some(1), Some(CAP_GPS)),
    p("gps once", "cli.about.gpsOnce", CliGroup::Where, None, None, Some(1), Some(CAP_GPS)),
    p("time sync", "cli.about.timeSync", CliGroup::Node, None, None, Some(1), Some(CAP_TIME_SYNC)),
    p("sensor scan", "cli.about.sensorScan", CliGroup::Sensors, None, None, Some(1), None),
];

const MCRS_NODE_EXTRA_SETTINGS: &[SettingDef] = &[
    s("fw.serve", CliGroup::Updates, Some("cli.about.fw.serve"), Some("cli.about.fw.serve.set"), None, Some(ONOFF), Some(1), None),
    s("time.serve", CliGroup::Node, Some("cli.about.time.serve"), Some("cli.about.time.serve.set"), None, Some(ONOFF), Some(1), Some(CAP_WIFI)),
    s("time.server", CliGroup::Node, Some("cli.about.time.server"), Some("cli.about.time.server.set"), Some("node.cli.timeServer"), None, Some(1), Some(CAP_WIFI)),
    s("time.beacon", CliGroup::Node, Some("cli.about.time.beacon"), Some("cli.about.time.beacon.set"), Some("node.cli.timeBeacon"), None, Some(1), Some(CAP_WIFI)),
    s("time.key", CliGroup::Node, Some("cli.about.time.key"), Some("cli.about.time.key.set"), Some("node.cli.timeKey"), None, Some(1), None),
    s("dyncr", CliGroup::Radio, Some("cli.about.dyncr"), Some("cli.about.dyncr.set"), None, Some(ONOFF), Some(1), None),
    s("seen.size", CliGroup::Repeat, Some("cli.about.seen.size"), Some("cli.about.seen.size.set"), Some("node.cli.seenSize"), Some(DEFAULT_ONLY), Some(1), None),
    s("flood.ttl", CliGroup::Repeat, Some("cli.about.flood.ttl"), Some("cli.about.flood.ttl.set"), Some("node.cli.floodTtl"), Some(OFF_ONLY), Some(1), None),
    s("ro.password", CliGroup::Access, Some("cli.about.ro.password"), Some("cli.about.ro.password.set"), Some("node.cli.roPassword"), None, Some(1), None),
    s("acl", CliGroup::Access, Some("cli.about.acl"), None, None, None, Some(1), None),
    s("room", CliGroup::Node, Some("cli.about.room"), Some("cli.about.room.set"), None, Some(ONOFF), Some(1), None),
    s("screen.home", CliGroup::Power, Some("cli.about.screen.home"), Some("cli.about.screen.home.set"), Some("node.cli.screenHome"), Some(SCREEN_HOME_NODE_VALS), Some(1), Some(CAP_SCREEN)),
    s("buzzer", CliGroup::Power, Some("cli.about.buzzer"), Some("cli.about.buzzer.set"), None, Some(ONOFF), Some(1), Some(CAP_BUZZER)),
    s("mqtt.status", CliGroup::Net, Some("cli.about.mqtt.status"), None, None, None, Some(1), Some(CAP_MQTT)),
    s("mqtt.ommesh", CliGroup::Net, Some("cli.about.mqtt.ommesh"), Some("cli.about.mqtt.ommesh.set"), None, Some(ONOFF), Some(1), Some(CAP_MQTT)),
    sf("spooler", CliGroup::Node, Some("cli.about.spooler"), Some("cli.about.spooler.set"), None, Some(SPOOLER_VALS), Some(1), None, FEAT_SPOOLER),
];

const MCRS_NODE_EXTRA_PLAIN: &[PlainDef] = &[
    p("fw ble", "cli.about.fwBle", CliGroup::Updates, None, None, Some(1), Some(CAP_BLE_OTA)),
    p("fw ble open", "cli.about.fwBleOpen", CliGroup::Updates, None, None, Some(1), Some(CAP_BLE_OTA)),
    p("fw ble stop", "cli.about.fwBleStop", CliGroup::Updates, None, None, Some(1), Some(CAP_BLE_OTA)),
    p("fw wifi", "cli.about.fwWifi", CliGroup::Updates, None, None, Some(1), Some(CAP_WIFI_OTA)),
    p("fw confirm", "cli.about.fwConfirm", CliGroup::Updates, None, None, Some(1), Some(CAP_OTA)),
    p("neighbors.clear", "cli.about.neighborsClear", CliGroup::Advert, None, None, Some(1), None),
    p("room.post ", "cli.about.roomPost", CliGroup::Node, Some("node.cli.roomPost"), None, Some(1), Some(CAP_ROOM)),
    p("room.stats", "cli.about.roomStats", CliGroup::Node, None, None, Some(1), Some(CAP_ROOM)),
    p("room.clear", "cli.about.roomClear", CliGroup::Node, None, None, Some(1), Some(CAP_ROOM)),
    p("time beacon", "cli.about.timeBeaconNow", CliGroup::Node, None, None, Some(1), Some(CAP_WIFI)),
    p("powersaving stats", "cli.about.powersavingStats", CliGroup::Power, None, None, Some(1), Some(CAP_POWERSAVING)),
    p("wifi espnow", "cli.about.wifiEspnow", CliGroup::Net, None, None, Some(1), Some(CAP_WIFI)),
    p("sensors", "cli.about.sensors", CliGroup::Sensors, None, None, Some(1), None),
    p("telemetry", "cli.about.telemetry", CliGroup::Sensors, None, None, Some(1), None),
    p("stats", "cli.about.stats", CliGroup::Node, None, None, Some(1), None),
    p("stats-core", "cli.about.statsCore", CliGroup::Node, None, None, Some(1), None),
    p("stats-radio", "cli.about.statsRadio", CliGroup::Node, None, None, Some(1), None),
    p("stats-packets", "cli.about.statsPackets", CliGroup::Node, None, None, Some(1), None),
    p("sensor add ", "cli.about.sensorAdd", CliGroup::Sensors, Some("node.cli.sensorAdd"), None, Some(1), None),
    p("sensor del ", "cli.about.sensorDel", CliGroup::Sensors, Some("node.cli.sensorDel"), None, Some(1), None),
    p("gps interval", "cli.about.gpsInterval", CliGroup::Where, None, None, Some(1), Some(CAP_GPS)),
    p("gps interval ", "cli.about.gpsInterval.set", CliGroup::Where, Some("node.cli.gpsInterval"), None, Some(1), Some(CAP_GPS)),
    pf("spooler stats", "cli.about.spoolerStats", CliGroup::Node, None, None, Some(1), None, FEAT_SPOOLER),
    pf("spooler ttl ", "cli.about.spoolerTtl", CliGroup::Node, Some("node.cli.spoolerTtl"), None, Some(1), None, FEAT_SPOOLER),
    pf("spooler format", "cli.about.spoolerFormat", CliGroup::Node, None, None, Some(1), None, FEAT_SPOOLER),
    pf("spooler clear", "cli.about.spoolerClear", CliGroup::Node, None, None, Some(1), None, FEAT_SPOOLER),
    pf("spooler acl list", "cli.about.spoolerAclList", CliGroup::Node, None, None, Some(1), None, FEAT_SPOOLER),
    pf("spooler acl add ", "cli.about.spoolerAclAdd", CliGroup::Node, Some("node.cli.publicKey64"), None, Some(1), None, FEAT_SPOOLER),
    pf("spooler acl del ", "cli.about.spoolerAclDel", CliGroup::Node, Some("node.cli.publicKey64"), None, Some(1), None, FEAT_SPOOLER),
];

const MCRS_RADIO_EXTRA_SETTINGS: &[SettingDef] = &[
    s("prefs.status", CliGroup::Node, Some("cli.about.prefs.status"), None, None, None, Some(1), None),
    s("rtpath", CliGroup::Repeat, Some("cli.about.rtpath"), Some("cli.about.rtpath.set"), None, Some(ONOFF), Some(1), None),
    s("flood.guard", CliGroup::Repeat, Some("cli.about.flood.guard"), Some("cli.about.flood.guard.set"), None, Some(ONOFF), Some(1), None),
    s("screen.home", CliGroup::Power, Some("cli.about.screen.home"), Some("cli.about.screen.home.set"), Some("node.cli.screenHome"), Some(SCREEN_HOME_RADIO_VALS), Some(1), Some(CAP_SCREEN)),
    s("ui.show_clock", CliGroup::Power, Some("cli.about.ui.show_clock"), Some("cli.about.ui.show_clock.set"), None, Some(ZERO_ONE), Some(1), Some(CAP_SCREEN)),
    s("advert.interval", CliGroup::Where, Some("cli.about.advert.interval"), Some("cli.about.advert.interval.set"), Some("node.cli.advertInterval"), None, Some(1), None),
    s("flood.advert.interval", CliGroup::Where, Some("cli.about.flood.advert.interval"), Some("cli.about.flood.advert.interval.set"), Some("node.cli.floodAdvertInterval"), None, Some(1), None),
    s("adc.multiplier", CliGroup::Power, Some("cli.about.adc.multiplier"), Some("cli.about.adc.multiplier.set"), Some("node.cli.adcMultiplier"), None, Some(1), Some(CAP_ADC_MULT)),
    s("wifi.enabled", CliGroup::Net, Some("cli.about.wifi.enabled.read"), None, None, None, Some(1), Some(CAP_WIFI)),
    s("wifi.pwd", CliGroup::Net, Some("cli.about.wifi.pwd"), None, None, None, Some(1), Some(CAP_WIFI)),
    sf("alert", CliGroup::Power, Some("cli.about.alert"), Some("cli.about.alert.set"), Some("node.cli.alertProfile"), None, Some(1), None, FEAT_ALERTS),
    sf("alert.led", CliGroup::Power, Some("cli.about.alert.led"), Some("cli.about.alert.led.set"), None, Some(ALERT_LED_VALS), Some(1), None, FEAT_ALERTS),
    sf("alert.tone", CliGroup::Power, Some("cli.about.alert.tone"), Some("cli.about.alert.tone.set"), None, Some(ALERT_TONE_VALS), Some(1), None, FEAT_ALERT_PIEZO),
    sf("alert.pattern", CliGroup::Power, Some("cli.about.alert.pattern"), Some("cli.about.alert.pattern.set"), None, Some(ALERT_PATTERN_VALS), Some(1), None, FEAT_ALERTS),
    sf("alert.quiet", CliGroup::Power, Some("cli.about.alert.quiet"), Some("cli.about.alert.quiet.set"), Some("node.cli.alertQuiet"), Some(OFF_ONLY), Some(1), None, FEAT_ALERTS),
    sf("alert.reminder", CliGroup::Power, Some("cli.about.alert.reminder"), Some("cli.about.alert.reminder.set"), Some("node.cli.alertReminder"), Some(OFF_ONLY), Some(1), None, FEAT_ALERT_REMINDER),
];

const MCRS_RADIO_EXTRA_PLAIN: &[PlainDef] = &[
    p("prefs save", "cli.about.prefsSave", CliGroup::Node, None, None, Some(1), None),
    p("log", "cli.about.log", CliGroup::Node, None, None, Some(1), None),
    p("gps", "cli.about.gps", CliGroup::Where, None, None, Some(1), Some(CAP_GPS)),
    p("gps ", "cli.about.gps.set", CliGroup::Where, None, Some(GPS_VALS), Some(1), Some(CAP_GPS)),
    p("gps advert ", "cli.about.gpsAdvert", CliGroup::Where, None, Some(GPS_ADVERT_VALS), Some(1), None),
    pf("alert", "cli.about.alert", CliGroup::Power, None, None, Some(1), None, FEAT_ALERTS),
    pf("alert help", "cli.about.alertHelp", CliGroup::Power, None, None, Some(1), None, FEAT_ALERTS),
    pf("alert test", "cli.about.alertTest", CliGroup::Power, None, None, Some(1), None, FEAT_ALERTS),
    pf("alert stop", "cli.about.alertStop", CliGroup::Power, None, None, Some(1), None, FEAT_ALERTS),
    pf("alert off", "cli.about.alertOff", CliGroup::Power, None, None, Some(1), None, FEAT_ALERTS),
];

fn expand_commands(plain: &[&[PlainDef]], settings: &[&[SettingDef]]) -> Vec<CliCommand> {
    let mut out = Vec::new();
    for slice in plain {
        for cmd in *slice {
            out.push(CliCommand {
                text: cmd.text.to_string(),
                arg: cmd.arg.map(str::to_string),
                values: cmd.values.map(|vs| vs.iter().map(|v| (*v).to_string()).collect()),
                about: cmd.about.to_string(),
                group: cmd.group,
                mcrs: cmd.mcrs,
                cap: cmd.cap,
                feat: cmd.feat,
            });
        }
    }
    for slice in settings {
        for st in *slice {
            if let Some(read) = st.read {
                out.push(CliCommand {
                    text: format!("get {}", st.key),
                    arg: None,
                    values: None,
                    about: read.to_string(),
                    group: st.group,
                    mcrs: st.mcrs,
                    cap: st.cap,
                    feat: st.feat,
                });
            }
        }
    }
    for slice in settings {
        for st in *slice {
            if let Some(write) = st.write {
                out.push(CliCommand {
                    text: format!("set {} ", st.key),
                    arg: st.arg.map(str::to_string),
                    values: st.values.map(|vs| vs.iter().map(|v| (*v).to_string()).collect()),
                    about: write.to_string(),
                    group: st.group,
                    mcrs: st.mcrs,
                    cap: st.cap,
                    feat: st.feat,
                });
            }
        }
    }
    out
}

pub fn node_commands() -> Vec<CliCommand> {
    expand_commands(&[PLAIN], &[SETTINGS])
}

pub fn radio_commands() -> Vec<CliCommand> {
    expand_commands(&[RADIO_PLAIN], &[RADIO_SETTINGS])
}

pub fn mcrs_node_commands() -> Vec<CliCommand> {
    expand_commands(
        &[MCRS_SHARED_PLAIN, MCRS_NODE_EXTRA_PLAIN],
        &[MCRS_SHARED_SETTINGS, MCRS_NODE_EXTRA_SETTINGS],
    )
}

pub fn mcrs_radio_commands() -> Vec<CliCommand> {
    expand_commands(
        &[MCRS_SHARED_PLAIN, MCRS_RADIO_EXTRA_PLAIN],
        &[MCRS_SHARED_SETTINGS, MCRS_RADIO_EXTRA_SETTINGS],
    )
}

/// Commands available on `target`, extended with `meshcore-rs` commands gated by `ctx`.
pub fn commands_for(target: CliTarget, ctx: Option<&CliContext>) -> Vec<CliCommand> {
    let mut base = match target {
        CliTarget::Radio => radio_commands(),
        CliTarget::Node => node_commands(),
    };
    let Some(ctx) = ctx else {
        return base;
    };
    let mcrs = ctx.mcrs.as_ref();
    if mcrs.is_none() && !ctx.is_rs {
        return base;
    }
    // Ommesh FW / meshcore-rs does not implement MeshCoreTel's `wifi.powersaving` (it uses
    // `wifi.ps` / `wifi ps 0|1` instead, #202). When capabilities are known and Wi-Fi is absent,
    // hide base Wi-Fi commands too (#195).
    let hide_all_wifi = mcrs.is_some_and(|info| !has_mcrs_cap(Some(info), CAP_WIFI));
    base.retain(|c| {
        if c.text == "get wifi.powersaving" || c.text == "set wifi.powersaving " {
            return false;
        }
        if hide_all_wifi
            && (c.text.starts_with("get wifi.") || c.text.starts_with("set wifi."))
        {
            return false;
        }
        true
    });
    let extra = match target {
        CliTarget::Radio => mcrs_radio_commands(),
        CliTarget::Node => mcrs_node_commands(),
    };
    for c in extra {
        let need = c.mcrs.unwrap_or(1);
        let allowed = if let Some(info) = mcrs {
            has_mcrs_version(Some(info), need)
                && c.cap.is_none_or(|cap| has_mcrs_cap(Some(info), cap))
                && c.feat.is_none_or(|feat| has_feature(Some(info), feat, 1))
        } else {
            need <= 1
        };
        if allowed {
            base.push(c);
        }
    }
    base
}

const FIRST_NODE: &[&str] = &["ver", "clock", "neighbors", "get radio", "get dutycycle", "advert"];
const FIRST_RADIO: &[&str] = &["ver", "get radio", "get tx", "get name", "board"];

fn normalize_draft(draft: &str) -> String {
    let trimmed_start = draft.trim_start();
    let mut out = String::with_capacity(trimmed_start.len());
    let mut in_ws = false;
    for ch in trimmed_start.chars() {
        if ch.is_whitespace() {
            if !in_ws {
                out.push(' ');
                in_ws = true;
            }
        } else {
            for lc in ch.to_lowercase() {
                out.push(lc);
            }
            in_ws = false;
        }
    }
    out
}

/// Suggests commands or values for `draft`. Note: `hint` fields contain the raw i18n key
/// (e.g. `"node.cli.dutycycle"`); callers translate keys in their UI locale.
pub fn suggest(
    draft: &str,
    target: CliTarget,
    limit: usize,
    ctx: Option<&CliContext>,
) -> Suggestions {
    let list = commands_for(target, ctx);
    let typed = normalize_draft(draft);
    if typed.trim().is_empty() {
        let mut starters: Vec<&str> = match target {
            CliTarget::Node => FIRST_NODE.to_vec(),
            CliTarget::Radio => FIRST_RADIO.to_vec(),
        };
        if ctx.is_some_and(|c| c.mcrs.is_some() || c.is_rs) {
            starters.push("fw");
        }
        let chips: Vec<Suggestion> = starters
            .into_iter()
            .map(|text| {
                let found = list.iter().find(|c| c.text.trim() == text);
                Suggestion {
                    label: text.to_string(),
                    fill: text.to_string(),
                    about: found.map(|f| f.about.clone()),
                    hint: None,
                }
            })
            .collect();
        let total = chips.len();
        return Suggestions {
            chips,
            hint: None,
            total,
        };
    }

    let with_space = format!("{typed} ");
    let full = if list
        .iter()
        .any(|c| c.values.is_some() && c.text == with_space)
    {
        with_space
    } else {
        typed.clone()
    };

    let at = list
        .iter()
        .filter(|c| {
            c.text.ends_with(' ')
                && full.starts_with(&c.text)
                && (c.arg.is_some() || c.values.is_some())
        })
        .max_by_key(|c| c.text.len());

    if let Some(at) = at {
        let rest = &full[at.text.len()..];
        let deeper: Vec<&CliCommand> = list
            .iter()
            .filter(|c| c.text != at.text && c.text.starts_with(&full) && c.text.len() > full.len())
            .collect();
        if deeper.is_empty() || !rest.is_empty() || at.values.is_some() {
            let mut chips: Vec<Suggestion> = at
                .values
                .as_deref()
                .unwrap_or(&[])
                .iter()
                .filter(|v| v.starts_with(rest) && v.as_str() != rest)
                .map(|v| Suggestion {
                    label: v.trim().to_string(),
                    fill: format!("{}{}", at.text, v),
                    about: None,
                    hint: None,
                })
                .collect();
            let mut seen: HashSet<String> =
                chips.iter().map(|c| c.fill.trim().to_string()).collect();
            for d in deeper {
                let sub = &d.text[at.text.len()..];
                let key = d.text.trim().to_string();
                if !seen.contains(&key) && sub.trim() != rest.trim() {
                    seen.insert(key);
                    chips.push(Suggestion {
                        label: sub.trim().to_string(),
                        fill: d.text.clone(),
                        about: Some(d.about.clone()),
                        hint: d.arg.clone(),
                    });
                }
            }
            let total = chips.len();
            return Suggestions {
                chips,
                hint: at.arg.clone(),
                total,
            };
        }
    }

    let word = typed.trim();
    let starts = list
        .iter()
        .filter(|c| c.text.starts_with(&typed) && c.text.trim() != word);
    let inside = list.iter().filter(|c| {
        word.len() >= 2 && !c.text.starts_with(&typed) && c.text.contains(word)
    });

    let mut seen: HashSet<String> = HashSet::new();
    let mut chips: Vec<Suggestion> = Vec::new();
    let mut total = 0usize;
    for c in starts.chain(inside) {
        let label = c.text.trim().to_string();
        if !seen.insert(label.clone()) {
            continue;
        }
        total += 1;
        if chips.len() < limit {
            chips.push(Suggestion {
                label,
                fill: c.text.clone(),
                about: Some(c.about.clone()),
                hint: c.arg.clone(),
            });
        }
    }
    let hint = chips.first().and_then(|c| c.hint.clone());
    Suggestions { chips, hint, total }
}

pub fn step_pick(current: Option<usize>, count: usize, key: ArrowKey) -> Option<usize> {
    if count == 0 {
        return None;
    }
    match current {
        None => Some(match key {
            ArrowKey::ArrowDown => 0,
            ArrowKey::ArrowUp => count - 1,
        }),
        Some(idx) => match key {
            ArrowKey::ArrowDown => (idx + 1 < count).then_some(idx + 1),
            ArrowKey::ArrowUp => idx.checked_sub(1),
        },
    }
}

pub fn console_assist(input: &ConsoleAssistInput) -> ConsoleAssist {
    let typed = !input.draft.trim().is_empty();
    let matched: Vec<Suggestion> = if typed && input.recall.is_none() {
        input
            .suggestions
            .chips
            .iter()
            .take(input.limit)
            .cloned()
            .collect()
    } else {
        Vec::new()
    };
    let shown = if input.focused && !input.dismissed {
        matched.clone()
    } else {
        Vec::new()
    };
    let active_pick = input.picked.filter(|&p| p < shown.len());
    let active_hint = match active_pick {
        Some(idx) => {
            if shown[idx].about.is_some() {
                shown[idx].hint.clone()
            } else {
                input.suggestions.hint.clone()
            }
        }
        None => input.suggestions.hint.clone(),
    };
    let show_list = !shown.is_empty();
    let show_hint_bar = typed
        && input.recall.is_none()
        && matched.is_empty()
        && active_hint.as_deref().is_some_and(|h| !h.is_empty())
        && active_hint != input.dismissed_hint;
    ConsoleAssist {
        shown,
        active_pick,
        active_hint,
        show_list,
        show_hint_bar,
    }
}

pub fn step_history(current: &HistoryWalk, past: &[String], key: ArrowKey) -> Option<HistoryWalk> {
    if past.is_empty() {
        return None;
    }
    match current.index {
        None => {
            if key == ArrowKey::ArrowDown {
                return None;
            }
            let last = past.len() - 1;
            Some(HistoryWalk {
                index: Some(last),
                draft: past[last].clone(),
                saved: current.draft.clone(),
            })
        }
        Some(idx) => match key {
            ArrowKey::ArrowUp => {
                let next = idx.saturating_sub(1);
                Some(HistoryWalk {
                    index: Some(next),
                    draft: past[next].clone(),
                    saved: current.saved.clone(),
                })
            }
            ArrowKey::ArrowDown => {
                let next = idx + 1;
                if next >= past.len() {
                    Some(HistoryWalk {
                        index: None,
                        draft: current.saved.clone(),
                        saved: String::new(),
                    })
                } else {
                    Some(HistoryWalk {
                        index: Some(next),
                        draft: past[next].clone(),
                        saved: current.saved.clone(),
                    })
                }
            }
        },
    }
}

/// Prepares a typed console command for the radio: strips surrounding whitespace,
/// then restores the single trailing space upstream `CommonCLI` requires when
/// clearing `guest.password` or `owner.info`.
pub fn prepare_console_command(draft: &str) -> String {
    let trimmed = draft.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    let parts: Vec<&str> = trimmed.split_whitespace().collect();
    let is_clearable = match parts.as_slice() {
        ["set", "guest.password" | "owner.info"] => true,
        ["room", "set", "guest.password" | "owner.info"] => true,
        _ => false,
    };
    if is_clearable {
        format!("{trimmed} ")
    } else {
        trimmed.to_string()
    }
}

/// Masks secret values in console commands for safe local log/history display.
pub fn mask_sensitive_command(command: &str) -> String {
    let trimmed = command.trim();
    let lower = trimmed.to_ascii_lowercase();
    for prefix in [
        "password ",
        "set guest.password ",
        "room set guest.password ",
        "set ro.password ",
        "set wifi.pwd ",
        "set prv.key ",
        "set bridge.secret ",
        "set pin ",
    ] {
        if lower.starts_with(prefix) && trimmed.len() > prefix.len() {
            return format!("{}••••", &trimmed[..prefix.len()]);
        }
    }
    command.to_string()
}

/// Returns true when a console command reboots, shuts down, reflashes, or mutates
/// critical radio/auth/security settings and should require explicit user confirmation.
pub fn is_dangerous_command(command: &str) -> bool {
    let lower = command.trim_start().to_ascii_lowercase();
    for exact in [
        "reboot",
        "clkreboot",
        "erase",
        "start ota",
        "poweroff",
        "shutdown",
        "fw update",
        "fw install",
        "fw rollback",
        "fw wifi",
        "fw ble",
        "fw tcp",
        "spooler format",
        "spooler clear",
        "room.clear",
    ] {
        if lower == exact
            || lower
                .strip_prefix(exact)
                .is_some_and(|rest| rest.starts_with(char::is_whitespace))
        {
            return true;
        }
    }
    for prefix in [
        "set radio ",
        "set pin ",
        "password ",
        "set prv.key",
        "set guest.password",
        "set ro.password",
        "setperm ",
        "set wifi.ssid ",
        "set wifi.pwd ",
        "set fw.root ",
        "set fw.owner ",
        "set room ",
    ] {
        if lower.starts_with(prefix) {
            return true;
        }
    }
    false
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn no_duplicate_command_texts_and_mcrs_gating_works() {
        for target in [CliTarget::Node, CliTarget::Radio] {
            let all = commands_for(
                target,
                Some(&CliContext {
                    mcrs: None,
                    is_rs: true,
                }),
            );
            let unique: HashSet<&str> = all.iter().map(|c| c.text.as_str()).collect();
            assert_eq!(unique.len(), all.len());
        }

        assert_eq!(suggest("fw", CliTarget::Radio, 12, None).chips.len(), 0);
        let mcrs = McrsInfo {
            version: 1,
            board: 7,
            role: 2,
            counter: 168,
            caps: CAP_SCREEN | CAP_TIME_SYNC | CAP_OTA,
            product_version: "0.9.0".into(),
            features: vec![],
        };
        let ctx = CliContext {
            mcrs: Some(mcrs),
            is_rs: false,
        };
        let radio = suggest("set screen ", CliTarget::Radio, 12, Some(&ctx));
        let labels: Vec<&str> = radio.chips.iter().map(|c| c.label.as_str()).collect();
        assert_eq!(labels, vec!["auto", "manual", "off"]);
        assert_eq!(suggest("set led", CliTarget::Radio, 12, Some(&ctx)).chips.len(), 0);
    }

    #[test]
    fn suggest_and_prepare_match_web() {
        let duty = suggest("duty", CliTarget::Node, 12, None);
        let labels: Vec<&str> = duty.chips.iter().map(|c| c.label.as_str()).collect();
        assert_eq!(labels, vec!["get dutycycle", "set dutycycle"]);
        assert_eq!(duty.chips[1].hint.as_deref(), Some("node.cli.dutycycle"));

        assert_eq!(prepare_console_command("set guest.password"), "set guest.password ");
        assert_eq!(prepare_console_command("room set guest.password"), "room set guest.password ");
        assert_eq!(prepare_console_command("set guest.password secret"), "set guest.password secret");
        assert_eq!(prepare_console_command("get radio "), "get radio");
        assert_eq!(mask_sensitive_command("set wifi.pwd hunter2"), "set wifi.pwd ••••");
    }

    #[test]
    fn ommesh_fw_hides_wifi_powersaving_and_exposes_fw_and_wifi_ps_commands() {
        // Upstream / MeshCoreTel node still sees `set wifi.powersaving`.
        let upstream = suggest("set wi", CliTarget::Node, 12, None);
        assert!(upstream.chips.iter().any(|c| c.label == "set wifi.powersaving"));
        assert!(!upstream.chips.iter().any(|c| c.label == "set wifi.ps"));

        // Ommesh FW Wi-Fi repeater hides `wifi.powersaving` and exposes `wifi.ps`, `wifi ps`,
        // `fw info`, `fw help`, `fw cancel`, `fw tcp`, `fw.server`, and `fw.serve` (#202, #195).
        let wifi_rep = CliContext {
            mcrs: Some(McrsInfo {
                version: 4,
                board: 1,
                role: 1,
                counter: 326,
                caps: CAP_WIFI | CAP_OTA | CAP_BLE_OTA | CAP_WIFI_OTA,
                product_version: "0.9.0".into(),
                features: vec![],
            }),
            is_rs: true,
        };
        let set_wi = suggest("set wi", CliTarget::Node, 12, Some(&wifi_rep));
        assert!(!set_wi.chips.iter().any(|c| c.label == "set wifi.powersaving"));
        assert!(set_wi.chips.iter().any(|c| c.label == "set wifi.ps"));
        let wifi_ps_vals: Vec<String> = suggest("wifi ps ", CliTarget::Node, 12, Some(&wifi_rep))
            .chips
            .into_iter()
            .map(|c| c.label)
            .collect();
        assert_eq!(wifi_ps_vals, vec!["0", "1"]);

        let get_fw: Vec<String> = suggest("get fw", CliTarget::Node, 12, Some(&wifi_rep))
            .chips
            .into_iter()
            .map(|c| c.label)
            .collect();
        assert!(get_fw.contains(&"get fw.server".to_string()));
        assert!(get_fw.contains(&"get fw.serve".to_string()));
        assert!(get_fw.contains(&"get fw.auto".to_string()));

        let fw_cmds: Vec<String> = suggest("fw ", CliTarget::Node, 20, Some(&wifi_rep))
            .chips
            .into_iter()
            .map(|c| c.label)
            .collect();
        for expected in ["fw info", "fw help", "fw cancel", "fw tcp", "fw check", "fw ble", "fw wifi"] {
            assert!(fw_cmds.contains(&expected.to_string()), "missing {expected} in {fw_cmds:?}");
        }

        // Non-Wi-Fi Ommesh FW repeater hides `fw.server`, `fw tcp`, and `wifi.*` while keeping `fw.serve` and `fw info`.
        let lora_rep = CliContext {
            mcrs: Some(McrsInfo {
                version: 4,
                board: 7,
                role: 1,
                counter: 326,
                caps: CAP_OTA | CAP_BLE_OTA,
                product_version: "0.9.0".into(),
                features: vec![],
            }),
            is_rs: true,
        };
        let lora_get_fw: Vec<String> = suggest("get fw", CliTarget::Node, 12, Some(&lora_rep))
            .chips
            .into_iter()
            .map(|c| c.label)
            .collect();
        assert!(!lora_get_fw.contains(&"get fw.server".to_string()));
        assert!(lora_get_fw.contains(&"get fw.serve".to_string()));
        assert!(suggest("set wi", CliTarget::Node, 12, Some(&lora_rep)).chips.is_empty());
        assert!(!suggest("fw ", CliTarget::Node, 20, Some(&lora_rep))
            .chips
            .iter()
            .any(|c| c.label == "fw tcp"));

        // Companion never sees repeater-only `fw.serve` even with Wi-Fi.
        let wifi_comp = CliContext {
            mcrs: Some(McrsInfo {
                version: 4,
                board: 1,
                role: 2,
                counter: 326,
                caps: CAP_WIFI | CAP_OTA,
                product_version: "0.9.0".into(),
                features: vec![],
            }),
            is_rs: true,
        };
        assert!(!suggest("get fw", CliTarget::Radio, 12, Some(&wifi_comp))
            .chips
            .iter()
            .any(|c| c.label == "get fw.serve"));
        assert!(suggest("fw ", CliTarget::Radio, 20, Some(&wifi_comp))
            .chips
            .iter()
            .any(|c| c.label == "fw tcp"));
    }

    #[test]
    fn ommesh_fw_exposes_get_mqtt_status_when_mqtt_cap_present() {
        let with_mqtt = CliContext {
            mcrs: Some(McrsInfo {
                version: 4,
                board: 1,
                role: 1,
                counter: 329,
                caps: CAP_WIFI | CAP_MQTT,
                product_version: "ommesh-fw D329".into(),
                features: vec![],
            }),
            is_rs: true,
        };
        let cmds = commands_for(CliTarget::Node, Some(&with_mqtt));
        assert!(cmds.iter().any(|c| c.text == "get mqtt.status"));
        assert!(!cmds.iter().any(|c| c.text.contains("wifi.powersaving")));

        let without_mqtt = CliContext {
            mcrs: Some(McrsInfo {
                version: 4,
                board: 1,
                role: 1,
                counter: 329,
                caps: CAP_WIFI,
                product_version: "ommesh-fw D329".into(),
                features: vec![],
            }),
            is_rs: true,
        };
        assert!(!commands_for(CliTarget::Node, Some(&without_mqtt))
            .iter()
            .any(|c| c.text == "get mqtt.status"));
    }

    #[test]
    fn mcep_v4_feature_gating_power_alerts_spooler_and_security() {
        use meshcore_protocol::mcrs::McepFeature;

        // Full MCEP v4 context has zero duplicate command texts on both targets.
        let full_v4 = McrsInfo {
            version: 4,
            board: 1,
            role: 1,
            counter: 410,
            caps: u32::MAX,
            product_version: "ommesh-fw 0.14.0".into(),
            features: vec![
                McepFeature { id: FEAT_ALERTS, version: 1 },
                McepFeature { id: FEAT_ALERT_PIEZO, version: 1 },
                McepFeature { id: FEAT_ALERT_REMINDER, version: 1 },
                McepFeature { id: FEAT_SPOOLER, version: 2 },
            ],
        };
        for target in [CliTarget::Node, CliTarget::Radio] {
            let all = commands_for(target, Some(&CliContext { mcrs: Some(full_v4.clone()), is_rs: true }));
            let unique: HashSet<&str> = all.iter().map(|c| c.text.as_str()).collect();
            assert_eq!(unique.len(), all.len(), "duplicate command in {target:?}");
        }

        // Repeater with MCEP v4 + FEAT_SPOOLER + CAP_ADC_MULT + CAP_ROOM sees spooler, batt.*, room.*, mcep, ro.password.
        let spooler_rep = CliContext {
            mcrs: Some(McrsInfo {
                version: 4,
                board: 1,
                role: 1,
                counter: 410,
                caps: CAP_WIFI | CAP_ADC_MULT | CAP_ROOM | CAP_SCREEN | CAP_GPS | CAP_OTA | CAP_BLE_OTA,
                product_version: "ommesh-fw 0.14.0".into(),
                features: vec![McepFeature { id: FEAT_SPOOLER, version: 2 }],
            }),
            is_rs: true,
        };
        let node_cmds = commands_for(CliTarget::Node, Some(&spooler_rep));
        for expected in [
            "mcep",
            "mcep features",
            "get features",
            "get batt.cutoff",
            "set batt.cutoff ",
            "get batt.resume",
            "get batt.sleep",
            "get adc.multiplier.unit",
            "set adc.multiplier.lsb ",
            "get ro.password",
            "set ro.password ",
            "get acl",
            "get spooler",
            "set spooler ",
            "spooler stats",
            "spooler ttl ",
            "spooler format",
            "spooler clear",
            "spooler acl list",
            "spooler acl add ",
            "spooler acl del ",
            "room.post ",
            "room.stats",
            "room.clear",
            "fw confirm",
            "fw ble open",
            "fw ble stop",
        ] {
            assert!(
                node_cmds.iter().any(|c| c.text == expected),
                "missing repeater command {expected}"
            );
        }
        assert!(!node_cmds.iter().any(|c| c.text.starts_with("catchup")));
        assert!(!node_cmds.iter().any(|c| c.text == "alert"));

        // Repeater WITHOUT FEAT_SPOOLER hides spooler commands.
        let plain_rep = CliContext {
            mcrs: Some(McrsInfo {
                version: 4,
                board: 7,
                role: 1,
                counter: 410,
                caps: CAP_OTA,
                product_version: "ommesh-fw 0.14.0".into(),
                features: vec![],
            }),
            is_rs: true,
        };
        let plain_cmds = commands_for(CliTarget::Node, Some(&plain_rep));
        assert!(!plain_cmds.iter().any(|c| c.text.contains("spooler")));
        assert!(!plain_cmds.iter().any(|c| c.text.starts_with("get batt.")));
        assert!(!plain_cmds.iter().any(|c| c.text.starts_with("room.")));

        // Companion with FEAT_ALERTS only (like heltec-paper, no piezo/reminder) sees LED/pattern/quiet but hides alert.tone and alert.reminder.
        let paper_comp = CliContext {
            mcrs: Some(McrsInfo {
                version: 4,
                board: 6,
                role: 2,
                counter: 410,
                caps: CAP_WIFI | CAP_SCREEN | CAP_ADC_MULT,
                product_version: "ommesh-fw 0.14.0".into(),
                features: vec![McepFeature { id: FEAT_ALERTS, version: 1 }],
            }),
            is_rs: true,
        };
        let paper_cmds = commands_for(CliTarget::Radio, Some(&paper_comp));
        assert!(paper_cmds.iter().any(|c| c.text == "alert"));
        assert!(paper_cmds.iter().any(|c| c.text == "get alert.led"));
        assert!(paper_cmds.iter().any(|c| c.text == "set alert.quiet "));
        assert!(paper_cmds.iter().any(|c| c.text == "get wifi.pwd"));
        assert!(paper_cmds.iter().any(|c| c.text == "get prefs.status"));
        assert!(paper_cmds.iter().any(|c| c.text == "prefs save"));
        assert!(!paper_cmds.iter().any(|c| c.text == "get alert.tone"));
        assert!(!paper_cmds.iter().any(|c| c.text == "get alert.reminder"));

        // Companion with piezo + reminder features exposes alert.tone and alert.reminder.
        let piezo_comp = CliContext {
            mcrs: Some(McrsInfo {
                version: 4,
                board: 1,
                role: 2,
                counter: 410,
                caps: CAP_SCREEN | CAP_ADC_MULT,
                product_version: "ommesh-fw 0.14.0".into(),
                features: vec![
                    McepFeature { id: FEAT_ALERTS, version: 1 },
                    McepFeature { id: FEAT_ALERT_PIEZO, version: 1 },
                    McepFeature { id: FEAT_ALERT_REMINDER, version: 1 },
                ],
            }),
            is_rs: true,
        };
        let piezo_cmds = commands_for(CliTarget::Radio, Some(&piezo_comp));
        assert!(piezo_cmds.iter().any(|c| c.text == "set alert.tone "));
        assert!(piezo_cmds.iter().any(|c| c.text == "set alert.reminder "));

        // Masking and danger checks for new commands.
        assert_eq!(mask_sensitive_command("set ro.password secret123"), "set ro.password ••••");
        assert!(is_dangerous_command("spooler format"));
        assert!(is_dangerous_command("spooler clear"));
        assert!(is_dangerous_command("room.clear"));
        assert!(is_dangerous_command("set ro.password secret"));
        assert!(is_dangerous_command("set ro.password"));
        assert!(is_dangerous_command("fw ble open"));
        assert!(!is_dangerous_command("spooler stats"));
        assert!(!is_dangerous_command("room.stats"));
    }
}
