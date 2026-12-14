# 构建 / 依赖 / 发版（Velocity 平台笔记）

> 本文件是 `tools/PluginTemplate`（Paper 模板）→ Velocity 插件**平台层替换**的落地记录：
> 哪些沿用模板、哪些必须换、踩过什么坑。发版流程与 CI 沿用模板。

## 1. 与 Paper 模板的差异（平台层替换清单）

| 项 | Paper 模板 | 本仓库 |
|---|---|---|
| 模块 | `plugin-core` + `plugin-paper` 双模块 | **单模块**（`src/main/java`） |
| 构建依赖 | `paper-api` / `folia-api` | `velocity-api:4.3.1`（`compileOnly` + `annotationProcessor`）、`gson`（compile-time）、`libs/limboapi-1.2.0.jar` |
| 插件描述 | `plugin.yml` | `@Plugin(id/name/version/authors/dependencies)` —— 注解处理器生成 `velocity-plugin.json` |
| 入口 | `TemplatePlugin` + Brigadier 命令 | `OrzMCLobby`（`ProxyInitializeEvent` / `ServerConnectedEvent` / `DisconnectEvent`…） |
| 命令面 | `/template` | **无**（后续要加用 Velocity `CommandManager`） |
| 测试 | JUnit + MockBukkit + 夜间 Paper/Folia 冒烟 | 无单元测试；验收走协议探针 + 真客户端三步（README「排障」里的日志关键字） |
| 门禁脚本 | `inspect-jar.sh` 查 `plugin.yml` | 查 `velocity-plugin.json`、`@Plugin` 版本 == tag/`mod_version`、**不得打包** velocity/limboapi/gson/adventure |
| CI | ci + codeql + dependency-submission + nightly-paper + nightly-folia + marketplace-pages | ci + codeql + dependency-submission（Paper/Folia/marketplace 相关全部删除） |
| 发版 | 三个平台（GitHub/Hangar/Modrinth） | 只有 GitHub Release（内部插件，不上插件市场） |

保留自模板的：Gradle wrapper、`LICENSE`、`CHANGELOG`（发版说明来源）、`project-info.json`（provenance）、
`scripts/release_notes.py`、`scripts/sync_version_changelog.py`、`release.yml` 骨架。

## 2. 版本一致性

两处必须一致，CI（`ci.yml`）与发版（`release.yml`）各查一次：

1. `gradle.properties` 的 `mod_version`；
2. `OrzMCLobby.java` 的 `@Plugin(version = "…")`（编译期常量，Velocity 只认这个）；
3. 发版时还必须等于 tag 去掉 `v` 的部分。

## 3. LimboAPI 依赖（一次说清）

- 官方 maven `https://maven.elytrium.net/repo/` 上 `net.elytrium.limboapi:api` **只到 `1.1.27`**，
  而本插件是对着 **1.2.0 的插件 jar** 编译的 → 用仓库内 `libs/limboapi-1.2.0.jar` + `compileOnly files(...)`。
- **升级 LimboAPI 前必做**：备份旧 jar → 替换 → 看启动日志 `Loaded plugin limboapi`。
  上游 dev-build 在本环境会初始化崩（`Can't create plugin limboapi` /
  `ClassCastException: LinkedTreeMap → LinkedHashMap` / `Unsupported class file major version 69`），
  并且会把依赖它的 `orzmclobby` 一起挂在 `plugins/` 下不加载。
- 与 EaglerXServer 共存：`plugins/limboapi/config.yml` 要开 `compatibility-mode: true`
  （并保持 `save-uncompressed-packets: true`）。

## 4. 探针的能力边界

`tools/probe.py` 能验「登录 → 配置 → 进等待屋」，但**验不了「从等待屋进真后端」**：
它不会回 `configuration_acknowledged`，日志会停在
`[play] start_configuration -> back to configuration` 并可能报 `A packet did not decode successfully`
—— 这是**探针限制**，不是服务端故障。真正的交接验收必须用真实客户端（README「排障」里的三条日志关键字）。

## 5. 部署回路

`tools/deploy.sh`：拷 jar（保留一份 `.bak`）→ 面板 `stop` → 轮询 `status == 0` → 面板 `open` →
等日志 `Listening on /0.0.0.0:25565` → grep 插件加载行。全部参数可覆盖。

**禁止 `docker restart`** 面板管理的实例容器：容器先停后删，restart 等于持久停服。
docker 命令在宿主上一律 `wsl.exe -e docker …`。
