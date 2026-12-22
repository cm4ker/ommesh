//! Pure domain and utility tool modules for Ommesh CLI & TUI.
//!
//! Wraps existing `meshcore-domain` and `meshcore-protocol` logic into
//! CLI/TUI-ready helpers with zero duplication:
//! - [`backup`]: full `ommesh-backup` v1 export/parse/preview/restore planning and
//!   chat history export (JSON / Markdown / plain text) & import.
//! - [`tidy`]: contact sorting/filtering (`NodeSort`, `NodeFilter`, silent-threshold
//!   hiding) and radio contact-memory clean-up candidates matching desktop `CleanUp.tsx`.
//! - [`rf`]: LoRa airtime calculator, line-of-sight & link-budget report,
//!   geographic `geo:` place/distance/bearing utilities, and message byte-budget checks.
//! - [`uri`]: `meshcore://` contact/channel share URI parsing & generation,
//!   `#hashtag` channel secret derivation, and private/public key validation.

pub mod backup;
pub mod rf;
pub mod tidy;
pub mod uri;
