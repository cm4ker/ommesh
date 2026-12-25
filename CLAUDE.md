# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

Ommesh is a companion client for MeshCore LoRa radios: one React client that runs in a browser, in a Tauri desktop shell and in a Capacitor phone shell. The README covers features, platforms, pairing and release channels; this file covers what you need to change the code.

## Commands

Node 24 and pnpm 10.17.1 (pinned in `package.json`).

```sh
pnpm install
pnpm web            # dev server at http://localhost:5180
pnpm typecheck      # every package
pnpm test           # scripts/*.test.mjs, then every package's tests
pnpm build          # protocol package + web bundle
pnpm news [X.Y.Z]   # a version's App Store, TestFlight and Telegram texts, from its news file
cargo test --manifest-path crates/meshcore-core/Cargo.toml   # the Rust radio core (CI runs it)
pnpm --filter @meshnet/desktop desktop:check                 # cargo check of the Tauri shell
node apps/android/dev.mjs [--skip-rust] [--watch]            # fast single-ABI debug build/install for apps/android
```

Tests use `node:test` through `tsx`, one `*.test.ts` beside the file it tests. One file, or one test by name:

```sh
cd apps/web && node --import tsx --test src/lib/los.test.ts
cd packages/meshcore && node --import tsx --test --test-name-pattern "trace" src/session.test.ts
```

`@meshnet/meshcore` is consumed through its `dist`. `pnpm web`, `pnpm typecheck` and `pnpm test` rebuild it first, but a running dev server does not: after editing `packages/meshcore`, run `pnpm meshcore`.

Shell builds (`pnpm desktop`, `pnpm desktop:bundle`, `pnpm android`, `pnpm ios`) need Rust, the Android SDK or Xcode, and are not part of `pnpm build`. CI (`.github/workflows/build.yml`) builds the Windows installers, the macOS app, the Linux AppImages and .deb packages, and the Android APK. The shell's macOS and Linux code is compiled only there and on a Mac; `desktop:check` on Windows does not see it.

## Trying a change without a radio

Open `http://localhost:5180/?demo`, choose **Demo**, connect to **MeshCore-demo**. The demo transport (`apps/web/src/transports/demo.ts`) fakes a radio with contacts, repeaters, messages, traces and telemetry. Check phone layouts at a phone-sized viewport; the phone and desktop layouts are different code paths.

## Architecture

**`packages/meshcore`** is the protocol, with no platform code. Layers, bottom up:
- `protocol/`: opcodes (`codes.ts`), command encoders (`commands.ts`), frame decoders (`frames.ts`), raw on-air packets (`packet.ts`), Cayenne LPP telemetry, airtime.
- `framing.ts`: the `<` / `>` + little-endian length framing for serial and TCP. BLE carries one frame per write or notification.
- `client.ts`: `MeshCoreClient`, request and response over a `Transport`.
- `session.ts`: `MeshSession`, the app's whole radio state (contacts, channels, messages and their delivery, routes, the one-at-a-time queue of remote requests) persisted through a `Storage` interface. Most protocol behaviour lives here.

**`apps/web`** is the client every shell bundles.
- `src/lib/session.ts` holds the single `MeshSession` (with `IndexedDbStorage`) and the `useSession` / `useSelector` hooks.
- `src/lib/*` is feature logic, mostly small stores read with `useSyncExternalStore`, plus pure helpers with tests. `components/` are screens, `ui/` the primitives.
- `src/styles.css` imports `src/styles/*.css`, one file per area, in cascade order. Where two rules of the same specificity meet, the later file wins, so moving a rule from one file to another can change what it overrides.
- `src/transports/` has one `Connector` per link. `connectors()` picks them at runtime from `shell()`: Tauri (BLE, with a Windows-specific GATT path in `tauriWinBle.ts`; serial; TCP), Capacitor (BLE, TCP) or browser (Web Bluetooth, Web Serial).
- `src/lib/nav.ts` is navigation: three sections (chats, mesh, radio; the radio section is labelled Settings), each a stack of screens. The phone shows the top of the stack; the desktop lays the same stack out side by side. Back handling is in `back.ts`.
- Map tools (ping, route, line of sight, who hears me, neighbours) are one `MeshTool` at a time (`lib/meshTool.ts`); a sheet on the phone or a panel on the desktop shows it, and the map draws it. Nodes are painted on one canvas (`lib/nodeCanvas.ts`).
- Link previews come from the project's preview server, `https://preview.cm4ker.ru` (`lib/linkFetch.ts`, `lib/linkPreview.ts`, `components/LinkPreview.tsx`): the server visits the link, so a reader's device never does. The server is a separate project, `ommesh-preview` (Rust, on 89.110.96.139 behind Caddy); its API and safety rules are in its README.

**`apps/desktop`** is the Tauri 2 shell (`src-tauri/`): BLE, serial, updater, tray, single instance, window state. See `docs/desktop-updates.md` for update channels and signing.

**`apps/mobile`** is the Capacitor 8 shell. Phones put the page's JavaScript to sleep in the background while the Bluetooth link stays up, so native code (`MeshRelay` on Android and iOS, an Android foreground service) holds the link. Read `apps/mobile/README.md` before touching it.

**`crates/meshcore-core`** is the Rust core the phone shells run through UniFFI while the page sleeps. `mux` shares one radio between several clients and keeps each client's messages; `watch` raises notices for what stays unread; `survey` runs a coverage survey on the positions the phone's native code hands in, with the rule of `apps/web/src/lib/surveyData.ts` (change both together). It is pure logic (no Bluetooth, clock or threads); the native owner performs the `Effect`s each call returns, so its rules are covered by `cargo test`. The one thing it does itself is keep the inboxes in SQLite (`store.rs`), inside the call, so a message read off the radio is on disk before the radio is asked for the next; `examples/inbox_bench.rs` measures that on a phone. It re-exports `meshcore-protocol` (shared opcodes, frames, and `ommesh-fw` MCEP v4 codecs matched with `packages/meshcore/src/protocol/`), and its `format.rs` mirrors `apps/web/src/lib/textFormat.ts` for its notices: change both together.

## Protocol source of truth

The spec is MeshCore firmware source, not other clients: `examples/companion_radio/MyMesh.cpp` at v1.18 (protocol version 14) for the companion commands and pushes, `examples/simple_repeater/MyMesh.cpp` for how repeaters answer, and `ommesh-fw` MCEP v4 for extended capabilities (alerts, Spooler / MCSP v2.3 archive catch-up, and `peerData`). Ommesh supports MeshCore only, never Meshtastic.

Anything sent over the air to test a change goes to the `#test` channel, never Public.

## Conventions

- **Every visible word is translated.** Strings live in `apps/web/src/i18n/<lang>/*.json` and are read with `t()`. Add each key to both `en` and `ru`. `pnpm --filter @meshnet/web test` fails on a missing key or a wrong plural form. Russian terms and style are in `i18n/ru/GLOSSARY.md`. Call `t()` while drawing or acting, never at a module's top level, and show an error to the reader through `errorText()`.
- **Plain words in the UI.** Name things the way a radio user would, not by protocol terms. The existing strings set the tone.
- **Lean UI first.** The maintainer has pushed back on overloaded screens more than once. Start with the smallest version and put details behind a tap.
- **Comments** are full sentences that explain why and what the reader cannot see from the code, as in the existing files. Match the surrounding style.
- **Names.** The product is called Ommesh, but package names (`@meshnet/*`), app identifiers (`dev.cm4ker.meshnet`) and storage names stay `meshnet`. Renaming them would cut installed apps off from their updates and stored history.
- **Colours** come only from the theme's custom properties (`apps/web/src/theme/themes.ts`: each theme's tokens, and `sharedTokens` for the few alike in every theme); the stylesheets in `apps/web/src/styles/` name none. `styles.test.ts` fails on a colour written out, on a stylesheet `styles.css` does not import, and on a rule for a class nothing uses.
- **Artwork.** The only source is `apps/web/public/icon.svg`; run `pnpm icons` after changing it.
- **Generated files** are not edited by hand: the icons, the sounds (`pnpm sounds`), the chat backgrounds (`apps/web/src/backgrounds/`, `pnpm backgrounds`), the emoji a reaction is chosen from (`apps/web/src/emoji/`, `pnpm emoji`, from emojibase-data), the People list at the end of both READMEs and in the app (`apps/web/src/lib/people.json`, `apps/web/public/people/`, `apps/web/src/fonts/caveat-thanks.woff2`; `pnpm people`, which the People workflow runs and commits to master on every new issue), `apps/mobile/ios/App/CapApp-SPM/Package.swift` (written by `cap sync`) and `apps/desktop/src-tauri/tauri.release.json` (written by `scripts/release.mjs`).
- **Commits** read `type(scope): What changes for the user (#issue)`, for example `feat(search): Put a clearing cross in every search field (#44)`. Types are `feat`, `fix`, `perf`, `docs`, `ci`. They are in English, and the body says in prose what changed and why.
- **Changelog.** Each user-visible change gets a line in both `CHANGELOG.md` and `CHANGELOG.ru.md` under `## Unreleased`, in the matching area heading, written for users. Commit it separately as `docs(changelog): …`.
- **Releases.** Ommesh comes out once a week: the Unreleased section is cut on Wednesday and the version tagged on Thursday. Every push to `master` still publishes a Dev release, which only apps switched to the Dev channel take. A `vX.Y.Z` tag that matches the root `package.json` version makes a stable release; after it, bump the root version to the next one. Work on a branch and open a pull request unless the maintainer says otherwise.
- **News.** A stable version needs `apps/web/src/news/X.Y.Z.json`, or its tag fails: at most five new things (a title under 60 characters that says what the reader can now do, and a sentence or two) and the fixes a line each, in `en` and `ru`, condensed from the Unreleased section. The app shows it after the update, and the update dialog, GitHub, Google Play, the App Store and Telegram get it too (`scripts/news.mjs`, `docs/desktop-updates.md`). A new thing's `show` (`chats`, `mesh` or `radio/<page>`) is where its Show button leads.
- **Issues** are tracked on GitHub (`cm4ker/ommesh`). Reference the issue number in commits.
