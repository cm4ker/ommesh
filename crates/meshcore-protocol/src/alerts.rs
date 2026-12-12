//! Proposed companion-local notification policy, MCRS alerts schemas v1/v2.
//! No new air packets. Capability numbers are provisional, shared with the firmware WIP.
use serde::{Deserialize, Serialize};

pub const CAP: u32 = 1 << 18;
pub const SUB: u8 = 0x06;
pub const CAP_EXTERNAL_LED: u32 = 1 << 19; // advertised in addition to CAP
pub const V1: u8 = 1;
pub const V2: u8 = 2;
pub const LED_ONBOARD: u8 = 1;
pub const LED_EXTERNAL: u8 = 8;
pub const GET: u8 = 0;
pub const SET: u8 = 1;
pub const TEST: u8 = 2;
pub const SILENCE: u8 = 3;

pub const CAP_REMINDER: u32 = 1 << 22; // Legacy Lab; not a public capability.
pub const CAP_OFFLINE_REPEAT: u32 = 1 << 24; // Timer only; no mailbox or read receipts.
pub const REMINDER_SUB: u8 = 0x08;
pub const REMINDER_SCHEMA: u8 = 1;
pub const REMINDER_MAX_MINUTES: u16 = 1440;

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ReminderReport {
    pub minutes: u16,
    pub durable: bool,
}

pub fn reminder_request(op: u8, draft: &[u8]) -> Option<Vec<u8>> {
    match (op, draft) {
        (GET, []) => Some(vec![REMINDER_SCHEMA, GET]),
        (SET, [lo, hi]) if u16::from_le_bytes([*lo, *hi]) <= REMINDER_MAX_MINUTES => {
            Some(vec![REMINDER_SCHEMA, SET, *lo, *hi])
        }
        _ => None,
    }
}

/// Frame::Mcrs excludes opcode 0x70 but includes the sub-opcode.
pub fn read_reminder_report(payload: &[u8], op: u8) -> Option<ReminderReport> {
    match payload {
        [REMINDER_SUB, REMINDER_SCHEMA, got, lo, hi, durable]
            if matches!(op, GET | SET) && *got == op && *durable <= 1 =>
        {
            let minutes = u16::from_le_bytes([*lo, *hi]);
            (minutes <= REMINDER_MAX_MINUTES).then_some(ReminderReport {
                minutes,
                durable: *durable == 1,
            })
        }
        _ => None,
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Report {
    pub outputs: u8,
    pub durable: bool,
    pub profile: [u8; 7],
}

pub fn valid_profile(version: u8, p: &[u8; 7], outputs: u8) -> bool {
    let a = u16::from_le_bytes([p[3], p[4]]);
    let b = u16::from_le_bytes([p[5], p[6]]);
    let mask = match version {
        V1 => 7,
        V2 => 15,
        _ => return false,
    };
    outputs & !mask == 0
        && match p[0] {
            0 => true,
            1 => outputs & LED_ONBOARD != 0,
            2 => version == V2 && outputs & LED_EXTERNAL != 0,
            _ => false,
        }
        && match p[1] {
            0 => true,
            1 => outputs & 2 != 0,
            2 => outputs & 4 != 0,
            _ => false,
        }
        && p[2] <= 2
        && ((a == 0xffff && b == 0xffff) || (a < 1440 && b < 1440 && a != b))
}

pub fn request(version: u8, op: u8, profile: &[u8], outputs: u8) -> Option<Vec<u8>> {
    if !matches!(version, V1 | V2) {
        return None;
    }
    match op {
        GET | SILENCE if profile.is_empty() => Some(vec![version, op]),
        SET | TEST if valid_profile(version, profile.try_into().ok()?, outputs) => {
            let mut out = vec![version, op];
            out.extend_from_slice(profile);
            Some(out)
        }
        _ => None,
    }
}

// Frame::Mcrs payload contains the sub-opcode as its first byte, but not opcode 0x70.
pub fn read_report(payload: &[u8], version: u8, expected_op: u8) -> Option<Report> {
    if payload.len() != 12
        || payload[..3] != [SUB, version, expected_op]
        || expected_op > SILENCE
        || payload[4] & !1 != 0
    {
        return None;
    }
    let profile = payload[5..].try_into().ok()?;
    valid_profile(version, &profile, payload[3]).then(|| Report {
        outputs: payload[3],
        durable: payload[4] == 1,
        profile,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn exact_contract() {
        let p = [1, 2, 2, 0x64, 5, 0xa4, 1]; // 23:00–07:00
        assert_eq!(
            request(V1, TEST, &p, 5).unwrap(),
            [1, 2, 1, 2, 2, 0x64, 5, 0xa4, 1]
        );
        assert!(request(V1, SET, &p, 3).is_none());
        for op in [GET, SILENCE] {
            assert!(request(V1, op, &p, 7).is_none());
        }
        let response = [6, 1, 0, 5, 1, 1, 2, 2, 0x64, 5, 0xa4, 1];
        assert_eq!(read_report(&response, V1, GET).unwrap().profile, p);
        for (i, v) in [
            (0, 5),
            (1, 2),
            (2, 1),
            (3, 13),
            (4, 2),
            (5, 2),
            (6, 3),
            (7, 3),
            (9, 6),
            (11, 6),
        ] {
            let mut bad = response;
            bad[i] = v;
            assert!(read_report(&bad, V1, GET).is_none());
        }
        assert!(read_report(&response[..11], V1, GET).is_none());
        let mut extra = response.to_vec();
        extra.push(0);
        assert!(read_report(&extra, V1, GET).is_none());
        assert!(valid_profile(V1, &[0, 0, 0, 255, 255, 255, 255], 0));
        assert!(!valid_profile(V1, &[0, 0, 0, 255, 255, 0, 0], 7));
        assert!(!valid_profile(V1, &[0, 0, 0, 0, 0, 0, 0], 7));
    }

    #[test]
    fn v2_accepts_only_advertised_external_led_and_exact_schema() {
        let p = [2, 0, 1, 255, 255, 255, 255];
        let body = [6, 2, 2, 8, 0, 2, 0, 1, 255, 255, 255, 255];
        assert_eq!(
            request(V2, TEST, &p, LED_EXTERNAL).unwrap(),
            [2, 2, 2, 0, 1, 255, 255, 255, 255]
        );
        assert_eq!(read_report(&body, V2, TEST).unwrap().profile, p);
        assert!(request(V2, TEST, &p, 7).is_none());
        assert!(request(V1, SET, &p, 15).is_none());
        assert!(read_report(&body, V1, TEST).is_none());
        assert!(request(3, GET, &[], 0).is_none());
        for (i, v) in [(1, 1), (3, 7), (3, 16), (4, 2), (5, 1), (5, 3), (6, 2)] {
            let mut bad = body;
            bad[i] = v;
            assert!(read_report(&bad, V2, TEST).is_none());
        }
        let mut off = body;
        off[5] = 0;
        assert!(read_report(&off, V2, TEST).is_some());
        off[1] = 1;
        assert!(read_report(&off, V1, TEST).is_none());
    }
}
