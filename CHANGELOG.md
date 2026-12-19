# Changelog

本文件是**发版时面向用户**的版本说明来源：`release.yml` 在打 tag 时取出对应版本小节，
写入 GitHub Release notes。缺少小节或内容太空会让发版**直接失败**（fail-closed），
避免发出"没有说明"的版本。

格式遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)；版本号遵循语义化版本。
写的时候以"服主拿到这一版需要知道什么"为准：新增 / 变更 / 修复 / **升级须知**。

## [Unreleased]

### 文档

- [`docs/limboapi.md`](docs/limboapi.md) 刷新上游状态（2026-12-19 核查）：上游已用等价写法自己修了
  启动崩溃（`de67779`，我们的 PR #287 被关闭），该修复进了 dev-build 但**不含 #286 光照修复**，
  最新正式 Release 仍是 1.2.0 → 结论不变：继续跑「官方 1.2.0 + 光照补丁」，继续等 #286。

- `CONTRIBUTING.md` 增加「依赖升级（Dependabot）」一节：CI 全绿才合、多个 PR 合并后要在 main 上
  复跑组合门禁（单个 PR 绿 ≠ 组合绿）、gson 是 compileOnly 需同步测试依赖、junit 大版本要核实
  `testRuntimeClasspath` 实际版本。

- 面向公开发布重写 README：**快速开始（5 分钟）**、完整 MCSManager 双目标示例、动作字段表、
  运行时行为表、排障表、已知限制；新增英文版 [`README.en.md`](README.en.md)。
- 新增 [`docs/examples.md`](docs/examples.md)：六份可直接抄的配置（MCSManager / systemd / docker /
  纯 RCON / 只做等待屋 / 灰度观察）+ 参数速查。
- 新增 [`docs/limboapi.md`](docs/limboapi.md)：为什么钉 1.2.0、dev-build 的崩溃根因与 PR、
  等待屋偏暗的上游 bug 与三种 workaround、Eaglercraft 兼容模式。
- 新增 [`docs/deploy-internal.md`](docs/deploy-internal.md)（维护者测试服回路）与
  [`CONTRIBUTING.md`](CONTRIBUTING.md)（本地门禁、发版流程、改动清单）。
- 新增 Issue 模板（bug report 强制附 `status` 输出，提醒不要贴密钥）。


## [1.5.0] - 2026-12-14

### 破坏性变更（移除）

- **删除「常驻大厅 / 自动回送」整套能力**：`fallbackServer`、`autoReturnEnabled`、
  `autoReturnPollMs`、`autoReturnMaxAttempts` 全部移除，连同 `KickedFromServerEvent` 里
  "重定向到 fallback" 的分支。
  原因：本插件的定位是**用最小资源实现等待屋** —— 等待屋本身就是内存世界（几乎零占用），
  再要求服主常驻一个大厅服（哪怕只有几十 MB）与"省资源"的目标相悖。
  老配置里残留这些键不会报错，只会打一条明确的「已移除」提示。

  | 如果你的需求是 | 现在的做法 |
  |---|---|
  | 后端没起来时别把玩家踢下线 | 等待屋（登录路径），后端就绪自动送入 |
  | 后端崩溃时不丢人 | 记住：代理保不住连接（Velocity 语义），插件会**立刻重启**后端，玩家重连即进等待屋 |
  | 玩家一直在线不缺人 | 这需要真实后端可转（常驻大厅），本插件明确不提供 |

### 变更

- 切服重试次数从已删除的 `autoReturnMaxAttempts` 迁到 `concurrency.switchMaxAttempts`（默认 3）。
- `ServerConnectedEvent` 改为清 `TargetRuntime` 的切服队列残留（`completePending`）。

### 升级须知

换 jar 重启即可。如果 `config.yml` 里还有 `fallbackServer` / `autoReturn*`，删掉它们
（保留也能启动，日志会提示已移除）。

## [1.4.2] - 2026-12-14

### 新增

- **配了常驻 fallback 服时，后端掉线不再踢人，而是把玩家「重定向」过去**：
  以前掉线一律 `DisconnectPlayer`（因为 Velocity 的 `Notify` 在踢人时等同断开），
  现在若 `fallbackServer` 指向一个**已注册**的后端（例如 NanoLimbo 这种轻量 limbo 服），
  掉线玩家会被送到那里继续待着，提示语变成"先送你到 <fallback>，服务器起来后自动回去"。
  目标服就绪后由已有的自动回送逻辑把人送回去。
- **fallback 上有玩家时会触发唤醒**：`fallbackServer` + `targets` 组合下，玩家在 fallback 上等待
  现在会被当作"有人要进"，走与登录/切服同一套唤醒（去重、退避、限速交接），
  以前只有 `isServerOnline` 轮询、目标服睡着时根本不会醒。

### 文档

- `docs/examples.md` 新增「零掉线」配方：NanoLimbo 作为常驻 lobby + `fallbackServer` +
  `velocity.toml` 的 `try = ["paper", "lobby"]`。
- README 已知限制里指向该配方（想要掉线不掉线必须有一个真实后端可转，代理本身没有"假后端"）。

### 升级须知

换 jar 重启即可，配置无需改动。想启用"零掉线"需要额外跑一个轻量后端（NanoLimbo 约 2 MB，
只需几十 MB 堆），见 `docs/examples.md`。

## [1.4.1] - 2026-12-14

### 修复

- **后端掉线时的兜底不再"假装兜住"**。真机验收发现：玩家在后端里时，从面板停掉后端，
  客户端直接 `Connection Lost`（提示语是我们的），并没有进等待屋。
  原因在 Velocity 的语义：`KickedFromServerEvent` 用 `Notify` 结果时，**只要不是"切服途中的 kick"，
  就会直接 `disconnect(消息)`**（v4.3.1 `ConnectedPlayer.handleKickEvent`）——
  后端没了，代理只能断开或转到另一个已注册后端，"保留连接"做不到。
  现在改为：
  - 被当前后端踢掉 → 显式 `DisconnectPlayer` + 可照着做的提示（"正在自动重启，请重新连接…"）；
  - 切服途中被踢 → `Notify`（这种情况 Velocity 会保留连接），提示"还在启动，正在重试"；
  - 两种情况都**立刻请求唤醒**（新增崩溃唤醒窗口，见下），重连时目标服通常已在启动甚至已就绪。
- **崩溃唤醒不再依赖重连**：以前 `noteCrash()` 只是记一次崩溃，`demand` 仍为 0 → 不会真的唤醒，
  要等玩家重连进等待屋才启动。现在崩溃会给一个**短期需求窗口**
  （`crashWakeWindowSeconds`，默认 300 秒，可用 `crashWake: false` 关闭），后端立刻重启。

### 文档

- README / README.en / examples：把"有玩家的后端掉线 → 兜进等待屋"改成真实行为
  （断开 + 提示 + 立刻重启，重连走等待屋），并说明为什么协议层做不到保留连接。

### 升级须知

换 jar 重启即可，配置无需改动。

## [1.4.0] - 2026-12-14

### 破坏性变更

- **配置改成 YAML**：`config.yml` / `secrets.yml`（原来的 `config.json` / `secrets.json` 不再写入）。
  理由：JSON 的大括号与引号对服主不友好，YAML 还能写注释。
  升级自动完成：首次启动若只找到旧的 `*.json`，会**自动转换**成 YAML 并保留旧文件
  （日志提示「已把 config.json 迁移为 config.yml」）；转换产物没有注释，可对照模板整理。
- 首次运行会写出**带中文注释的完整模板** `config.yml`（打包在 jar 里），每个键都有说明；
  `secrets.yml` 同样带示例注释。改配置时不用再翻文档。

### 新增

- YAML 解析器（SnakeYAML）**shade 进插件 jar**（代理只自带 TOML，不提供 YAML），
  因此无需用户额外装任何东西；jar 从 67 KB 变成约 396 KB。
- **未知键告警**：`config.yml` 里拼错的键会打 WARN（否则改了没生效还找不到原因）。
- 实测记录：**MCSManager 不接受 `X-Api-Key` 请求头**（403），面板场景必须把 `apikey` 放查询串；
  `headers` 是给自建 webhook / 云 API 用的。
- **模板漂移守卫**（单测）：打包的 `config.yml` 必须与内置默认值逐字段一致，
  改了默认值却忘记同步模板会直接测试失败。

### 升级须知

换 jar 重启即可；旧的 `config.json` / `secrets.json` 会被自动转换成 `*.yml`（旧文件不删，确认后可删）。
如果之前手改过密钥文件权限，记得对新文件再 `chmod 600 secrets.yml`。

## [1.3.0] - 2026-12-14

### 破坏性变更

- **凭据只认一种来源**：`plugins/orzmclobby/secrets.json`，用 `${secret:名字}` 引用。
  **删除了** 1.2.x 的 `${env:名字}` 与 `${file:路径}` 两种写法（通用插件只保留一套，用户不用猜；
  `${file:绝对路径}` 也等于给配置一个「任意本地文件读取」原语，公开插件不该留）。
  迁移：把旧的 key 写成 `{"panelKey": "…"}`，配置里 `apikey=${secret:panelKey}`。
- 引用不存在的密钥时**该方向会被禁用**（fail-closed）并打 ERROR，而不是带着空串去认证
  —— 后者的表现是"面板 403"，用户看不出是配置问题。

### 新增

- **`secrets.json`**：唯一凭据文件，支持多个键（多目标多密钥）、启动时体检权限（POSIX 下
  group/other 可读会 WARN 建议 `chmod 600`）、值永不进日志（只打印键名）。
- **`http` 出口支持自定义头与请求体**：`headers`（值支持 `${secret:…}`）与 `body`。
  凭据优先放头部（`X-Api-Key` / `Authorization`），URL 就能安全地贴出来。
- **`/orzmclobby status`**（别名 `/oml`）：每个目标一行（状态机阶段 / 在线人数 / 等待与切服队列 / 出口）。
- **`/orzmclobby reload`**：重读 `config.json` + `secrets.json`，**换密钥/改参数不再重启代理**；
  正在等待的玩家会被迁移到新的运行态，不会掉进黑洞。
- 明文密钥嗅探：URL / argv 里直接写了 `apikey=…` 时 WARN，提示改用 `${secret:…}`。

### 变更

- `command` 出口的日志描述也做脱敏（argv 里带 token 时不泄露）。

### 升级须知

1. 换 jar；
2. 新建 `plugins/orzmclobby/secrets.json`（建议 `chmod 600`），例如 `{"panelKey": "<面板 apikey>"}`；
3. 配置里所有 `apikey=…` 改成 `apikey=${secret:panelKey}`（或改放 `headers`）；
4. `/orzmclobby reload` 或重启代理。

不迁移的话：日志会明确报「缺少密钥 X，该方向已禁用」，睡/醒自动关掉，等待屋照常工作。

## [1.2.1] - 2026-12-13

### 新增

- **`${file:PATH}` 占位**：密钥可以放在插件数据目录里的文件（默认 `plugins/orzmclobby/panel.key`），
  配置写 `"url": "…&apikey=${file:panel.key}"`。相对路径按数据目录解析，绝对路径原样使用。
  比环境变量更适合放凭据：文件随实例目录迁移、不进 git，也不会出现在 `docker inspect` 的输出里。
- 占位没解析出来（环境变量没设 / 文件不存在）时会打一条 WARN，直接写明缺的是哪个 `ENV`/`FILE`
  —— 否则表现是"面板 401"，很难一眼看出是配置问题。

### 升级须知

- 换 jar 即可。想用文件放密钥：
  1. 把面板 apikey 写进 `plugins/orzmclobby/panel.key`（一行，无多余内容）；
  2. 配置里把 `apikey=…` 换成 `apikey=${file:panel.key}`；
  3. 重启代理。日志里 URL 仍显示 `apikey=***`。
- `${env:NAME}` 继续支持（容器环境变量方式，需要实例 `docker.env`）。

### 文档

- 推荐配置改为**睡/醒统一走面板 API**（`wake=http POST open` + `sleep=http POST stop`）：
  生命周期只有一条通道，面板统一记账。`command` / `rcon` 保留为无面板环境的替代方案，
  `rcon` 的取舍（两条通道）写清在 README。


## [1.2.0] - 2026-12-13

### 新增

- **按需启停（睡 / 醒）**：每个目标服可以「空载 N 分钟自动休眠、有人要进就自动唤醒」，
  类似 Exaroton 的 sleep/wake。三件事由代理自己判断（都来自 status ping 与队列，不需要外部系统）：
  - 空载：`players.online == 0` 连续 `emptyMinutes`，且已运行 ≥ `minUptimeMinutes`；
  - 有需求：登录被兜进等待屋、在线切服被拦下、后端崩溃有玩家掉线；
  - 就绪：ping 成功（不是 TCP 连通），成功后才按 `handoverPerSecond` 限速放人进去。
- **可插拔执行出口**（`wake` / `sleep` 各自独立选 `mode`）：`none` / `http` / `command` / `rcon`。
  插件里没有任何平台专属代码 —— MCSManager、systemd、docker、自定义脚本都只是配置。
  密钥写 `${env:NAME}`，日志自动脱敏。
- **多目标**：`targets[]` 支持 paper + folia 各自独立的空闲计时、唤醒去重与队列。
- **在线切服保护**：`/server folia` 而 folia 睡着时，拦下连接并**让玩家留在原服**，
  后台唤醒，就绪后自动送过去；失败只提示、不踢人。
- **崩溃兜底**：有玩家的后端掉线时把玩家兜进等待屋并请求唤醒，带熔断
  （`crashWakeWindowSeconds` / `crashWakeMaxPerWindow`），避免崩溃循环。
- 单元测试（`src/test`）：状态机 12 例 + 配置/脱敏 4 例，覆盖空闲计时、最短运行、队列非空不睡、
  唤醒去重与退避、预算重置、熔断、休眠失败回滚。

### 变更

- **就绪轮询从「每玩家一个 2 秒 ping」改为「每目标一个」**：N 个玩家同时等待时，
  ping 次数从 `N × 0.5/秒` 降到 `1/秒`（此前正好打在正在启动的后端上）。
- 等待屋的 bossbar 文案会区分「启动中 / 重启中 / 上线」。
- `Config` 增加 `targets[]` 与 `concurrency`；**旧配置无需改动**（没有 `targets` 时行为与 1.1.x 完全一致）。

### 升级须知

- 换 jar 即可，**默认不启用任何启停**（所有 `mode` 默认 `none`）。
- 想启用时按 README「按需启停」一节加 `targets`；用 MCSManager 托管实例的机器，
  建议 `sleep: rcon` + `wake: http`（面板 `protected_instance/open`），
  **不要**用 `docker stop` 动面板管理的容器。
- RCON 需要后端 `server.properties` 里 `enable-rcon=true` 并设置密码（测试服已开）。


## [1.1.7] - 2026-12-13

### 修复

- **1.1.6 越界把等待屋整个搞挂**（部署后约 1 分钟窗口里 `waitingRoom=false`）。1.1.6 用
  `y = -128..512` 步进去"碰"每个 light section，但 LimboAPI 的 `light[]` 是 **1 基**
  （`y<0 → 索引 0`；`y>=0 → (y>>4)+1`），世界只有 18 段，`y > 271` 直接
  `ArrayIndexOutOfBounds` → `Failed to build the waiting room, falling back to auto-return only`。
  改为**每个候选 Y 单独 try/catch**（越界跳过），不再让"一处越界整屋崩"。
- 保留 1.1.6 的有效部分：`fillSkyLight(15)` + `fillBlockLight(15)` 把每个 chunk **所有 section**
  的数组灌满，再逐 section 刷新 `lastUpdate`（快照只带"有更新"的 section）。
  自检：`touched 648`（36 chunk × 18 段）、`18/18 sections`、`max sky/block=15`。

### 升级须知

- 换 jar 即可，配置无需改动。

## [1.1.6] - 2026-12-13

### 修复（尝试）

- **Java 客户端（1.20.4 与 26.3 都一样）大厅整片黑**，而 Eaglercraft 正常、快照里也确有光照
  （自检 `18/18 sections, max sky/block=15`）→ 判断是"光落在哪个 section"对不上：
  LimboAPI 的 `light[]` 索引带世界最小 Y 偏移，如果与发给客户端的维度高度/掩码不一致，
  我们按房间包围盒写的那几个 section 就会被客户端映射到别的层（房间那层仍是 0）。
- 改法：**把每个 chunk 的所有 section 都用 `fillSkyLight/fillBlockLight(15)` 灌满**，
  再逐 section `setSkyLight/setBlockLight` 碰一下刷新 `lastUpdate`（不刷新的话快照会把 light section 裁掉）。
  这样不管客户端怎么映射，房间所在层都一定是 15。
- 启动日志新增 `touched N`（逐 section 更新的次数）便于确认这条路径真的执行了。

### 升级须知

- 换 jar 即可，配置无需改动；行为（触发/轮询/交接）不受影响。

## [1.1.4] - 2026-12-13

### 变更（诊断）

- 光照自检行同时打印**快照里的**光照值（客户端实际收到的就是快照，不是活的世界对象）：

  ```
  Waiting hall lighting: 36 chunk(s), center chunk light sections 18/18,
    live sky/block @(0,66,0)=15/15, snapshot(section 4) sky/block=15/15
  ```

  如果 `snapshot` 那两个值是空的/0，说明是 LimboAPI 拷贝快照时丢了光照（我们还能在工作区里绕）；
  如果也是 15，说明**数据已经正确发到客户端**，剩下的就是客户端/协议侧的事（上游）。

### 升级须知

- 只加了一行日志，行为不变。

## [1.1.3] - 2026-12-13

### 修复

- **Java 客户端里仍有大片暗区**（1.1.1 只修了"光照数据没进快照"，不够）。两个补充：
  1. **世界时间固定为白天**：`Limbo#setWorldTime(1000)`。之前没设时间，客户端可能按"夜间"计算日照
     系数 → 天空光 15 被乘成 0，室内就是黑的。
  2. **方块光也铺满 15**（不再只按灯距衰减）：方块光不受日照系数 / 维度 `has_skylight` 影响，
     只依赖天空光的路子在某些维度/时间下会把屋子压黑。现在天空光与方块光都是 15 → 整屋明亮。
     代价是没有层次（虚拟世界本来也没有光照引擎），换来"任何客户端、任何时间都不会黑"。

### 升级须知

- 换 jar 即可，配置无需改动。

## [1.1.1] - 2026-12-13

### 修复

- **Java 客户端里大厅有一大片是黑的**（Eaglercraft 里正常）。原来用 `world.fillSkyLight(15)` /
  `fillBlockLight(12)` 铺光，而 LimboAPI 的 `fill*` 直接改 `LightSection` 里的 `NibbleArray3D`、
  **不更新 `LightSection#lastUpdate`**；`SimpleChunk.createSnapshot` 只把「lastUpdate 有更新」的
  light section 塞进发给客户端的 chunk 包 → 客户端收到的是没有光照的区块（整片黑）。
  Eaglercraft 客户端不消费光照数据，所以那边看不出问题。
  改成**逐点** `VirtualChunk#setSkyLight/setBlockLight`（走 `LightSection#setSkyLight`，内部刷新
  `lastUpdate`），快照才会带上光照。
- 天空光铺满整个大厅底盒 → **室内均匀明亮、不再有黑块**（虚拟世界没有光照引擎，不做阴影）。
  方块光按「到最近一盏灯的曼哈顿距离」逐点衰减一并写入（当前亮度总和会被天空光盖过，
  留着是为了以后把天空光调暗做"灯光氛围"时不用再改结构）。
- 启动日志新增自检行 `Waiting hall lighting: N chunk(s), center chunk light sections 1/1, sky@…=15`
  —— 以后换 LimboAPI 版本时能一眼看出光照有没有被快照裁掉。

### 升级须知

- 换 jar 即可，配置无需改动。

## [1.1.2] - 2026-12-13

### 修复

- 1.1.1 新增的启动自检行把坐标读错了（`SimpleChunk#getSkyLight` 的 Y 是**绝对**坐标，
  写的却是 `2`，读到的是另一个 light section），会打出 `block=0` 这种误导性数字。
  改成用 `roomBaseY + 2` 采样：现在能直接看到 `sky@(0,66,0)=15`。仅日志问题，光照数据本身没变。

## [1.1.0] - 2026-12-13

### 新增

- **交接前提醒**：检测到目标服就绪后，不再"瞬间把人送走"，而是先放一声提示音 + 屏幕中央弹
  「服务器已就绪 / 正在进入 paper…」+ actionbar，bossbar 变绿显示「即将进入…」，等
  `handoverNoticeMs`（默认 1500ms）再真正交接 —— 玩家有时间知道自己要被送到哪里。
- 自动回送（`fallbackServer` 那套）前同样会放这声提示音。

### 新增配置

| 键 | 默认 | 说明 |
|---|---|---|
| `handoverNoticeMs` | `1500` | 就绪到真正交接之间的提醒时长；`0` = 立刻送走（1.0.2 行为） |
| `handoverSound` | `minecraft:block.note_block.bell` | 提示音（Minecraft 音效键）；空串 = 不放声音 |
| `handoverSoundVolume` | `1.0` | 音量 |
| `handoverSoundPitch` | `1.0` | 音高 |
| `handoverTitle` | `true` | 是否弹屏幕中央提示 |

### 升级须知

- 老配置**不需要改**：缺的键会用默认值（`handoverNoticeMs=1500`，即会多 1.5 秒提醒）。
  想要 1.0.2 那种"立刻交接"，把 `handoverNoticeMs` 设成 `0`。
- 音效键写错不会影响交接：非法值只记一条 warn 并跳过放音。

## [1.0.2] - 2026-12-13

### 修复

- **进等待屋后玩家无法移动**：`WaitingSession.onSpawn` 原来调 `limboPlayer.disableFalling()`，
  而 LimboAPI 的该方法是发 `abilities = flying(2) | allowFlying(4)` 且 **flySpeed = 0、walkSpeed = 0**
  —— 两个速度都置 0，玩家被"冻"在原地，走不动也飞不动。改成 `enableFalling()`（清掉 flying 位 +
  恢复默认速度 0.05/0.1），现在可以在大厅里正常走动。

### 升级须知

- 只影响等待屋里的移动，不改触发/轮询/交接行为；直接换 jar 即可（配置无需改动）。
- 1.0.1 的大厅尺寸（`roomRadius=16`/`roomWallHeight=7`）仍然只有**在 config.json 里显式写上**才属于你，
  删掉或没改的服还是老尺寸（见 1.0.1 的说明）。

## [1.0.1] - 2026-12-13

等待屋改成**大厅**：开门等待时可能同时进来很多人，原来的 17×17 小房间显得拥挤。

### 变更

- 默认尺寸 17×17×4 → **33×33×7**（外形 35×35×9）：`roomRadius` 默认 8 → 16、`roomWallHeight` 4 → 7。
- 墙面从「交错小窗」改成**整条玻璃带**（底部 2 格实心、中间 4 行玻璃、顶部一圈压顶），沿墙每 6 格一根壁柱 —— 大厅的通透感和尺度感都靠这个。
- 地面：外沿一圈深色包边 + 中心两个同心方形描边（都是贴地贴图，不凸起、不挡路）。
- 去掉了原来中央的 5×5 台子和 3×3 台面：现在**中央完全空旷**，站着不挡视线也不挡走位。
- 新增 4 根立柱（距墙 3 格，柱顶一盏灯）+ 天花板中央 7×7 玻璃天窗；天花板灯格从每 4 格改成每 6 格，抬头不乱。
- 启动日志改成 `Waiting hall built: 35x35x9 (footprint x height)`（原来把外形尺寸写成了「interior」）。

### 升级须知

- **已经存在的 `plugins/orzmclobby/config.json` 不会自动变大**（配置值优先于代码默认值）。
  想让老服也变成大厅，请把该文件里的 `roomRadius` 改成 `16`、`roomWallHeight` 改成 `7`；
  否则仍然是 1.0.0 的小房间。删掉 config.json 会重新生成默认值，但会丢你改过的其它配置。
- 等待屋的**行为**没有任何变化：触发条件、轮询间隔、超时、交接时机都与 1.0.0 一致，只是视觉与尺寸变了。
- 材质键未改（`floorBlock` / `wallBlock` / `accentBlock` / `glassBlock` / `lightBlock`），老配置继续生效。

## [1.0.0] - 2026-12-13

首个独立仓库版本（此前存在于测试服工程目录，未入库）。

### 新增

- **虚拟等待屋**：目标服（默认 `paper`）离线时，把进服玩家留在 LimboAPI 虚拟世界里
  （内存生成 19×19 小屋 + bossbar「服务器启动中」），目标服就绪后自动送过去。
- **自动回送**：玩家已落到兜底服（`fallbackServer` 非空时）而目标服恢复后，自动把玩家送回目标服。
- 目标服就绪判定走**协议层 status ping**（不是 TCP 连通性），避免玩家被送进还在加载插件的后端。
- `config.json` 全量可配：目标服/兜底服、轮询间隔与最大尝试、等待屋尺寸与材质、最长等待时间。

### 升级须知（从旧的内嵌工程迁过来的服主）

- 插件 id 仍是 `orzmclobby`，配置目录仍是 `plugins/orzmclobby/`，`config.json` 键名未变
  —— **直接替换 jar 即可**，不需要改配置。
- `waitingRoomMaxWaitSeconds` 同时决定 LimboAPI 的读超时；如果你把目标服启动时间调长过，
  记得把它也调大（默认 900 秒，足够覆盖 76 秒的 Paper 启动）。
- LimboAPI 需 **1.2.0**（编译期依赖，运行时由服务端插件目录提供），且与 EaglerXServer 共存时
  要开 `plugins/limboapi/config.yml` 的 `compatibility-mode: true`。
