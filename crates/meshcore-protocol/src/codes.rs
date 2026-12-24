//! The MeshCore Companion Radio Protocol constants, as the firmware speaks it.
//!
//! Every number here matches `examples/companion_radio/MyMesh.cpp` in the
//! MeshCore firmware tree.

pub const PUB_KEY_SIZE: usize = 32;
/// A contact is named on the wire by the first six bytes of its key.
pub const PUB_KEY_PREFIX_SIZE: usize = 6;
pub const MAX_PATH_SIZE: usize = 64;
/// The largest frame either side will accept. Longer ones are truncated by the firmware.
pub const MAX_FRAME_SIZE: usize = 176;
/// `10 * CIPHER_BLOCK_SIZE`: the longest text a packet carries, in bytes, name prefix included on a channel.
pub const MAX_TEXT_LEN: usize = 160;
/// The longest text this client puts in a direct message (reserves 2 bytes for attempt >= 5).
pub const DIRECT_TEXT_LEN: usize = MAX_TEXT_LEN - 2;
/// `MAX_POST_TEXT_LEN` of the room server.
pub const ROOM_TEXT_LEN: usize = MAX_TEXT_LEN - 9;
pub const OUT_PATH_UNKNOWN: u8 = 0xff;
/// The protocol version this client claims in `CMD_DEVICE_QUERY`.
pub const APP_PROTOCOL_VERSION: u8 = 3;
/// The firmware copies at most this many bytes of a login password.
pub const MAX_PASSWORD_LEN: usize = 15;
/// The USB serial link runs at this rate on every board.
pub const SERIAL_BAUD: u32 = 115_200;

/// The Nordic UART service the firmware exposes over BLE.
pub const BLE_SERVICE_UUID: &str = "6e400001-b5a3-f393-e0a9-e50e24dcca9e";
/// The app writes here.
pub const BLE_RX_UUID: &str = "6e400002-b5a3-f393-e0a9-e50e24dcca9e";
/// The firmware notifies here.
pub const BLE_TX_UUID: &str = "6e400003-b5a3-f393-e0a9-e50e24dcca9e";
pub const BLE_NAME_PREFIX: &str = "MeshCore-";

// App -> radio.
pub const CMD_APP_START: u8 = 1;
pub const CMD_SEND_TXT_MSG: u8 = 2;
pub const CMD_SEND_CHANNEL_TXT_MSG: u8 = 3;
pub const CMD_GET_CONTACTS: u8 = 4;
pub const CMD_GET_DEVICE_TIME: u8 = 5;
pub const CMD_SET_DEVICE_TIME: u8 = 6;
pub const CMD_SEND_SELF_ADVERT: u8 = 7;
pub const CMD_SET_ADVERT_NAME: u8 = 8;
pub const CMD_ADD_UPDATE_CONTACT: u8 = 9;
pub const CMD_SYNC_NEXT_MESSAGE: u8 = 10;
pub const CMD_SET_RADIO_PARAMS: u8 = 11;
pub const CMD_SET_RADIO_TX_POWER: u8 = 12;
pub const CMD_RESET_PATH: u8 = 13;
pub const CMD_SET_ADVERT_LAT_LON: u8 = 14;
pub const CMD_REMOVE_CONTACT: u8 = 15;
pub const CMD_SHARE_CONTACT: u8 = 16;
pub const CMD_EXPORT_CONTACT: u8 = 17;
pub const CMD_IMPORT_CONTACT: u8 = 18;
pub const CMD_REBOOT: u8 = 19;
pub const CMD_GET_BATT_AND_STORAGE: u8 = 20;
pub const CMD_SET_TUNING_PARAMS: u8 = 21;
pub const CMD_DEVICE_QUERY: u8 = 22;
pub const CMD_EXPORT_PRIVATE_KEY: u8 = 23;
pub const CMD_IMPORT_PRIVATE_KEY: u8 = 24;
pub const CMD_SEND_RAW_DATA: u8 = 25;
pub const CMD_SEND_LOGIN: u8 = 26;
pub const CMD_SEND_STATUS_REQ: u8 = 27;
pub const CMD_HAS_CONNECTION: u8 = 28;
pub const CMD_LOGOUT: u8 = 29;
pub const CMD_GET_CONTACT_BY_KEY: u8 = 30;
pub const CMD_GET_CHANNEL: u8 = 31;
pub const CMD_SET_CHANNEL: u8 = 32;
pub const CMD_SIGN_START: u8 = 33;
pub const CMD_SIGN_DATA: u8 = 34;
pub const CMD_SIGN_FINISH: u8 = 35;
pub const CMD_SEND_TRACE_PATH: u8 = 36;
pub const CMD_SET_DEVICE_PIN: u8 = 37;
pub const CMD_SET_OTHER_PARAMS: u8 = 38;
pub const CMD_SEND_TELEMETRY_REQ: u8 = 39;
pub const CMD_GET_CUSTOM_VARS: u8 = 40;
pub const CMD_SET_CUSTOM_VAR: u8 = 41;
pub const CMD_GET_ADVERT_PATH: u8 = 42;
pub const CMD_GET_TUNING_PARAMS: u8 = 43;
pub const CMD_SEND_BINARY_REQ: u8 = 50;
pub const CMD_FACTORY_RESET: u8 = 51;
pub const CMD_SEND_PATH_DISCOVERY_REQ: u8 = 52;
pub const CMD_SET_FLOOD_SCOPE_KEY: u8 = 54;
pub const CMD_SEND_CONTROL_DATA: u8 = 55;
pub const CMD_GET_STATS: u8 = 56;
pub const CMD_SEND_ANON_REQ: u8 = 57;
pub const CMD_SET_AUTO_ADD_CONFIG: u8 = 58;
pub const CMD_GET_AUTO_ADD_CONFIG: u8 = 59;
pub const CMD_GET_ALLOWED_REPEAT_FREQ: u8 = 60;
pub const CMD_SET_PATH_HASH_MODE: u8 = 61;
pub const CMD_SEND_CHANNEL_DATA: u8 = 62;
pub const CMD_SET_DEFAULT_FLOOD_SCOPE: u8 = 63;
pub const CMD_GET_DEFAULT_FLOOD_SCOPE: u8 = 64;
pub const CMD_SEND_RAW_PACKET: u8 = 65;
/// v14: a console command for this radio itself; the answer is `RESP_CLI_REPLY`.
pub const CMD_RUN_CLI_COMMAND: u8 = 66;
/// `meshcore-rs` extension command (`[0x70, subcmd, ...args]`), answered with `RESP_MCRS`.
pub const CMD_MCRS: u8 = 0x70;

// Radio -> app, in answer to a command. Always below 0x80.
pub const RESP_OK: u8 = 0;
pub const RESP_ERR: u8 = 1;
pub const RESP_CONTACTS_START: u8 = 2;
pub const RESP_CONTACT: u8 = 3;
pub const RESP_END_OF_CONTACTS: u8 = 4;
pub const RESP_SELF_INFO: u8 = 5;
pub const RESP_SENT: u8 = 6;
pub const RESP_CONTACT_MSG_RECV: u8 = 7;
pub const RESP_CHANNEL_MSG_RECV: u8 = 8;
pub const RESP_CURR_TIME: u8 = 9;
pub const RESP_NO_MORE_MESSAGES: u8 = 10;
pub const RESP_EXPORT_CONTACT: u8 = 11;
pub const RESP_BATT_AND_STORAGE: u8 = 12;
pub const RESP_DEVICE_INFO: u8 = 13;
pub const RESP_PRIVATE_KEY: u8 = 14;
pub const RESP_DISABLED: u8 = 15;
pub const RESP_CONTACT_MSG_RECV_V3: u8 = 16;
pub const RESP_CHANNEL_MSG_RECV_V3: u8 = 17;
pub const RESP_CHANNEL_INFO: u8 = 18;
pub const RESP_SIGN_START: u8 = 19;
pub const RESP_SIGNATURE: u8 = 20;
pub const RESP_CUSTOM_VARS: u8 = 21;
pub const RESP_ADVERT_PATH: u8 = 22;
pub const RESP_TUNING_PARAMS: u8 = 23;
pub const RESP_STATS: u8 = 24;
pub const RESP_AUTO_ADD_CONFIG: u8 = 25;
pub const RESP_ALLOWED_REPEAT_FREQ: u8 = 26;
pub const RESP_CHANNEL_DATA_RECV: u8 = 27;
pub const RESP_DEFAULT_FLOOD_SCOPE: u8 = 28;
pub const RESP_CLI_REPLY: u8 = 29;
/// The highest standard upstream answer code this core knows.
pub const RESP_LAST: u8 = RESP_CLI_REPLY;
/// `meshcore-rs` extension answer (`[0x70, subcmd, ...body]`).
pub const RESP_MCRS: u8 = 0x70;

// Radio -> app, unprompted. Always 0x80 and above, which is how they are told apart.
pub const PUSH_ADVERT: u8 = 0x80;
pub const PUSH_PATH_UPDATED: u8 = 0x81;
pub const PUSH_SEND_CONFIRMED: u8 = 0x82;
pub const PUSH_MSG_WAITING: u8 = 0x83;
pub const PUSH_RAW_DATA: u8 = 0x84;
pub const PUSH_LOGIN_SUCCESS: u8 = 0x85;
pub const PUSH_LOGIN_FAIL: u8 = 0x86;
pub const PUSH_STATUS_RESPONSE: u8 = 0x87;
pub const PUSH_LOG_RX_DATA: u8 = 0x88;
pub const PUSH_TRACE_DATA: u8 = 0x89;
pub const PUSH_NEW_ADVERT: u8 = 0x8a;
pub const PUSH_TELEMETRY_RESPONSE: u8 = 0x8b;
pub const PUSH_BINARY_RESPONSE: u8 = 0x8c;
pub const PUSH_PATH_DISCOVERY_RESPONSE: u8 = 0x8d;
pub const PUSH_CONTROL_DATA: u8 = 0x8e;
pub const PUSH_CONTACT_DELETED: u8 = 0x8f;
pub const PUSH_CONTACTS_FULL: u8 = 0x90;
/// `meshcore-rs` extension push (`[0xE0, subcode, ...]`).
pub const PUSH_MCRS: u8 = 0xe0;
/// Phone relay mirror frame (`0xf0`, cmd_len, cmd, answer).
pub const PUSH_MIRROR: u8 = 0xf0;
/// Phone relay peer frame (`0xf1`, ...).
pub const PEER: u8 = 0xf1;
pub const PUSH_PEER: u8 = PEER;

/// MCRS v2 subcommands / push subcodes for binary P2P datagrams.
pub const MCRS_SUB_INFO: u8 = 0x00;
pub const MCRS_SUB_SEND_PEER_DATA: u8 = 0x01;
pub const MCRS_SUB_SYNC_PEER_DATA: u8 = 0x02;
pub const MCRS_SUB_PEER_DATA_WAITING: u8 = 0x03;
pub const MCRS_SUB_ACL_PAGE: u8 = 0x04;
pub const MCRS_SUB_MCSP: u8 = 0x0B;

/// Peer frame sub-opcodes (`PEER` = 0xf1).
pub const PEER_HELLO: u8 = 0;
pub const PEER_ENTRY: u8 = 1;
pub const PEER_KEEP: u8 = 2;
pub const PEER_SAVED: u8 = 3;
pub const PEER_VERSION: u8 = 3;
/// First relay that understands tracked sends and waits for TX before mirroring.
pub const TX_QUEUE_RELAY_VERSION: u8 = 3;
pub const KEEP_MIRRORS: u8 = 1;
/// Second flag bit in `PEER_KEEP`: the client also counts `e:` / `d:` peer entries in `PEER_SAVED`.
pub const KEEP_META: u8 = 2;
pub const KEEP_VERSION: u8 = 2;

pub fn is_push_code(code: u8) -> bool {
    code >= 0x80
}

pub fn is_push(code: u8) -> bool {
    is_push_code(code)
}

/// The answers that carry a message from the radio's queue.
pub fn is_message(code: u8) -> bool {
    matches!(
        code,
        RESP_CONTACT_MSG_RECV
            | RESP_CHANNEL_MSG_RECV
            | RESP_CONTACT_MSG_RECV_V3
            | RESP_CHANNEL_MSG_RECV_V3
            | RESP_CHANNEL_DATA_RECV
    )
}

// Error codes (`RESP_ERR`).
pub const ERR_UNSUPPORTED_CMD: u8 = 1;
pub const ERR_NOT_FOUND: u8 = 2;
pub const ERR_TABLE_FULL: u8 = 3;
pub const ERR_BAD_STATE: u8 = 4;
pub const ERR_FILE_IO_ERROR: u8 = 5;
pub const ERR_ILLEGAL_ARG: u8 = 6;

pub fn error_name(code: u8) -> String {
    match code {
        ERR_UNSUPPORTED_CMD => "unsupported command".to_string(),
        ERR_NOT_FOUND => "not found".to_string(),
        ERR_TABLE_FULL => "table full".to_string(),
        ERR_BAD_STATE => "bad state".to_string(),
        ERR_FILE_IO_ERROR => "file I/O error".to_string(),
        ERR_ILLEGAL_ARG => "illegal argument".to_string(),
        other => format!("error {other}"),
    }
}

// Text types.
pub const TXT_TYPE_PLAIN: u8 = 0;
pub const TXT_TYPE_CLI_DATA: u8 = 1;
pub const TXT_TYPE_SIGNED_PLAIN: u8 = 2;
pub const TXT_TYPE_CLI_COMMAND: u8 = 3;

// Advert / node types.
pub const ADV_TYPE_NONE: u8 = 0;
pub const ADV_TYPE_CHAT: u8 = 1;
pub const ADV_TYPE_REPEATER: u8 = 2;
pub const ADV_TYPE_ROOM: u8 = 3;
pub const ADV_TYPE_SENSOR: u8 = 4;

// Stats types.
pub const STATS_TYPE_CORE: u8 = 0;
pub const STATS_TYPE_RADIO: u8 = 1;
pub const STATS_TYPE_PACKETS: u8 = 2;

// Zero-hop control packet types (`CTL_TYPE_*`).
pub const CTL_NODE_DISCOVER_REQ: u8 = 0x80;
pub const CTL_NODE_DISCOVER_RESP: u8 = 0x90;
pub const CTL_TYPE_NODE_DISCOVER_REQ: u8 = CTL_NODE_DISCOVER_REQ;
pub const CTL_TYPE_NODE_DISCOVER_RESP: u8 = CTL_NODE_DISCOVER_RESP;

// Telemetry modes.
pub const TELEM_MODE_DENY: u8 = 0;
pub const TELEM_MODE_ALLOW_FLAGS: u8 = 1;
pub const TELEM_MODE_ALLOW_ALL: u8 = 2;

// Advert location policies.
pub const ADVERT_LOC_NONE: u8 = 0;
pub const ADVERT_LOC_SHARE: u8 = 1;
pub const ADVERT_LOC_PREFS: u8 = 2;

// Contact flags.
pub const CONTACT_FLAG_FAVOURITE: u8 = 0x01;
pub const CONTACT_FLAG_TELEMETRY_BASE: u8 = 0x02;
pub const CONTACT_FLAG_TELEMETRY_LOCATION: u8 = 0x04;
pub const CONTACT_FLAG_TELEMETRY_ENVIRONMENT: u8 = 0x08;
pub const CONTACT_FLAG_REMOTE_CLI: u8 = 0x10;

// Auto-add config bits.
pub const AUTO_ADD_OVERWRITE_OLDEST: u8 = 0x01;
pub const AUTO_ADD_CHAT: u8 = 0x02;
pub const AUTO_ADD_REPEATER: u8 = 0x04;
pub const AUTO_ADD_ROOM: u8 = 0x08;
pub const AUTO_ADD_SENSOR: u8 = 0x10;

// Binary request types (`CMD_SEND_BINARY_REQ`).
pub const REQ_GET_STATUS: u8 = 0x01;
pub const REQ_KEEP_ALIVE: u8 = 0x02;
pub const REQ_GET_TELEMETRY_DATA: u8 = 0x03;
pub const REQ_GET_AVG_MIN_MAX: u8 = 0x04;
pub const REQ_GET_ACCESS_LIST: u8 = 0x05;
pub const REQ_GET_NEIGHBOURS: u8 = 0x06;
pub const REQ_GET_OWNER_INFO: u8 = 0x07;
pub const REQ_SUBSCRIBE: u8 = 0x08;
pub const REQ_UNSUBSCRIBE: u8 = 0x09;
pub const REQ_MCRS: u8 = 0x70;

// ACL roles.
pub const ACL_GUEST: u8 = 0;
pub const ACL_READ_ONLY: u8 = 1;
pub const ACL_READ_WRITE: u8 = 2;
pub const ACL_ADMIN: u8 = 3;

// Neighbour sort orders.
pub const NEIGHBOUR_ORDER_NEWEST: u8 = 0;
pub const NEIGHBOUR_ORDER_OLDEST: u8 = 1;
pub const NEIGHBOUR_ORDER_STRONGEST: u8 = 2;
pub const NEIGHBOUR_ORDER_WEAKEST: u8 = 3;

/// The channel data type Ommesh's reactions travel under.
pub const REACTION_DATA_TYPE: u16 = 0xff0e;
