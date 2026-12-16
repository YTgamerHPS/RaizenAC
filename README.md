# RaizenAC

Packet-based anti-cheat for **Paper 1.21.11** (Java 21), made for a Velocity network with Java premium + cracked players and Geyser/Floodgate Bedrock players.
No anti-cheat detects every cheat and none is free of false positives. RaizenAC defaults to **alert / monitor only**.

## Files (flat layout, like the report plugin)

| File | Purpose |
|---|---|
| `pom.xml` | Maven build (Paper API 1.21.11, PacketEvents 2.11.1, Java 21) |
| `.github/workflows/build.yml` | Builds the jar on GitHub, publishes it as release "Latest Build" |
| `plugin.yml` | Command and permissions |
| `config.yml` | General, grace windows, alerts, punishments, Discord, database, performance, per-world |
| `combat.yml` `movement.yml` `packets.yml` `checks.yml` | One section per check: mode, thresholds, actions, parameters |
| `client.yml` | Join-time client detection |
| `messages.yml` | All alert and command messages |
| `*.java` | Source: `RaizenAC` (main), `PacketIn`, `Detect`, `Cfg`, `Env`, `Vl`, `Punish`, `Alerts`, `Store`, `Client`, `Combat`, `Movement`, `Packets`, `Blocks`, `Gui`, `Cmd`, `Model` |

## Build on GitHub (phone friendly)

1. Upload all files to your repo root. The workflow file must be at `.github/workflows/build.yml`.
2. Settings > Actions > General > Workflow permissions > **Read and write permissions**.
3. Push (or run the workflow manually). Download `RaizenAC.jar` from the Actions artifact or from Releases > Latest Build.
4. If the build fails, open the failed job log and send me the red error lines.

## Install

1. Put **PacketEvents** (Spigot/Paper jar, version 2.11.1 or newer, from Modrinth or SpigotMC) in `plugins/` of every Paper backend server.
2. Put `RaizenAC.jar` in `plugins/` and restart. Do not use `/reload`.
3. Install on the **Paper backends only**, not on Velocity. Velocity forwarding must be enabled as usual.
4. Bedrock: keep Floodgate on the backend too (same `key.pem`). Without it RaizenAC still detects Floodgate UUIDs (they start with zeros), but Floodgate on the backend is more reliable.
5. Give staff permissions (below). Watch alerts for a few days before using PUNISH.

## LuckPerms (default players get nothing)

```
/lp group moderator permission set raizenac.use true
/lp group moderator permission set raizenac.alerts true
/lp group moderator permission set raizenac.alerts.join true
/lp group moderator permission set raizenac.alerts.violations true
/lp group moderator permission set raizenac.inspect true
/lp group moderator permission set raizenac.evidence true
/lp group moderator permission set raizenac.violations true
/lp group moderator permission set raizenac.recheck true
/lp group moderator permission set raizenac.scan true
/lp group moderator permission set raizenac.teleport true
/lp group moderator permission set raizenac.staff true
/lp group admin permission set raizenac.admin true
```

| Permission | Allows |
|---|---|
| `raizenac.use` | help, info, status, version |
| `raizenac.alerts` | toggle own alerts |
| `raizenac.alerts.join` / `.violations` | receive join / cheat alerts |
| `raizenac.inspect` | inspect (GUI), profile, client |
| `raizenac.scan` / `.recheck` / `.evidence` | scan, recheck, evidence + history |
| `raizenac.violations` / `.violations.reset` | view / reset violations |
| `raizenac.check` / `.check.manage` | check list+info / enable, disable, mode |
| `raizenac.exempt` / `.trust` | manage exempt / trusted lists |
| `raizenac.punish` / `.reload` / `.debug` / `.performance` | those commands |
| `raizenac.teleport` | clickable teleport in alerts and GUI |
| `raizenac.staff` | marker: never punished automatically |
| `raizenac.bypass` | never checked at all (do not give to players) |
| `raizenac.admin` | everything above except bypass (OP default) |

## Commands (`/raizenac`, aliases `/rac`, `/raizen`)

`help`, `info`, `status`, `alerts`, `inspect <p>`, `profile <p>`, `client <p>`, `scan <p>`, `recheck <p>`, `evidence <p>`, `history <p>`,
`violations <p>`, `violations reset <p>`, `check list`, `check info <check>`, `check enable|disable <check>`, `check mode <check> <mode>`,
`exempt add|remove <p>`, `trust add|remove <p>`, `punish <p>`, `reload`, `debug`, `performance`, `version`, `tp <p>` (used by alert clicks).

- **exempt**: no checks at all. **trusted**: checks and alerts run, but never mitigated or punished.
- Runtime changes (`check mode`, exempt, trust) are saved in `data.yml`; your yml files are never rewritten.

## Modes

`DISABLED` < `LOG_ONLY` (store) < `ALERT_ONLY` (+ staff alert) < `MONITOR` (+ watch) < `MITIGATE` (+ cancel/setback) < `PUNISH` (+ actions).
Punishment needs **all** of: PUNISH mode, VL >= threshold, enough flags inside the window, enough confidence, cooldown over, not staff/trusted.
Join-time client detection never punishes.

## How it works

- PacketEvents listener (netty thread) copies movement and swing packets into a per-player queue; one main-thread task per tick processes them in order. No world access off the main thread.
- Hit checks run inside the damage event so they can cancel a hit.
- Grace windows (teleport, knockback, elytra, vehicles, potion changes, ...) and a TPS/ping gate prevent false flags. Floodgate/Bedrock players are skipped.
- Database (SQLite default, MySQL optional) and Discord webhook run on their own worker threads. If the database fails, the plugin keeps working with in-memory evidence.

## Implemented checks (see `*.yml` for the method and limits of each)

- **Combat**: Reach, Hitbox, KillAura (multi-target, switching), AutoClicker, Criticals, Aimbot (snaps), AimAssist (robotic rotation), BadRotations, ImpossibleAttack
- **Movement**: Speed, Fly (hover, gravity, non-decelerating rise), Glide, AirJump, HighJump, LongJump, Step, Spider, Jesus, NoFall, Phase, Clip, ElytraFly, BoatFly, NoSlow
- **Packets**: Timer, BadPackets (A/B/C), Blink, PacketSpam
- **World / inventory**: FastBreak, FastPlace, Scaffold, Tower, BlockReach, InvalidPlacement, FastUse (eat/potion), FastBow, InventoryAutomation

## Known limitations (honest)

- **Not implemented**: AutoBlock, EntityFly (horses etc.), X-ray / suspicious mining statistics, FastPotion for thrown potions, dedicated Bedrock checks (Bedrock players are skipped on purpose).
- There is **no full movement prediction engine** (like GrimAC's). Movement checks use physics bounds and grace windows, so cheats that stay inside normal bounds are not caught.
- Join-time detection sees only the brand, channels, protocol version, ping and connection pattern. Brand names can be spoofed; mods on a vanilla-looking client are invisible.
- Blink and Timer cannot be separated from a long client lag spike with certainty; they stay evidence-only by default.
- Reach/Hitbox compare against the target's current server position with a ping based allowance, not a rewound history.
- Other plugins that move players without teleport or velocity events may need larger `grace` values or per-world overrides.

## Testing status

- **Not yet compiled or run on a server in the environment where this was written** (no network access there). The first GitHub build will show real compile errors if any; send the log and they get fixed.
- No unit or integration tests exist yet. Every default is conservative, but you must test PvP, sprint/jump, elytra, boats, knockback, pearls, high ping, Geyser, Velocity, database failure and restarts yourself before enabling MITIGATE or PUNISH.
- Never claim zero false positives. Start in the default modes, read alerts, tune thresholds, then enable punishments check by check.

## Troubleshooting

- *Plugin does not load, "Unknown dependency packetevents"*: install the PacketEvents plugin jar on the backend.
- *Build fails at dependency download*: check the repository URLs in `pom.xml` and re-run; send the log.
- *No alerts*: give yourself `raizenac.alerts.violations`, run `/raizenac alerts`, check `/raizenac check list` for DISABLED checks.
- *Database memory-only*: SQLite/MySQL driver missing on the server; see the console message at startup.
- *False alerts from a spawn/launch plugin*: raise the matching `grace` value or set that check to LOG_ONLY for the world under `worlds:`.
