//! WASM bindings for all `meshcore-domain` pure domain modules.

use std::collections::{BTreeMap, HashMap, HashSet};

use meshcore_domain::{
    battery::BatteryChemistry,
    cli::{self, ArrowKey, CliContext, CliTarget, ConsoleAssistInput, HistoryWalk},
    composer::{self, ComposerTarget, HeaderKind, RadioShape, Segment},
    coverage,
    format::{self, FormatChoice, FormatRun},
    history,
    los::{self, ElevationProfile, LinkRadio},
    multipart::{self, MultipartInput},
    node_order::{self, NodeFilter, NodeSort, NodeSortItem},
    omapp, place, presets,
    routing::{self, LinkBook, LinkGraph, RoutingContact},
    storage,
    text::{self, LookalikeLevel},
    tidy::{self, TidyContactInput},
};
use serde::{Deserialize, Serialize};
use wasm_bindgen::prelude::*;

use crate::{from_js, to_js};

// ---- Battery & Presets ----

#[wasm_bindgen(js_name = batteryPercent)]
pub fn battery_percent(mv: u16, chemistry_code: &str) -> Option<u8> {
    BatteryChemistry::from_code(chemistry_code).percent(mv)
}

#[wasm_bindgen(js_name = radioPresets)]
pub fn radio_presets() -> Result<JsValue, JsError> {
    to_js(&presets::RADIO_PRESETS)
}

#[wasm_bindgen(js_name = loraBandwidthsHz)]
pub fn lora_bandwidths_hz() -> Vec<u32> {
    presets::BANDWIDTHS_HZ.to_vec()
}

#[wasm_bindgen(js_name = presetLabel)]
pub fn preset_label(
    frequency_khz: u32,
    bandwidth_hz: u32,
    spreading_factor: u8,
    coding_rate: u8,
    ru: bool,
) -> String {
    presets::preset_label(frequency_khz, bandwidth_hz, spreading_factor, coding_rate, ru)
}

// ---- Lookalikes, Text, Pasted Keys, Emoji ----

#[wasm_bindgen(js_name = packLookalikes)]
pub fn pack_lookalikes(text: &str, level: &str) -> String {
    let lvl = match level {
        "off" => LookalikeLevel::Off,
        "near" => LookalikeLevel::Near,
        "cursive" => LookalikeLevel::Cursive,
        _ => LookalikeLevel::Exact,
    };
    text::pack_lookalikes(text, lvl)
}

#[wasm_bindgen(js_name = packLookalikesFlags)]
pub fn pack_lookalikes_flags(text: &str, on: bool, near: bool, cursive: bool) -> String {
    text::pack_lookalikes_flags(text, on, near, cursive)
}

#[wasm_bindgen(js_name = looksDifferent)]
pub fn looks_different(ch: &str) -> bool {
    let mut chars = ch.chars();
    match (chars.next(), chars.next()) {
        (Some(c), None) => text::looks_different(c),
        _ => false,
    }
}

#[wasm_bindgen(js_name = decodeLookalikes)]
pub fn decode_lookalikes(text: &str) -> String {
    text::decode_lookalikes(text)
}

#[wasm_bindgen(js_name = parseReplyHead)]
pub fn parse_reply_head(text: &str) -> Result<JsValue, JsError> {
    match text::parse_reply_head(text) {
        Some(head) => to_js(&head),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = parsePastedKey)]
pub fn parse_pasted_key(raw: &str) -> Result<JsValue, JsError> {
    match text::parse_pasted_key(raw) {
        Some(pk) => to_js(&pk),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = emojiOnlyCount)]
pub fn emoji_only_count(text: &str) -> Option<usize> {
    text::emoji_only_count(text)
}

#[wasm_bindgen(js_name = firstEmojiGrapheme)]
pub fn first_emoji_grapheme(name: &str) -> Option<String> {
    text::first_emoji_grapheme(name)
}

#[wasm_bindgen(js_name = extractWebLinks)]
pub fn extract_web_links(text: &str) -> Result<JsValue, JsError> {
    to_js(&text::extract_web_links(text))
}

#[wasm_bindgen(js_name = longestLink)]
pub fn longest_link(text: &str) -> Option<String> {
    text::longest_link(text)
}

// ---- Places ----

#[wasm_bindgen(js_name = placeOfMark)]
pub fn place_of_mark(mark: &str) -> Result<JsValue, JsError> {
    match place::place_of_mark(mark) {
        Some(p) => to_js(&p),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = findPlacesUtf16)]
pub fn find_places_utf16(text: &str) -> Result<JsValue, JsError> {
    to_js(&place::find_places_utf16(text))
}

#[wasm_bindgen(js_name = placeMessage)]
pub fn place_message(text: &str, from_utf16: usize) -> Result<JsValue, JsError> {
    match place::place_message(text, from_utf16) {
        Some(pm) => to_js(&pm),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = textWithPlaces)]
pub fn text_with_places(text: &str, fallback_label: &str) -> String {
    place::text_with_places(text, fallback_label)
}

#[wasm_bindgen(js_name = roughPoint)]
pub fn rough_point(lat: f64, lon: f64) -> Result<JsValue, JsError> {
    to_js(&place::rough_point(lat, lon))
}

#[wasm_bindgen(js_name = placeText)]
pub fn place_text(lat: f64, lon: f64, rough: bool, accuracy: Option<f64>) -> String {
    place::place_text(lat, lon, rough, accuracy)
}

#[wasm_bindgen(js_name = parseLatLon)]
pub fn parse_lat_lon(text: &str) -> Result<JsValue, JsError> {
    match place::parse_lat_lon(text) {
        Some(pt) => to_js(&pt),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = pointFromText)]
pub fn point_from_text(text: &str) -> Result<JsValue, JsError> {
    match place::point_from_text(text) {
        Some(pt) => to_js(&pt),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = tileMetresPerPixel)]
pub fn tile_metres_per_pixel(lat: f64, zoom: f64) -> f64 {
    place::tile_metres_per_pixel(lat, zoom)
}

#[wasm_bindgen(js_name = zoomToFit)]
pub fn zoom_to_fit(lat: f64, metres: f64, px: f64) -> u8 {
    place::zoom_to_fit(lat, metres, px)
}

// ---- Rich Text Formatting ----

#[wasm_bindgen(js_name = parseFormat)]
pub fn parse_format(text: &str) -> Result<JsValue, JsError> {
    to_js(&format::parse_format(text))
}

#[wasm_bindgen(js_name = plainText)]
pub fn plain_text(text: &str) -> String {
    format::plain_text(text)
}

#[wasm_bindgen(js_name = formatRunsUtf16)]
pub fn format_runs_utf16(text: &str) -> Result<JsValue, JsError> {
    to_js(&format::format_runs_utf16(text))
}

#[wasm_bindgen(js_name = toggleFormatUtf16)]
pub fn toggle_format_utf16(
    text: &str,
    start: usize,
    end: usize,
    choice: &str,
) -> Result<JsValue, JsError> {
    let ch = match choice {
        "bold" => FormatChoice::Bold,
        "italic" => FormatChoice::Italic,
        "strike" => FormatChoice::Strike,
        "code" => FormatChoice::Code,
        "spoiler" => FormatChoice::Spoiler,
        other => return Err(JsError::new(&format!("unknown format choice: {other}"))),
    };
    match format::toggle_format_utf16(text, start, end, ch) {
        Some(res) => to_js(&res),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = formatAroundUtf16)]
pub fn format_around_utf16(
    text: &str,
    start: usize,
    end: usize,
    choice: &str,
) -> Result<bool, JsError> {
    let ch = match choice {
        "bold" => FormatChoice::Bold,
        "italic" => FormatChoice::Italic,
        "strike" => FormatChoice::Strike,
        "code" => FormatChoice::Code,
        "spoiler" => FormatChoice::Spoiler,
        other => return Err(JsError::new(&format!("unknown format choice: {other}"))),
    };
    Ok(format::format_around_utf16(text, start, end, ch))
}

// ---- Composer ----

#[wasm_bindgen(js_name = composerAirtimeMs)]
pub fn composer_airtime_ms(size: usize, radio: JsValue) -> Result<f64, JsError> {
    let radio: RadioShape = from_js(radio)?;
    Ok(composer::airtime_ms(size, radio))
}

#[wasm_bindgen(js_name = composerHeaderBytes)]
pub fn composer_header_bytes(kind: &str, path_bytes: usize) -> usize {
    let k = if kind == "channel" {
        HeaderKind::Channel
    } else {
        HeaderKind::Direct
    };
    composer::header_bytes(k, path_bytes)
}

#[wasm_bindgen(js_name = composerPathBytes)]
pub fn composer_path_bytes(out_path_len: u8) -> usize {
    composer::path_bytes(out_path_len)
}

#[wasm_bindgen(js_name = composerCeilingOf)]
pub fn composer_ceiling_of(kind: &str) -> usize {
    let k = match kind {
        "channel" => ComposerTarget::Channel,
        "room" => ComposerTarget::Room,
        _ => ComposerTarget::Direct,
    };
    composer::ceiling_of(k)
}

#[wasm_bindgen(js_name = composerBlockEdges)]
pub fn composer_block_edges(ceiling: usize) -> Vec<usize> {
    composer::block_edges(ceiling)
}

#[wasm_bindgen(js_name = composerCostOf)]
pub fn composer_cost_of(
    text: &str,
    pack_on: bool,
    pack_near: bool,
    pack_cursive: bool,
    prefix: &str,
    ceiling: usize,
    header: usize,
    radio: JsValue,
) -> Result<JsValue, JsError> {
    let r: Option<RadioShape> = if radio.is_null() || radio.is_undefined() {
        None
    } else {
        Some(from_js(radio)?)
    };
    to_js(&composer::cost_of(
        text,
        pack_on,
        pack_near,
        pack_cursive,
        prefix,
        ceiling,
        header,
        r,
    ))
}

#[wasm_bindgen(js_name = composerSegments)]
pub fn composer_segments(
    text: &str,
    pack_on: bool,
    pack_near: bool,
    pack_cursive: bool,
    budget: f64,
    mark_swapped: bool,
) -> Result<JsValue, JsError> {
    to_js(&composer::segments(
        text,
        pack_on,
        pack_near,
        pack_cursive,
        budget as i64,
        mark_swapped,
    ))
}

#[wasm_bindgen(js_name = composerWithFormat)]
pub fn composer_with_format(segs: JsValue, runs: JsValue) -> Result<JsValue, JsError> {
    let segs: Vec<Segment> = from_js(segs)?;
    let runs: Vec<FormatRun> = from_js(runs)?;
    to_js(&composer::with_format(&segs, &runs))
}

#[wasm_bindgen(js_name = composerMentionQueryUtf16)]
pub fn composer_mention_query_utf16(value: &str, caret_utf16: usize) -> Result<JsValue, JsError> {
    match composer::mention_query_utf16(value, caret_utf16) {
        Some(q) => to_js(&q),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = composerMentionOf)]
pub fn composer_mention_of(name: &str) -> String {
    composer::mention_of(name)
}

#[wasm_bindgen(js_name = composerQuoteHeadLengthUtf16)]
pub fn composer_quote_head_length_utf16(text: &str) -> usize {
    composer::quote_head_length_utf16(text)
}

#[wasm_bindgen(js_name = composerQuoteSource)]
pub fn composer_quote_source(text: &str, place_fallback: &str) -> String {
    composer::quote_source(text, place_fallback)
}

#[wasm_bindgen(js_name = composerQuoteOf)]
pub fn composer_quote_of(
    text: &str,
    later: JsValue,
    place_fallback: &str,
) -> Result<String, JsError> {
    let later_vec: Vec<String> = if later.is_null() || later.is_undefined() {
        Vec::new()
    } else {
        from_js(later)?
    };
    Ok(composer::quote_of(text, &later_vec, place_fallback))
}

#[wasm_bindgen(js_name = composerSplitParts)]
pub fn composer_split_parts(text: &str, budget: usize) -> Result<JsValue, JsError> {
    to_js(&composer::split_parts(text, budget))
}

#[wasm_bindgen(js_name = composerSplitPartsGrouped)]
pub fn composer_split_parts_grouped(
    text: &str,
    budget: usize,
    group_id: Option<u8>,
) -> Result<JsValue, JsError> {
    to_js(&composer::split_parts_with_group(text, budget, group_id))
}

#[wasm_bindgen(js_name = multipartParsePart)]
pub fn multipart_parse_part(text: &str) -> Result<JsValue, JsError> {
    match multipart::parse_multipart_part(text) {
        Some(part) => to_js(&part),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = multipartAssemble)]
pub fn multipart_assemble(
    inputs: JsValue,
    now_ms: f64,
    timeout_ms: f64,
) -> Result<JsValue, JsError> {
    let items: Vec<MultipartInput> = from_js(inputs)?;
    to_js(&multipart::assemble_multipart(
        &items,
        now_ms as i64,
        timeout_ms as i64,
    ))
}

#[wasm_bindgen(js_name = composerTranslit)]
pub fn composer_translit(text: &str) -> String {
    composer::translit(text)
}

#[wasm_bindgen(js_name = composerHasCyrillic)]
pub fn composer_has_cyrillic(text: &str) -> bool {
    composer::has_cyrillic(text)
}

// ---- CLI Catalog & Assist ----

#[wasm_bindgen(js_name = cliNodeCommands)]
pub fn cli_node_commands() -> Result<JsValue, JsError> {
    to_js(&cli::node_commands())
}

#[wasm_bindgen(js_name = cliRadioCommands)]
pub fn cli_radio_commands() -> Result<JsValue, JsError> {
    to_js(&cli::radio_commands())
}

#[wasm_bindgen(js_name = cliMcrsNodeCommands)]
pub fn cli_mcrs_node_commands() -> Result<JsValue, JsError> {
    to_js(&cli::mcrs_node_commands())
}

#[wasm_bindgen(js_name = cliMcrsRadioCommands)]
pub fn cli_mcrs_radio_commands() -> Result<JsValue, JsError> {
    to_js(&cli::mcrs_radio_commands())
}

fn parse_cli_target(target: &str) -> CliTarget {
    if target == "radio" {
        CliTarget::Radio
    } else {
        CliTarget::Node
    }
}

#[wasm_bindgen(js_name = cliCommandsFor)]
pub fn cli_commands_for(target: &str, ctx: JsValue) -> Result<JsValue, JsError> {
    let c: Option<CliContext> = if ctx.is_null() || ctx.is_undefined() {
        None
    } else {
        Some(from_js(ctx)?)
    };
    to_js(&cli::commands_for(parse_cli_target(target), c.as_ref()))
}

#[wasm_bindgen(js_name = cliSuggest)]
pub fn cli_suggest(
    draft: &str,
    target: &str,
    limit: usize,
    ctx: JsValue,
) -> Result<JsValue, JsError> {
    let c: Option<CliContext> = if ctx.is_null() || ctx.is_undefined() {
        None
    } else {
        Some(from_js(ctx)?)
    };
    to_js(&cli::suggest(draft, parse_cli_target(target), limit, c.as_ref()))
}

#[wasm_bindgen(js_name = cliStepPick)]
pub fn cli_step_pick(current: Option<usize>, count: usize, key: &str) -> Option<usize> {
    let k = if key == "ArrowUp" {
        ArrowKey::ArrowUp
    } else {
        ArrowKey::ArrowDown
    };
    cli::step_pick(current, count, k)
}

#[wasm_bindgen(js_name = cliConsoleAssist)]
pub fn cli_console_assist(input: JsValue) -> Result<JsValue, JsError> {
    let inp: ConsoleAssistInput = from_js(input)?;
    to_js(&cli::console_assist(&inp))
}

#[wasm_bindgen(js_name = cliStepHistory)]
pub fn cli_step_history(current: JsValue, past: JsValue, key: &str) -> Result<JsValue, JsError> {
    let cur: HistoryWalk = from_js(current)?;
    let p: Vec<String> = from_js(past)?;
    let k = if key == "ArrowUp" {
        ArrowKey::ArrowUp
    } else {
        ArrowKey::ArrowDown
    };
    match cli::step_history(&cur, &p, k) {
        Some(next) => to_js(&next),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = cliPrepareConsoleCommand)]
pub fn cli_prepare_console_command(draft: &str) -> String {
    cli::prepare_console_command(draft)
}

#[wasm_bindgen(js_name = cliMaskSensitiveCommand)]
pub fn cli_mask_sensitive_command(command: &str) -> String {
    cli::mask_sensitive_command(command)
}

#[wasm_bindgen(js_name = cliIsDangerousCommand)]
pub fn cli_is_dangerous_command(command: &str) -> bool {
    cli::is_dangerous_command(command)
}

// ---- Mini-Apps (.omapp & Remote Catalog + SHA-256) ----

#[wasm_bindgen(js_name = sha256Hex)]
pub fn sha256_hex(bytes: &[u8]) -> String {
    omapp::sha256_hex(bytes)
}

#[wasm_bindgen(js_name = verifySha256)]
pub fn verify_sha256(bytes: &[u8], expected_hex: &str) -> bool {
    omapp::verify_sha256(bytes, expected_hex)
}

#[wasm_bindgen(js_name = isDevAppId)]
pub fn is_dev_app_id(app_id: u16) -> bool {
    omapp::is_dev_app_id(app_id)
}

#[wasm_bindgen(js_name = isValidOmappFilename)]
pub fn is_valid_omapp_filename(file: &str) -> bool {
    omapp::is_valid_omapp_filename(file)
}

#[wasm_bindgen(js_name = validateManifestJson)]
pub fn validate_manifest_json(json: &str) -> Option<String> {
    let val: serde_json::Value = match serde_json::from_str(json) {
        Ok(v) => v,
        Err(_) => return Some("manifest must be an object".into()),
    };
    omapp::validate_manifest(&val)
}

#[wasm_bindgen(js_name = decodeOmapp)]
pub fn decode_omapp(bytes: &[u8]) -> Result<JsValue, JsError> {
    let pkg = omapp::decode_omapp(bytes).map_err(|e| JsError::new(&e))?;
    to_js(&pkg)
}

#[wasm_bindgen(js_name = encodeOmapp)]
pub fn encode_omapp(pkg: JsValue) -> Result<Vec<u8>, JsError> {
    let pkg: omapp::MiniAppPackage = from_js(pkg)?;
    omapp::encode_omapp(&pkg).map_err(|e| JsError::new(&e))
}

#[wasm_bindgen(js_name = parseRemoteCatalogJson)]
pub fn parse_remote_catalog_json(json: &str) -> Result<JsValue, JsError> {
    match omapp::parse_remote_catalog_json(json) {
        Some(doc) => to_js(&doc),
        None => Ok(JsValue::NULL),
    }
}

// ---- LOS & Terrarium Elevation ----

#[wasm_bindgen(js_name = snrLimit)]
pub fn snr_limit(sf: u8) -> f64 {
    los::snr_limit(sf)
}

#[wasm_bindgen(js_name = distanceM)]
pub fn distance_m(lat1: f64, lon1: f64, lat2: f64, lon2: f64) -> f64 {
    los::distance_m(lat1, lon1, lat2, lon2)
}

#[wasm_bindgen(js_name = bearingDeg)]
pub fn bearing_deg(lat1: f64, lon1: f64, lat2: f64, lon2: f64) -> f64 {
    los::bearing_deg(lat1, lon1, lat2, lon2)
}

#[wasm_bindgen(js_name = computeLos)]
pub fn compute_los(
    profile: JsValue,
    height_a: f64,
    height_b: f64,
    radio: JsValue,
) -> Result<JsValue, JsError> {
    let profile: ElevationProfile = from_js(profile)?;
    let radio: LinkRadio = from_js(radio)?;
    match los::compute_los(&profile, height_a, height_b, radio) {
        Some(res) => to_js(&res),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = terrariumElevationM)]
pub fn terrarium_elevation_m(r: u8, g: u8, b: u8) -> f32 {
    los::terrarium_elevation_m(r, g, b)
}

#[wasm_bindgen(js_name = terrariumMercatorPixel)]
pub fn terrarium_mercator_pixel(lat: f64, lon: f64) -> Vec<f64> {
    let (x, y) = los::terrarium_mercator_pixel(lat, lon);
    vec![x, y]
}

#[wasm_bindgen(js_name = profileSampleCount)]
pub fn profile_sample_count(dist_m: f64) -> usize {
    los::profile_sample_count(dist_m)
}

#[wasm_bindgen(js_name = requiredTerrariumTiles)]
pub fn required_terrarium_tiles(
    lat1: f64,
    lon1: f64,
    lat2: f64,
    lon2: f64,
    count: usize,
) -> Result<JsValue, JsError> {
    to_js(&los::required_terrarium_tiles(lat1, lon1, lat2, lon2, count))
}

// ---- Coverage ----

#[wasm_bindgen(js_name = coverageHexSide)]
pub fn coverage_hex_side(cell_m: f64) -> f64 {
    coverage::hex_side(cell_m)
}

#[wasm_bindgen(js_name = coverageCellPolygon)]
pub fn coverage_cell_polygon(lat: f64, lon: f64, cell_m: f64) -> Result<JsValue, JsError> {
    to_js(&coverage::cell_polygon(lat, lon, cell_m))
}

#[wasm_bindgen(js_name = parseCoverageJson)]
pub fn parse_coverage_json(raw: &str) -> Result<JsValue, JsError> {
    match coverage::parse_coverage_json(raw) {
        Some(cov) => to_js(&cov),
        None => Ok(JsValue::NULL),
    }
}

// ---- Node Ordering ----

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct OwnedNodeSortItem {
    public_key: String,
    name: String,
    kind: u8,
    flags: u8,
    last_advert: u32,
    #[serde(default)]
    last_mod: u32,
    #[serde(default)]
    last_heard_at: Option<f64>,
    lat: f64,
    lon: f64,
    out_path_len: u8,
    logged_in: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct NodeOrderResult {
    visible: Vec<usize>,
    hidden_silent: usize,
}

#[wasm_bindgen(js_name = filterAndSortNodes)]
pub fn filter_and_sort_nodes(
    items: JsValue,
    filter: &str,
    sort: &str,
    favourites_first: bool,
    query: &str,
    silent_days: Option<u32>,
    now_secs: u32,
    self_lat: Option<f64>,
    self_lon: Option<f64>,
) -> Result<JsValue, JsError> {
    let owned: Vec<OwnedNodeSortItem> = from_js(items)?;
    let refs: Vec<NodeSortItem<'_>> = owned
        .iter()
        .map(|o| NodeSortItem {
            public_key: &o.public_key,
            name: &o.name,
            kind: o.kind,
            flags: o.flags,
            last_advert: o.last_advert,
            last_mod: o.last_mod,
            last_heard_at_ms: o.last_heard_at.map(|v| v as i64),
            lat: o.lat,
            lon: o.lon,
            out_path_len: o.out_path_len,
            logged_in: o.logged_in,
        })
        .collect();
    let f = match filter {
        "people" => NodeFilter::People,
        "repeaters" => NodeFilter::Repeaters,
        "rooms" => NodeFilter::Rooms,
        "sensors" => NodeFilter::Sensors,
        "favourites" => NodeFilter::Favourites,
        "yours" => NodeFilter::Yours,
        _ => NodeFilter::All,
    };
    let s = match sort {
        "name" => NodeSort::Name,
        "nearest" => NodeSort::Nearest,
        "relays" => NodeSort::Relays,
        _ => NodeSort::Heard,
    };
    let self_pos = self_lat.zip(self_lon);
    let (visible, hidden_silent) = node_order::filter_and_sort_nodes(
        &refs,
        f,
        s,
        favourites_first,
        query,
        silent_days,
        now_secs,
        self_pos,
    );
    to_js(&NodeOrderResult {
        visible,
        hidden_silent,
    })
}

// ---- Contact Freshness & Clean-Up (`meshcore_domain::tidy`) ----

#[wasm_bindgen(js_name = contactHeardAtMs)]
pub fn contact_heard_at_ms(
    last_advert: u32,
    last_mod: u32,
    last_heard_at_ms: Option<f64>,
) -> f64 {
    tidy::contact_heard_at_ms(last_advert, last_mod, last_heard_at_ms.map(|v| v as i64)) as f64
}

#[wasm_bindgen(js_name = contactLastWordMs)]
pub fn contact_last_word_ms(
    last_advert: u32,
    last_mod: u32,
    last_heard_at_ms: Option<f64>,
    now_ms: f64,
) -> f64 {
    tidy::contact_last_word_ms(
        last_advert,
        last_mod,
        last_heard_at_ms.map(|v| v as i64),
        now_ms as i64,
    ) as f64
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct JsTidyContactInput {
    key: String,
    kind: u8,
    flags: u8,
    last_advert: u32,
    #[serde(default)]
    last_mod: u32,
    #[serde(default)]
    last_heard_at: Option<f64>,
    #[serde(default)]
    unsaved: bool,
    #[serde(default)]
    is_yours: bool,
    #[serde(default)]
    has_chat: bool,
}

#[wasm_bindgen(js_name = computeTidyPlan)]
pub fn compute_tidy_plan(contacts: JsValue, days: u32, now_ms: f64) -> Result<JsValue, JsError> {
    let raw: Vec<JsTidyContactInput> = from_js(contacts)?;
    let inputs: Vec<TidyContactInput> = raw
        .into_iter()
        .map(|c| TidyContactInput {
            key: c.key,
            kind: c.kind,
            flags: c.flags,
            last_advert: c.last_advert,
            last_mod: c.last_mod,
            last_heard_at: c.last_heard_at.map(|v| v as i64),
            unsaved: c.unsaved,
            is_yours: c.is_yours,
            has_chat: c.has_chat,
        })
        .collect();
    to_js(&tidy::compute_tidy_plan(&inputs, days, now_ms as i64))
}

#[wasm_bindgen(js_name = isMemoryTight)]
pub fn is_memory_tight(used: usize, max: usize, contacts_full: bool) -> bool {
    tidy::is_memory_tight(used, max, contacts_full)
}

#[wasm_bindgen(js_name = shouldRunAutoTidy)]
pub fn should_run_auto_tidy(
    days: Option<u32>,
    last_run_at_ms: f64,
    force: bool,
    now_ms: f64,
) -> bool {
    tidy::should_run_auto_tidy(days, last_run_at_ms as i64, force, now_ms as i64)
}

// ---- Routing Codec & Link Graph ----

#[wasm_bindgen(js_name = contactRoute)]
pub fn contact_route(out_path_len: i32, out_path_hex: &str) -> Result<JsValue, JsError> {
    match routing::contact_route(out_path_len, out_path_hex) {
        Some(hops) => to_js(&hops),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = encodeRoute)]
pub fn encode_route(hashes: JsValue, hash_size: usize) -> Result<JsValue, JsError> {
    let h: Vec<String> = from_js(hashes)?;
    match routing::encode_route(&h, hash_size) {
        Some(enc) => to_js(&enc),
        None => Ok(JsValue::NULL),
    }
}

#[wasm_bindgen(js_name = traceLegs)]
pub fn trace_legs(snrs: Vec<f64>, hops: usize) -> Result<JsValue, JsError> {
    to_js(&routing::trace_legs(&snrs, hops))
}

#[wasm_bindgen(js_name = routeSignature)]
pub fn route_signature(out_path_len: i32, out_path: &str) -> String {
    routing::route_signature(out_path_len, out_path)
}

#[wasm_bindgen(js_name = planWayFromBook)]
pub fn plan_way_from_book(
    book_json: &str,
    contacts: JsValue,
    target: &str,
    now_ms: f64,
    allow_direct: bool,
    avoid_links: JsValue,
    doubt_links: JsValue,
) -> Result<JsValue, JsError> {
    let book: LinkBook = if book_json.is_empty() {
        LinkBook::new()
    } else {
        LinkBook::from_json(book_json)
    };
    let contacts: Vec<RoutingContact> = from_js(contacts)?;
    let avoid: HashSet<String> = if avoid_links.is_null() || avoid_links.is_undefined() {
        HashSet::new()
    } else {
        from_js(avoid_links)?
    };
    let doubt: HashMap<String, f64> = if doubt_links.is_null() || doubt_links.is_undefined() {
        HashMap::new()
    } else {
        from_js(doubt_links)?
    };
    let graph = LinkGraph::build(
        &book,
        &contacts,
        &BTreeMap::new(),
        &BTreeMap::new(),
        now_ms as i64,
    );
    match routing::plan_way(&graph, target, allow_direct, &avoid, &doubt) {
        Some(way) => to_js(&way),
        None => Ok(JsValue::NULL),
    }
}

// ---- Storage Protocol, Coalescing Buffer & Chunked Save Planner ----

fn parse_u64_hex(s: &str) -> Result<u64, JsError> {
    let trimmed = s.trim();
    let hex = trimmed
        .strip_prefix("0x")
        .or_else(|| trimmed.strip_prefix("0X"))
        .unwrap_or(trimmed);
    u64::from_str_radix(hex, 16)
        .map_err(|e| JsError::new(&format!("invalid 64-bit hex hash '{s}': {e}")))
}

fn parse_u64_hex_list(val: JsValue) -> Result<Vec<u64>, JsError> {
    let strings: Vec<String> = from_js(val)?;
    strings.iter().map(|s| parse_u64_hex(s)).collect()
}

#[wasm_bindgen(js_name = historyPartSize)]
pub fn history_part_size() -> usize {
    storage::HISTORY_PART_SIZE
}

#[wasm_bindgen(js_name = hashBytes64)]
pub fn hash_bytes_64(bytes: &[u8]) -> String {
    format!("{:016x}", storage::hash_bytes_64(bytes))
}

#[wasm_bindgen(js_name = computePartHashes)]
pub fn compute_part_hashes(
    message_jsons: JsValue,
    part_size: Option<usize>,
) -> Result<JsValue, JsError> {
    let msgs: Vec<String> = from_js(message_jsons)?;
    let size = part_size.unwrap_or(storage::HISTORY_PART_SIZE);
    let hashes: Vec<String> = storage::compute_part_hashes(&msgs, size)
        .into_iter()
        .map(|h| format!("{h:016x}"))
        .collect();
    to_js(&hashes)
}

#[wasm_bindgen(js_name = planChunkedSave)]
pub fn plan_chunked_save(
    prev_head_json: Option<String>,
    new_head_json: &str,
    prev_part_hashes: JsValue,
    new_part_hashes: JsValue,
) -> Result<JsValue, JsError> {
    let prev: Option<Vec<u64>> = if prev_part_hashes.is_null() || prev_part_hashes.is_undefined() {
        None
    } else {
        Some(parse_u64_hex_list(prev_part_hashes)?)
    };
    let next = parse_u64_hex_list(new_part_hashes)?;
    let plan = storage::plan_chunked_save(
        prev_head_json.as_deref(),
        new_head_json,
        prev.as_deref(),
        &next,
    );
    to_js(&plan)
}

#[wasm_bindgen(js_name = assemblePartIndices)]
pub fn assemble_part_indices(head_parts: usize, available_parts: usize) -> usize {
    storage::assemble_part_indices(head_parts, available_parts)
}

#[wasm_bindgen]
pub struct WasmStorageBuffer {
    inner: storage::StorageBuffer,
}

impl Default for WasmStorageBuffer {
    fn default() -> Self {
        Self::new()
    }
}

#[wasm_bindgen]
impl WasmStorageBuffer {
    #[wasm_bindgen(constructor)]
    pub fn new() -> Self {
        Self {
            inner: storage::StorageBuffer::new(),
        }
    }

    #[wasm_bindgen(js_name = isEmpty)]
    pub fn is_empty(&self) -> bool {
        self.inner.is_empty()
    }

    #[wasm_bindgen(js_name = pendingMessageOps)]
    pub fn pending_message_ops(&self) -> usize {
        self.inner.pending_message_ops()
    }

    #[wasm_bindgen(js_name = shouldFlush)]
    pub fn should_flush(&self, threshold: Option<usize>) -> bool {
        self.inner
            .should_flush(threshold.unwrap_or(storage::DEFAULT_BUFFERED_FLUSH_THRESHOLD))
    }

    pub fn push(&mut self, op: JsValue) -> Result<(), JsError> {
        let op: storage::StorageOp = from_js(op)?;
        self.inner.push(op);
        Ok(())
    }

    #[wasm_bindgen(js_name = drainOps)]
    pub fn drain_ops(&mut self) -> Result<JsValue, JsError> {
        to_js(&self.inner.drain_ops())
    }
}

// ---- History v1 Format & Import Planner ----

#[derive(Serialize)]
#[serde(untagged)]
enum JsEnvelope<T, E> {
    Ok { ok: bool, value: T },
    Err { ok: bool, error: E },
}

fn ok_envelope<T: Serialize, E: Serialize>(value: T) -> Result<JsValue, JsError> {
    to_js(&JsEnvelope::<T, E>::Ok { ok: true, value })
}

fn err_envelope<T: Serialize, E: Serialize>(error: E) -> Result<JsValue, JsError> {
    to_js(&JsEnvelope::<T, E>::Err { ok: false, error })
}

fn history_result_envelope(
    res: Result<history::HistoryFile, history::HistoryFileError>,
) -> Result<JsValue, JsError> {
    match res {
        Ok(file) => ok_envelope::<_, history::HistoryFileError>(file),
        Err(err) => err_envelope::<history::HistoryFile, _>(err),
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct JsWriteHistoryInput {
    #[serde(default, alias = "self")]
    self_info: Option<history::HistorySelf>,
    #[serde(default)]
    channels: Vec<history::ChannelInput>,
    #[serde(default)]
    contacts: Vec<history::ContactInput>,
    #[serde(default)]
    removed: Vec<history::RemovedContactInput>,
    #[serde(default)]
    messages: Vec<history::MessageInput>,
    app: String,
    #[serde(alias = "now")]
    now_ms: f64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct JsPlanImportSource {
    kind: history::HistorySourceKind,
    #[serde(default)]
    radio_key: Option<String>,
    body: history::HistoryBody,
    #[serde(default)]
    console: usize,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct JsImportTarget {
    #[serde(alias = "self")]
    self_info: history::HistorySelf,
    #[serde(default)]
    channels: Vec<history::ChannelInput>,
    #[serde(default)]
    contacts: Vec<history::ContactInput>,
    #[serde(default, alias = "now")]
    now_ms: Option<f64>,
}

#[derive(Serialize)]
#[serde(tag = "kind", rename_all = "camelCase", rename_all_fields = "camelCase")]
enum JsPlanImportError {
    OtherRadio {
        radio_key: String,
        message: String,
    },
}

#[wasm_bindgen(js_name = historyFormatIsoUtc)]
pub fn history_format_iso_utc(ms: f64) -> String {
    history::format_iso_utc(ms as i64)
}

#[wasm_bindgen(js_name = historyParseIsoMs)]
pub fn history_parse_iso_ms(s: &str) -> Option<f64> {
    history::parse_iso_rfc3339_ms(s).map(|ms| ms as f64)
}

#[wasm_bindgen(js_name = historyFileName)]
pub fn history_file_name(radio_name: &str, now_ms: f64, tz_offset_min: i32) -> String {
    history::history_file_name(radio_name, now_ms as i64, tz_offset_min)
}

#[wasm_bindgen(js_name = writeHistory)]
pub fn write_history(input: JsValue) -> Result<String, JsError> {
    let dto: JsWriteHistoryInput = from_js(input)?;
    let input = history::WriteHistoryInput {
        self_info: dto.self_info,
        channels: dto.channels,
        contacts: dto.contacts,
        removed: dto.removed,
        messages: dto.messages,
        app: dto.app,
        now_ms: dto.now_ms as i64,
    };
    let file = history::write_history(&input).map_err(|e| JsError::new(&e))?;
    serde_json::to_string(&file).map_err(|e| JsError::new(&e.to_string()))
}

#[wasm_bindgen(js_name = parseHistory)]
pub fn parse_history(json_text: &str) -> Result<JsValue, JsError> {
    history_result_envelope(history::parse_history(json_text))
}

#[wasm_bindgen(js_name = readHistory)]
pub fn read_history(raw: JsValue) -> Result<JsValue, JsError> {
    let val: serde_json::Value = if raw.is_undefined() {
        serde_json::Value::Null
    } else {
        match serde_wasm_bindgen::from_value(raw) {
            Ok(v) => v,
            Err(_) => {
                return history_result_envelope(Err(history::HistoryFileError::not_history()));
            }
        }
    };
    history_result_envelope(history::read_history(&val))
}

#[wasm_bindgen(js_name = readHistoryOrBackup)]
pub fn read_history_or_backup(json_text: &str) -> Result<JsValue, JsError> {
    history_result_envelope(history::read_history_or_backup(json_text))
}

#[wasm_bindgen(js_name = historyConversationOf)]
pub fn history_conversation_of(
    chat: JsValue,
    channels_by_secret: JsValue,
) -> Result<Option<String>, JsError> {
    let chat: history::HistoryChat = from_js(chat)?;
    let slots: BTreeMap<String, u8> =
        if channels_by_secret.is_null() || channels_by_secret.is_undefined() {
            BTreeMap::new()
        } else {
            from_js(channels_by_secret)?
        };
    Ok(history::conversation_of(&chat, &slots))
}

#[wasm_bindgen(js_name = planHistoryImport)]
pub fn plan_history_import(
    source: JsValue,
    target: JsValue,
    now_ms: Option<f64>,
) -> Result<JsValue, JsError> {
    let src_dto: JsPlanImportSource = from_js(source)?;
    let tgt_dto: JsImportTarget = from_js(target)?;
    let resolved_now = now_ms
        .or(tgt_dto.now_ms)
        .ok_or_else(|| JsError::new("planHistoryImport: missing nowMs"))?;
    let src = history::PlanImportSource {
        kind: src_dto.kind,
        radio_key: src_dto.radio_key,
        body: src_dto.body,
        console: src_dto.console,
    };
    let tgt = history::ImportTarget {
        self_info: tgt_dto.self_info,
        channels: tgt_dto.channels,
        contacts: tgt_dto.contacts,
        now_ms: resolved_now as i64,
    };
    match history::plan_import(&src, &tgt) {
        Ok(plan) => ok_envelope::<_, JsPlanImportError>(plan),
        Err(err) => {
            let message = err.to_string();
            let js_err = match err {
                history::PlanImportError::OtherRadio { radio_key } => {
                    JsPlanImportError::OtherRadio { radio_key, message }
                }
            };
            err_envelope::<history::ImportPlan, _>(js_err)
        }
    }
}

#[wasm_bindgen(js_name = dedupMessageKey)]
pub fn dedup_message_key(
    conversation: &str,
    direction: &str,
    timestamp: u32,
    sender: Option<String>,
    sender_prefix: Option<String>,
    text: &str,
) -> String {
    history::dedup_message_key(
        conversation,
        direction,
        timestamp,
        sender.as_deref(),
        sender_prefix.as_deref(),
        text,
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn storage_helpers_and_buffer_work() {
        assert_eq!(history_part_size(), 200);
        assert_eq!(hash_bytes_64(b""), "cbf29ce484222325");
        assert_eq!(hash_bytes_64(b"foobar"), "85944171f73967e8");
        assert_eq!(
            parse_u64_hex("cbf29ce484222325").unwrap(),
            0xcbf2_9ce4_8422_2325
        );
        assert_eq!(
            parse_u64_hex("0x85944171f73967e8").unwrap(),
            0x8594_4171_f739_67e8
        );
        assert_eq!(assemble_part_indices(3, 5), 3);
        assert_eq!(assemble_part_indices(3, 2), 2);

        let buf = WasmStorageBuffer::new();
        assert!(buf.is_empty());
        assert_eq!(buf.pending_message_ops(), 0);
        assert!(!buf.should_flush(None));
    }

    #[test]
    fn history_helpers_and_dto_shapes() {
        assert_eq!(history_format_iso_utc(0.0), "1970-01-01T00:00:00.000Z");
        assert_eq!(
            history_parse_iso_ms("2026-09-28T14:03:11.000Z"),
            Some(1_790_604_191_000.0)
        );
        assert_eq!(history_parse_iso_ms("nope"), None);
        assert_eq!(
            history_file_name("Node / 1", 1_790_604_191_000.0, 0),
            "ommesh-Node-1-2026-09-28.json"
        );
        assert_eq!(
            dedup_message_key("ch:0", "in", 100, Some("Alice".into()), None, "hi"),
            "ch:0\nin\n100\nAlice\nhi"
        );
        assert_eq!(
            dedup_message_key("c:aa", "in", 100, Some("Alice".into()), Some("aabb".into()), "hi"),
            "c:aa\nin\n100\naabb\nhi"
        );

        let ok_json = serde_json::to_value(JsEnvelope::<u32, ()>::Ok { ok: true, value: 42 }).unwrap();
        assert_eq!(ok_json, serde_json::json!({ "ok": true, "value": 42 }));

        let err_json = serde_json::to_value(JsEnvelope::<(), history::HistoryFileError>::Err {
            ok: false,
            error: history::HistoryFileError::field("radio.key"),
        })
        .unwrap();
        assert_eq!(
            err_json,
            serde_json::json!({
                "ok": false,
                "error": {
                    "kind": "field",
                    "path": "radio.key",
                    "message": "the history file is wrong at radio.key"
                }
            })
        );

        let other_radio = serde_json::to_value(JsEnvelope::<(), JsPlanImportError>::Err {
            ok: false,
            error: JsPlanImportError::OtherRadio {
                radio_key: "aabbccdd".into(),
                message: "this history belongs to radio aabbccdd".into(),
            },
        })
        .unwrap();
        assert_eq!(
            other_radio,
            serde_json::json!({
                "ok": false,
                "error": {
                    "kind": "otherRadio",
                    "radioKey": "aabbccdd",
                    "message": "this history belongs to radio aabbccdd"
                }
            })
        );

        // Verify JsWriteHistoryInput and JsImportTarget accept both canonical camelCase and TS aliases.
        let write_dto: JsWriteHistoryInput = serde_json::from_value(serde_json::json!({
            "selfInfo": { "key": "a2".repeat(32), "name": "Node-1" },
            "app": "Ommesh",
            "nowMs": 1_790_000_000_000i64
        }))
        .unwrap();
        assert!(write_dto.self_info.is_some());
        assert!(write_dto.channels.is_empty());

        let target_dto: JsImportTarget = serde_json::from_value(serde_json::json!({
            "self": { "key": "a2".repeat(32), "name": "Node-1" },
            "now": 1_790_000_000_000i64
        }))
        .unwrap();
        assert_eq!(target_dto.now_ms, Some(1_790_000_000_000.0));
        assert!(target_dto.channels.is_empty());
    }
}
