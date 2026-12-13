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
