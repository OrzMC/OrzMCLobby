# OrzMC Lobby

**Velocity 等待屋 + 按需启停插件**：核心没起来时把玩家留在虚拟大厅里等着，核心一就绪就自动送进去；
核心空载一段时间就自动休眠，有人要进再自动唤醒（类似 Exaroton 的 sleep / wake）。

- 玩家连进来、目标服在启动中 → 落到 LimboAPI 生成的**虚拟等待屋**（内存世界，不动硬盘），bossbar 显示进度
- 目标服就绪（**协议层 status ping** 判定，不是 TCP）→ 放提示音 + 屏幕提示，1.5 秒后自动送入
- 目标服空载 N 分钟 → 自动停服；有人登录 / 有人 `/server` 切过来 / 后端崩溃掉线 → 自动拉起
- 睡/醒的动作是**可配置出口**：面板 API、systemd/docker 命令、RCON、或干脆什么都不做
- 多目标：paper / folia 可以各自独立策略
- 整份配置是 YAML，首次启动生成**带中文注释的模板**；凭据单独放 `secrets.yml`

> 英文说明见 [`README.en.md`](README.en.md)。

---

## 它解决什么问题

大多数“按需启停”工具要你不停止服器进程（烧钱/烧内存），或者依赖某个特定面板的私有功能。
这个插件的分工是：**代理负责感知与决策，执行只是一条可配置的动作**。

| 能力 | 谁做 |
|---|---|
| 知道目标服在不在、有几个人 | 代理：`status ping` 的响应里有在线人数 |
| 知道有人想进 | 代理：登录事件 / `/server` 切换 / 后端掉线 |
| 什么时候睡、什么时候醒 | 代理：每个目标一份状态机（含去重、退避、崩溃熔断） |
| 真正停/起 | **你配置的一条动作**：HTTP 请求、命令、RCON，或 `none` |

所以它不绑 MCSManager、不绑 Docker，也不要求你换面板 —— 换个环境只改配置。

---

## 要求

| 项 | 要求 |
|---|---|
| 代理 | **Velocity 4.3+**（本插件按 Java 25 字节码编译，服务端必须能跑 Java 25） |
| LimboAPI | **1.2.0**（GitHub Release），见 [`docs/limboapi.md`](docs/limboapi.md)（含已知问题） |
| Java | 25（与 Velocity 4.3.1 一致） |

> 没有 LimboAPI 时插件仍能加载：等待屋与崩溃兜底会关闭，按需启停照常工作。

---

## 快速开始（约 5 分钟）

1. **装 LimboAPI**：从 [LimboAPI Releases](https://github.com/Elytrium/LimboAPI/releases/tag/1.2.0) 下载
   `limboapi-1.2.0.jar` 放进 `plugins/`。用 Eaglercraft 的话把 `plugins/limboapi/config.yml` 的
   `compatibility-mode` 设为 `true`。
2. **装本插件**：`plugins/OrzMCLobby-<version>.jar`，启动一次代理。
   - 会生成 `plugins/orzmclobby/config.yml`（带注释的完整模板）与 `secrets.yml`。
3. **填凭据**：把面板/接口的 key 写进 `plugins/orzmclobby/secrets.yml`，并 `chmod 600 secrets.yml`。
4. **配目标服**：编辑 `config.yml` 的 `targets`，改成你的面板地址 + 实例 UUID（下面有整份可抄的例子）。
5. **应用**：控制台执行 `orzmclobby status` 看状态，确认无误后 `orzmclobby reload`。

只想要“等待屋”、不需要自动启停？那三步就够：装 LimboAPI、装插件、把 `targetServer` 改成你的
默认后端名（`velocity.toml` 的 `[servers]` 键），`targets` 留空。

---

## 配置

**`plugins/orzmclobby/config.yml`** 首次启动会自动生成（模板内每个键都有注释说明）。最小可用：

```yaml
targetServer: paper      # 登录时先按这个后端判定（velocity.toml 的 [servers] 键）
targets: []              # 空 = 只做等待屋，不做启停
```

带自动启停的完整例子（MCSManager，paper + folia）：

```yaml
targetServer: paper
waitingRoomMaxWaitSeconds: 900

targets:
  - server: paper
    idle: { enabled: true, emptyMinutes: 5, minUptimeMinutes: 10, crashWake: true }
    wake:
      mode: http
      method: POST
      timeoutMs: 20000            # 面板 open 会阻塞到容器起来
      url: "http://127.0.0.1:23333/api/protected_instance/open?apikey=${secret:panelKey}&daemonId=<daemon>&uuid=<paper-uuid>"
    sleep:
      mode: http
      method: POST
      timeoutMs: 20000
      url: "http://127.0.0.1:23333/api/protected_instance/stop?apikey=${secret:panelKey}&daemonId=<daemon>&uuid=<paper-uuid>"

  - server: folia
    idle: { enabled: true, emptyMinutes: 5, minUptimeMinutes: 10 }
    wake:
      mode: http
      method: POST
      timeoutMs: 20000
      url: "http://127.0.0.1:23333/api/protected_instance/open?apikey=${secret:panelKey}&daemonId=<daemon>&uuid=<folia-uuid>"
    sleep:
      mode: http
      method: POST
      timeoutMs: 20000
      url: "http://127.0.0.1:23333/api/protected_instance/stop?apikey=${secret:panelKey}&daemonId=<daemon>&uuid=<folia-uuid>"
```

`plugins/orzmclobby/secrets.yml`（**唯一**凭据文件，`chmod 600`）：

```yaml
panelKey: "你的面板 API Key"
```

更多可直接抄的形态（systemd、docker、纯 RCON、无面板）见 [`docs/examples.md`](docs/examples.md)。

### 关键字段

| 键 | 默认 | 说明 |
|---|---|---|
| `targetServer` | `paper` | 登录时按它判定；有 `targets` 时等价于 `targets[0]` 的判定对象 |
| `targets[].server` | — | 必须是 `velocity.toml` `[servers]` 里的键 |
| `targets[].idle.emptyMinutes` | `5` | 连续空载多久休眠 |
| `targets[].idle.minUptimeMinutes` | `10` | 起来后至少活这么久才允许休眠（防抖） |
| `targets[].idle.crashWake` | `true` | 后端崩溃时是否自动唤醒 |
| `targets[].wake` / `.sleep` | `mode: none` | 动作定义，见下 |
| `waitingRoomMaxWaitSeconds` | `900` | 等待屋最长等待；同时决定 LimboAPI 的读超时 |
| `waitingRoomEnabled` | `true` | 关掉就只剩自动启停 / 自动回送 |
| `fallbackServer` | `""` | 非空时启用「先落兜底服，目标服恢复后自动回送」；同时把后端掉线从"断开"改成"重定向到它"（需该后端已注册） |
| `handoverNoticeMs` | `1500` | 就绪 → 真正送入之间的提示时长（`0` = 立刻送） |
| `concurrency.handoverPerSecond` | `2` | 多人同时就绪时的送入速度（防止压垮刚起来的后端） |

### 动作（`wake` / `sleep` 各自独立选）

| `mode` | 字段 | 适用 |
|---|---|---|
| `none` | — | 不做（默认；灰度/仅观测） |
| `http` | `method` / `url` / `headers` / `body` / `timeoutMs` | 面板 API、自建 webhook、云厂商接口 |
| `command` | `argv`（数组，不走 shell）/ `timeoutMs` | `systemctl`、`docker`、任意脚本 |
| `rcon` | `port` / `password` / `command` / `timeoutMs` | 只想让后端自己优雅退出（不需要外部权限） |

- 字符串字段都支持 `${secret:名字}`，从 `secrets.yml` 取值；值不进日志（URL 里的密钥打成 `***`）。
- **引用不存在的密钥时该方向会被禁用**并打 ERROR —— 不会带着空串去认证。
- 某些接口只认查询参数（例如 MCSManager 的 `?apikey=`，它不接受 `X-Api-Key` 头），
  能放头部的就放头部：那样 URL 可以安全地贴出来。

---

## 命令

| 命令 | 权限 | 说明 |
|---|---|---|
| `/orzmclobby status`（`/oml status`） | `orzmclobby.admin`（控制台始终可用） | 每个目标一行：阶段 / 在线人数 / 等待与切服队列 / 出口 |
| `/orzmclobby reload` | 同上 | 重读 `config.yml` + `secrets.yml`；换密钥不用重启代理 |

`status` 输出示例：

```
OrzMC Lobby secrets=1
paper: SLEEPING players=0 waiting=0 pending=0 wake=http sleep=http
folia: SLEEPING players=0 waiting=0 pending=0 wake=http sleep=http
```

> 等待屋的几何参数（`roomRadius` 等）改动仍需重启代理才生效。

---

## 运行时会看到什么

| 场景 | 行为 |
|---|---|
| 玩家登录，目标服已在运行 | 插件不介入，Velocity 按 `velocity.toml` 的 `try` 正常路由 |
| 玩家登录，目标服没起 | 进等待屋 + 触发 `wake`；就绪后按 `handoverPerSecond` 逐个送入 |
| 玩家在 A 服执行 `/server B`，B 没起 | **拦下这次切换**，玩家留在 A 继续玩，后台唤醒 B，就绪后自动送过去 |
| 有玩家的后端掉线/崩溃 | 玩家会被**断开**（代理保不住连接，见「已知限制」），提示语写明"正在重启，请重连"；插件同时**立刻请求唤醒**，重连时通常已在启动甚至已就绪 |
| 切服途中目标服挂了 | 保留连接 + 提示"还在启动，正在重试"（这种情况 Velocity 允许保留） |
| 多人同时进 | 只下发**一次**唤醒；ping 每目标一份（不是每人一份） |
| 目标服空载 | `emptyMinutes` 后执行 `sleep`；队列里有人时永不休眠 |

---

## 排障

| 现象 | 先看什么 |
|---|---|
| 日志 `缺少密钥 xxx …该方向已禁用` | `secrets.yml` 里的键名要和 `${secret:名字}` 完全一致 |
| 日志 `动作被拒绝：HTTP 403` | 面板 key 是否正确/有实例权限；MCSManager 必须用 `?apikey=` 查询参数 |
| 玩家一直卡在“连接中” | 本插件用 status ping 判就绪，正常不会发生；若发生请贴 `status` 输出与后端启动日志 |
| 等待屋很暗 | LimboAPI 1.2.0 的上游光照 bug，见 [`docs/limboapi.md`](docs/limboapi.md) |
| 面板显示 `status=1` 但进程还在 | 不要在核心**启动过程中**手动 stop；用面板 `kill` 复位后再 `open` |
| 想先观察再启用 | 把 `targets` 里两个方向的 `mode` 都留 `none`，只靠 `status` 看时机 |

`tools/probe.py` 是无头协议探针，能验证「进等待屋」，**验不了**「从等待屋进真后端」
（它不完成配置阶段）。真机验收请用真实客户端，日志关键字：

- `holding in the waiting room` —— 兜住了
- `目标服已就绪，开始交接排队玩家` —— 判定就绪并开始送入
- `is being moved from the waiting room to <server>` —— 正在交接

---

## 已知限制

- **LimboAPI 1.2.0 的等待屋偏暗**：上游 `ChunkDataPacket` 光照 mask 的 bug（已提 PR
  [Elytrium/LimboAPI#286](https://github.com/Elytrium/LimboAPI/pull/286)），细节与 workaround 见
  [`docs/limboapi.md`](docs/limboapi.md)。
- 唤醒耗时取决于你的后端：MCSManager 实例第一次启动通常 **90–120 秒**（容器的 `open` 会阻塞到创建完成，
  所以 `timeoutMs` 别低于 10 秒）。
- 等待屋是内存世界，玩家在里面**不能**建造/掉落（这是有意的）。
- **后端掉线时无法把已在线玩家"挪进"等待屋**：Velocity 的 `KickedFromServerEvent` 在
  "被当前后端踢掉"时，`Notify` 结果等同于 `disconnect`（只有切服途中的 kick 才保留连接）。
  后端没了，代理只能断开或转到另一个已注册后端。所以本插件的行为是：**立刻重启 + 断开并提示重连**，
  重连即进等待屋。**想彻底不掉线**需要一个常驻的轻量后端（例如 NanoLimbo）＋ `fallbackServer`：
  配好之后掉线玩家会被**重定向**过去而不是断开，插件再把人自动送回 —— 完整配方见
  [`docs/examples.md`](docs/examples.md#7-零掉线常驻-limbo-后端--fallbackserver)。

---

## 构建与发版（给改代码的人）

```bash
./gradlew --no-daemon clean build test     # 产物 build/libs/OrzMCLobby-<version>.jar
bash scripts/inspect-jar.sh               # JAR 门禁：结构 / 版本 / 必须含 shade 进来的 snakeyaml
```

- 需要 JDK 25；`libs/limboapi-1.2.0.jar` 是编译期依赖（官方 maven 只到 1.1.27）。
- 版本号在两处同步：`gradle.properties` 的 `mod_version` 与 `@Plugin(version = "…")`；CI 会校验。
- 发版：改 `CHANGELOG.md`（必须有 `## [x.y.z]` 小节）→ 打 `vX.Y.Z` tag → 流水线构建并发布。
- 开发与部署细节：`AGENTS.md`（仓库内规则）、[`docs/deploy-internal.md`](docs/deploy-internal.md)（维护者的测试服回路）。

## 许可证

MIT，见 [LICENSE](LICENSE)。LimboAPI 由其作者维护，许可证见上游仓库。

---

**相关仓库**：[OrzMC 父仓库](https://github.com/OrzMC/OrzMC) ·
[LimboAPI](https://github.com/Elytrium/LimboAPI) ·
[问题反馈](https://github.com/OrzMC/OrzMCLobby/issues)
