# OrzMC Lobby

OrzMC 测试服的 **Velocity 落点插件**（`orzmclobby`）：目标服没起来时把玩家留在**虚拟等待屋**，
目标服一就绪就自动送进去。

- 目标服在线 → 按 `velocity.toml` 的 `try = ["paper"]` 直进（本插件不介入）
- 目标服离线 → 落到 LimboAPI 虚拟世界（内存生成的 33×33 大厅：玻璃带墙 + 4 根立柱 + 中央天窗，bossbar 提示「服务器启动中」）
- 目标服就绪 → 先放提示音 + 屏幕提示「服务器已就绪」（默认 1.5 秒），再自动把玩家送过去（就绪用**协议层 status ping** 判定）
- 可选**自动回送**：玩家先落到兜底服，目标服恢复后自动送回
- 可选**按需启停**（1.2.0+）：目标服空载 N 分钟自动休眠，有人要进（登录 / 切服 / 崩溃掉线）就自动唤醒 ——
  类似 Exaroton 的 sleep/wake，但执行动作是**可配置出口**，插件本身不认识面板 / docker / systemd

真实 Java 客户端与 Eaglercraft 网页端均已实测通过。设计背景与踩坑记录见
[`docs/release.md`](docs/release.md) 与父仓库 `docs/orzmclobby-handover.md`。

## 构建

需要 **JDK 25**（Velocity 4.3.1 用 Java 25 字节码）。

```bash
./gradlew --no-daemon clean check build     # 产物: build/libs/OrzMCLobby-<version>.jar
bash scripts/inspect-jar.sh                 # 校验 jar 结构 + 版本 + 不打包运行时 API
```

`libs/limboapi-1.2.0.jar` 是编译期依赖：**LimboAPI 1.2.0 不在官方 maven**（`maven.elytrium.net`
只到 1.1.27），所以按交接方案把 jar 放进仓库（`compileOnly files(...)`）。
升级 LimboAPI 前先看 [`docs/release.md`](docs/release.md) 的「LimboAPI 依赖」——上游 dev-build 在本环境会初始化崩。

## 部署

```bash
tools/deploy.sh          # 拷 jar → 面板 stop → 等 status==0 → open → 等 Listening → 验插件加载行
```

参数全部可用环境变量覆盖（`MCSM_BASE` / `MCSM_DAEMON_ID` / `MCSM_VELOCITY_UUID` /
`MCSM_APIKEY_FILE` / `PLUGIN_DIR`），默认值指向当前测试服。面板 apikey 放在**工程外**的文件里，
不入库、不打印。

⚠️ **不要 `docker restart`** 面板管理的实例容器（容器先停后删，restart 等于持久停服）；
一律走面板 `stop` → `open`。docker 命令在宿主上一律 `wsl.exe -e docker …`。

## 如何验证（交接验收三步）

`tools/probe.py` 是无头协议探针，**能验「进等待屋」，验不了「从等待屋进真后端」**
（它不会回 `configuration_acknowledged`）。完整验收要这样跑：

1. 面板停 `paper` → 客户端进服 → Velocity 日志出现 `holding in the waiting room`；
2. 面板启 `paper` → 日志出现 `is being moved from the waiting room to paper`，
   时间戳要紧贴后端日志的 `Done (…)`（差 1 秒内 = 就绪判定没退化成 TCP）；
3. 后端 `logs/latest.log` 出现 `<玩家名> joined the game` = 交接成功。

## 按需启停（睡 / 醒）

每个目标服一条策略：**什么时候睡/醒** 由代理自己判断（status ping 的在线人数 + 队列），
**怎么睡/醒** 由三种可配置出口执行。默认全部关闭（`mode: "none"`），升级后行为与 1.1.x 完全一致。

**推荐：睡和醒走同一个通道（面板 API）** —— 生命周期只有一条路径，状态由面板统一记账，
排查时"谁停的、谁起的"没有歧义：

```json
"targets": [
  {
    "server": "paper",
    "idle": { "enabled": true, "emptyMinutes": 5, "minUptimeMinutes": 10, "crashWake": true },
    "wake":  { "mode": "http", "method": "POST", "timeoutMs": 5000,
               "url": "http://orzmc-mcsmanager-web:23333/api/protected_instance/open?apikey=${env:ORZMC_PANEL_APIKEY}&daemonId=<daemon>&uuid=<paper-uuid>" },
    "sleep": { "mode": "http", "method": "POST", "timeoutMs": 15000,
               "url": "http://orzmc-mcsmanager-web:23333/api/protected_instance/stop?apikey=${env:ORZMC_PANEL_APIKEY}&daemonId=<daemon>&uuid=<paper-uuid>" }
  },
  {
    "server": "folia",
    "wake":  { "mode": "http", "method": "POST", "url": "…/open?…&uuid=<folia-uuid>" },
    "sleep": { "mode": "http", "method": "POST", "url": "…/stop?…&uuid=<folia-uuid>" }
  }
]
```

面板的 `stop` 会把实例配置的 `stopCommand`（`stop`）送进控制台 → 正常存档退出，
面板状态 `3 → 1 → 0`。**不需要** RCON 密码，也不用碰容器。

**没有面板时**（systemd / docker / 裸进程）用别的出口，同一份代码：

```json
"wake":  { "mode": "command", "argv": ["systemctl", "start", "minecraft-paper"] },
"sleep": { "mode": "command", "argv": ["systemctl", "stop", "minecraft-paper"] }
```

`rcon` 仍然保留（`{"mode":"rcon","port":25575,"command":"stop","password":"${env:…}"}`）——
适合"只想让后端自己优雅退出、不想给代理任何面板凭据"的场景；代价是休眠和唤醒走了两条不同通道，
排障时要同时看面板与后端日志。

**出口**（`wake` / `sleep` 各自独立选）：

| mode | 说明 | 典型用途 |
|---|---|---|
| `none` | 不做任何事（默认） | 只兜人、不启停；灰度 |
| `http` | 发一个 HTTP 请求（2xx = 已受理） | MCSManager `protected_instance/open|stop`、自建 webhook |
| `command` | 直接执行 argv（不走 shell，`exit 0` = 成功） | `systemctl start minecraft`、`docker start …` |
| `rcon` | 向后端发一条 RCON 命令 | **休眠**：`stop` → 正常存档退出，无需任何外部权限 |

- RCON 的**主机自动取** `velocity.toml` 里注册的地址（`MCSM-716c2f:25565` → 同主机的 `25575`），只需配密码。
- 启动方向不能用 RCON（进程都没了），所以 `sleep: rcon` 常与 `wake: http/command` 搭配。

**凭据：只有一个来源 —— `secrets.json`**（1.3.0 起不再支持 `${env:…}` / `${file:…}`）

```bash
chmod 600 plugins/orzmclobby/secrets.json
```
```json
{ "paperPanelKey": "…", "foliaPanelKey": "…", "webhookToken": "…" }
```
```json
"wake": { "mode": "http", "method": "POST", "timeoutMs": 20000,
          "headers": { "X-Api-Key": "${secret:paperPanelKey}" },
          "url": "http://orzmc-mcsmanager-web:23333/api/protected_instance/open?daemonId=…&uuid=…" }
```

- **凭据优先放头部**（`X-Api-Key` / `Authorization`），URL 就可以安全地贴出来 —— 但要注意
  **MCSManager 只认 `?apikey=` 查询参数**（`X-Api-Key` 头实测 403），所以面板场景只能放查询串；
  查询串里的 `apikey=…` 插件日志会脱敏，但你自己贴 URL 时记得删。
- 引用了不存在的密钥时，**该方向直接禁用**并打 ERROR（不会带着空串去认证 —— 那样只会得到"面板 403"）。
- `/orzmclobby reload` 会重读 `secrets.json`，**换密钥不用重启代理**。
- 文件对 group/other 可读时启动会 WARN（POSIX）；容器部署可以把机密文件直接挂成 `secrets.json`。
- 明文嗅探：URL/argv 里直接写 `apikey=…` 会 WARN，提示改用 `${secret:…}`。

**`http` 出口支持的字段**

| 字段 | 说明 |
|---|---|
| `method` / `url` | 方法与地址，均支持 `${secret:…}` |
| `headers` | 自定义请求头（值支持 `${secret:…}`） |
| `body` | 请求体（UTF-8，非空才发送） |
| `timeoutMs` | 整个请求的超时；面板 `open` 会阻塞到容器创建完成，建议 ≥ 20000 |

**并发语义**（`concurrency`）：

| 键 | 默认 | 作用 |
|---|---|---|
| `handoverPerSecond` | `2` | 多人同时就绪时按这个速度逐个送进去，避免把刚起来的后端压垮 |
| `maxPendingPerTarget` | `60` | 单个目标最多排队的切服玩家 |
| `wakeBackoffSeconds` | `[20,40,80]` | 唤醒失败的重试间隔；数组长度 = 最多尝试次数 |
| `wakeGraceSeconds` | `30` | 最后一次尝试后等多久才判定「起不来」 |
| `sleepCooldownSeconds` | `60` | 两次休眠的最小间隔（防抖） |
| `crashWakeWindowSeconds` / `crashWakeMaxPerWindow` | `300` / `2` | 崩溃唤醒熔断：窗口内超过次数就暂停自动唤醒 |
| `tickMs` / `pingIntervalMs` | `250` / `2000` | 看门狗节拍 / 每个目标的 ping 间隔 |

行为要点：

- **同一时刻最多一次唤醒在飞**：N 个玩家同时进也只调一次 `open`，其余人照常进等待屋/排队。
- **队列非空不许睡**：等待屋有人、或有人排队切服，就绝不休眠。
- **在线切服**（`/server folia` 而 folia 睡着）：拦下这次连接，**玩家留在原服继续玩**，
  后台唤醒，就绪后自动送过去；唤醒失败只会提示「仍不可用」，不会把人踢下线。
- **崩溃兜底**：有玩家的后端掉线时，把玩家兜进等待屋并请求唤醒；熔断窗口内不会无限重启。
- 若用的是 MCSManager 实例：**休眠必须让它自己 `stop`**（RCON）或走面板 API，
  不要用 `docker stop` 去动面板管理的容器（会状态漂移，见父仓库 ADR-040）。

## 命令

| 命令 | 权限 | 说明 |
|---|---|---|
| `/orzmclobby status`（别名 `/oml status`） | `orzmclobby.admin`（控制台始终可用） | 每个目标一行：状态机阶段 / 在线人数 / 等待与切服队列 / 出口 |
| `/orzmclobby reload` | 同上 | 重读 `config.json` + `secrets.json`；等待中的玩家会迁移到新运行态 |

> 等待室的几何配置（`roomRadius` / 方块等）改动仍需重启代理才生效。

## 配置

配置是 **YAML**：`plugins/orzmclobby/config.yml`（首次启动生成**带中文注释的完整模板**，
每个键都在注释里说明）。凭据在同目录的 `secrets.yml`。

```yaml
targetServer: paper
waitingRoomMaxWaitSeconds: 900
targets:
  - server: paper
    idle: { emptyMinutes: 5, minUptimeMinutes: 10 }
    wake:  { mode: http, method: POST, timeoutMs: 20000,
             url: "http://…/api/protected_instance/open?apikey=${secret:panelKey}&daemonId=…&uuid=…" }
    sleep: { mode: http, method: POST, timeoutMs: 20000,
             url: "http://…/api/protected_instance/stop?apikey=${secret:panelKey}&daemonId=…&uuid=…" }
```

- 键拼错会打 WARN（`config.yml 里有未知键 'xxx'`），不会静默忽略。
- 旧版 `config.json` / `secrets.json` 首次启动会**自动转换**成 YAML（旧文件保留，可删）。
- 改完 `/orzmclobby reload` 生效。

数值默认值一览：

| 键 | 默认 | 说明 |
|---|---|---|
| `enabled` | `true` | 总开关 |
| `targetServer` | `"paper"` | 目标服（`velocity.toml` `[servers]` 的键名）；有 `targets` 时只表示「登录时先按谁判定」 |
| `targets` | `[]` | 按需启停的目标列表（见上一节）；空 = 沿用 `targetServer` 且不启停 |
| `concurrency` | 见上一节 | 交接限速 / 唤醒退避 / 崩溃熔断 |
| `fallbackServer` | `""` | 空 = 无兜底；非空才启用「落兜底服 → 目标起来自动回送」 |
| `autoReturnEnabled` | `true` | 上面那套的开关（`fallbackServer` 为空时自动失效） |
| `autoReturnPollMs` | `2000` | 轮询间隔，**必须 ≥ 就绪探测超时（1500ms）** |
| `autoReturnMaxAttempts` | `3` | 自动回送最大尝试 |
| `waitingRoomEnabled` | `true` | 虚拟等待屋开关（依赖 LimboAPI） |
| `waitingRoomMaxWaitSeconds` | `900` | 最长等待；同时决定 LimboAPI 读超时 |
| `roomRadius` / `roomBaseY` / `roomWallHeight` | `16` / `64` / `7` | 大厅尺寸：`roomRadius=16` → 内部 33×33、外形 35×35×9 |
| `floorBlock` / `wallBlock` / `accentBlock` / `glassBlock` / `lightBlock` | `stone_bricks` / `stone_bricks` / `oak_planks` / `glass` / `sea_lantern` | 材质 |
| `handoverNoticeMs` | `1500` | 就绪→真正交接之间的提醒时长；`0` = 立刻送走 |
| `handoverSound` / `handoverSoundVolume` / `handoverSoundPitch` | `minecraft:block.note_block.bell` / `1.0` / `1.0` | 交接提示音（空串 = 不放） |
| `handoverTitle` | `true` | 交接前是否弹屏幕中央提示 |
| `debug` | `false` | 每轮打印玩家所在服务器 |

## 发版

打 `vX.Y.Z` tag → `.github/workflows/release.yml` 构建 + 校验（jar 内 `@Plugin(version)` 必须等于 tag）
+ 从 `CHANGELOG.md` 取该版本小节作为 Release notes。

版本有两处需要同步：`gradle.properties` 的 `mod_version` 与 `OrzMCLobby.java` 的
`@Plugin(version = "…")`。CI 会校验两者一致，发布流水线再校验与 tag 一致。

## 许可证

MIT，见 [`LICENSE`](LICENSE)。
