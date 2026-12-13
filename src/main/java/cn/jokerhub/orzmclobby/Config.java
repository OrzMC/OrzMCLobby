package cn.jokerhub.orzmclobby;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Plugin configuration, stored as config.json next to the plugin's data directory.
 */
public final class Config {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** Master switch. */
    public boolean enabled = true;
    /** Server everyone is trying to reach. */
    public String targetServer = "paper";
    /**
     * 玩家落到的兜底服（Velocity `try` 的次选）。
     *
     * <p>默认空 = 没有兜底：只有非空时才启用「落兜底服 → 目标服起来自动回送」。
     * （历史默认值是已下线的 `hub`，删掉 config.json 会让 auto-return 对着一个不存在的服空转。）
     */
    public String fallbackServer = "";

    /** Move players that are stuck on the fallback server back to the target once it is up. */
    public boolean autoReturnEnabled = true;
    /** How often (ms) the fallback-server watcher checks the target. */
    public long autoReturnPollMs = 2000L;
    /** Verbose logging of the polling loop. */
    public boolean debug = false;

    /** Give up after this many hand-over attempts per session (prevents whitelist bounce loops). */
    public int autoReturnMaxAttempts = 3;

    /** Hold players in a LimboAPI virtual world while the target is offline (needs the limboapi plugin). */
    public boolean waitingRoomEnabled = true;
    /** Give up and disconnect after this many seconds in the waiting room. */
    public long waitingRoomMaxWaitSeconds = 900L;

    /**
     * 检测到目标服就绪后、真正把人送进去之前，先提醒一下（"准备进服"）。
     *
     * <p>这段时间玩家还能在大厅里走动/看清提示，然后才被送走。设为 0 = 立刻送走（1.0.2 的行为）。
     */
    public long handoverNoticeMs = 1500L;
    /** 交接前播放的音效（Minecraft 音效键）；空串 = 不放声音。 */
    public String handoverSound = "minecraft:block.note_block.bell";
    /** 音效音量（0–1，>1 会衰减更快）。 */
    public float handoverSoundVolume = 1.0f;
    /** 音效音高（0.5–2）。 */
    public float handoverSoundPitch = 1.0f;
    /** 交接前是否在屏幕中央弹一行提示（title/subtitle）。 */
    public boolean handoverTitle = true;

    /** Block palette / geometry of the tiny waiting room. */
    public String floorBlock = "minecraft:stone_bricks";
    public String wallBlock = "minecraft:stone_bricks";
    public String accentBlock = "minecraft:oak_planks";
    public String glassBlock = "minecraft:glass";
    public String lightBlock = "minecraft:sea_lantern";
    /**
     * 大厅半径（格）。墙体在 ±(r+1)，所以 r=16 得到 33×33 的内部空间、35×35 外形。
     *
     * <p>默认做成大厅而不是小房间：开门等待时可能同时进来很多人，房间太小会显得拥挤。
     */
    public int roomRadius = 16;
    /** 地面高度（第一层可站立方块的 Y）。 */
    public int roomBaseY = 64;
    /** 墙高（格）。底部 2 格实心、中间玻璃带、顶上一圈压顶。 */
    public int roomWallHeight = 7;

    public static Config load(Path dataDirectory, org.slf4j.Logger logger) {
        Path file = dataDirectory.resolve("config.json");
        try {
            Files.createDirectories(dataDirectory);
            if (!Files.exists(file)) {
                String json = GSON.toJson(new Config());
                Files.write(file, json.getBytes(StandardCharsets.UTF_8));
                logger.info("Wrote default config to {}", file);
                return GSON.fromJson(json, Config.class);
            }
            String json = Files.readString(file, StandardCharsets.UTF_8);
            Config loaded = GSON.fromJson(json, Config.class);
            return loaded == null ? new Config() : loaded;
        } catch (IOException | RuntimeException e) {
            logger.warn("Failed to read config.json ({}), using defaults.", e.toString());
            return new Config();
        }
    }
}
