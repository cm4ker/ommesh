//! Pure Rust implementation of the MeshCore companion radio protocol.
//!
//! No I/O, no threads, no system clock, no SQLite or FFI dependencies: this
//! crate compiles identically for native shells (desktop, Android, iOS) and
//! `wasm32-unknown-unknown` (browser).

pub mod airtime;
pub mod bytes;
pub mod codes;
pub mod commands;
pub mod frames;
pub mod framing;
pub mod group;
pub mod identity;
pub mod lpp;
pub mod mcrs;
pub mod mcsp;
pub mod packet;
pub mod peer;
pub mod push;
pub mod reaction;
pub mod region;

pub mod alerts;
