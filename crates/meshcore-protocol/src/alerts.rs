//! Companion-local sound & light alert CLI codec + MCEP v4 BLE focus constants.
//! All alert configuration, preview, silence, and reminder settings travel over
//! standard Companion CLI (`get alert`, `set alert ...`, `alert test ...`, `alert stop`),
//! gated by versioned MCEP v4 features (`FEAT_ALERTS`, `FEAT_ALERT_PIEZO`,
//! `FEAT_ALERT_EXT_LED`, `FEAT_ALERT_FOCUS`, `FEAT_ALERT_REMINDER`).
use serde::{Deserialize, Serialize};

pub const FOCUS_SUB: u8 = 0x07;
pub const LED_ONBOARD: u8 = 1;
pub const PIEZO_SINGLE: u8 = 2;
pub const PIEZO_BRIDGE: u8 = 4;
pub const LED_EXTERNAL: u8 = 8;

pub const GET: u8 = 0;
pub const SET: u8 = 1;
pub const TEST: u8 = 2;
pub const SILENCE: u8 = 3;

pub const REMINDER_MAX_MINUTES: u16 = 1440;

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ReminderReport {
    pub minutes: u16,
    pub durable: bool,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Report {
    pub outputs: u8,
    pub durable: bool,
    pub profile: [u8; 7],
}

pub fn valid_profile(p: &[u8; 7], outputs: u8) -> bool {
    let a = u16::from_le_bytes([p[3], p[4]]);
    let b = u16::from_le_bytes([p[5], p[6]]);
    outputs & !0x0F == 0
        && match p[0] {
            0 => true,
            1 => outputs & LED_ONBOARD != 0,
            2 => outputs & LED_EXTERNAL != 0,
            _ => false,
        }
        && match p[1] {
            0 => true,
            1 => outputs & PIEZO_SINGLE != 0,
            2 => outputs & PIEZO_BRIDGE != 0,
            _ => false,
        }
        && p[2] <= 2
        && ((a == 0xFFFF && b == 0xFFFF) || (a < 1440 && b < 1440 && a != b))
}

fn led_tok(v: u8) -> Option<&'static str> {
    match v {
        0 => Some("off"),
        1 => Some("stock"),
        2 => Some("ext"),
        _ => None,
    }
}

fn tone_tok(v: u8) -> Option<&'static str> {
    match v {
        0 => Some("off"),
        1 => Some("single"),
        2 => Some("bridge"),
        _ => None,
    }
}

fn pat_tok(v: u8) -> Option<&'static str> {
    match v {
        0 => Some("tiny"),
        1 => Some("two"),
        2 => Some("three"),
        _ => None,
    }
}

fn parse_led_tok(s: &str) -> Option<u8> {
    match s {
        "off" | "0" => Some(0),
        "stock" | "onboard" | "1" => Some(1),
        "ext" | "external" | "2" => Some(2),
        _ => None,
    }
}

fn parse_tone_tok(s: &str) -> Option<u8> {
    match s {
        "off" | "0" => Some(0),
        "single" | "1" => Some(1),
        "bridge" | "2" => Some(2),
        _ => None,
    }
}

fn parse_pat_tok(s: &str) -> Option<u8> {
    match s {
        "tiny" | "0" => Some(0),
        "two" | "1" => Some(1),
        "three" | "2" => Some(2),
        _ => None,
    }
}

fn parse_hhmm(s: &str) -> Option<u16> {
    let (h, m) = s.split_once(':')?;
    if m.len() != 2 || h.is_empty() || h.len() > 2 {
        return None;
    }
    let hh: u16 = h.parse().ok()?;
    let mm: u16 = m.parse().ok()?;
    (hh < 24 && mm < 60).then_some(hh * 60 + mm)
}

fn format_quiet(p: &[u8; 7]) -> Option<String> {
    let from = u16::from_le_bytes([p[3], p[4]]);
    let to = u16::from_le_bytes([p[5], p[6]]);
    if from == 0xFFFF && to == 0xFFFF {
        return Some("off".to_string());
    }
    if from < 1440 && to < 1440 && from != to {
        return Some(format!(
            "{:02}:{:02}-{:02}:{:02}",
            from / 60,
            from % 60,
            to / 60,
            to % 60
        ));
    }
    None
}

/// Format atomic CLI apply command: `set alert <led> <tone> <pat> <quiet> [rem]`.
pub fn format_cli_set_alert(
    profile: &[u8; 7],
    outputs: u8,
    reminder: Option<u16>,
) -> Option<String> {
    if !valid_profile(profile, outputs) {
        return None;
    }
    let led = led_tok(profile[0])?;
    let tone = tone_tok(profile[1])?;
    let pat = pat_tok(profile[2])?;
    let quiet = format_quiet(profile)?;
    if let Some(mins) = reminder {
        if mins > REMINDER_MAX_MINUTES {
            return None;
        }
        Some(format!("set alert {led} {tone} {pat} {quiet} {mins}"))
    } else {
        Some(format!("set alert {led} {tone} {pat} {quiet}"))
    }
}

/// Format CLI draft preview command: `alert test <led> <tone> <pat>` (or `alert stop` if silent).
pub fn format_cli_preview(profile: &[u8; 7], outputs: u8) -> Option<String> {
    if !valid_profile(profile, outputs) {
        return None;
    }
    if profile[0] == 0 && profile[1] == 0 {
        return Some("alert stop".to_string());
    }
    let led = led_tok(profile[0])?;
    let tone = tone_tok(profile[1])?;
    let pat = pat_tok(profile[2])?;
    Some(format!("alert test {led} {tone} {pat}"))
}

/// Format CLI reminder command: `set alert.reminder <minutes>`.
pub fn format_cli_set_reminder(minutes: u16) -> Option<String> {
    (minutes <= REMINDER_MAX_MINUTES).then(|| format!("set alert.reminder {minutes}"))
}

/// Parse `get alert` CLI reply:
/// `> led:stock tone:bridge pat:tiny quiet:22:00-07:00 rem:15m out:0x0F saved:1`
pub fn parse_cli_alert_status(raw: &str) -> Option<(Report, ReminderReport)> {
    let trimmed = raw.trim().strip_prefix('>').unwrap_or(raw).trim();
    let mut led: Option<u8> = None;
    let mut tone: Option<u8> = None;
    let mut pat: Option<u8> = None;
    let mut quiet: Option<(u16, u16)> = None;
    let mut rem: Option<u16> = None;
    let mut outs: Option<u8> = None;
    let mut saved: Option<bool> = None;

    for tok in trimmed.split_whitespace() {
        let Some((k, v)) = tok.split_once(':') else {
            continue;
        };
        match k {
            "led" => led = parse_led_tok(v),
            "tone" => tone = parse_tone_tok(v),
            "pat" => pat = parse_pat_tok(v),
            "quiet" => {
                quiet = if v == "off" || v == "none" {
                    Some((0xFFFF, 0xFFFF))
                } else {
                    let (a, b) = v.split_once('-')?;
                    let fa = parse_hhmm(a)?;
                    let fb = parse_hhmm(b)?;
                    (fa != fb).then_some((fa, fb))
                };
            }
            "rem" => {
                rem = if v == "off" {
                    Some(0)
                } else {
                    let num = v.strip_suffix('m').unwrap_or(v);
                    let m: u16 = num.parse().ok()?;
                    (m <= REMINDER_MAX_MINUTES).then_some(m)
                };
            }
            "out" => {
                let hex = v.strip_prefix("0x").or_else(|| v.strip_prefix("0X"))?;
                outs = u8::from_str_radix(hex, 16).ok();
            }
            "saved" => {
                saved = match v {
                    "0" => Some(false),
                    "1" => Some(true),
                    _ => None,
                };
            }
            _ => {}
        }
    }

    let (from, to) = quiet?;
    let outputs = outs?;
    let durable = saved?;
    let from_b = from.to_le_bytes();
    let to_b = to.to_le_bytes();
    let profile = [led?, tone?, pat?, from_b[0], from_b[1], to_b[0], to_b[1]];
    if !valid_profile(&profile, outputs) {
        return None;
    }
    let minutes = rem.unwrap_or(0);
    Some((
        Report {
            outputs,
            durable,
            profile,
        },
        ReminderReport { minutes, durable },
    ))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cli_roundtrip_and_validation() {
        let p = [1, 2, 0, 0x64, 5, 0xa4, 1]; // stock, bridge, tiny, 23:00-07:00
        let cmd = format_cli_set_alert(&p, 0x0F, Some(15)).unwrap();
        assert_eq!(cmd, "set alert stock bridge tiny 23:00-07:00 15");
        assert_eq!(
            format_cli_preview(&p, 0x0F).unwrap(),
            "alert test stock bridge tiny"
        );
        assert!(format_cli_set_alert(&p, 0x01, None).is_none()); // bridge unsupported

        let reply = "> led:stock tone:bridge pat:tiny quiet:23:00-07:00 rem:15m out:0x0F saved:1";
        let (rep, rem) = parse_cli_alert_status(reply).unwrap();
        assert_eq!(rep.outputs, 0x0F);
        assert!(rep.durable);
        assert_eq!(rep.profile, p);
        assert_eq!(rem, ReminderReport { minutes: 15, durable: true });

        let ext_reply = "> led:ext tone:off pat:two quiet:off rem:off out:0x0F saved:0";
        let (rep2, rem2) = parse_cli_alert_status(ext_reply).unwrap();
        assert_eq!(rep2.profile, [2, 0, 1, 255, 255, 255, 255]);
        assert!(!rep2.durable);
        assert_eq!(rem2.minutes, 0);

        // Reject invalid outputs or mismatched LED
        assert!(parse_cli_alert_status("> led:ext tone:off pat:tiny quiet:off rem:off out:0x07 saved:1").is_none());
        assert!(parse_cli_alert_status("Unknown command").is_none());
    }
}
