use super::*;
use meshcore_protocol::alerts::{self, ReminderReport, Report};
use std::sync::atomic::{AtomicU32, Ordering};

const FOCUS_CAP: u32 = 1 << 21;
const FOCUS_SUB: u8 = 0x07;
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
    pub schema: u8, // selected only from the current INFO response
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
        let schema = match info {
            Some(i)
                if i.role == meshcore_protocol::mcrs::ROLE_COMPANION
                    && i.version >= 1
                    && meshcore_protocol::mcrs::mcrs_board_name(i.board).is_some()
                    && has_mcrs_cap(Some(i), alerts::CAP) =>
            {
                use meshcore_protocol::mcrs::*;
                // D320 advertises this profile for known companion mappings. Keep
                // legacy T096 support and do not probe v2 on unknown/older boards.
                let public_external_profile = has_mcrs_cap(Some(i), alerts::CAP_OFFLINE_REPEAT)
                    && matches!(i.board, BOARD_HELTEC_V4 | BOARD_HELTEC_V3 | BOARD_XIAO_C6
                        | BOARD_T_ECHO | BOARD_PRO_MICRO | BOARD_HELTEC_T114 | BOARD_T3S3);
                if has_mcrs_cap(Some(i), alerts::CAP_EXTERNAL_LED)
                    && (i.board == BOARD_HELTEC_T096 || public_external_profile)
                {
                    alerts::V2
                } else {
                    alerts::V1
                }
            }
            _ => 0,
        };
        // Never reuse a previous shape/output mask, including across INFO changes on one link.
        let schema_changed = self.alerts.schema != schema;
        if schema_changed || schema == 0 {
            self.alerts.report = None;
            self.alerts.phase = "";
        }
        self.alerts.schema = schema;
        self.alerts.focus_supported = schema == alerts::V2 && has_mcrs_cap(info, FOCUS_CAP)
            && info.is_some_and(|i| i.board == meshcore_protocol::mcrs::BOARD_HELTEC_T096);
        // Both capabilities use the same local timer command. Neither negotiates message transport.
        let reminder_supported = schema != 0
            && (has_mcrs_cap(info, alerts::CAP_OFFLINE_REPEAT)
                || has_mcrs_cap(info, alerts::CAP_REMINDER));
        if schema_changed || !reminder_supported || self.alerts.reminder_supported != reminder_supported {
            self.alerts.reminder_report = None;
            self.alerts.reminder_phase = "";
        }
        self.alerts.reminder_supported = reminder_supported;
        self.alerts.discovery = if schema != 0 {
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

    pub fn companion_alerts(
        &mut self,
        link: u32,
        op: u8,
        draft: &[u8],
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = vec![];
        if matches!(op, SETTINGS_GET_LOCAL_OP | SETTINGS_SET_LOCAL_OP) {
            return self.companion_settings(link, op, draft, now_ms);
        }
        if matches!(op, REMINDER_GET_LOCAL_OP | REMINDER_SET_LOCAL_OP) {
            let wire_op = if op == REMINDER_GET_LOCAL_OP { alerts::GET } else { alerts::SET };
            return self.companion_reminder(link, wire_op, draft, now_ms);
        }
        if op == FOCUS_LOCAL_OP {
            if link == 0 || self.alerts.link != link || !self.alerts.focus_supported
                || self.status != SessionStatus::Ready || !matches!(draft.len(), 0 | 32)
            {
                return out;
            }
            if let Some(client) = self.client.as_mut() {
                let mut body = Vec::with_capacity(draft.len() + 1);
                body.push(1);
                body.extend_from_slice(draft);
                let (_, effects) = client.enqueue_mcrs(FOCUS_SUB, Some(&body));
                self.translate_client_effects(effects, now_ms, &mut out);
            }
            return out;
        }
        if link == 0
            || self.alerts.link != link
            || self.alerts.discovery != "supported"
            || self.status != SessionStatus::Ready
            || self.self_info.is_none()
            || self
                .pending
                .values()
                .any(|p| matches!(p, PendingOp::CompanionAlerts { .. }))
        {
            return out;
        }
        if op != alerts::GET
            && (self.alerts.report.is_none() || self.alerts.phase == "unverified")
        {
            return out;
        }
        let outputs = self.alerts.report.as_ref().map_or(0, |r| r.outputs);
        if let Some(body) = alerts::request(self.alerts.schema, op, draft, outputs) {
            let expected = if op == alerts::SET {
                draft.try_into().ok()
            } else {
                None
            };
            self.queue_alert_op(link, op, expected, &body, now_ms, &mut out);
            self.alerts.phase = "busy";
            out.push(SessionEffect::MetaChanged);
        }
        out
    }
    /// One local UI operation; never sends a combined command over BLE.
    /// Both lanes reserve their pending operation before returning to the UI;
    /// the same MeshClient serializes the original wire commands and readbacks.
    fn companion_settings(
        &mut self,
        link: u32,
        op: u8,
        draft: &[u8],
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = vec![];
        if link == 0 || self.alerts.link != link || self.alerts.discovery != "supported"
            || self.status != SessionStatus::Ready || self.self_info.is_none() || self.client.is_none()
            || self.pending.values().any(|p| matches!(
                p, PendingOp::CompanionAlerts { .. } | PendingOp::CompanionReminder { .. }
            ))
        {
            return out;
        }
        if op == SETTINGS_GET_LOCAL_OP {
            if !draft.is_empty() { return out; }
            out.extend(self.companion_alerts(link, alerts::GET, &[], now_ms));
            if self.reminder_on_link(link) {
                out.extend(self.companion_reminder(link, alerts::GET, &[], now_ms));
            }
            return out;
        }
        let Some((&mask, bytes)) = draft.split_first() else { return out; };
        let (profile, reminder) = match mask {
            1 if bytes.len() == 7 => (Some(bytes), None),
            2 if bytes.len() == 2 => (None, Some(bytes)),
            3 if bytes.len() == 9 => (Some(&bytes[..7]), Some(&bytes[7..])),
            _ => return out,
        };
        // A bad draft/unsupported lane must not partially apply the other lane.
        if profile.is_some_and(|p| self.alerts.phase == "unverified" ||
            self.alerts.report.as_ref().is_none_or(|r|
                alerts::request(self.alerts.schema, alerts::SET, p, r.outputs).is_none()))
            || reminder.is_some_and(|m| !self.reminder_on_link(link) ||
                self.alerts.reminder_report.is_none() || self.alerts.reminder_phase == "unverified" ||
                alerts::reminder_request(alerts::SET, m).is_none())
        {
            return out;
        }
        if let Some(p) = profile {
            out.extend(self.companion_alerts(link, alerts::SET, p, now_ms));
        }
        if let Some(m) = reminder {
            out.extend(self.companion_reminder(link, alerts::SET, m, now_ms));
        }
        out
    }

    fn companion_reminder(
        &mut self,
        link: u32,
        op: u8,
        draft: &[u8],
        now_ms: i64,
    ) -> Vec<SessionEffect> {
        let mut out = vec![];
        if !self.reminder_on_link(link)
            || self.status != SessionStatus::Ready
            || self.self_info.is_none()
            || self.client.is_none()
            || (op == alerts::SET
                && (self.alerts.reminder_report.is_none() || self.alerts.reminder_phase == "unverified"))
            || self.pending.values().any(|p| matches!(p, PendingOp::CompanionReminder { .. }))
        {
            return out;
        }
        if let Some(body) = alerts::reminder_request(op, draft) {
            let expected = if op == alerts::SET {
                <[u8; 2]>::try_from(draft).ok().map(u16::from_le_bytes)
            } else {
                None
            };
            self.queue_reminder_op(link, op, expected, &body, now_ms, &mut out);
            self.alerts.reminder_phase = "busy";
            out.push(SessionEffect::MetaChanged);
        }
        out
    }

    fn reminder_on_link(&self, link: u32) -> bool {
        link != 0 && self.alerts.link == link && self.alerts.reminder_supported
            && self.alerts.discovery == "supported"
    }

    fn queue_reminder_op(
        &mut self,
        link: u32,
        op: u8,
        expected: Option<u16>,
        body: &[u8],
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        if let Some(client) = self.client.as_mut() {
            let (id, effects) = client.enqueue_mcrs(alerts::REMINDER_SUB, Some(body));
            self.pending.insert(id, PendingOp::CompanionReminder { link, op, expected });
            self.translate_client_effects(effects, now_ms, out);
        }
    }

    pub(super) fn finish_reminder_op(
        &mut self,
        link: u32,
        op: u8,
        expected: Option<u16>,
        frames: Vec<Frame>,
        now_ms: i64,
        out: &mut Vec<SessionEffect>,
    ) -> (bool, bool) {
        if !self.reminder_on_link(link) {
            return (false, false);
        }
        let report = frames.first().and_then(|frame| match frame {
            Frame::Mcrs { payload, .. } => alerts::read_reminder_report(payload, op),
            _ => None,
        });
        let Some(report) = report else {
            return self.fail_reminder_op(link);
        };
        if op == alerts::SET {
            self.queue_reminder_op(link, alerts::GET, expected, &[alerts::REMINDER_SCHEMA, alerts::GET], now_ms, out);
            return (false, false);
        }
        self.alerts.reminder_phase = match expected {
            Some(minutes) if minutes != report.minutes => "different",
            Some(_) if report.durable => "saved",
            Some(_) => "temporary",
            None => "loaded",
        };
        self.alerts.reminder_report = Some(report);
        (true, false)
    }

    pub(super) fn fail_reminder_op(&mut self, link: u32) -> (bool, bool) {
        if !self.reminder_on_link(link) {
            return (false, false);
        }
        // Keep the last read on this link for the form, but require a new GET before another write.
        self.alerts.reminder_phase = "unverified";
        (true, false)
    }

    fn queue_alert_op(
        &mut self,
        link: u32,
        op: u8,
        expected: Option<[u8; 7]>,
        body: &[u8],
        now: i64,
        out: &mut Vec<SessionEffect>,
    ) {
        if let Some(client) = self.client.as_mut() {
            let (id, ef) = client.enqueue_mcrs(alerts::SUB, Some(body));
            self.pending
                .insert(id, PendingOp::CompanionAlerts { link, op, expected });
            self.translate_client_effects(ef, now, out);
        }
    }
    pub(super) fn finish_alert_op(
        &mut self,
        link: u32,
        op: u8,
        expected: Option<[u8; 7]>,
        frames: Vec<Frame>,
        now: i64,
        out: &mut Vec<SessionEffect>,
    ) -> (bool, bool) {
        if self.alerts.link != link || self.alerts.discovery != "supported" {
            return (false, false);
        }
        let report = frames.first().and_then(|f| match f {
            Frame::Mcrs { payload, .. } => alerts::read_report(payload, self.alerts.schema, op),
            _ => None,
        });
        let Some(report) = report else {
            return self.fail_alert_op(link);
        };
        if op == alerts::SET {
            // Do not infer persistence from SET or from the locally cached draft.
            self.queue_alert_op(
                link,
                alerts::GET,
                expected,
                &[self.alerts.schema, alerts::GET],
                now,
                out,
            );
            return (false, false);
        }
        self.alerts.phase = match op {
            alerts::GET if expected.is_some_and(|p| p != report.profile) => "different",
            alerts::GET if expected.is_some() && report.durable => "saved",
            alerts::GET if expected.is_some() => "temporary",
            alerts::TEST => "tested",
            alerts::SILENCE => "silenced",
            _ => "loaded",
        };
        // TEST and SILENCE acknowledge an action, not an authoritative settings read.
        // Never replace controls, draft, or durability status with their response.
        if op == alerts::GET {
            self.alerts.report = Some(report);
        }
        (true, false)
    }
    pub(super) fn fail_alert_op(&mut self, link: u32) -> (bool, bool) {
        if self.alerts.link != link || self.alerts.discovery != "supported" {
            return (false, false);
        }
        // Keep the same-link last-known profile mounted. It must not be used to send
        // another mutation or preview until a fresh GET verifies the current radio state.
        self.alerts.phase = "unverified";
        (true, false)
    }
}
