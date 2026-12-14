# AGENTS.md — OrzMCLobby（父仓库 `tools/OrzMCLobby`）

> 本文件是本仓库的**单一事实源**。动手前先读它，再读父仓库 `AGENTS.md`（规则是下限，本文件是上限）。
> 上一级背景：父仓库 [`docs/orzmclobby-handover.md`](../../docs/orzmclobby-handover.md)（Velocity 落点插件交接单）。

## 这个仓库是什么

OrzMC 测试服的 **Velocity 代理插件**：目标服离线时把玩家放进 LimboAPI 虚拟等待屋，就绪后自动送入。
只有一个模块，没有命令面，没有 Paper/Bukkit 依赖（模板是从 `tools/PluginTemplate` 生成的，平台层已替换成 Velocity）。

```
src/main/java/cn/jokerhub/orzmclobby/
  OrzMCLobby.java      主类：事件订阅（登录/切服/掉线/连接）、目标装配、reload
  Config.java          config.yml：等待屋 + targets[]（启停策略）+ concurrency（旧 json 自动迁移）
  YamlFile.java        YAML 读写（SnakeYAML 已 shade 进 jar）+ 模板拷贝
  Secrets.java         唯一凭据来源 plugins/orzmclobby/secrets.yml（可 reload、权限体检）
  Env.java             ${secret:NAME} 展开、日志脱敏、明文嗅探
  LobbyCommand.java    /orzmclobby status|reload
  WaitingRoom.java     虚拟世界搭建（方块/发光/边界）
  WaitingSession.java  单玩家会话：bossbar、被动等待就绪、限速交接
  TargetRuntime.java   单目标运行态：ping 缓存、等待/切服队列、限速交接、动作提交
  TargetStateMachine.java  纯逻辑状态机（SLEEPING/STARTING/AWAKE/DRAINING），可单测
  LifecycleWatchdog.java   唯一 tick 循环（每目标一份 ping，全代理一个任务）
  lifecycle/
    LifecycleAction.java  启停动作接口（插件不认识任何平台）
    HttpAction.java       通用 HTTP 出口（面板/webhook）
    CommandAction.java    argv 执行（systemctl/docker/脚本，不走 shell）
    RconAction.java       最小 RCON 客户端（让后端自己 stop）
    NoneAction.java       空实现（灰度/未配置）
libs/limboapi-1.2.0.jar   编译期依赖（官方 maven 没有 1.2.0）
src/test/java/...         状态机 12 例 + Env 4 例（纯逻辑，不依赖 Velocity）
tools/deploy.sh           部署到测试服（面板 stop/open + 校验加载）
tools/probe.py            无头协议探针（回归夹具，能力边界见 README）
scripts/inspect-jar.sh    JAR 门禁：结构 + @Plugin 版本 + 不打包运行时 API + 必须含 shade 的 snakeyaml
src/main/resources/       config.yml / secrets.yml 首次运行写出的注释模板（改了 Config 必须同步）
docs/
  examples.md             六份可直接抄的配置（面板/systemd/docker/RCON/仅等待屋/灰度）
  limboapi.md             版本钉法、dev-build 崩溃根因、等待屋偏暗的上游 bug 与 workaround
  release.md              构建/依赖/发版（Velocity 平台笔记）
  deploy-internal.md      维护者测试服回路（面板 UUID、deploy.sh、运维小抄）
README.md / README.en.md  面向陌生服主的说明（中/英）
CONTRIBUTING.md           本地门禁、发版流程、目录说明
```

## 常用命令

```bash
./gradlew --no-daemon clean check build    # 构建（JDK 25）
bash scripts/inspect-jar.sh                # JAR 门禁（CI 同款）
tools/deploy.sh                            # 部署测试服
python3 tools/probe.py ProbeBot 127.0.0.1 25565 15   # 无头探针
```

## 十条**不能换写法**的硬约束（换回去就会复发，实测过）

1. **就绪判定必须用协议层 status ping**：`server.ping().get(1500, TimeUnit.MILLISECONDS)`，异常一律当「没好」。
   Paper 容器端口在插件还没加载完时就已经监听 —— TCP 探测实测**早 52 秒**放行，玩家会被送进后端卡
   「连接中」30 秒然后 `Connection Lost`（后端日志只有 `lost connection`，没有 `joined the game`）。
2. **LimboAPI 读超时必须 ≥ 等待屋最长等待**：
   `setReadTimeout((int) Math.min(3_600_000L, Math.max(60L, waitingRoomMaxWaitSeconds) * 1000L))`。
   写死 60 秒时，纸服启动 76 秒 → 屋里干等的玩家被**静默踢掉**。
3. **`ServerConnectedEvent` 落到目标服时要清掉切服队列里的残留**（`TargetRuntime.completePending`），
   否则下一次轮询会把刚进去的玩家又挤出来。
4. **周期任务整体包 `try/catch (Throwable)`**：repeating task 抛一次就静默停止，之后所有轮询消失，
   表现与「未启用」完全一致，极难排查。
5. **就绪轮询只能有一份**：早期 `WaitingSession` 每个玩家各起一个 2 秒 ping，N 个玩家同时进 =
   N 份 ping 打在正在启动的后端上。现在是「每目标一份 ping」（`TargetRuntime.pingIfDue`），
   会话只被动等 `beginHandover()`。
6. **交接前必须确认 `isOnlineCached()`**：没有这条守卫时，目标还没起来就会把等待屋里的人
   "送进去"，玩家看到连接失败（1.2.0 开发中实测踩过）。
7. **状态机只允许 tick 线程改**：事件线程（登录/切服/掉线）只能往 `TargetRuntime.inbox` 丢意图，
   ping 结果由 netty 线程写 volatile。破坏这条就要加锁，加锁就会在登录路径上死等。
8. **HTTP 出口必须显式 HTTP/1.1**：`java.net.http` 默认先试 h2c upgrade，MCSManager(Koa)
   收到 `Upgrade` 头直接关连接（表现为 `header parser received no bytes`）。
9. **配置是 YAML，凭据只有一种写法 `${secret:名字}`**：值来自 `plugins/orzmclobby/secrets.yml`。
   不要加回 `${env:…}` / `${file:…}`（多套写法等于让用户猜，且 `${file:绝对路径}` 会变成
   任意本地文件读取原语）。缺密钥时<b>禁用该方向</b>（fail-closed）并打 ERROR，
   绝不能拿着空串去认证 —— 那只会表现为"面板 403"，看不出是配置问题。
10. **改 Config 字段/默认值必须同步 `src/main/resources/config.yml` 模板**：有单测
   （`ConfigYamlTest.shippedTemplateMatchesBuiltInDefaults`）逐字段比对，漂移会红。
   模板是用户看到的第一份文档，比 README 更重要。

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
