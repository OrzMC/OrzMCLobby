# LimboAPI：版本、兼容性与已知问题

本插件的等待屋完全建立在 [LimboAPI](https://github.com/Elytrium/LimboAPI) 之上。
LimboAPI 不在 Velocity/Paper 的官方 maven 里稳定发布新版本，所以这里把踩过的事实写清楚。

## 版本要求

| 项 | 值 |
|---|---|
| 运行版本 | **LimboAPI 1.2.0**（GitHub Release 资产） |
| 编译版本 | 仓库内 `libs/limboapi-1.2.0.jar`（`compileOnly`） |
| 官方 maven | 只到 `1.1.27`，**没有** 1.2.0 —— 所以本仓库内置了编译用 jar |

下载：<https://github.com/Elytrium/LimboAPI/releases/tag/1.2.0>

## 为什么钉 1.2.0（而不是最新的 dev-build）

2026-12 实测：LimboAPI 的 **dev-build / master 在 Velocity 4.3.1 + Java 25 上初始化就崩**，
而且会把依赖它的插件一起带崩（`orzmclobby` 不加载）。根因已定位并提 PR：

- `SimpleItemComponentManager` 静态初始化把 `LinkedTreeMap` 换成了 `LinkedHashMap`，
  而 Gson 反序列化出来的嵌套 Map 永远是 `LinkedTreeMap` →
  `ClassCastException: LinkedTreeMap cannot be cast to LinkedHashMap`，在 `<clinit>` 里直接炸。
- 修复 PR：[Elytrium/LimboAPI#287](https://github.com/Elytrium/LimboAPI/pull/287)。
  上游随后用等价写法自己修掉了（把 `LinkedHashMap` 改成 `Map`，见下方「上游状态」），
  该 PR 已被关闭（未合并）。

但 dev-build / master **仍不含** #286 的光照修复，所以仍然钉 **1.2.0 正式版**（+ 光照补丁）。

## 上游状态（2026-12-19 核查）

| 项 | 状态 |
|---|---|
| [PR #286](https://github.com/Elytrium/LimboAPI/pull/286)（光照 mask） | **OPEN**，0 review / 0 comment；master 里 `ChunkDataPacket.encode()` 仍是原写法 |
| [PR #287](https://github.com/Elytrium/LimboAPI/pull/287)（`LinkedTreeMap` 崩溃） | **CLOSED（未合并）**：上游在 `de67779 Add support for legacy GSON versions`（2026-12-15）里用等价写法修了（`LinkedHashMap` → `Map`） |
| [Issue #285](https://github.com/Elytrium/LimboAPI/issues/285)（等待屋偏暗） | **OPEN** |
| 上游最新提交 | `de67779`（2026-12-15）；其上还有 `a965e7e Minecraft 26.4.1 support`（#290） |
| 最新 Release | 仍为 **1.2.0**（2026-11-01） |
| 最新 dev-build | `de67779`（2026-12-19 发布）：**修了启动崩溃、支持 26.4.1，但不含光照修复** |

结论：
- **官方 1.2.0 = 等待屋偏暗**（能启动）；**dev-build = 能启动，但仍不含光照修复**（依旧偏暗）。
  启动崩溃这个回归只存在于 `46ab1a3` 之后的 master/dev-build，1.2.0 本身没有。
- 所以当前唯一可用组合仍是「官方 1.2.0 + 本地打 #286 的补丁」，也就是本仓库测试服在跑的那个 jar。
- 因此**对外公开发布推迟**，判据不变：**#286 合并 + 上游发正式版**（届时换官方 jar、删掉
  `limboapi-1.2.0-lightfix.jar`，本插件代码无需改动）；在那之前本仓库定位仍是自用/测试服。

## 已知问题：等待屋偏暗（1.2.0）

1.2.0 的 `ChunkDataPacket.encode()` 复用了 0 基的 `create117Mask()` 作为 sky/block **光照 mask**，
但 light section 是 **1 基**的（索引 0 = 世界下方那一段，`getLight()` 有 18 项而 block sections 只有 16 项）。
结果：每段光照数组整体下移一段，玩家所在段没有光照 → 客户端把它渲染成纯黑（只有自发光方块可见）。

- 修复 PR：[Elytrium/LimboAPI#286](https://github.com/Elytrium/LimboAPI/pull/286)
  （按非空 light section 构建 mask、只写 mask 位置对应的数组，天空光在块光之前）。
- 本仓库的测试服目前跑的是**本地打过这个补丁的 1.2.0**（只替换 `ChunkDataPacket` 一个类），
  补丁内容就是上面那个 PR；出于许可证与溯源考虑，**不随本插件分发**。

### 你现在可以怎么办

1. **等上游发布**（最省事）：`#286` 合入后的版本会自带修复。
2. **接受偏暗**：把 `lightBlock` 换成发光方块，并把 `floorBlock`/`wallBlock` 也换成自发光材质
   （例如 `minecraft:shroomlight`、`minecraft:glowstone`），大厅靠方块自发光照明。
3. **自己打补丁**：按 `#286` 的 diff 改 `ChunkDataPacket`，重新构建 LimboAPI 的 1.2.0。
   注意 dev-build 现在有上面那个 `LinkedTreeMap` 崩溃，不要直接用 master。

## 与 Eaglercraft（EaglerXServer）共存

Eaglercraft 网页端的协议实现不完整，需要在 `plugins/limboapi/config.yml` 里打开兼容模式：

```yaml
compatibility-mode: true
```

本插件的测试服同时跑 Geyser（基岩）、EaglerXServer（网页）与真实 Java 客户端，等待屋对三者都实测通过。

## 读超时

LimboAPI 的 `readTimeout` 必须 ≥ 等待屋的最长等待时间，否则干等的玩家会被**静默踢掉**。
本插件按 `waitingRoomMaxWaitSeconds` 自动设置（封顶 1 小时），不需要你手动配。

## 相关文件

- 上游光照问题的完整排查记录（含实测数据、`javap` 结论、PR 链接）：
  [`upstream-limboapi-light.md`](upstream-limboapi-light.md)
