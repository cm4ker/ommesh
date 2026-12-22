//! MeshCore share URI (`meshcore://...`), hashtag/private channel secret,
//! and key validation utilities matching desktop `NewChat.tsx` and `ContactsPages.tsx`.
//!
//! Delegates all URI/advert parsing to `meshcore_domain::text::parse_pasted_key`,
//! channel secret derivation to `meshcore_protocol::group`, and Ed25519 key checks
//! to `meshcore_protocol::identity`.

use std::collections::hash_map::RandomState;
use std::collections::HashSet;
use std::hash::{BuildHasher, Hasher};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

use meshcore_protocol::bytes::{from_hex, to_hex};
use meshcore_protocol::codes::{ADV_TYPE_CHAT, ADV_TYPE_SENSOR};
use meshcore_protocol::packet::{parse_advert, parse_raw_packet, PAYLOAD_TYPE_ADVERT};
use meshcore_session::{
    channel_conversation, ChannelRecord, ContactRecord, SelfInfoRecord, SessionSnapshot,
};
use serde::{Deserialize, Serialize};

#[allow(unused_imports)]
pub use meshcore_domain::text::{parse_pasted_key, PastedKey};
#[allow(unused_imports)]
pub use meshcore_protocol::group::{channel_hash, hashtag_secret};
#[allow(unused_imports)]
pub use meshcore_protocol::identity::{private_key_fault, public_key_of, PrivateKeyFault};

/// Canonical secret of the default "Public" channel on every MeshCore radio.
pub const PUBLIC_CHANNEL_SECRET: &str = "8b3387e9c5cdea6ac9e5edbaa115cd72";

/// Firmware stores contact and channel names in 32 bytes including the trailing NUL byte.
pub const MAX_CONTACT_NAME_BYTES: usize = 31;
pub const MAX_CHANNEL_NAME_BYTES: usize = 31;

/// Normalized result of parsing a pasted key, channel secret, or `meshcore://...` share URI.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum ParsedShare {
    Contact(ParsedContactUri),
    Channel(ParsedChannelUri),
    PrivateKey { warning: String },
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ParsedContactUri {
    pub public_key: String,
    pub name: Option<String>,
    pub node_type: u8,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub lat: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub lon: Option<f64>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ParsedChannelUri {
    pub name: String,
    pub secret_hex: String,
}

/// Public `#hashtag` channel metadata derived via `meshcore_protocol::group::hashtag_secret`.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HashtagChannel {
    pub name: String,
    pub secret_hex: String,
    pub secret_bytes: [u8; 16],
    pub channel_hash: u8,
    pub formatted_secret: String,
    pub uri: String,
}

/// Whether a channel's encryption key is publicly known (Public or `#hashtag`) or private.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ChannelAccess {
    Public,
    Private,
}

// ---- Parsing ----

/// Parses a `meshcore://` contact/channel/advert URI or bare hex key/secret
/// using `meshcore_domain::text::parse_pasted_key`.
pub fn parse_share_input(raw: &str) -> Result<ParsedShare, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err("Empty key or meshcore:// URI".into());
    }
    match parse_pasted_key(trimmed) {
        Some(PastedKey::Contact {
            public_key,
            name,
            kind,
            lat,
            lon,
        }) => {
            let node_type = kind
                .filter(|&k| (ADV_TYPE_CHAT..=ADV_TYPE_SENSOR).contains(&k))
                .unwrap_or(ADV_TYPE_CHAT);
            Ok(ParsedShare::Contact(ParsedContactUri {
                public_key,
                name,
                node_type,
                lat,
                lon,
            }))
        }
        Some(PastedKey::Channel { name, secret_hex }) => {
            Ok(ParsedShare::Channel(ParsedChannelUri { name, secret_hex }))
        }
        Some(PastedKey::PrivateKey { .. }) => Ok(ParsedShare::PrivateKey {
            warning: "That looks like a 64-byte radio private key — do not share it or add it as a contact.".into(),
        }),
        None => Err("Unrecognized key or meshcore:// URI".into()),
    }
}

/// Parses a contact share URI or 64-hex public key.
pub fn parse_contact_uri(raw: &str) -> Result<ParsedContactUri, String> {
    match parse_share_input(raw)? {
        ParsedShare::Contact(c) => Ok(c),
        ParsedShare::Channel(_) => Err("Input is a channel secret/URI, not a contact".into()),
        ParsedShare::PrivateKey { warning } => Err(warning),
    }
}

/// Parses a channel share URI or 32-hex channel secret.
pub fn parse_channel_uri(raw: &str) -> Result<ParsedChannelUri, String> {
    match parse_share_input(raw)? {
        ParsedShare::Channel(ch) => Ok(ch),
        ParsedShare::Contact(_) => Err("Input is a contact key/URI, not a channel".into()),
        ParsedShare::PrivateKey { warning } => Err(warning),
    }
}

// ---- URI Generation ----

fn percent_encode_query(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for &b in s.as_bytes() {
        let unreserved =
            b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~');
        if unreserved {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

/// Generates a canonical `meshcore://contact/add?...` share URI that round-trips
/// through `parse_pasted_key` and desktop `readPasted`.
pub fn build_contact_uri(
    public_key_hex: &str,
    name: Option<&str>,
    node_type: Option<u8>,
    lat: Option<f64>,
    lon: Option<f64>,
) -> Result<String, String> {
    let key = validate_public_key_hex(public_key_hex)?;
    let kind = match node_type {
        Some(k) if (ADV_TYPE_CHAT..=ADV_TYPE_SENSOR).contains(&k) => k,
        Some(other) => {
            return Err(format!(
                "Contact type must be in {ADV_TYPE_CHAT}..={ADV_TYPE_SENSOR} (got {other})"
            ))
        }
        None => ADV_TYPE_CHAT,
    };

    let mut params = Vec::new();
    if let Some(n) = name.map(str::trim).filter(|n| !n.is_empty()) {
        params.push(format!("name={}", percent_encode_query(n)));
    }
    params.push(format!("public_key={key}"));
    params.push(format!("type={kind}"));
    if let (Some(la), Some(lo)) = (lat, lon) {
        if la.is_finite()
            && lo.is_finite()
            && (-90.0..=90.0).contains(&la)
            && (-180.0..=180.0).contains(&lo)
            && (la.abs() > 1e-5 || lo.abs() > 1e-5)
        {
            params.push(format!("lat={la:.6}"));
            params.push(format!("lon={lo:.6}"));
        }
    }
    Ok(format!("meshcore://contact/add?{}", params.join("&")))
}

/// Generates a share URI for a [`ContactRecord`].
pub fn contact_share_uri(contact: &ContactRecord) -> Result<String, String> {
    let has_pos = contact.lat.abs() > 1e-5 || contact.lon.abs() > 1e-5;
    build_contact_uri(
        &contact.public_key,
        if contact.name.is_empty() {
            None
        } else {
            Some(&contact.name)
        },
        Some(contact.kind),
        has_pos.then_some(contact.lat),
        has_pos.then_some(contact.lon),
    )
}

/// Generates a share URI for the connected radio's own [`SelfInfoRecord`].
pub fn self_share_uri(self_info: &SelfInfoRecord) -> Result<String, String> {
    let has_pos = self_info.lat.abs() > 1e-5 || self_info.lon.abs() > 1e-5;
    let kind = if (ADV_TYPE_CHAT..=ADV_TYPE_SENSOR).contains(&self_info.adv_type) {
        self_info.adv_type
    } else {
        ADV_TYPE_CHAT
    };
    build_contact_uri(
        &self_info.public_key,
        if self_info.name.is_empty() {
            None
        } else {
            Some(&self_info.name)
        },
        Some(kind),
        has_pos.then_some(self_info.lat),
        has_pos.then_some(self_info.lon),
    )
}

/// Generates a canonical `meshcore://channel/add?name=...&secret=...` share URI.
pub fn build_channel_uri(name: &str, secret_hex: &str) -> Result<String, String> {
    let secret = validate_channel_secret_hex(secret_hex)?;
    let trimmed = name.trim();
    if trimmed.is_empty() {
        Ok(format!("meshcore://channel/add?secret={secret}"))
    } else {
        Ok(format!(
            "meshcore://channel/add?name={}&secret={secret}",
            percent_encode_query(trimmed)
        ))
    }
}

/// Generates a share URI for a [`ChannelRecord`].
pub fn channel_share_uri(channel: &ChannelRecord) -> Result<String, String> {
    build_channel_uri(&channel.name, &channel.secret)
}

/// Wraps a raw exported MeshCore advert packet (`CMD_EXPORT_CONTACT`) as `meshcore://<hex>`.
pub fn build_advert_card_uri(raw_advert_packet: &[u8]) -> Result<String, String> {
    let packet = parse_raw_packet(raw_advert_packet)
        .ok_or_else(|| "Invalid raw MeshCore packet".to_string())?;
    if packet.payload_type != PAYLOAD_TYPE_ADVERT {
        return Err("Packet is not an advert payload".into());
    }
    parse_advert(&packet.payload).ok_or_else(|| "Truncated or invalid advert payload".to_string())?;
    Ok(format!("meshcore://{}", to_hex(raw_advert_packet)))
}

// ---- Hashtag & Private Channel Secrets + Key Validation ----

fn strip_hex_separators(raw: &str) -> String {
    raw.chars()
        .filter(|c| !c.is_whitespace() && *c != '-' && *c != ':')
        .collect::<String>()
        .to_ascii_lowercase()
}

/// Formats a hex string into space-separated groups (e.g. 4-char blocks like desktop `NewChat.tsx`).
pub fn format_hex_groups(hex: &str, group_len: usize) -> String {
    if group_len == 0 {
        return hex.to_string();
    }
    let clean = strip_hex_separators(hex);
    let mut out = String::with_capacity(clean.len() + clean.len() / group_len);
    for (idx, ch) in clean.chars().enumerate() {
        if idx > 0 && idx % group_len == 0 {
            out.push(' ');
        }
        out.push(ch);
    }
    out
}

/// Validates and normalizes a 32-hex (16-byte) channel secret (strips spaces, dashes, colons).
pub fn validate_channel_secret_hex(raw: &str) -> Result<String, String> {
    let hex = strip_hex_separators(raw);
    if hex.len() != 32 || !hex.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(format!(
            "Channel secret must be 32 hex characters (16 bytes), got {} chars",
            hex.len()
        ));
    }
    Ok(hex)
}

/// Parses a 32-hex channel secret into `[u8; 16]`.
pub fn parse_channel_secret_bytes(raw: &str) -> Result<[u8; 16], String> {
    let hex = validate_channel_secret_hex(raw)?;
    let bytes = from_hex(&hex).map_err(|e| e.to_string())?;
    bytes
        .try_into()
        .map_err(|_| "Channel secret must be exactly 16 bytes".to_string())
}

/// Validates and normalizes a 64-hex (32-byte) node public key.
pub fn validate_public_key_hex(raw: &str) -> Result<String, String> {
    let hex = strip_hex_separators(raw);
    if hex.len() != 64 || !hex.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(format!(
            "Public key must be 64 hex characters (32 bytes), got {} chars",
            hex.len()
        ));
    }
    Ok(hex)
}

/// Validates a 128-hex (64-byte) MeshCore expanded Ed25519 private key via
/// `meshcore_protocol::identity::{private_key_fault, public_key_of}` and returns
/// `(private_key, derived_public_key)`.
pub fn validate_private_key_hex(raw: &str) -> Result<([u8; 64], [u8; 32]), String> {
    let hex = strip_hex_separators(raw);
    if hex.len() != 128 || !hex.bytes().all(|b| b.is_ascii_hexdigit()) {
        return Err(format!(
            "Private key must be 128 hex characters (64 bytes), got {} chars",
            hex.len()
        ));
    }
    let bytes = from_hex(&hex).map_err(|e| e.to_string())?;
    match private_key_fault(&bytes) {
        Some(PrivateKeyFault::Shape) => {
            return Err("Private key fails Ed25519 scalar clamping check".into());
        }
        Some(PrivateKeyFault::Prefix) => {
            return Err("Private key derives a reserved public key prefix (0x00 or 0xff)".into());
        }
        None => {}
    }
    let pub_key = public_key_of(&bytes).map_err(|e| e.to_string())?;
    let priv_arr: [u8; 64] = bytes
        .try_into()
        .map_err(|_| "Private key must be 64 bytes".to_string())?;
    Ok((priv_arr, pub_key))
}

/// Normalizes a public `#hashtag` channel name matching `hashtagName` in `apps/web/src/lib/channels.ts`:
/// strips leading `#`s, strips whitespace, lowercases, and prefixes a single `#`.
pub fn normalize_hashtag_name(raw: &str) -> Option<String> {
    let stripped = raw.trim().trim_start_matches('#');
    let compact: String = stripped
        .chars()
        .filter(|c| !c.is_whitespace())
        .collect::<String>()
        .to_lowercase();
    if compact.is_empty() {
        return None;
    }
    Some(format!("#{compact}"))
}

/// Derives a public `#hashtag` channel's 16-byte secret, hash byte, and share URI
/// using `meshcore_protocol::group::hashtag_secret`.
pub fn derive_hashtag_channel(raw_name: &str) -> Result<HashtagChannel, String> {
    let name = normalize_hashtag_name(raw_name)
        .ok_or_else(|| "Hashtag channel name cannot be empty".to_string())?;
    if name.len() > MAX_CHANNEL_NAME_BYTES {
        return Err(format!(
            "Channel name exceeds {MAX_CHANNEL_NAME_BYTES} UTF-8 bytes ({} bytes)",
            name.len()
        ));
    }
    let secret_bytes = hashtag_secret(&name);
    let secret_hex = to_hex(&secret_bytes);
    let hash = channel_hash(&secret_bytes);
    let formatted_secret = format_hex_groups(&secret_hex, 4);
    let uri = build_channel_uri(&name, &secret_hex)?;

    Ok(HashtagChannel {
        name,
        secret_hex,
        secret_bytes,
        channel_hash: hash,
        formatted_secret,
        uri,
    })
}

/// Generates a fresh 16-byte private channel secret seeded from OS-randomized `RandomState`
/// instances, wall-clock nanoseconds, process ID, and a monotonic counter, mixed via SHA-256.
pub fn generate_private_channel_secret() -> [u8; 16] {
    static COUNTER: AtomicU64 = AtomicU64::new(1);
    let seq = COUNTER.fetch_add(1, Ordering::Relaxed);
    let now_nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let pid = std::process::id();

    let mut entropy = String::with_capacity(128);
    entropy.push_str(&format!("ommesh-chan-{pid:x}-{seq:x}-{now_nanos:x}"));
    for i in 0..4u64 {
        let mut h = RandomState::new().build_hasher();
        h.write_u64(i);
        h.write_u64(seq);
        entropy.push_str(&format!("-{:016x}", h.finish()));
    }
    hashtag_secret(&entropy)
}

/// Generates a fresh 32-hex private channel secret string.
pub fn generate_private_channel_secret_hex() -> String {
    to_hex(&generate_private_channel_secret())
}

/// Returns `true` when `secret_hex` matches the default "Public" channel key.
pub fn is_public_channel_secret(secret_hex: &str) -> bool {
    strip_hex_separators(secret_hex) == PUBLIC_CHANNEL_SECRET
}

/// Classifies a channel as [`ChannelAccess::Public`] (default Public or `#hashtag`-derived)
/// or [`ChannelAccess::Private`], matching `channelAccess` in `apps/web/src/lib/channels.ts`.
pub fn classify_channel_access(name: &str, secret_hex: &str) -> ChannelAccess {
    let secret = strip_hex_separators(secret_hex);
    if secret == PUBLIC_CHANNEL_SECRET {
        return ChannelAccess::Public;
    }
    let bare = name.trim().trim_start_matches('#');
    if !bare.is_empty() {
        let exact_hash = to_hex(&hashtag_secret(&format!("#{bare}")));
        if exact_hash == secret {
            return ChannelAccess::Public;
        }
        if let Some(norm) = normalize_hashtag_name(bare) {
            if to_hex(&hashtag_secret(&norm)) == secret {
                return ChannelAccess::Public;
            }
        }
    }
    ChannelAccess::Private
}

/// Picks the best available channel slot index for a new channel, matching
/// `freeChannelIndex` in `apps/web/src/lib/channels.ts`.
///
/// Prefers a free slot with no prior messages; returns `None` when all slots are occupied.
pub fn free_channel_slot(
    snapshot: &SessionSnapshot,
    preferred_secret_hex: Option<&str>,
) -> Option<u8> {
    if let Some(pref) = preferred_secret_hex {
        let norm = strip_hex_separators(pref);
        if let Some(existing) = snapshot
            .channels
            .iter()
            .find(|c| c.secret.eq_ignore_ascii_case(&norm))
        {
            return Some(existing.index);
        }
    }

    let max = snapshot
        .device_info
        .as_ref()
        .map(|d| d.max_channels)
        .filter(|&m| m > 0)
        .unwrap_or(8);
    let used: HashSet<u8> = snapshot.channels.iter().map(|c| c.index).collect();
    let free: Vec<u8> = (0..max).filter(|i| !used.contains(i)).collect();
    if free.is_empty() {
        return None;
    }

    // Prefer an unused slot that has no leftover chat history.
    free.iter()
        .copied()
        .find(|&idx| {
            let conv = channel_conversation(idx);
            snapshot.messages.get(&conv).is_none_or(Vec::is_empty)
        })
        .or_else(|| free.first().copied())
}

/// Validates a contact or channel name against MeshCore's 31-byte UTF-8 firmware limit.
pub fn validate_contact_name(name: &str) -> Result<String, String> {
    let trimmed = name.trim();
    if trimmed.len() > MAX_CONTACT_NAME_BYTES {
        return Err(format!(
            "Name is too long ({} bytes, max {MAX_CONTACT_NAME_BYTES} UTF-8 bytes)",
            trimmed.len()
        ));
    }
    Ok(trimmed.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use meshcore_protocol::bytes::ByteWriter;
    use meshcore_protocol::codes::{ADV_TYPE_REPEATER, ADV_TYPE_ROOM};
    use meshcore_protocol::frames::DeviceInfo;

    const SAMPLE_KEY: &str = "4523c9e1a07b5f2d8e61b0c4a9d3f7e21c8b6a5d0e9f4c3b2a1d7e6f5c4b3a29";
    const SAMPLE_SECRET: &str = "8f3a51c20d9e7b44a610e2f59c38d07b";

    #[test]
    fn contact_and_channel_uri_roundtrip() {
        let uri = build_contact_uri(
            SAMPLE_KEY,
            Some("Hill Top 🌲"),
            Some(ADV_TYPE_REPEATER),
            Some(55.751244),
            Some(37.618423),
        )
        .unwrap();
        assert!(uri.starts_with("meshcore://contact/add?"));

        let parsed = parse_contact_uri(&uri).unwrap();
        assert_eq!(parsed.public_key, SAMPLE_KEY);
        assert_eq!(parsed.name.as_deref(), Some("Hill Top 🌲"));
        assert_eq!(parsed.node_type, ADV_TYPE_REPEATER);
        assert!((parsed.lat.unwrap() - 55.751244).abs() < 1e-5);
        assert!((parsed.lon.unwrap() - 37.618423).abs() < 1e-5);

        let ch_uri = build_channel_uri("Dacha & Grill", SAMPLE_SECRET).unwrap();
        let parsed_ch = parse_channel_uri(&ch_uri).unwrap();
        assert_eq!(parsed_ch.name, "Dacha & Grill");
        assert_eq!(parsed_ch.secret_hex, SAMPLE_SECRET);
    }

    #[test]
    fn parses_raw_advert_card_uri_and_bare_keys() {
        let mut payload = ByteWriter::new();
        payload
            .bytes(&from_hex(SAMPLE_KEY).unwrap())
            .u32(1_762_900_000)
            .zeros(64)
            .u8(0x90 | ADV_TYPE_ROOM)
            .i32(55_751_244)
            .i32(37_618_423)
            .string("Club");
        let mut raw = ByteWriter::new();
        raw.u8(0x11).u8(0).bytes(&payload.into_bytes());
        let packet_bytes = raw.into_bytes();

        let card_uri = build_advert_card_uri(&packet_bytes).unwrap();
        let parsed = parse_contact_uri(&card_uri).unwrap();
        assert_eq!(parsed.public_key, SAMPLE_KEY);
        assert_eq!(parsed.name.as_deref(), Some("Club"));
        assert_eq!(parsed.node_type, ADV_TYPE_ROOM);

        // Bare 64-hex key with spaces -> Contact.
        let spaced = format_hex_groups(SAMPLE_KEY, 4);
        assert_eq!(parse_contact_uri(&spaced).unwrap().public_key, SAMPLE_KEY);

        // Bare 128-hex private key -> PrivateKey warning.
        let priv_parse = parse_share_input(&format!("{SAMPLE_KEY}{SAMPLE_KEY}")).unwrap();
        assert!(matches!(priv_parse, ParsedShare::PrivateKey { .. }));
    }

    #[test]
    fn hashtag_channel_derivation_and_access_classification() {
        assert_eq!(normalize_hashtag_name("  ##Ber lin "), Some("#berlin".into()));
        assert_eq!(normalize_hashtag_name("###   "), None);

        let ch = derive_hashtag_channel("Berlin").unwrap();
        assert_eq!(ch.name, "#berlin");
        assert_eq!(ch.secret_hex.len(), 32);
        assert_eq!(ch.secret_bytes, hashtag_secret("#berlin"));
        assert_eq!(ch.channel_hash, channel_hash(&ch.secret_bytes));
        assert_eq!(classify_channel_access(&ch.name, &ch.secret_hex), ChannelAccess::Public);
        assert_eq!(classify_channel_access("Public", PUBLIC_CHANNEL_SECRET), ChannelAccess::Public);
        assert_eq!(classify_channel_access("SecretOps", SAMPLE_SECRET), ChannelAccess::Private);

        // Generated private secrets are valid 32-hex and distinct.
        let s1 = generate_private_channel_secret_hex();
        let s2 = generate_private_channel_secret_hex();
        assert_eq!(validate_channel_secret_hex(&s1).unwrap(), s1);
        assert_ne!(s1, s2);
    }

    #[test]
    fn private_key_validation_and_free_channel_slot() {
        let mut priv_key = [0x24u8; 64];
        priv_key[0] &= !7;
        priv_key[31] &= 0x7f;
        priv_key[31] |= 0x40;
        let hex = to_hex(&priv_key);
        let (parsed_priv, parsed_pub) = validate_private_key_hex(&hex).unwrap();
        assert_eq!(parsed_priv, priv_key);
        assert_eq!(parsed_pub, public_key_of(&priv_key).unwrap());

        // Bad clamping rejected.
        let mut bad = priv_key;
        bad[0] |= 1;
        assert!(validate_private_key_hex(&to_hex(&bad)).is_err());

        // Free channel slot picks unused slot with no leftover messages.
        let mut snap = SessionSnapshot::default();
        snap.device_info = Some(DeviceInfo {
            firmware_ver_code: 9,
            max_contacts: 100,
            max_channels: 4,
            ble_pin: 0,
            build_date: String::new(),
            manufacturer: String::new(),
            firmware_version: String::new(),
            repeat_enabled: None,
            path_hash_mode: None,
        });
        snap.channels = vec![ChannelRecord {
            index: 0,
            name: "Public".into(),
            secret: PUBLIC_CHANNEL_SECRET.into(),
        }];
        assert_eq!(free_channel_slot(&snap, None), Some(1));
        assert_eq!(free_channel_slot(&snap, Some(PUBLIC_CHANNEL_SECRET)), Some(0));
    }

    #[test]
    fn contact_name_limit_validation() {
        assert_eq!(validate_contact_name("  Alice  "), Ok("Alice".into()));
        let too_long = "а".repeat(16); // 32 UTF-8 bytes > 31
        assert!(validate_contact_name(&too_long).is_err());
    }

    #[test]
    fn record_share_helpers_and_error_cases() {
        let contact = ContactRecord {
            public_key: SAMPLE_KEY.into(),
            kind: ADV_TYPE_REPEATER,
            flags: 0,
            out_path_len: 0xff,
            out_path: "0".repeat(128),
            name: "Ridge".into(),
            last_advert: 0,
            lat: 55.123456,
            lon: 73.654321,
            last_mod: 0,
            last_heard_at: None,
            path_since: None,
        };
        let c_uri = contact_share_uri(&contact).unwrap();
        let parsed = parse_contact_uri(&c_uri).unwrap();
        assert_eq!(parsed.name.as_deref(), Some("Ridge"));
        assert_eq!(parsed.node_type, ADV_TYPE_REPEATER);
        assert!(parsed.lat.is_some());

        let ch = ChannelRecord {
            index: 1,
            name: "#omsk".into(),
            secret: SAMPLE_SECRET.into(),
        };
        let ch_uri = channel_share_uri(&ch).unwrap();
        assert_eq!(parse_channel_uri(&ch_uri).unwrap().secret_hex, SAMPLE_SECRET);
        assert!(parse_contact_uri(&ch_uri).is_err());
        assert!(parse_channel_uri(&c_uri).is_err());
        assert!(parse_share_input("   ").is_err());
        assert!(parse_share_input("not-a-key").is_err());

        let secret_bytes = parse_channel_secret_bytes(&format_hex_groups(SAMPLE_SECRET, 8)).unwrap();
        assert_eq!(to_hex(&secret_bytes), SAMPLE_SECRET);
        assert!(parse_channel_secret_bytes("abcd").is_err());
    }
}
