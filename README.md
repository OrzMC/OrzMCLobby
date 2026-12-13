# OrzMC Lobby

OrzMC 测试服的 **Velocity 落点插件**（`orzmclobby`）：目标服没起来时把玩家留在**虚拟等待屋**，
目标服一就绪就自动送进去。

- 目标服在线 → 按 `velocity.toml` 的 `try = ["paper"]` 直进（本插件不介入）
- 目标服离线 → 落到 LimboAPI 虚拟世界（内存生成的 33×33 大厅：玻璃带墙 + 4 根立柱 + 中央天窗，bossbar 提示「服务器启动中」）
- 目标服就绪 → 先放提示音 + 屏幕提示「服务器已就绪」（默认 1.5 秒），再自动把玩家送过去（就绪用**协议层 status ping** 判定）
- 可选**自动回送**：玩家先落到兜底服，目标服恢复后自动送回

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

## 配置

`plugins/orzmclobby/config.json`（首次启动自动生成默认值）：

| 键 | 默认 | 说明 |
|---|---|---|
| `enabled` | `true` | 总开关 |
| `targetServer` | `"paper"` | 目标服（`velocity.toml` `[servers]` 的键名） |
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
