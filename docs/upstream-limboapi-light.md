# Upstream issue draft — LimboAPI 1.2.0: limbo chunks render unlit on Java clients

> 状态：**已提交** → <https://github.com/Elytrium/LimboAPI/issues/285>（2026-12-13）
> 触发背景：OrzMC 的等待屋（Velocity 落点插件）在 Java 客户端里整片黑，Eaglercraft 端正常。
> 下面保留的是**发布时的正文草稿**（含英文模板分节），后续跟进记录追加在文末。

## Title (suggested)

`Java clients render limbo chunks black even though the chunk snapshot carries light (1.2.0, 1.20.4 + 26.3)`

## Environment

| 项 | 值 |
|---|---|
| LimboAPI | **1.2.0** (release `limboapi-1.2.0.jar`, SHA-256 `…` — 从 GitHub Release 拿的) |
| Proxy | Velocity **4.3.1-45**, Java **25** (`eclipse-temurin:25-jre`) |
| Clients tested | Java **1.20.4** and **26.3** (both dark), Eaglercraft 26.2 via EaglerXServer 1.1.1 (renders fine — it ignores server light) |
| Other plugins | EaglerXServer 1.1.1, Geyser 2.12.1, our lobby plugin |
| limboapi config | `compatibility-mode: true`, `save-uncompressed-packets: true` |

## What we do

```java
VirtualWorld world = factory.createVirtualWorld(Dimension.OVERWORLD, 0.5, 65.0, 0.5, 0f, 0f);
// … setBlock() the hall (35x35x9, solid ceiling, glass bands) …

// light: fill everything, then touch each section so LightSection#lastUpdate is refreshed
world.fillSkyLight(15);
world.fillBlockLight(15);
for (VirtualChunk chunk : world.getChunks()) {
    for (int step = -1; step < 32; step++) {
        int y = step * 16;
        try {
            chunk.setSkyLight(0, y, 0, (byte) 15);
            chunk.setBlockLight(0, y, 0, (byte) 15);
        } catch (RuntimeException ignored) { }   // past the world height
    }
}

limbo = factory.createLimbo(world)
        .setName("OrzMC Waiting Room")
        .setGameMode(GameMode.ADVENTURE)
        .setWorldTime(1000L)
        .setReadTimeout(900_000)
        .setViewDistance(4)
        .setSimulationDistance(4);
```

## Evidence that the light is in the data we send

Our startup self-check reads the **snapshot** (what goes into `ChunkDataPacket`), not the live world:

```
Waiting hall lighting: 36 chunk(s), touched 648,
  center chunk snapshot light: 18/18 sections, max sky=15, max block=15
```

(`getFullChunkSnapshot().getLight()` → all 18 entries non-null, max values 15/15.)

## Observed behaviour

* Both **1.20.4** and **26.3** clients render the hall **almost entirely black** (only texture-bright blocks
  like sea lanterns are visible; no light falloff around them).
* Eaglercraft renders the same world fine (its client does not consume server light data).
* Things we already tried, none of which changed anything:
  * `fillSkyLight(15)` / `fillBlockLight(15)` only (→ we learned these do **not** refresh
    `LightSection#lastUpdate`, so the sections were filtered out of the snapshot — fixed by touching each section);
  * per-position `setSkyLight`/`setBlockLight` for the room's box only;
  * filling **every** section of **every** chunk (current state);
  * `Limbo#setWorldTime(1000)` (was unset before, in case the client used a night daylight factor);
  * verifying `light[]` indexing: `SimpleChunk#getLightSection` is 1-based (`y<0 → 0`, `y>=0 → (y>>4)+1`),
    so we now cover all valid Y.

## Tried `dev-build` too — it does not load at all here

`Dev-build 81c1d04` (2026-12-10, `limboapi-1.2.0.jar`, `major version 69` = Java 25 bytecode) on
**Velocity 4.3.1-45 / Java 25** fails during plugin init:

```
[ERROR] com.google.inject.ProvisionException (limboapi)
Caused by: java.lang.ClassCastException:
    class com.google.gson.internal.LinkedTreeMap cannot be cast to class java.util.LinkedHashMap
    at net.elytrium.limboapi.server.item.SimpleItemComponentManager.lambda$static$0(SimpleItemComponentManager.java:79)
    at net.elytrium.limboapi.server.item.SimpleItemComponentManager.<clinit>(SimpleItemComponentManager.java:78)

[WARN] [com.google.inject.internal.util.LineNumbers]: Failed loading line numbers. ASM is probably out of date.
    java.lang.IllegalArgumentException: Unsupported class file major version 69
```

So the dev-build can't be evaluated in this stack at all (we rolled back to the official 1.2.0 jar).
FYI: this is the same failure we hit earlier with an older dev-build, so it is reproducible:

* `SimpleItemComponentManager` static init casts a Gson `LinkedTreeMap` to `LinkedHashMap` → hard crash
  (looks like a Gson config/`TypeToken` mismatch on Java 25 / newer Gson);
* Velocity 4.3.1's bundled ASM cannot read `major version 69` classes, so even the error report degrades
  (`Unsupported class file major version 69`).

## Questions

1. Is there any additional step required for the client to honour chunk light in a limbo
   (e.g. a light-update packet after `spawnPlayer`, or something about the light mask)?
2. `LimboImpl.createJoinGamePacket` sends
   `new DimensionInfo(dimensionKey, dimensionKey, false, false, protocolVersion)` — do those two booleans set
   `hasSkylight=false` / `hasCeiling=false` on the client's dimension type? If `hasSkylight` is false the client
   will ignore sky light (expected), but block light 15 should still light the room.
3. Is chunk light known to work on 1.20.4 and 26.x with 1.2.0, or is this a regression we should test against
   `dev-build`?

## Notes

* Proxy is in offline mode, limbo login is handled by LimboAPI (`LoginLimboRegisterEvent` + `addOnJoinCallback`).
* `spawnPlayer` happens through `LoginLimboRegisterEvent.addOnJoinCallback(...)` → `limbo.spawnPlayer(player, handler)`.

---

## 跟进（提交后）

- 2026-12-13 提交 issue #285（标题 `[BUG] Chunk light is not applied by Java clients in limbo worlds (1.20.4 & 26.3), although the chunk snapshot carries it`）。
- `/velocity dump` 已在本机生成（`/server/velocity-dump-2026-12-13-16-06-33.json`，已确认不含域名/IP/token），
  但 `dump.velocitypowered.com` 从这台机器上传失败（连接不通），issue 里说明了可随时贴任意段落。
- 之后若上游回复/给出版本，回到本文件记录结论；修好后我们的代码**不需要改**（光照数据已正确）。

### 2026-12-13 根因定位（等不及上游，本地直接修）

维护者决定不再等上游，直接 clone `Elytrium/LimboAPI` 到本地定位 → **找到真凶**，并提交了两个 PR：

| PR | 内容 |
|---|---|
| [#286](https://github.com/Elytrium/LimboAPI/pull/286) | `fix: pair light masks with light section indices so limbo chunks are lit` |
| [#287](https://github.com/Elytrium/LimboAPI/pull/287) | `fix: restore LinkedTreeMap types so the plugin can start (Gson raw map cast)` |

**根因（不是世界数据，也不是 `setSkyLight` 的用法）**：`ChunkDataPacket.encode()` 把 **0-based 的区块掩码**
直接复用成 sky/block **光照掩码**：

```java
long[] mask = this.create117Mask();            // chunk 区块掩码，bit i = 世界第 i 段（0-based）
ProtocolTools.writeBitSet(buf, version, mask); // Skylight mask    ← 错
ProtocolTools.writeBitSet(buf, version, mask); // BlockLight mask  ← 错
ProtocolUtils.writeVarInt(buf, this.chunk.getLight().length);      // 18 个数组全写
```

而**光照段是 1-based**（index 0 = 世界下方那一段，这正是 `ChunkSnapshot#getLight()` 有 18 项、
`sections` 只有 16 项的原因）。于是每个光照数组整体**下移一段**：唯一非空段在 y=64..79 的区块，
光照被贴到 y=48..63，玩家脚下那段**完全没有光照数据** → 客户端整片黑，只剩发光方块可见。
另外无论掩码几位都写 18 个数组，数组与置位对不上。

**修法**：掩码按实际存在的光照段构造（1-based），每个置位**只写一个数组**，sky 在前、block 在后，均按 bit 升序。

**验证**（Velocity 4.3.1-45 / Java 25，1.20.4 与 26.3 客户端）：修前全黑、修后全亮（维护者目视确认）；
快照自检在修前修后都是 `18/18 sections, max sky=15, max block=15`，所以自检"正常"并不能证明包是对的。

**顺带挖出的第二个 bug**：`46ab1a3 Initial Minecraft 26.4 support` 把 `SimpleItemComponentManager` 里的
`LinkedTreeMap` 改成了 `LinkedHashMap`，Gson 对 raw Map 的嵌套值只会产生 `LinkedTreeMap` →
静态初始化 `ClassCastException`，**master/dev-build 根本起不来**（这才是之前 dev-build 崩溃的真因，
与 JDK 25 / Velocity ASM 读不了 major 69 无关）。PR #287 恢复原类型。

**生产临时方案**：上游发版前，proxy 里跑 `limboapi-1.2.0-lightfix.jar`
（官方 1.2.0 + 仅用 javac 重编译的 `ChunkDataPacket.class`）。上游出修复版后换官方 jar、删掉 lightfix，
**我们自己的插件代码无需改动**。

> 2026-12-19 复核：启动崩溃那项上游已在自己 dev-build 里修了（`de67779`），但 **#286 光照修复仍 OPEN**、
> 最新正式 Release 仍是 1.2.0 —— 继续等 #286，状态表见 [`limboapi.md`](limboapi.md)。

