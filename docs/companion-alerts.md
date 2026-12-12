# Companion sound and light in Native Android Dev

The phone's Notifications settings are separate. **Settings → This radio → Companion sound and light** controls the attached radio. The menu item (and settings search entry) is shown **only when the connected companion advertises MCEP v4 feature `alerts` (`0x12` v1)**. Standard firmware can still use the app and sees no alert menu item or alert commands.

## MCEP v4 feature discovery + CLI transport

Instead of per-command schema bytes or a crowded 32-bit `caps` mask, MCEP v4 `SUB_INFO` (`0x70 0x00`) returns a versioned list of `(feature_id, version)` pairs:

| Feature ID | Name | Gates |
| --- | --- | --- |
| `0x12` | `alerts` (v1) | Shows the **Sound and light** menu item & enables quiet CLI control (`get alert`, `set alert ...`, `alert test ...`, `alert stop`) |
| `0x13` | `alert_piezo` (v1) | Buzzer wiring (`single`/`bridge`), signal pattern (`Tiny` / 2 / 3), quiet hours, and header buzzer switch |
| `0x14` | `alert_ext_led` (v1) | External LED output option (`ext`) |
| `0x15` | `alert_focus` (v1) | Direct-BLE open-chat buzzer mute heartbeat (`0x70 0x07 [32B pubkey]`) |
| `0x16` | `alert_reminder` (v1) | Offline repeat reminder interval (`set alert.reminder`) |

All alert settings, previews, and silence actions travel over **quiet Companion CLI** (`enqueue_quiet_cli`, identical to Wi-Fi and timezone settings, without polluting the user console):
- Readback: `get alert` → `> led:... tone:... pat:... quiet:... rem:... out:0x.. saved:.`
- Atomic apply: `set alert <led> <tone> <pat> <quiet> [rem]` followed by `get alert` verification
- Draft preview: `alert test <led> <tone> <pat>` (does not save to flash)
- Stop: `alert stop`

### Bundled Android wiring help

The **Sound and light → How to wire** sheet uses the current companion's MCEP board ID and reported outputs across all 10 boards from [`ommesh-fw/docs/alerts/README.md`](https://github.com/cm4ker/ommesh-fw/blob/main/docs/alerts/README.md). Wireless Paper has only its onboard LED; MeshPocket omits external LED; T096 retains its approved Rev B schematic artwork.
