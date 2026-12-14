# OrzMC Lobby

A **waiting room + on-demand lifecycle** plugin for Velocity: hold players in a generated
in-memory lobby while your backend is down, hand them over the moment it's ready, and put the
backend to sleep when nobody is on — wake it again when someone tries to join
(Exaroton-style sleep/wake).

- Player joins while the target server is starting → lands in a **virtual waiting room**
  (memory world, no disk writes), progress shown on a bossbar
- Target server becomes ready (detected with a **status ping**, not a TCP probe) → sound + title,
  then automatic hand-over after 1.5 s
- Target idle for N minutes → stop it; a join / `/server` switch / backend crash → start it again
- **How** to stop and start is a configurable action: HTTP request, shell command, RCON, or nothing
- Multiple targets: e.g. paper and folia with independent policies
- YAML config with a **fully commented template** written on first run; credentials live in `secrets.yml`

> 中文说明见 [`README.md`](README.md)。

---

## Design in one table

| Job | Who does it |
|---|---|
| Know whether a backend is up and how many players it has | Proxy — the status ping response carries the player count |
| Know that someone wants in | Proxy — login event / `/server` switch / backend kick |
| Decide when to sleep and when to wake | Proxy — one state machine per target (dedupe, backoff, crash circuit breaker) |
| Actually stop/start | **One action you configure**: HTTP, command, RCON, or `none` |

That is why nothing here is tied to a particular panel: switching environments is a config change.

---

## Requirements

| Item | Requirement |
|---|---|
| Proxy | **Velocity 4.3+** (compiled for Java 25) |
| LimboAPI | **1.2.0** — see [`docs/limboapi.md`](docs/limboapi.md) for known issues |
| Java | 25 (matches Velocity 4.3.1) |

> Without LimboAPI the plugin still loads: the waiting room and crash fallback are disabled,
> while sleep/wake keeps working.

---

## Quick start (~5 minutes)

1. Install **LimboAPI 1.2.0** from [its releases](https://github.com/Elytrium/LimboAPI/releases/tag/1.2.0)
   into `plugins/`. Using Eaglercraft? Set `compatibility-mode: true` in `plugins/limboapi/config.yml`.
2. Drop `OrzMCLobby-<version>.jar` into `plugins/` and start the proxy once — it writes
   `plugins/orzmclobby/config.yml` (commented template) and `secrets.yml`.
3. Put your panel/API key into `plugins/orzmclobby/secrets.yml`, then `chmod 600 secrets.yml`.
4. Edit `targets` in `config.yml` (full copy-paste example below).
5. In the console: `orzmclobby status`, then `orzmclobby reload`.

Only want the waiting room? Steps 1–2 plus `targetServer: <your backend>` and leave `targets: []`.

---

## Configuration

Minimal:

```yaml
targetServer: paper      # backend used for the login-time check (a [servers] key in velocity.toml)
targets: []              # empty = waiting room only
```

With lifecycle management (MCSManager, paper + folia):

```yaml
targets:
  - server: paper
    idle: { enabled: true, emptyMinutes: 5, minUptimeMinutes: 10, crashWake: true }
    wake:
      mode: http
      method: POST
      timeoutMs: 20000            # the panel's open blocks until the container exists
      url: "http://127.0.0.1:23333/api/protected_instance/open?apikey=${secret:panelKey}&daemonId=<daemon>&uuid=<paper-uuid>"
    sleep:
      mode: http
      method: POST
      timeoutMs: 20000
      url: "http://127.0.0.1:23333/api/protected_instance/stop?apikey=${secret:panelKey}&daemonId=<daemon>&uuid=<paper-uuid>"
```

```yaml
# plugins/orzmclobby/secrets.yml  (chmod 600)
panelKey: "your panel API key"
```

### Actions

| `mode` | Fields | Use for |
|---|---|---|
| `none` | — | nothing (default: observe only) |
| `http` | `method` / `url` / `headers` / `body` / `timeoutMs` | panel APIs, webhooks, cloud APIs |
| `command` | `argv` (array, no shell) / `timeoutMs` | `systemctl`, `docker`, any script |
| `rcon` | `port` / `password` / `command` / `timeoutMs` | let the backend stop itself, no external permission needed |

String fields accept `${secret:name}` resolved from `secrets.yml`; values never reach the log
(`apikey=***`). A missing secret **disables that direction** with an ERROR instead of
authenticating with an empty string.

More copy-paste recipes (systemd, docker, RCON-only, no panel): [`docs/examples.md`](docs/examples.md).

---

## Commands

| Command | Permission | |
|---|---|---|
| `/orzmclobby status` (`/oml status`) | `orzmclobby.admin` (console always) | one line per target: phase / players / queues / actions |
| `/orzmclobby reload` | same | re-read `config.yml` + `secrets.yml` — no restart needed to rotate keys |

```
OrzMC Lobby secrets=1
paper: SLEEPING players=0 waiting=0 pending=0 wake=http sleep=http
```

---

## Behavior

| Situation | What happens |
|---|---|
| Join, backend is up | not touched — Velocity routes as usual |
| Join, backend is down | waiting room + `wake`; players are handed over at `handoverPerSecond` |
| `/server B` while B is asleep | the switch is held back, **the player keeps playing on A**, B wakes in the background, then they are moved |
| Backend with players dies | players are **disconnected** with an actionable message (a proxy cannot keep a connection whose backend vanished) while a wake is requested immediately — rejoining lands in the waiting room |
| Many joins at once | exactly **one** wake request; one ping per target |

---

## Known limitations

- **LimboAPI 1.2.0 renders the waiting room dark** — upstream light-mask bug in `ChunkDataPacket`
  (fixed in [PR #286](https://github.com/Elytrium/LimboAPI/pull/286)). Details and workarounds:
  [`docs/limboapi.md`](docs/limboapi.md).
- Wake latency is your backend's startup time; MCSManager instances typically need **90–120 s**.
- The waiting room is a memory world: no building, no drops (by design).
- **Players on a backend that dies cannot be moved into the waiting room**: Velocity only keeps the
  connection for kicks *during a server switch*; otherwise the `Notify` result disconnects.
  The plugin therefore restarts the backend immediately and asks the player to reconnect
  (reconnecting goes through the waiting room). For **zero disconnects** run a tiny always-on
  limbo backend (e.g. NanoLimbo) and set `fallbackServer` — the plugin then *redirects* instead of
  disconnecting and sends players back once the target is ready:
  [`docs/examples.md`](docs/examples.md#7-零掉线常驻-limbo-后端--fallbackserver).

---

## Building

```bash
./gradlew --no-daemon clean build test     # -> build/libs/OrzMCLobby-<version>.jar
bash scripts/inspect-jar.sh               # structure / version / bundled YAML parser
```

Requires JDK 25. The version lives in two places (`gradle.properties` and `@Plugin(version)`);
CI checks both, and the release pipeline checks them against the tag.

## License

MIT — see [LICENSE](LICENSE). LimboAPI is maintained upstream; see its repository for licensing.
