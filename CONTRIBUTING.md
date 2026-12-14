# 参与开发

本仓库是 Velocity 插件（Java 25 + Gradle wrapper），不属于 Bukkit 生态 —— 改之前先读
[`AGENTS.md`](AGENTS.md)（仓库内的硬约束，很多是实测踩出来的）。

## 本地门禁

```bash
./gradlew --no-daemon clean build test     # 单测：状态机 / 配置 / 脱敏 / YAML 模板漂移
bash scripts/inspect-jar.sh               # JAR 门禁：结构、版本、必须含 shade 的 snakeyaml
```

- JDK **25** 是硬约束（Velocity 4.3.1 的字节码）。
- `libs/limboapi-1.2.0.jar` 是编译期依赖（官方 maven 只到 1.1.27），原因见
  [`docs/limboapi.md`](docs/limboapi.md)。
- 改了 `Config` 的字段或默认值，**必须同步** `src/main/resources/config.yml` 模板——
  单测会逐字段比对，漂移会红。

## 提交与发版

- 提交信息：Conventional Commits + 中文描述（与 OrzMC 其他仓库一致）。
- 破坏性变更要在 `CHANGELOG.md` 里写「### 破坏性变更」+「### 升级须知」（面向用户该怎么办）。
- 版本号两处同步：`gradle.properties` 的 `mod_version` ↔ `@Plugin(version = "…")`；
  CI 校验一致，发布流水线再校验与 tag 一致。
- 发版：`CHANGELOG.md` 增加 `## [x.y.z]` 小节 → 打 `vX.Y.Z` tag → 流水线构建、校验、发布。

## 目录

```
src/main/java/cn/jokerhub/orzmclobby/
  OrzMCLobby.java       事件订阅（登录/切服/掉线/连接）、目标装配、reload
  Config.java           config.yml 解析 + 旧 json 迁移 + 未知键告警
  Secrets.java          secrets.yml（唯一凭据来源，可 reload、权限体检）
  Env.java              ${secret:名} 展开 / 日志脱敏 / 明文嗅探
  YamlFile.java         YAML 读写（SnakeYAML 已 shade）
  WaitingRoom.java      虚拟世界搭建
  WaitingSession.java   单玩家会话（bossbar、被动等待就绪、限速交接）
  TargetRuntime.java    单目标运行态：ping 缓存、队列、限速交接、动作提交
  TargetStateMachine.java  纯逻辑状态机（SLEEPING/STARTING/AWAKE/DRAINING）
  LifecycleWatchdog.java   唯一 tick 循环（每目标一份 ping）
  LobbyCommand.java     /orzmclobby status|reload
  lifecycle/            可插拔执行出口：http / command / rcon / none
src/test/java/…         状态机、配置、YAML 模板、凭据与脱敏
```

## 反馈

- 功能/缺陷：GitHub Issues（请附 `orzmclobby status` 输出与相关日志，**不要贴密钥**）。
- 安全：见 [`SECURITY.md`](SECURITY.md)。
