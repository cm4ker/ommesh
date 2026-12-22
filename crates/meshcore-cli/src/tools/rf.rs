//! RF, line-of-sight, geographic place, and message composer budget utilities.
//!
//! Wraps `meshcore_protocol::airtime`, `meshcore_domain::los`, `meshcore_domain::place`,
//! `meshcore_domain::composer`, and `meshcore_domain::presets` with zero duplication.

use meshcore_protocol::codes::OUT_PATH_UNKNOWN;
use meshcore_session::{AirPacketRecord, SelfInfoRecord};
use serde::{Deserialize, Serialize};

#[allow(unused_imports)]
pub use meshcore_domain::composer::{
    block_edges, ceiling_of, cost_of, has_cyrillic, header_bytes, path_bytes, split_parts,
    split_parts_with_group, translit, ComposerTarget, Cost, HeaderKind, RadioShape, BLOCK, STAMP,
};
#[allow(unused_imports)]
pub use meshcore_domain::los::{
    bearing_deg, compute_los, distance_m, profile_sample_count, snr_limit, snr_quality,
    ElevationProfile, LineOfSight, LinkQuality, LinkRadio, LosVerdict, ProfilePoint, WorstPoint,
    EARTH_M, K_FACTOR,
};
#[allow(unused_imports)]
pub use meshcore_domain::place::{
    find_places_utf16, parse_lat_lon, place_message, place_of_mark, place_text, point_from_text,
    rough_point, text_with_places, FoundPlace, LatLon, Place, PlaceMessage, ROUGH_M,
};
#[allow(unused_imports)]
pub use meshcore_domain::presets::{
    match_preset, preset_label, RadioPreset, BANDWIDTHS_HZ, RADIO_PRESETS,
};
#[allow(unused_imports)]
pub use meshcore_domain::text::{decode_lookalikes, pack_lookalikes, LookalikeLevel};
#[allow(unused_imports)]
pub use meshcore_protocol::airtime::{
    lora_airtime_ms, neighbour_search_ms, reply_budget_ms, sealed_bytes, trace_budget_ms,
    AirtimeRadio, ReplySize, ReplyWay,
};

// ---- LoRa Airtime Calculator ----

/// Summary of LoRa packet time-on-air and protocol timeout budgets.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AirtimeSummary {
    pub payload_bytes: usize,
    pub frequency_khz: Option<u32>,
    pub bandwidth_hz: u32,
    pub spreading_factor: u8,
    pub coding_rate: u8,
    pub preset_id: Option<String>,
    pub symbol_ms: f64,
    pub airtime_ms: f64,
    /// Minimum pause before next TX under a 1% duty-cycle limit (e.g. EU 868 MHz).
    pub duty_cycle_1pct_wait_ms: f64,
    pub trace_1hop_budget_ms: f64,
    pub trace_3hop_budget_ms: f64,
    pub neighbour_search_ms: f64,
}

impl AirtimeSummary {
    /// Formats a clean multi-line CLI/TUI report.
    pub fn format_report(&self) -> String {
        let mut out = String::new();
        let freq = self
            .frequency_khz
            .map(|f| format!("{:.3} MHz · ", f as f64 / 1000.0))
            .unwrap_or_default();
        let preset = self
            .preset_id
            .as_deref()
            .map(|p| format!(" [{p}]"))
            .unwrap_or_default();
        let bw_khz = self.bandwidth_hz as f64 / 1000.0;
        out.push_str(&format!(
            "LoRa Airtime: {freq}BW {bw_khz:.2} kHz · SF{} · CR 4/{}{preset}\n",
            self.spreading_factor, self.coding_rate
        ));
        out.push_str(&format!("Payload:      {} B\n", self.payload_bytes));
        out.push_str(&format!(
            "Time on air:  {:.1} ms  (symbol {:.2} ms)\n",
            self.airtime_ms, self.symbol_ms
        ));
        out.push_str(&format!(
            "1% duty wait: {:.2} s\n",
            self.duty_cycle_1pct_wait_ms / 1000.0
        ));
        out.push_str(&format!(
            "Budgets:      1-hop trace {:.1} s · 3-hop trace {:.1} s · neighbour search {:.1} s\n",
            self.trace_1hop_budget_ms / 1000.0,
            self.trace_3hop_budget_ms / 1000.0,
            self.neighbour_search_ms / 1000.0
        ));
        out
    }
}

/// Calculates LoRa packet airtime and derived timeout budgets using `meshcore_protocol::airtime`.
pub fn calculate_airtime(
    payload_bytes: usize,
    bandwidth_hz: u32,
    spreading_factor: u8,
    coding_rate: u8,
    frequency_khz: Option<u32>,
) -> Result<AirtimeSummary, String> {
    if bandwidth_hz == 0 {
        return Err("Bandwidth must be > 0 Hz".into());
    }
    if !(5..=12).contains(&spreading_factor) {
        return Err(format!(
            "Spreading factor must be in 5..=12 (got {spreading_factor})"
        ));
    }
    if !(5..=8).contains(&coding_rate) {
        return Err(format!(
            "Coding rate denominator must be in 5..=8 (got {coding_rate})"
        ));
    }

    let radio = AirtimeRadio {
        bandwidth_hz: f64::from(bandwidth_hz),
        spreading_factor,
        coding_rate,
    };
    let airtime_ms = lora_airtime_ms(payload_bytes, radio);
    let symbol_ms = (2.0_f64.powf(f64::from(spreading_factor)) / f64::from(bandwidth_hz)) * 1000.0;
    let preset_id = frequency_khz.and_then(|fk| {
        match_preset(fk, bandwidth_hz, spreading_factor, coding_rate).map(|p| p.id.to_string())
    });

    Ok(AirtimeSummary {
        payload_bytes,
        frequency_khz,
        bandwidth_hz,
        spreading_factor,
        coding_rate,
        preset_id,
        symbol_ms,
        airtime_ms,
        duty_cycle_1pct_wait_ms: airtime_ms * 99.0,
        trace_1hop_budget_ms: trace_budget_ms(1, 1, radio),
        trace_3hop_budget_ms: trace_budget_ms(3, 1, radio),
        neighbour_search_ms: neighbour_search_ms(radio),
    })
}

/// Calculates LoRa airtime using the connected radio's active RF parameters.
pub fn calculate_airtime_from_self(
    payload_bytes: usize,
    self_info: &SelfInfoRecord,
) -> Result<AirtimeSummary, String> {
    calculate_airtime(
        payload_bytes,
        self_info.bandwidth_hz,
        self_info.spreading_factor,
        self_info.coding_rate,
        Some(self_info.frequency_khz),
    )
}

/// Aggregated channel-activity metrics over a sliding time window (for Air Monitor CLI/TUI).
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AirActivitySummary {
    pub window_ms: i64,
    pub packet_count: usize,
    pub packets_per_min: f64,
    pub total_airtime_ms: f64,
    pub channel_busy_pct: f64,
    pub avg_snr: Option<f64>,
    pub avg_rssi: Option<f64>,
}

/// Computes packet rate and estimated LoRa channel utilization from [`AirPacketRecord`]s
/// within `[now_ms - window_ms, now_ms]`, delegating per-packet airtime to `lora_airtime_ms`.
pub fn air_activity_summary(
    packets: &[AirPacketRecord],
    radio: RadioShape,
    window_ms: i64,
    now_ms: i64,
) -> AirActivitySummary {
    let win = window_ms.max(1);
    let cutoff = now_ms.saturating_sub(win);
    let air_radio = AirtimeRadio {
        bandwidth_hz: f64::from(radio.bandwidth_hz.max(1)),
        spreading_factor: radio.spreading_factor,
        coding_rate: radio.coding_rate,
    };

    let mut count = 0usize;
    let mut total_airtime_ms = 0.0f64;
    let mut snr_sum = 0.0f64;
    let mut rssi_sum = 0.0f64;

    for p in packets {
        if p.at_ms >= cutoff && p.at_ms <= now_ms {
            count += 1;
            total_airtime_ms += lora_airtime_ms(p.size, air_radio);
            snr_sum += p.snr;
            rssi_sum += f64::from(p.rssi);
        }
    }

    let packets_per_min = (count as f64) * (60_000.0 / win as f64);
    let channel_busy_pct = ((total_airtime_ms / win as f64) * 100.0).min(100.0);

    AirActivitySummary {
        window_ms: win,
        packet_count: count,
        packets_per_min,
        total_airtime_ms,
        channel_busy_pct,
        avg_snr: (count > 0).then(|| snr_sum / count as f64),
        avg_rssi: (count > 0).then(|| rssi_sum / count as f64),
    }
}

// ---- Line-of-Sight & Link Budget ----

/// Geographic endpoint with antenna height above ground (metres) and optional ground elevation (m ASL).
#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GeoEndpoint {
    pub lat: f64,
    pub lon: f64,
    pub height_m: f64,
    pub ground_elev_m: f64,
}

impl GeoEndpoint {
    pub fn new(lat: f64, lon: f64, height_m: f64) -> Self {
        Self {
            lat,
            lon,
            height_m,
            ground_elev_m: 0.0,
        }
    }

    pub fn with_ground(lat: f64, lon: f64, height_m: f64, ground_elev_m: f64) -> Self {
        Self {
            lat,
            lon,
            height_m,
            ground_elev_m,
        }
    }
}

/// Complete line-of-sight, Earth-curvature, Fresnel clearance, and LoRa link-budget summary.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LosSummary {
    pub from: GeoEndpoint,
    pub to: GeoEndpoint,
    pub distance_m: f64,
    pub distance_label: String,
    pub bearing_deg: f64,
    pub reverse_bearing_deg: f64,
    pub compass: String,
    pub frequency_mhz: f64,
    pub radio: LinkRadio,
    pub midpoint_bulge_m: f64,
    pub midpoint_fresnel_m: f64,
    pub worst_clearance_m: f64,
    pub worst_fresnel_ratio: f64,
    pub verdict: LosVerdict,
    pub free_space_loss_db: f64,
    pub terrain_loss_db: f64,
    pub total_path_loss_db: f64,
    pub arrives_dbm: f64,
    pub rx_limit_dbm: f64,
    pub margin_db: f64,
    pub quality: LinkQuality,
    pub has_terrain_profile: bool,
    pub analysis: LineOfSight,
}

impl LosSummary {
    /// Formats a clean multi-line RF / line-of-sight report for CLI stdout or TUI panels.
    pub fn format_report(&self) -> String {
        let verdict_str = match self.verdict {
            LosVerdict::Clear => "CLEAR (>= 60% 1st Fresnel)",
            LosVerdict::Grazed => "GRAZED (0..60% 1st Fresnel)",
            LosVerdict::Blocked => "BLOCKED (obstructed)",
        };
        let quality_str = match self.quality {
            LinkQuality::Good => "Good",
            LinkQuality::Fair => "Fair",
            LinkQuality::Weak => "Weak",
        };
        let terrain_note = if self.has_terrain_profile {
            "DEM terrain profile"
        } else {
            "smooth 4/3-Earth model (no DEM)"
        };

        let mut out = String::new();
        out.push_str(&format!(
            "Line of Sight: {}  {} ({:.1}° / rev {:.1}°)\n",
            self.distance_label, self.compass, self.bearing_deg, self.reverse_bearing_deg
        ));
        out.push_str(&format!(
            "From:          {:.5}, {:.5}  (ant {:.1} m, ground {:.0} m)\n",
            self.from.lat, self.from.lon, self.from.height_m, self.from.ground_elev_m
        ));
        out.push_str(&format!(
            "To:            {:.5}, {:.5}  (ant {:.1} m, ground {:.0} m)\n",
            self.to.lat, self.to.lon, self.to.height_m, self.to.ground_elev_m
        ));
        out.push_str(&format!(
            "Radio:         {:.3} MHz · BW {:.2} kHz · SF{} · CR 4/{} · TX {:.0} dBm\n",
            self.frequency_mhz,
            self.radio.bandwidth_hz / 1000.0,
            self.radio.spreading_factor,
            self.radio.coding_rate,
            self.radio.tx_power_dbm
        ));
        out.push_str(&format!("Model:         {terrain_note}\n"));
        out.push_str(&format!(
            "Geometry:      4/3 Earth bulge {:.1} m · 1st Fresnel mid {:.1} m\n",
            self.midpoint_bulge_m, self.midpoint_fresnel_m
        ));
        out.push_str(&format!(
            "Clearance:     worst {:+.1} m ({:.0}% F1) -> {verdict_str}\n",
            self.worst_clearance_m,
            self.worst_fresnel_ratio * 100.0
        ));
        out.push_str(&format!(
            "Path loss:     FSPL {:.1} dB + diffraction {:.1} dB = {:.1} dB\n",
            self.free_space_loss_db, self.terrain_loss_db, self.total_path_loss_db
        ));
        out.push_str(&format!(
            "Link budget:   Rx {:.1} dBm vs sensitivity {:.1} dBm -> margin {:+.1} dB ({quality_str})\n",
            self.arrives_dbm, self.rx_limit_dbm, self.margin_db
        ));
        out
    }
}

/// Builds a [`LinkRadio`] from the connected radio's [`SelfInfoRecord`].
pub fn link_radio_from_self(self_info: &SelfInfoRecord) -> LinkRadio {
    LinkRadio {
        frequency_khz: f64::from(self_info.frequency_khz),
        bandwidth_hz: f64::from(self_info.bandwidth_hz),
        spreading_factor: self_info.spreading_factor,
        coding_rate: self_info.coding_rate,
        tx_power_dbm: f64::from(self_info.tx_power),
        ..LinkRadio::default()
    }
}

/// Builds a default [`LinkRadio`] tuned to `frequency_mhz`.
pub fn link_radio_at_mhz(frequency_mhz: f64) -> LinkRadio {
    LinkRadio {
        frequency_khz: frequency_mhz * 1000.0,
        ..LinkRadio::default()
    }
}

fn validate_endpoint(label: &str, p: GeoEndpoint) -> Result<(), String> {
    if !p.lat.is_finite() || !(-90.0..=90.0).contains(&p.lat) {
        return Err(format!("{label} latitude out of range [-90, 90]: {}", p.lat));
    }
    if !p.lon.is_finite() || !(-180.0..=180.0).contains(&p.lon) {
        return Err(format!(
            "{label} longitude out of range [-180, 180]: {}",
            p.lon
        ));
    }
    if !p.height_m.is_finite() || p.height_m < 0.0 {
        return Err(format!(
            "{label} antenna height must be finite and >= 0 m: {}",
            p.height_m
        ));
    }
    if !p.ground_elev_m.is_finite() {
        return Err(format!("{label} ground elevation must be finite"));
    }
    Ok(())
}

/// Computes distance, bearing, Earth-curvature + 1st Fresnel clearance, and LoRa link budget
/// between `from` and `to` at `frequency_mhz` using `meshcore_domain::los`.
///
/// When `terrain_elevations` is `None`, constructs a smooth interpolated ground profile between
/// `from.ground_elev_m` and `to.ground_elev_m` so 4/3 Earth-curvature bulge and Fresnel clearance
/// are evaluated accurately even offline without DEM tiles.
pub fn compute_los_summary(
    from: GeoEndpoint,
    to: GeoEndpoint,
    frequency_mhz: f64,
    radio_override: Option<LinkRadio>,
    terrain_elevations: Option<&[f64]>,
) -> Result<LosSummary, String> {
    validate_endpoint("From", from)?;
    validate_endpoint("To", to)?;
    if !frequency_mhz.is_finite() || frequency_mhz <= 0.0 {
        return Err(format!("Frequency must be > 0 MHz (got {frequency_mhz})"));
    }

    let mut radio = radio_override.unwrap_or_else(|| link_radio_at_mhz(frequency_mhz));
    radio.frequency_khz = frequency_mhz * 1000.0;

    let dist_m = distance_m(from.lat, from.lon, to.lat, to.lon);
    let bearing = bearing_deg(from.lat, from.lon, to.lat, to.lon);
    let rev_bearing = bearing_deg(to.lat, to.lon, from.lat, from.lon);

    let (elevations, has_terrain_profile) = match terrain_elevations {
        Some(slice) if slice.len() >= 2 => (slice.to_vec(), true),
        Some(_) => {
            return Err("Terrain elevation profile must contain at least 2 samples".into());
        }
        None => {
            let samples = profile_sample_count(dist_m);
            let vals: Vec<f64> = (0..samples)
                .map(|i| {
                    let t = i as f64 / (samples - 1) as f64;
                    from.ground_elev_m + (to.ground_elev_m - from.ground_elev_m) * t
                })
                .collect();
            (vals, false)
        }
    };

    let profile = ElevationProfile {
        distance_m: dist_m,
        elevations,
    };
    let analysis = compute_los(&profile, from.height_m, to.height_m, radio)
        .ok_or_else(|| "Failed to compute line-of-sight profile".to_string())?;

    let mid_fresnel = analysis
        .points
        .get(analysis.points.len() / 2)
        .map(|p| p.fresnel)
        .unwrap_or(0.0);
    let total_path_loss_db = analysis.free_space_db + analysis.terrain_db;
    let quality = if analysis.margin_db >= 10.0 {
        LinkQuality::Good
    } else if analysis.margin_db >= 0.0 {
        LinkQuality::Fair
    } else {
        LinkQuality::Weak
    };

    Ok(LosSummary {
        from,
        to,
        distance_m: dist_m,
        distance_label: format_distance(dist_m),
        bearing_deg: bearing,
        reverse_bearing_deg: rev_bearing,
        compass: compass_direction(bearing).to_string(),
        frequency_mhz,
        radio,
        midpoint_bulge_m: analysis.bulge_m,
        midpoint_fresnel_m: mid_fresnel,
        worst_clearance_m: analysis.worst.clearance_m,
        worst_fresnel_ratio: analysis.worst.ratio,
        verdict: analysis.verdict,
        free_space_loss_db: analysis.free_space_db,
        terrain_loss_db: analysis.terrain_db,
        total_path_loss_db,
        arrives_dbm: analysis.arrives_dbm,
        rx_limit_dbm: analysis.limit_dbm,
        margin_db: analysis.margin_db,
        quality,
        has_terrain_profile,
        analysis,
    })
}

// ---- Geographic Place & Distance/Direction Helpers ----

/// 8-point compass direction matching `apps/web/src/lib/geo.ts`.
pub fn compass_direction(bearing: f64) -> &'static str {
    const POINTS: [&str; 8] = ["N", "NE", "E", "SE", "S", "SW", "W", "NW"];
    let norm = ((bearing % 360.0) + 360.0) % 360.0;
    let idx = ((norm / 45.0).round() as usize) % 8;
    POINTS[idx]
}

/// Formats a distance in metres as `"420 m"`, `"2.4 km"`, or `"128 km"` (matches `geo.ts`).
pub fn format_distance(metres: f64) -> String {
    let m = metres.max(0.0);
    if m < 1_000.0 {
        format!("{} m", m.round() as i64)
    } else {
        let km = m / 1_000.0;
        if km < 100.0 {
            format!("{km:.1} km")
        } else {
            format!("{} km", km.round() as i64)
        }
    }
}

/// Formats distance and initial forward bearing between two points (e.g. `"4.2 km NE (48°)"`).
pub fn format_distance_and_direction(lat1: f64, lon1: f64, lat2: f64, lon2: f64) -> String {
    let dist = distance_m(lat1, lon1, lat2, lon2);
    let brg = bearing_deg(lat1, lon1, lat2, lon2);
    format!(
        "{} {} ({:.0}°)",
        format_distance(dist),
        compass_direction(brg),
        brg
    )
}

/// Parses a `geo:` URI, `m:` / `[WAY]` / `[LOC]` mark, map URL (Google/Yandex/Apple/OSM),
/// or plain/comma-decimal coordinates into a [`Place`].
pub fn parse_geo_or_coords(input: &str) -> Result<Place, String> {
    let trimmed = input.trim();
    if trimmed.is_empty() {
        return Err("Location input is empty".into());
    }
    if let Some(p) = place_of_mark(trimmed) {
        return Ok(p);
    }
    if let Some(found) = find_places_utf16(trimmed).into_iter().next() {
        return Ok(found.place);
    }
    if let Some(pt) = point_from_text(trimmed) {
        return Ok(Place {
            lat: pt.lat,
            lon: pt.lon,
            u: None,
            rough: false,
            label: String::new(),
        });
    }
    Err(format!("Could not parse coordinates or place: '{trimmed}'"))
}

/// Formats coordinates as a canonical `geo:` URI via `meshcore_domain::place::place_text`.
pub fn format_geo_uri(
    lat: f64,
    lon: f64,
    rough: bool,
    accuracy_m: Option<f64>,
) -> Result<String, String> {
    if !lat.is_finite() || !(-90.0..=90.0).contains(&lat) {
        return Err(format!("Latitude out of range [-90, 90]: {lat}"));
    }
    if !lon.is_finite() || !(-180.0..=180.0).contains(&lon) {
        return Err(format!("Longitude out of range [-180, 180]: {lon}"));
    }
    Ok(place_text(lat, lon, rough, accuracy_m))
}

// ---- Message Composer Byte Budget & UTF-8 Limit Checks ----

/// Builds a [`RadioShape`] from the connected radio's [`SelfInfoRecord`].
pub fn radio_shape_from_self(self_info: &SelfInfoRecord) -> RadioShape {
    RadioShape {
        spreading_factor: self_info.spreading_factor,
        bandwidth_hz: self_info.bandwidth_hz,
        coding_rate: self_info.coding_rate,
    }
}

/// Result of checking a message's UTF-8 byte length against MeshCore radio limits.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MessageBudgetCheck {
    pub target: ComposerTarget,
    pub typed_bytes: usize,
    pub sent_bytes: usize,
    pub prefix_bytes: usize,
    pub max_bytes: usize,
    pub budget_bytes: i64,
    pub remaining_bytes: i64,
    pub over_bytes: usize,
    pub fits: bool,
    pub aes_blocks: usize,
    pub packet_bytes: usize,
    pub airtime_ms: Option<f64>,
    pub packed_text: String,
    pub lookalike_saved_bytes: usize,
    /// When the message overflows the single-packet limit, pre-computed multi-part split chunks.
    pub suggested_parts: Vec<String>,
}

impl MessageBudgetCheck {
    /// Formats a concise one-line status summary for CLI or TUI composer status bar.
    pub fn format_summary(&self) -> String {
        let air = self
            .airtime_ms
            .map(|ms| format!(", ~{ms:.0} ms"))
            .unwrap_or_default();
        if self.fits {
            format!(
                "{}/{} B ({} AES blocks, {} B packet{air})",
                self.sent_bytes, self.budget_bytes, self.aes_blocks, self.packet_bytes
            )
        } else {
            let split_note = if self.suggested_parts.len() > 1 {
                format!(", splits into {} parts", self.suggested_parts.len())
            } else {
                String::new()
            };
            format!(
                "OVER by {} B ({}/{} B{split_note})",
                self.over_bytes, self.sent_bytes, self.budget_bytes
            )
        }
    }
}

/// Checks message UTF-8 byte length, AES-16 block cost, LoRa airtime, and optional multi-part split
/// against MeshCore radio limits (`DIRECT_TEXT_LEN`, `ROOM_TEXT_LEN`, `CHANNEL_TEXT_LEN`).
pub fn check_message_budget(
    text: &str,
    target: ComposerTarget,
    sender_name: Option<&str>,
    out_path_len: Option<u8>,
    lookalike_level: LookalikeLevel,
    radio: Option<RadioShape>,
) -> MessageBudgetCheck {
    let prefix = match target {
        ComposerTarget::Channel => sender_name
            .filter(|n| !n.is_empty())
            .map(|n| format!("{n}: "))
            .unwrap_or_default(),
        ComposerTarget::Direct | ComposerTarget::Room => String::new(),
    };
    let ceiling = ceiling_of(target);
    let header_kind = match target {
        ComposerTarget::Channel => HeaderKind::Channel,
        ComposerTarget::Direct | ComposerTarget::Room => HeaderKind::Direct,
    };
    let p_bytes = path_bytes(out_path_len.unwrap_or(OUT_PATH_UNKNOWN));
    let header = header_bytes(header_kind, p_bytes);

    let (pack_on, pack_near, pack_cursive) = match lookalike_level {
        LookalikeLevel::Off => (false, false, false),
        LookalikeLevel::Exact => (true, false, false),
        LookalikeLevel::Near => (true, true, false),
        LookalikeLevel::Cursive => (true, true, true),
    };

    let cost = cost_of(
        text,
        pack_on,
        pack_near,
        pack_cursive,
        &prefix,
        ceiling,
        header,
        radio,
    );
    let packed_text = pack_lookalikes(text, lookalike_level);
    let lookalike_saved_bytes = cost.typed.saturating_sub(cost.used);
    let remaining_bytes = cost.budget - cost.used as i64;
    let fits = cost.over == 0;
    let suggested_parts = if !fits && cost.budget > 16 {
        split_parts(&packed_text, cost.budget as usize)
    } else {
        Vec::new()
    };

    MessageBudgetCheck {
        target,
        typed_bytes: cost.typed,
        sent_bytes: cost.used,
        prefix_bytes: cost.prefix,
        max_bytes: ceiling,
        budget_bytes: cost.budget,
        remaining_bytes,
        over_bytes: cost.over,
        fits,
        aes_blocks: cost.blocks,
        packet_bytes: cost.packet,
        airtime_ms: cost.air_ms,
        packed_text,
        lookalike_saved_bytes,
        suggested_parts,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn airtime_matches_preset_and_validates_params() {
        let sum = calculate_airtime(64, 250_000, 11, 5, Some(869_525)).unwrap();
        assert_eq!(sum.preset_id.as_deref(), Some("eu-uk"));
        assert!(sum.airtime_ms > 400.0 && sum.airtime_ms < 800.0);
        assert!(sum.trace_3hop_budget_ms > sum.trace_1hop_budget_ms);
        assert!(sum.format_report().contains("869.525 MHz"));
        assert!(sum.format_report().contains("[eu-uk]"));

        assert!(calculate_airtime(64, 0, 11, 5, None).is_err());
        assert!(calculate_airtime(64, 250_000, 4, 5, None).is_err());
        assert!(calculate_airtime(64, 250_000, 11, 9, None).is_err());
    }

    #[test]
    fn los_summary_computes_distance_bearing_fresnel_and_report() {
        // Short 3 km flat path at 869.525 MHz with 15 m masts -> Clear.
        let a = GeoEndpoint::new(55.0000, 73.0000, 15.0);
        let b = GeoEndpoint::new(55.0270, 73.0000, 15.0);
        let clear = compute_los_summary(a, b, 869.525, None, None).unwrap();
        assert!((clear.distance_m - 3_002.0).abs() < 30.0);
        assert_eq!(clear.compass, "N");
        assert_eq!(clear.verdict, LosVerdict::Clear);
        assert!(clear.margin_db > 20.0);
        assert_eq!(clear.quality, LinkQuality::Good);
        assert!(!clear.has_terrain_profile);
        let report = clear.format_report();
        assert!(report.contains("CLEAR"));
        assert!(report.contains("869.525 MHz"));

        // Inject a 90 m hill in the middle -> Blocked.
        let mut hill = vec![100.0; 21];
        hill[10] = 190.0;
        let blocked = compute_los_summary(a, b, 869.525, None, Some(&hill)).unwrap();
        assert!(blocked.has_terrain_profile);
        assert_eq!(blocked.verdict, LosVerdict::Blocked);
        assert!(blocked.terrain_loss_db > 10.0);

        // Invalid latitude rejected.
        assert!(compute_los_summary(GeoEndpoint::new(95.0, 0.0, 10.0), b, 869.525, None, None).is_err());
    }

    #[test]
    fn geo_parse_format_and_direction_labels() {
        let p = parse_geo_or_coords("geo:55.75,37.62;u=1000").unwrap();
        assert!((p.lat - 55.75).abs() < 1e-6);
        assert!(p.rough);

        let url_p = parse_geo_or_coords("https://yandex.ru/maps/?ll=37.6173%2C55.7558&z=12").unwrap();
        assert!((url_p.lat - 55.7558).abs() < 1e-6);
        assert!((url_p.lon - 37.6173).abs() < 1e-6);

        assert_eq!(format_geo_uri(55.75581, 37.61732, false, None).unwrap(), "geo:55.75581,37.61732");
        assert_eq!(format_geo_uri(55.75581, 37.61732, true, None).unwrap(), "geo:55.76,37.62;u=1000");

        assert_eq!(compass_direction(0.0), "N");
        assert_eq!(compass_direction(90.0), "E");
        assert_eq!(compass_direction(225.0), "SW");
        assert_eq!(format_distance(420.0), "420 m");
        assert_eq!(format_distance(2_450.0), "2.5 km");
        assert_eq!(format_distance(128_400.0), "128 km");
        let dd = format_distance_and_direction(55.0, 73.0, 55.0, 73.1);
        assert!(dd.contains("E ("));
    }

    #[test]
    fn message_budget_check_counts_bytes_lookalikes_and_splits() {
        let radio = RadioShape {
            spreading_factor: 7,
            bandwidth_hz: 62_500,
            coding_rate: 7,
        };
        let cyr = check_message_budget(
            "Буду в 10:15 у входа, возьму запасной аккумулятор для T-Echo",
            ComposerTarget::Direct,
            None,
            Some(2),
            LookalikeLevel::Exact,
            Some(radio),
        );
        assert!(cyr.fits);
        assert_eq!(cyr.typed_bytes, 99);
        assert_eq!(cyr.sent_bytes, 88);
        assert_eq!(cyr.lookalike_saved_bytes, 11);
        assert_eq!(cyr.aes_blocks, 6);
        assert!(cyr.airtime_ms.unwrap() > 500.0);
        assert!(cyr.suggested_parts.is_empty());

        // Channel message includes `sender_name: ` prefix in budget.
        let long_msg = "mesh ".repeat(40); // 200 bytes > 155 - prefix
        let over = check_message_budget(
            &long_msg,
            ComposerTarget::Channel,
            Some("BaseNode"),
            None,
            LookalikeLevel::Off,
            Some(radio),
        );
        assert!(!over.fits);
        assert_eq!(over.prefix_bytes, "BaseNode: ".len());
        assert!(over.over_bytes > 0);
        assert!(over.suggested_parts.len() >= 2);
        assert!(over.format_summary().starts_with("OVER by "));
    }

    #[test]
    fn air_activity_and_geo_variants() {
        let radio = RadioShape {
            spreading_factor: 11,
            bandwidth_hz: 250_000,
            coding_rate: 5,
        };
        let now = 1_760_000_060_000;
        let packets = vec![
            AirPacketRecord {
                at_ms: now - 5_000,
                snr: 4.0,
                rssi: -90,
                route_type: 1,
                payload_type: 4,
                hops: 1,
                size: 110,
                raw_hex: String::new(),
                flood: true,
                path_hashes: vec![],
                origin_key: None,
            },
            AirPacketRecord {
                at_ms: now - 10_000,
                snr: 8.0,
                rssi: -80,
                route_type: 2,
                payload_type: 2,
                hops: 0,
                size: 64,
                raw_hex: String::new(),
                flood: false,
                path_hashes: vec![],
                origin_key: None,
            },
            // Outside 60s window -> ignored.
            AirPacketRecord {
                at_ms: now - 90_000,
                snr: -10.0,
                rssi: -120,
                route_type: 1,
                payload_type: 4,
                hops: 2,
                size: 110,
                raw_hex: String::new(),
                flood: true,
                path_hashes: vec![],
                origin_key: None,
            },
        ];
        let act = air_activity_summary(&packets, radio, 60_000, now);
        assert_eq!(act.packet_count, 2);
        assert!((act.packets_per_min - 2.0).abs() < 1e-6);
        assert!(act.total_airtime_ms > 500.0);
        assert!(act.channel_busy_pct > 0.5 && act.channel_busy_pct < 5.0);
        assert!((act.avg_snr.unwrap() - 6.0).abs() < 1e-6);
        assert!((act.avg_rssi.unwrap() - (-85.0)).abs() < 1e-6);

        // Additional coordinate formats.
        let google = parse_geo_or_coords("https://maps.google.com/@55.7558,37.6173,14z").unwrap();
        assert!((google.lat - 55.7558).abs() < 1e-6);
        let way = parse_geo_or_coords("[WAY]54.98,73.37").unwrap();
        assert!((way.lat - 54.98).abs() < 1e-6);
        let comma = parse_geo_or_coords("55,7558 37,6173").unwrap();
        assert!((comma.lon - 37.6173).abs() < 1e-6);
        assert!(parse_geo_or_coords("not-a-place").is_err());
    }
}
