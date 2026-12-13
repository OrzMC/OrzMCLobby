# AGENTS.md — OrzMCLobby（父仓库 `tools/OrzMCLobby`）

> 本文件是本仓库的**单一事实源**。动手前先读它，再读父仓库 `AGENTS.md`（规则是下限，本文件是上限）。
> 上一级背景：父仓库 [`docs/orzmclobby-handover.md`](../../docs/orzmclobby-handover.md)（Velocity 落点插件交接单）。

## 这个仓库是什么

OrzMC 测试服的 **Velocity 代理插件**：目标服离线时把玩家放进 LimboAPI 虚拟等待屋，就绪后自动送入。
只有一个模块，没有命令面，没有 Paper/Bukkit 依赖（模板是从 `tools/PluginTemplate` 生成的，平台层已替换成 Velocity）。

```
src/main/java/cn/jokerhub/orzmclobby/
  OrzMCLobby.java     主类：事件订阅、就绪轮询、自动回送、玩家会话管理
  Config.java         config.json 反序列化与默认值
  WaitingRoom.java    虚拟世界搭建（方块/发光/边界）
  WaitingSession.java 单玩家会话：bossbar、就绪后 disconnect → 目标服
libs/limboapi-1.2.0.jar   编译期依赖（官方 maven 没有 1.2.0）
tools/deploy.sh           部署到测试服（面板 stop/open + 校验加载）
tools/probe.py            无头协议探针（回归夹具，能力边界见 README）
scripts/inspect-jar.sh    JAR 门禁：结构 + @Plugin 版本 + 不打包运行时 API
```

## 常用命令

```bash
./gradlew --no-daemon clean check build    # 构建（JDK 25）
bash scripts/inspect-jar.sh                # JAR 门禁（CI 同款）
tools/deploy.sh                            # 部署测试服
python3 tools/probe.py ProbeBot 127.0.0.1 25565 15   # 无头探针
```

## 四条**不能换写法**的硬约束（换回去就会复发，实测过）

1. **就绪判定必须用协议层 status ping**：`server.ping().get(1500, TimeUnit.MILLISECONDS)`，异常一律当「没好」。
   Paper 容器端口在插件还没加载完时就已经监听 —— TCP 探测实测**早 52 秒**放行，玩家会被送进后端卡
   「连接中」30 秒然后 `Connection Lost`（后端日志只有 `lost connection`，没有 `joined the game`）。
2. **LimboAPI 读超时必须 ≥ 等待屋最长等待**：
   `setReadTimeout((int) Math.min(3_600_000L, Math.max(60L, waitingRoomMaxWaitSeconds) * 1000L))`。
   写死 60 秒时，纸服启动 76 秒 → 屋里干等的玩家被**静默踢掉**。
3. **`ServerConnectedEvent` 落到目标服时要清 `attempts / held / gaveUp`**，否则下一次 connect
   会把刚进去的玩家又挤出来。
4. **周期任务整体包 `try/catch (Throwable)`**：repeating task 抛一次就静默停止，之后所有轮询消失，
   表现与「未启用」完全一致，极难排查。

## 平台与环境

- Velocity 4.3.1 / Java 25 / Gradle wrapper（版本与 `tools/PluginTemplate` 对齐，不要依赖宿主 `$HOME/gradle9`）。
- LimboAPI **1.2.0**：官方 maven 只到 1.1.27 → 用 `libs/limboapi-1.2.0.jar`（`compileOnly`）。
  **升级前必读** `docs/release.md`：上游 dev-build 在本环境会初始化崩，且会把本插件一起挂掉不加载。
- 与 EaglerXServer 共存需要 `plugins/limboapi/config.yml` 的 `compatibility-mode: true`。
- 部署机是 Windows 11 + WSL docker：docker 命令一律 `wsl.exe -e docker …`；
  **禁止 `docker restart`** 面板管理的实例容器（只能走面板 `stop`/`open`）。
- 面板 apikey 在**工程外**文件（`MCSM_APIKEY_FILE`），不入库、不打印、不写进日志。

## 提交与发版

- 提交信息：Conventional Commits + 中文描述（与父仓库一致）。
- 版本同步两处：`gradle.properties` 的 `mod_version` ↔ `OrzMCLobby.java` 的 `@Plugin(version = "…")`
  （CI 校验一致；发布流水线再校验与 tag 一致）。
- 发版：改 CHANGELOG（`## [x.y.z]` 小节，必须是条目列表）→ 两处版本号 → 打 `vX.Y.Z` tag → CI 出 jar。
- **面向用户的升级须知**（需要服主手动做什么）必须写进 CHANGELOG 该版本小节，release notes 直接取自那里。
- 父仓库只 bump 指针（`tools/OrzMCLobby`），代码改动都发生在本仓库。
