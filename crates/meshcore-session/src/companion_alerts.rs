use super::*;
use meshcore_protocol::alerts::{self, ReminderReport, Report};
use meshcore_protocol::mcrs::{
    has_feature, FEAT_ALERTS, FEAT_ALERT_EXT_LED, FEAT_ALERT_FOCUS, FEAT_ALERT_PIEZO,
    FEAT_ALERT_REMINDER, ROLE_COMPANION,
};
use std::sync::atomic::{AtomicU32, Ordering};

const FOCUS_LOCAL_OP: u8 = 4;
const REMINDER_GET_LOCAL_OP: u8 = 5;
const REMINDER_SET_LOCAL_OP: u8 = 6;
const SETTINGS_GET_LOCAL_OP: u8 = 7;
const SETTINGS_SET_LOCAL_OP: u8 = 8;

// Local connection epoch, not an identifier on air. Fresh across new session objects as well.
static NEXT_LINK: AtomicU32 = AtomicU32::new(1);

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AlertStatus {
    pub link: u32,
    pub piezo_supported: bool,
    pub ext_led_supported: bool,
    pub focus_supported: bool,
    pub reminder_supported: bool,
    pub reminder_phase: &'static str,
    pub reminder_report: Option<ReminderReport>,
    pub discovery: &'static str,
    pub phase: &'static str,
    pub report: Option<Report>,
}

impl MeshSession {
    pub(super) fn alerts_link_started(&mut self) {
        self.alerts = AlertStatus {
            link: NEXT_LINK.fetch_add(1, Ordering::Relaxed),
            discovery: "probing",
            ..Default::default()
        };
    }

    pub(super) fn alerts_discovered(&mut self, info: Option<&McrsInfo>) {
        if self.alerts.link == 0 {
            return;
        }
        let supported = info.is_some_and(|i| {
            i.role == ROLE_COMPANION && has_feature(Some(i), FEAT_ALERTS, 1)
        });
        let piezo_supported = supported && has_feature(info, FEAT_ALERT_PIEZO, 1);
        let ext_led_supported = supported && has_feature(info, FEAT_ALERT_EXT_LED, 1);
        let focus_supported = supported && has_feature(info, FEAT_ALERT_FOCUS, 1);
        let reminder_supported = supported && has_feature(info, FEAT_ALERT_REMINDER, 1);

        let caps_changed = !supported
            || self.alerts.piezo_supported != piezo_supported
            || self.alerts.ext_led_supported != ext_led_supported
            || self.alerts.reminder_supported != reminder_supported;
        if caps_changed {
            self.alerts.report = None;
            self.alerts.phase = "";
            self.alerts.reminder_report = None;
            self.alerts.reminder_phase = "";
        }
        self.alerts.piezo_supported = piezo_supported;
        self.alerts.ext_led_supported = ext_led_supported;
        self.alerts.focus_supported = focus_supported;
        self.alerts.reminder_supported = reminder_supported;
        self.alerts.discovery = if supported {
            "supported"
        } else {
            "unsupported"
        };
    }

    pub(super) fn alerts_discovery_failed(&mut self) {
        self.alerts = AlertStatus {
            link: self.alerts.link,
            discovery: "unverified",
            ..Default::default()
        };
    }

    fn alert_cli_busy(&self) -> bool {
        self.pending.values().any(|p| {
            matches!(
                p,
                PendingOp::QuietCli {
                    kind: QuietCliKind::AlertGet { .. }
                        | QuietCliKind::AlertSet { .. }
                        | QuietCliKind::AlertPreview { .. }
                        | QuietCliKind::AlertStop { .. },
                    ..
                }
            )
        })
    }

    pub fn companion_alerts(
        &mut self,
        link: u32,
        op: u8,
        draft: &[u8],
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = Vec::new();
        if op == FOCUS_LOCAL_OP {
            if link == 0
                || self.alerts.link != link
                || !self.alerts.focus_supported
                || self.status != SessionStatus::Ready
                || !matches!(draft.len(), 0 | 32)
            {
                return out;
            }
            if let Some(client) = self.client.as_mut() {
                let payload = if draft.is_empty() { None } else { Some(draft) };
                let (_, effects) = client.enqueue_mcrs(alerts::FOCUS_SUB, payload);
                self.translate_client_effects(effects, now_ms, &mut out);
            }
            return out;
        }

        if link == 0
            || self.alerts.link != link
            || self.alerts.discovery != "supported"
            || self.status != SessionStatus::Ready
            || self.self_info.is_none()
            || !self.has_own_cli()
            || self.alert_cli_busy()
        {
            return out;
        }

        match op {
            alerts::GET | SETTINGS_GET_LOCAL_OP | REMINDER_GET_LOCAL_OP => {
                if !draft.is_empty() {
                    return out;
                }
                self.alerts.phase = "busy";
                if self.alerts.reminder_supported {
                    self.alerts.reminder_phase = "busy";
                }
                self.enqueue_quiet_cli("get alert", QuietCliKind::AlertGet { link }, now_ms, &mut out);
                out.push(SessionEffect::MetaChanged);
            }
            alerts::SET => {
                let Some(outputs) = self.alerts.report.as_ref().map(|r| r.outputs) else {
                    return out;
                };
                if self.alerts.phase == "unverified" {
                    return out;
                }
                let Ok(profile) = <[u8; 7]>::try_from(draft) else {
                    return out;
                };
                let Some(cmd) = alerts::format_cli_set_alert(&profile, outputs, None) else {
                    return out;
                };
                self.alerts.phase = "busy";
                self.enqueue_quiet_cli(
                    &cmd,
                    QuietCliKind::AlertSet {
                        link,
                        expected_profile: Some(profile),
                        expected_reminder: None,
                    },
                    now_ms,
                    &mut out,
                );
                out.push(SessionEffect::MetaChanged);
            }
            REMINDER_SET_LOCAL_OP => {
                if !self.alerts.reminder_supported
                    || self.alerts.reminder_report.is_none()
                    || self.alerts.reminder_phase == "unverified"
                {
                    return out;
                }
                let Ok(bytes) = <[u8; 2]>::try_from(draft) else {
                    return out;
                };
                let mins = u16::from_le_bytes(bytes);
                let Some(cmd) = alerts::format_cli_set_reminder(mins) else {
                    return out;
                };
                self.alerts.reminder_phase = "busy";
                self.enqueue_quiet_cli(
                    &cmd,
                    QuietCliKind::AlertSet {
                        link,
                        expected_profile: None,
                        expected_reminder: Some(mins),
                    },
                    now_ms,
                    &mut out,
                );
                out.push(SessionEffect::MetaChanged);
            }
            SETTINGS_SET_LOCAL_OP => {
                let Some((&mask, bytes)) = draft.split_first() else {
                    return out;
                };
                let (profile_slice, rem_slice) = match mask {
                    1 if bytes.len() == 7 => (Some(bytes), None),
                    2 if bytes.len() == 2 => (None, Some(bytes)),
                    3 if bytes.len() == 9 => (Some(&bytes[..7]), Some(&bytes[7..])),
                    _ => return out,
                };
                let expected_profile = match profile_slice {
                    Some(p) => {
                        if self.alerts.phase == "unverified" {
                            return out;
                        }
                        let Ok(arr) = <[u8; 7]>::try_from(p) else {
                            return out;
                        };
                        Some(arr)
                    }
                    None => None,
                };
                let expected_reminder = match rem_slice {
                    Some(m) => {
                        if !self.alerts.reminder_supported
                            || self.alerts.reminder_report.is_none()
                            || self.alerts.reminder_phase == "unverified"
                        {
                            return out;
                        }
                        let Ok(arr) = <[u8; 2]>::try_from(m) else {
                            return out;
                        };
                        Some(u16::from_le_bytes(arr))
                    }
                    None => None,
                };
                let cmd = match (expected_profile, expected_reminder) {
                    (Some(p), rem) => {
                        let Some(outputs) = self.alerts.report.as_ref().map(|r| r.outputs) else {
                            return out;
                        };
                        let Some(c) = alerts::format_cli_set_alert(&p, outputs, rem) else {
                            return out;
                        };
                        self.alerts.phase = "busy";
                        if rem.is_some() {
                            self.alerts.reminder_phase = "busy";
                        }
                        c
                    }
                    (None, Some(mins)) => {
                        let Some(c) = alerts::format_cli_set_reminder(mins) else {
                            return out;
                        };
                        self.alerts.reminder_phase = "busy";
                        c
                    }
                    (None, None) => return out,
                };
                self.enqueue_quiet_cli(
                    &cmd,
                    QuietCliKind::AlertSet {
                        link,
                        expected_profile,
                        expected_reminder,
                    },
                    now_ms,
                    &mut out,
                );
                out.push(SessionEffect::MetaChanged);
            }
            alerts::TEST => {
                let Some(outputs) = self.alerts.report.as_ref().map(|r| r.outputs) else {
                    return out;
                };
                if self.alerts.phase == "unverified" {
                    return out;
                }
                let Ok(profile) = <[u8; 7]>::try_from(draft) else {
                    return out;
                };
                let Some(cmd) = alerts::format_cli_preview(&profile, outputs) else {
                    return out;
                };
                self.alerts.phase = "busy";
                self.enqueue_quiet_cli(
                    &cmd,
                    QuietCliKind::AlertPreview { link },
                    now_ms,
                    &mut out,
                );
                out.push(SessionEffect::MetaChanged);
            }
            alerts::SILENCE => {
                if !draft.is_empty()
                    || self.alerts.report.is_none()
                    || self.alerts.phase == "unverified"
                {
                    return out;
                }
                self.alerts.phase = "busy";
                self.enqueue_quiet_cli(
                    "alert stop",
                    QuietCliKind::AlertStop { link },
                    now_ms,
                    &mut out,
                );
                out.push(SessionEffect::MetaChanged);
            }
            _ => {}
        }
        out
    }

    pub(super) fn handle_alert_quiet_cli(
        &mut self,
        kind: QuietCliKind,
        reply: Option<String>,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> (bool, bool) {
        let reply_ok = |r: &Option<String>| {
            r.as_deref().is_some_and(|s| {
                let t = s.trim();
                !t.is_empty()
                    && !t.starts_with("Err")
                    && !t.starts_with("err")
                    && !t.starts_with("ERR")
                    && !t.starts_with("Unknown")
            })
        };
        match kind {
            QuietCliKind::AlertGet { link } => {
                if self.alerts.link != link || self.alerts.discovery != "supported" {
                    return (false, false);
                }
                if let Some(raw) = reply {
                    if let Some((report, reminder)) = alerts::parse_cli_alert_status(&raw) {
                        self.alerts.report = Some(report);
                        self.alerts.phase = "";
                        if self.alerts.reminder_supported {
                            self.alerts.reminder_report = Some(reminder);
                            self.alerts.reminder_phase = "";
                        }
                        return (true, false);
                    }
                }
                self.alerts.phase = "unverified";
                if self.alerts.reminder_supported {
                    self.alerts.reminder_phase = "unverified";
                }
                (true, false)
            }
            QuietCliKind::AlertSet {
                link,
                expected_profile,
                expected_reminder,
            } => {
                if self.alerts.link != link || self.alerts.discovery != "supported" {
                    return (false, false);
                }
                if reply_ok(&reply) {
                    // Optimistically reflect confirmed values, then read back live state via `get alert`.
                    if let (Some(p), Some(r)) = (expected_profile, self.alerts.report.as_mut()) {
                        r.profile = p;
                    }
                    if let (Some(m), Some(rem)) =
                        (expected_reminder, self.alerts.reminder_report.as_mut())
                    {
                        rem.minutes = m;
                    }
                    self.enqueue_quiet_cli(
                        "get alert",
                        QuietCliKind::AlertGet { link },
                        now_ms,
                        out,
                    );
                    return (true, false);
                }
                if expected_profile.is_some() {
                    self.alerts.phase = "unverified";
                }
                if expected_reminder.is_some() {
                    self.alerts.reminder_phase = "unverified";
                }
                (true, false)
            }
            QuietCliKind::AlertPreview { link } | QuietCliKind::AlertStop { link } => {
                if self.alerts.link != link || self.alerts.discovery != "supported" {
                    return (false, false);
                }
                self.alerts.phase = if reply_ok(&reply) { "" } else { "unverified" };
                (true, false)
            }
            _ => (false, false),
        }
    }
}
