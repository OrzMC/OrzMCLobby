# 可直接抄的配置示例

所有示例都假设 `targetServer` 已是你的默认后端名，凭据放在 `plugins/orzmclobby/secrets.yml`
（`chmod 600`）。改完执行 `orzmclobby reload`（等待室几何参数除外）。

- [1. MCSManager：paper + folia（睡/醒都走面板）](#1-mcsmanagerpaper--folia睡醒都走面板)
- [2. systemd 托管的后端](#2-systemd-托管的后端)
- [3. Docker 托管（非 MCSManager）](#3-docker-托管非-mcsmanager)
- [4. 只用 RCON：让后端自己退出，唤醒交给面板](#4-只用-rcon让后端自己退出唤醒交给面板)
- [5. 不用面板，也不启停（只做等待屋 + 自动回送）](#5-不用面板也不启停只做等待屋--自动回送)
- [6. 灰度：先只观察，不动手](#6-灰度先只观察不动手)

---

## 1. MCSManager：paper + folia（睡/醒都走面板）

`secrets.yml`：

```yaml
panelKey: "面板 ⚙️ API Key"
```

`config.yml`：

```yaml
targetServer: paper
waitingRoomMaxWaitSeconds: 900

targets:
  - server: paper
    idle: { enabled: true, emptyMinutes: 5, minUptimeMinutes: 10, crashWake: true }
    wake:
      mode: http
      method: POST
      timeoutMs: 20000
      url: "http://127.0.0.1:23333/api/protected_instance/open?apikey=${secret:panelKey}&daemonId=<daemon-id>&uuid=<paper-uuid>"
    sleep:
      mode: http
      method: POST
      timeoutMs: 20000
      url: "http://127.0.0.1:23333/api/protected_instance/stop?apikey=${secret:panelKey}&daemonId=<daemon-id>&uuid=<paper-uuid>"

  - server: folia
    idle: { enabled: true, emptyMinutes: 5, minUptimeMinutes: 10 }
    wake:
      mode: http
      method: POST
      timeoutMs: 20000
      url: "http://127.0.0.1:23333/api/protected_instance/open?apikey=${secret:panelKey}&daemonId=<daemon-id>&uuid=<folia-uuid>"
    sleep:
      mode: http
      method: POST
      timeoutMs: 20000
      url: "http://127.0.0.1:23333/api/protected_instance/stop?apikey=${secret:panelKey}&daemonId=<daemon-id>&uuid=<folia-uuid>"
```

要点：

- **MCSManager 只认 `?apikey=` 查询参数**（`X-Api-Key` 头会 403）。
- `daemonId` / `uuid` 来自面板的实例详情；`open` 会阻塞到容器创建完成，所以 `timeoutMs` 给足（≥ 10 秒）。
- 面板的 `stop` 会把实例的 `stopCommand`（通常是 `stop`）送进控制台 → 正常存档退出，面板状态 3 → 1 → 0。

---

## 2. systemd 托管的后端

`config.yml`：

```yaml
targets:
  - server: paper
    idle: { emptyMinutes: 10, minUptimeMinutes: 15 }
    wake:
      mode: command
      argv: ["systemctl", "start", "minecraft-paper"]
      timeoutMs: 15000
    sleep:
      mode: command
      argv: ["systemctl", "stop", "minecraft-paper"]
      timeoutMs: 30000
```

- `argv` **不经过 shell**：没有引号/通配符/管道，也没有注入面。需要管道时自己写个脚本再调用它。
- 退出码非 0 视为失败（会按退避重试）。

---

## 3. Docker 托管（非 MCSManager）

```yaml
targets:
  - server: paper
    idle: { emptyMinutes: 5, minUptimeMinutes: 10 }
    wake:
      mode: command
      argv: ["docker", "start", "mc-paper"]
      timeoutMs: 20000
    sleep:
      mode: command
      argv: ["docker", "stop", "--time", "60", "mc-paper"]
      timeoutMs: 90000
```

> 前提：Velocity 进程里能调用 `docker`（容器内需要挂载 docker socket / CLI）。
> **如果实例由 MCSManager 托管，不要用这条路** —— 容器随停随删、还会与面板状态漂移；
> 请用示例 1 的面板 API。

---

## 4. 只用 RCON：让后端自己退出，唤醒交给面板

适合“不想给代理任何实例管理权限，但允许它发一条控制台命令”的场景。

```yaml
targets:
  - server: paper
    idle: { emptyMinutes: 5, minUptimeMinutes: 10 }
    wake:
      mode: http
      method: POST
      timeoutMs: 20000
      url: "http://127.0.0.1:23333/api/protected_instance/open?apikey=${secret:panelKey}&daemonId=<daemon-id>&uuid=<paper-uuid>"
    sleep:
      mode: rcon
      port: 25575
      command: stop
      password: "${secret:paperRcon}"
```

- RCON 的**主机自动取** `velocity.toml` 里该后端的注册地址，所以只需要端口 + 密码。
- 后端要开 `enable-rcon=true` 并设 `rcon.password`。
- 代价：睡和醒走两条不同通道，排障时要同时看面板状态与后端日志。一致性优先就都用面板（示例 1）。

---

## 5. 不用面板，也不启停（只做等待屋 + 自动回送）

```yaml
targetServer: paper
targets: []
# 可选：玩家先落到大厅服，目标服恢复后自动回送
fallbackServer: hub
autoReturnEnabled: true
```

---

## 6. 灰度：先只观察，不动手

```yaml
targets:
  - server: paper
    idle: { emptyMinutes: 5, minUptimeMinutes: 10 }
    wake:  { mode: none }
    sleep: { mode: none }
```

看 `orzmclobby status` 与日志，确认“该睡/该醒”的时机对不对，再逐个把 `mode` 改成真实动作。

---

## 参数速查

| 你的后端重启要多久 | 建议 `waitingRoomMaxWaitSeconds` | 建议 `timeoutMs`（http/command） |
|---|---|---|
| < 30 秒（轻量 Paper） | 300 | 15000 |
| 60–120 秒（MCSManager 容器） | 600–900 | 20000 |
| > 2 分钟（大世界/大量插件） | 1200 | 30000 |

`emptyMinutes` / `minUptimeMinutes` 的取舍：

- 测试服可以激进（`2 / 5`），省资源优先；
- 对外服建议保守（`10 / 15`），避免“刚起来又睡”造成玩家体感抖动。

---

## 7. 零掉线：常驻 limbo 后端 + fallbackServer

代理**没有"假后端"** —— 后端没了，它只能断开或转到另一个**已注册**的后端。所以想让
"后端掉线但不踢人"，需要一个常驻的轻量后端。

推荐 [NanoLimbo](https://github.com/Nan1t/NanoLimbo)（约 2 MB，只吃几十 MB 堆，纯内存世界）。

### 1) 跑一个 NanoLimbo

```bash
java -Xms64M -Xmx128M -jar NanoLimbo-<version>.jar   # 默认监听 65535，配置见其 settings.yml
```

用 MCSManager 托管也可以（实例类型 `universal`，启动命令同上）。

### 2) 在 Velocity 注册它，并让它成为兜底

`velocity.toml`：

```toml
[servers]
paper = "127.0.0.1:25565"
lobby = "127.0.0.1:65535"      # NanoLimbo

# 后端挂掉时 Velocity 会按 try 列表继续尝试 → 直接把玩家转到 lobby
try = ["paper", "lobby"]
```

### 3) 让插件接管"回送"与"唤醒"

```yaml
fallbackServer: lobby        # 玩家落到这里；目标服就绪后自动送回
autoReturnEnabled: true
targetServer: paper

targets:
  - server: paper
    idle: { emptyMinutes: 5, minUptimeMinutes: 10 }
    wake:  { mode: http, method: POST, timeoutMs: 20000,
             url: "http://…/protected_instance/open?apikey=${secret:panelKey}&daemonId=…&uuid=…" }
    sleep: { mode: http, method: POST, timeoutMs: 20000,
             url: "http://…/protected_instance/stop?apikey=${secret:panelKey}&daemonId=…&uuid=…" }
```

现在的链路：

| 事件 | 结果 |
|---|---|
| 玩家在 paper 上，paper 被停/崩 | 提示"先送你到 lobby，服务器起来后自动回去" → **玩家落到 NanoLimbo，不掉线** |
| 有人在 lobby 上等 | 插件把这次等待当作"有人要进" → 唤醒 paper（去重/退避/限速交接） |
| paper 就绪 | 自动把 lobby 上的玩家送回 paper（`autoReturnMaxAttempts` 次重试） |
| 登录时 paper 没起 | 仍然走**等待屋**（LimboAPI），比先进 lobby 再回送少一跳 |

> 只想要"掉线不掉线"，可以关掉等待屋（`waitingRoomEnabled: false`）：登录时也会先落到 lobby，
> 由自动回送送到 paper。代价是玩家多看一次"正在进入"。
