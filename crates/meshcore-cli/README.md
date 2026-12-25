# Ommesh CLI & TUI (`ommesh`)

Standalone native terminal & scriptable CLI client for [MeshCore](https://github.com/meshcore-dev/MeshCore) companion LoRa radios, built directly on the shared sans-IO Rust core (`meshcore-protocol`, `meshcore-domain`, `meshcore-session`) and `meshcore-transport`.

Requires no browser, WebView2, or Node.js — works locally, in scripts/automation (`--json` / NDJSON), and over SSH.

## Transports

- **Bluetooth LE** — native WinRT GATT with interactive PIN pairing on Windows; `btleplug` (BlueZ / CoreBluetooth) on Linux and macOS.
- **USB Serial** — configurable baud rate (`300`–`4000000`, default `115200`), DTR/RTS line policies (`auto`, `off-off`, `off-on`, `on-off`, `on-on`), and raw **Port Journal** viewer.
- **TCP / Wi-Fi** — `host:port` (default port `5000`) with `TCP_NODELAY` and keepalive.
- **Demo** — built-in scripted MeshCore radio (`--demo`) for exploring the UI and testing commands without hardware.

## Install / Build

### Pre-built binaries
Download an archive from [GitHub Releases](https://github.com/cm4ker/ommesh/releases/latest):
- Windows: `Ommesh-cli-windows-x64.zip` / `Ommesh-cli-windows-arm64.zip`
- macOS: `Ommesh-cli-macos-universal.tar.gz`
- Linux: `Ommesh-cli-linux-x64.tar.gz` / `Ommesh-cli-linux-arm64.tar.gz`

### Install from source into `PATH`

```sh
cargo install --path crates/meshcore-cli
```

On Linux, install development libraries for BLE and Serial first:
```sh
sudo apt-get install libdbus-1-dev libudev-dev pkg-config
```

Or run directly from the repository root:
```sh
pnpm cli --demo
pnpm cli:build
```

## Interactive TUI

Run `ommesh` with no subcommand (or `ommesh tui`):

```sh
ommesh                 # Opens 6:Connect with live BLE + Serial auto-scan (or reconnects last radio)
ommesh --demo          # Opens straight into Demo mode
ommesh --serial COM5
ommesh --tcp 192.168.1.50:5000
ommesh --ble AABBCCDDEEFF
```

### Tabs & Keybindings

| Shortcut | Action |
| :--- | :--- |
| `1`–`7` / `Tab` / `Shift+Tab` | Switch tabs: `1:Chats`, `2:Mesh`, `3:Console`, `4:Radio`, `5:Air`, `6:Connect`, `7:Logs` |
| `Ctrl+K` | Global Command Palette (jump to chats, nodes, tabs, quick actions) |
| `?` | Help overlay |
| `a` / `A` | Send zero-hop / flood advertisement |
| `q` / `Ctrl+C` | Quit cleanly (flushes session snapshot to disk) |

- **`1:Chats`** — pinned chats (`p`), filter (`/`), new DM/channel (`n`), channel settings/region/delete (`c`), message details & echoes (`d`), reactions (`e`), retry (`R`), delete/clear (`x`/`X`), flood toggle (`f`), live UTF-8 byte & airtime budget.
- **`2:Mesh`** — role/sort/silent filters (`/` `F` `S` `H`), live **Who Hears Me** scanner (`w`/`W`), **Contact Tidy** & removed-contact restore (`T`), 5 node detail sub-views (`v`), **Line-of-Sight (LOS)** calculator (`K`), login/status/telemetry/neighbours/ping/detour/path discovery.
- **`3:Console`** — own radio CLI and remote repeater CLI (`t`), `Tab` command autocomplete (`meshcore-domain::cli`), history, and confirmation prompts for dangerous commands.
- **`4:Radio`** — identity, LoRa presets & custom RF, TX power, battery chemistry, Wi-Fi, flood scope & Region Survey, auto-add, tuning, custom vars, MCEP v4 companion alerts, BLE PIN, private key export, backup export/restore, history export, power/reboot/reset.
- **`5:Air`** — live channel busy %, pkt/min, noise floor, decoded air packets, and recorded protocol frame inspector (`v` / `f` / `r`).
- **`6:Connect`** — automatic BLE + Serial scan on open, saved radios (`x` forget, `A` auto-connect), TCP modal (`t`), Serial baud/DTR/RTS settings (`S`), live **Port Journal** (`J`), BLE PIN pairing (`p`).

## One-Shot & Streaming CLI

Pass `--json` to any command for machine-readable JSON (or NDJSON for streaming commands).

```sh
# Discovery & pairing
ommesh scan
ommesh pair AABBCCDDEEFF
ommesh journal COM5

# Status, contacts, channels & messaging
ommesh --demo status
ommesh --demo contacts --sort hops
ommesh --demo contacts tidy --days 30
ommesh --demo channels
ommesh --demo send Alice "Hello over LoRa!" --wait
ommesh --demo send Public "Broadcast test" --channel
ommesh --demo listen --air --json

# Mesh, routing & remote nodes
ommesh --demo node discover
ommesh --demo node cli "Hill Repeater" clock
ommesh --demo node neighbours "Hill Repeater" --all
ommesh --demo route ping "Hill Repeater" --rounds 3
ommesh --demo survey regions

# Offline archive (Spooler) & companion catch-up
ommesh --demo catchup status
ommesh --demo catchup start "Hill Repeater"
ommesh --demo spooler stats "Hill Repeater"
ommesh --demo spooler acl "Hill Repeater" list

# Radio admin, backups & offline RF tools
ommesh --demo radio stats
ommesh --demo radio wifi status
ommesh --demo radio alerts status
ommesh --demo backup export
ommesh --demo history export --format md
ommesh tools airtime --bytes 80
ommesh tools los 55.030,73.370 55.050,73.400 --h1 10 --h2 25 --freq-mhz 869.618
```

## Local Data

Stored under your OS local data directory in `ommesh-cli/` (`--no-save` disables reading/writing):
- `config.json` — saved radios, serial port preferences, pinned chats, battery chemistry.
- `sessions/<radio_id>.json` — persisted `MeshSession` snapshots.
- `link_books/<radio_key>.json` — routing engine link graph cache.
- `backups/` — exported Ommesh backup files.
