package cn.jokerhub.orzmclobby;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Plugin configuration, stored as config.json next to the plugin's data directory.
 *
 * <p>配置分三层，互相独立：
 * <ul>
 *   <li>等待屋（{@code waitingRoom*}）：目标服离线时把人兜住，与生命周期开关无关；</li>
 *   <li>目标服（{@code targets[]}）：每个目标一份「空闲休眠 / 按需唤醒」策略；</li>
 *   <li>并发（{@code concurrency}）：交接限速、唤醒重试退避、崩溃唤醒熔断。</li>
 * </ul>
 *
 * <p><b>兼容</b>：老配置只有 {@code targetServer}、没有 {@code targets} 时，等价于
 * “一个目标 + wake/sleep 都为 none”，即保持 1.1.x 的行为（只兜人、不启停）。
 */
public final class Config {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** Master switch. */
    public boolean enabled = true;

    /**
     * 旧字段：单目标服名。没有 {@code targets} 时用它派生一个目标（保持向后兼容）。
     *
     * <p>有 {@code targets} 时本字段只用来决定「登录时先按谁判定」（等价于 {@code targets[0]}）。
     */
    public String targetServer = "paper";

    /** Verbose logging of the polling loop. */
    public boolean debug = false;

    /** Hold players in a LimboAPI virtual world while the target is offline (needs the limboapi plugin). */
    public boolean waitingRoomEnabled = true;
    /** Give up and disconnect after this many seconds in the waiting room. */
    public long waitingRoomMaxWaitSeconds = 900L;

    /**
     * 检测到目标服就绪后、真正把人送进去之前，先提醒一下（"准备进服"）。
     *
     * <p>这段时间玩家还能在大厅里走动/看清提示，然后才被送走。设为 0 = 立刻送走。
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
     */
    public int roomRadius = 16;
    /** 地面高度（第一层可站立方块的 Y）。 */
    public int roomBaseY = 64;
    /** 墙高（格）。底部 2 格实心、中间玻璃带、顶上一圈压顶。 */
    public int roomWallHeight = 7;

    /** 每个目标服的启停策略；空 = 沿用 {@link #targetServer} 且不启停。 */
    public List<Target> targets = new ArrayList<>();

    /** 并发与限速。 */
    public Concurrency concurrency = new Concurrency();

    /** 单个目标服：空闲休眠 + 按需唤醒。 */
    public static final class Target {
        /** Velocity 里注册的服务名（velocity.toml 的 [servers] 键）。 */
        public String server = "";
        /** 等待屋/提示里显示的名字；空 = 用 server。 */
        public String label = "";
        /** 空闲休眠策略。 */
        public Idle idle = new Idle();
        /** 唤醒动作（有人要进服时调用）。 */
        public Action wake = new Action();
        /** 休眠动作（空载超时后调用）。 */
        public Action sleep = new Action();

        public String displayName() {
            return label == null || label.isBlank() ? server : label;
        }
    }

    /** 空闲休眠策略。 */
    public static final class Idle {
        /** false = 永不休眠（只保留唤醒）。 */
        public boolean enabled = true;
        /** 连续空载多少分钟后休眠。 */
        public int emptyMinutes = 5;
        /** 启动后至少运行多少分钟才允许休眠（防抖）。 */
        public int minUptimeMinutes = 10;
        /** 后端崩溃（非我们主动停服）时是否自动唤醒。 */
        public boolean crashWake = true;
    }

    /**
     * 一条「动作」定义。四种 mode，互相独立可组合（例如 sleep=rcon、wake=http）。
     */
    public static final class Action {
        /** none | http | command | rcon */
        public String mode = "none";
        /** 超时（毫秒）。 */
        public int timeoutMs = 5000;

        /** http：请求方法。 */
        public String method = "GET";
        /** http：URL，可用 {@code ${secret:NAME}} 引用凭据。 */
        public String url = "";
        /**
         * http：附加请求头（值同样支持 {@code ${secret:NAME}}）。
         *
         * <p>凭据优先放这里（{@code X-Api-Key} / {@code Authorization}），而不是查询串：
         * URL 更容易被贴进 issue 或日志，头部更安全。
         */
        public Map<String, String> headers = new LinkedHashMap<>();
        /** http：请求体（非空时按 UTF-8 发送，支持占位）。 */
        public String body = "";

        /** command：argv（不经过 shell，避免注入）。 */
        public List<String> argv = new ArrayList<>();

        /** rcon：要执行的命令。 */
        public String command = "stop";
        /** rcon：端口，0 = 25575（Minecraft 默认）。 */
        public int port = 25575;
        /** rcon：密码，用 {@code ${secret:NAME}} 引用。 */
        public String password = "";

        public boolean isNone() {
            return mode == null || mode.isBlank() || "none".equalsIgnoreCase(mode);
        }
    }

    /** 并发与限速。 */
    public static final class Concurrency {
        /** 每秒最多交接多少玩家（等待屋 + 切服合并计算）。 */
        public int handoverPerSecond = 2;
        /** 单个目标最多同时排队的切服玩家。 */
        public int maxPendingPerTarget = 60;
        /** 同一个玩家切服失败后最多重试几次（超过就放弃并提示）。 */
        public int switchMaxAttempts = 3;
        /** 唤醒失败后的重试间隔（秒）；数组长度即最多尝试次数。 */
        public List<Long> wakeBackoffSeconds = new ArrayList<>(List.of(20L, 40L, 80L));
        /** 唤醒请求超时后，先观察多久（秒）再判定失败，避免重复启动。 */
        public int wakeGraceSeconds = 30;
        /** 两次休眠之间至少间隔多少秒（防抖）。 */
        public int sleepCooldownSeconds = 60;
        /** 崩溃唤醒熔断窗口（秒）。 */
        public int crashWakeWindowSeconds = 300;
        /** 熔断窗口内最多自动唤醒几次。 */
        public int crashWakeMaxPerWindow = 2;
        /** 主循环周期（毫秒）。 */
        public int tickMs = 250;
        /** 每个目标的 ping 间隔（毫秒）。 */
        public int pingIntervalMs = 2000;
    }

    public static final String FILE_NAME = "config.yml";
    private static final String LEGACY_JSON = "config.json";
    private static final String TEMPLATE = "/config.yml";

    /**
     * 读配置。三种情况：
     * <ol>
     *   <li>有 {@code config.yml} → 直接读；</li>
     *   <li>只有旧的 {@code config.json} → <b>自动迁移</b>成 YAML（旧文件保留，日志提示可删）；</li>
     *   <li>都没有 → 写出<b>带注释的模板</b>（打包在 jar 里），用户照着改即可。</li>
     * </ol>
     */
    /** 无日志重载（单测用；生产走 {@link #load(Path, org.slf4j.Logger)}）。 */
    public static Config load(Path dataDirectory) {
        return load(dataDirectory, null);
    }

    public static Config load(Path dataDirectory, org.slf4j.Logger logger) {
        Path file = dataDirectory.resolve(FILE_NAME);
        Path legacy = dataDirectory.resolve(LEGACY_JSON);
        try {
            Files.createDirectories(dataDirectory);
            if (!Files.exists(file) && Files.exists(legacy)) {
                Config migrated = readJson(legacy, logger);
                YamlFile.writeMap(file, toMap(migrated));
                if (logger != null) {
                    logger.warn("已把 {} 迁移为 {}（旧文件保留，确认无误后可删除；注释需手动补回）",
                            LEGACY_JSON, FILE_NAME);
                }
                return migrated;
            }
            if (!Files.exists(file)) {
                if (!YamlFile.copyResource(TEMPLATE, file)) {
                    YamlFile.writeMap(file, toMap(new Config()));
                }
                if (logger != null) {
                    logger.info("已生成带注释的默认配置 {}", file);
                }
            }
            return parse(file, logger);
        } catch (IOException | RuntimeException e) {
            if (logger != null) {
                logger.warn("读取 {} 失败（{}），使用内置默认值。", file.getFileName(), e.toString());
            }
            return normalize(new Config(), logger);
        }
    }

    private static Config parse(Path file, org.slf4j.Logger logger) throws IOException {
        Map<String, Object> map = YamlFile.readMap(file);
        warnUnknownKeys(map, logger);
        // YAML → Map → JSON → Gson：默认值与校验只有一份实现，不因格式分叉
        String json = GSON.toJson(map);
        Config loaded = GSON.fromJson(json, Config.class);
        return normalize(loaded == null ? new Config() : loaded, logger);
    }

    private static Config readJson(Path file, org.slf4j.Logger logger) throws IOException {
        String json = Files.readString(file, StandardCharsets.UTF_8);
        Config loaded = GSON.fromJson(json, Config.class);
        return normalize(loaded == null ? new Config() : loaded, logger);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> toMap(Config cfg) {
        Map<String, Object> map = GSON.fromJson(GSON.toJson(cfg), Map.class);
        // Gson 反序列化成弱类型 Map 时所有数字都是 Double；写 YAML 前把整数值还原成整数，
        // 否则迁移出来的文件是 `waitingRoomMaxWaitSeconds: 900.0` 这种别扭写法。
        return (Map<String, Object>) normalizeNumbers(map);
    }

    private static Object normalizeNumbers(Object value) {
        if (value instanceof Double d) {
            if (d == Math.rint(d) && Math.abs(d) < 1e15) {
                return d.longValue();
            }
            return d;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((k, v) -> out.put(String.valueOf(k), normalizeNumbers(v)));
            return out;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>();
            list.forEach(v -> out.add(normalizeNumbers(v)));
            return out;
        }
        return value;
    }

    /** 1.5.0 删除的配置项：给出"已移除"的明确提示，而不是笼统的"未知键"。 */
    private static final Map<String, String> REMOVED_KEYS = Map.of(
            "fallbackServer", "常驻大厅/自动回送已移除：等待屋是唯一的兜底（1.5.0）",
            "autoReturnEnabled", "常驻大厅/自动回送已移除：等待屋是唯一的兜底（1.5.0）",
            "autoReturnPollMs", "常驻大厅/自动回送已移除：等待屋是唯一的兜底（1.5.0）",
            "autoReturnMaxAttempts", "常驻大厅/自动回送已移除：等待屋是唯一的兜底（1.5.0）");

    /** 拼错的键不会生效也不会报错——这里把不认识的键名指出来。 */
    private static void warnUnknownKeys(Map<String, Object> map, org.slf4j.Logger logger) {
        if (logger == null) {
            return;
        }
        Set<String> known = fieldNames(Config.class);
        for (String key : map.keySet()) {
            if (known.contains(key)) {
                continue;
            }
            String removed = REMOVED_KEYS.get(key);
            if (removed != null) {
                logger.warn("config.yml 的 '{}' 已移除：{}", key, removed);
            } else {
                logger.warn("config.yml 里有未知键 '{}'（拼写错误？）", key);
            }
        }
        Object targets = map.get("targets");
        if (targets instanceof List<?> list) {
            Set<String> targetKeys = fieldNames(Target.class);
            for (Object element : list) {
                if (element instanceof Map<?, ?> entry) {
                    for (Object key : entry.keySet()) {
                        if (!targetKeys.contains(String.valueOf(key))) {
                            logger.warn("config.yml 的 targets[] 里有未知键 '{}'（拼写错误？）", key);
                        }
                    }
                }
            }
        }
    }

    private static Set<String> fieldNames(Class<?> type) {
        Set<String> names = new HashSet<>();
        for (java.lang.reflect.Field f : type.getDeclaredFields()) {
            if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                names.add(f.getName());
            }
        }
        return names;
    }

    /** 补默认值、兼容旧配置、校验非法项（非法项降级为 none 并 warn）。 */
    private static Config normalize(Config cfg, org.slf4j.Logger logger) {
        if (cfg.concurrency == null) {
            cfg.concurrency = new Concurrency();
        }
        Concurrency c = cfg.concurrency;
        c.handoverPerSecond = Math.max(1, c.handoverPerSecond);
        c.maxPendingPerTarget = Math.max(1, c.maxPendingPerTarget);
        c.switchMaxAttempts = Math.max(1, c.switchMaxAttempts);
        c.wakeGraceSeconds = Math.max(0, c.wakeGraceSeconds);
        c.sleepCooldownSeconds = Math.max(0, c.sleepCooldownSeconds);
        c.crashWakeWindowSeconds = Math.max(0, c.crashWakeWindowSeconds);
        c.crashWakeMaxPerWindow = Math.max(0, c.crashWakeMaxPerWindow);
        c.tickMs = Math.max(100, c.tickMs);
        c.pingIntervalMs = Math.max(500, c.pingIntervalMs);
        if (c.wakeBackoffSeconds == null || c.wakeBackoffSeconds.isEmpty()) {
            c.wakeBackoffSeconds = new ArrayList<>(List.of(20L, 40L, 80L));
        }

        if (cfg.targets == null) {
            cfg.targets = new ArrayList<>();
        }
        if (cfg.targets.isEmpty() && cfg.targetServer != null && !cfg.targetServer.isBlank()) {
            // 旧配置：只兜人、不启停
            Target legacy = new Target();
            legacy.server = cfg.targetServer;
            cfg.targets.add(legacy);
        }

        for (Target t : cfg.targets) {
            if (t.idle == null) {
                t.idle = new Idle();
            }
            t.idle.emptyMinutes = Math.max(1, t.idle.emptyMinutes);
            t.idle.minUptimeMinutes = Math.max(0, t.idle.minUptimeMinutes);
            if (t.wake == null) {
                t.wake = new Action();
            }
            if (t.sleep == null) {
                t.sleep = new Action();
            }
            validate(t.server, "wake", t.wake, logger);
            validate(t.server, "sleep", t.sleep, logger);
        }
        return cfg;
    }

    private static void validate(String server, String kind, Action a, org.slf4j.Logger logger) {
        if (a.isNone()) {
            return;
        }
        String mode = a.mode.toLowerCase(java.util.Locale.ROOT);
        a.mode = mode;
        switch (mode) {
            case "http" -> {
                if (a.url == null || a.url.isBlank()) {
                    logger.warn("{}.{}: mode=http 但 url 为空，已降级为 none", server, kind);
                    a.mode = "none";
                }
            }
            case "command" -> {
                if (a.argv == null || a.argv.isEmpty()) {
                    logger.warn("{}.{}: mode=command 但 argv 为空，已降级为 none", server, kind);
                    a.mode = "none";
                }
            }
            case "rcon" -> {
                if (a.port <= 0) {
                    a.port = 25575;
                }
                if (a.command == null || a.command.isBlank()) {
                    a.command = "stop";
                }
            }
            default -> {
                logger.warn("{}.{}: 未知 mode='{}'，已降级为 none", server, kind, a.mode);
                a.mode = "none";
            }
        }
    }
}
