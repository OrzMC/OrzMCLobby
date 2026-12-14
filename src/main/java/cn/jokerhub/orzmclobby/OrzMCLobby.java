package cn.jokerhub.orzmclobby;

import cn.jokerhub.orzmclobby.lifecycle.CommandAction;
import cn.jokerhub.orzmclobby.lifecycle.HttpAction;
import cn.jokerhub.orzmclobby.lifecycle.LifecycleAction;
import cn.jokerhub.orzmclobby.lifecycle.NoneAction;
import cn.jokerhub.orzmclobby.lifecycle.RconAction;
import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import net.elytrium.limboapi.api.Limbo;
import net.elytrium.limboapi.api.LimboFactory;
import net.elytrium.limboapi.api.chunk.VirtualWorld;
import net.elytrium.limboapi.api.event.LoginLimboRegisterEvent;
import net.elytrium.limboapi.api.player.GameMode;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.slf4j.Logger;

/**
 * Three related jobs:
 * 1. Waiting room: while the target server is offline, hold incoming players in a tiny in-memory
 *    room served by LimboAPI, then hand them over as soon as the target answers a ping.
 * 2. Lifecycle: 每个目标服可以「空载自动休眠 / 有人要进就唤醒」，动作通过可插拔出口
 *    （http / command / rcon / none）执行 —— 插件本身不认识面板、docker 或 systemd。
 * 3. Auto return: players that already fell back to the fallback server are moved to the target
 *    once it becomes reachable.
 */
@Plugin(
        id = "orzmclobby",
        name = "OrzMC Lobby",
        version = "1.4.2",
        description = "Virtual waiting room + on-demand server lifecycle for the OrzMC network.",
        authors = {"OrzMC"},
        dependencies = {@Dependency(id = "limboapi", optional = true)}
)
public final class OrzMCLobby {

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDirectory;

    private Config config;
    private Secrets secrets = null;
    private Limbo limbo;
    private LifecycleWatchdog watchdog;
    private boolean commandsRegistered;

    private final Map<String, TargetRuntime> targets = new LinkedHashMap<>();
    private final List<TargetRuntime> targetList = new ArrayList<>();
    private TargetRuntime defaultTarget;

    private final Set<UUID> gaveUp = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Integer> attempts = new ConcurrentHashMap<>();
    private final Map<UUID, String> connectedTo = new ConcurrentHashMap<>();
    private ScheduledTask autoReturnTask;

    @Inject
    public OrzMCLobby(ProxyServer proxy, Logger logger, @DataDirectory Path dataDirectory) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    public ProxyServer getProxy() {
        return proxy;
    }

    public Logger getLogger() {
        return logger;
    }

    public Config getConfig() {
        return config;
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        this.config = Config.load(dataDirectory, logger);
        this.secrets = Secrets.load(dataDirectory, logger);
        if (!config.enabled) {
            logger.info("OrzMC Lobby is disabled in config.json.");
            return;
        }
        if (config.waitingRoomEnabled) {
            initWaitingRoom();
        }
        initTargets();
        registerCommands();

        boolean hasFallback = config.fallbackServer != null && !config.fallbackServer.isBlank();
        logger.info("OrzMC Lobby enabled: targets=[{}], fallback={}, autoReturn={}, waitingRoom={}",
                String.join(", ", targets.keySet()), hasFallback ? config.fallbackServer : "none",
                config.autoReturnEnabled && hasFallback, limbo != null);
        if (config.autoReturnEnabled && hasFallback) {
            startAutoReturn();
        }
    }

    private void initWaitingRoom() {
        Object instance = proxy.getPluginManager().getPlugin("limboapi")
                .flatMap(PluginContainer::getInstance)
                .orElse(null);
        if (!(instance instanceof LimboFactory limboFactory)) {
            logger.warn("limboapi plugin not found: waiting room disabled (auto-return still works).");
            return;
        }
        try {
            VirtualWorld world = WaitingRoom.build(limboFactory, config);
            this.limbo = limboFactory.createLimbo(world)
                    .setName("OrzMC Waiting Room")
                    .setGameMode(GameMode.ADVENTURE)
                    // 固定白天：虚拟世界不设时间时客户端可能按"夜间"算日照系数，
                    // 天空光 15 会被乘成 0（整屋发黑）。1000 ticks = 上午。
                    .setWorldTime(1000L)
                    // 客户端在等待屋里几乎不发包，读超时按“最长等待时间”给足，不能被 60s 踢掉
                    .setReadTimeout((int) Math.min(3_600_000L, Math.max(60L, config.waitingRoomMaxWaitSeconds) * 1000L))
                    .setViewDistance(4)
                    .setSimulationDistance(4);
            logger.info("Waiting hall built: {}", WaitingRoom.describe(config));
            logger.info("Waiting hall lighting: {} chunk(s), touched {}, {}", world.getChunks().size(),
                    WaitingRoom.lastLightTouches(), WaitingRoom.lightReport(world));
        } catch (Throwable t) {
            this.limbo = null;
            logger.error("Failed to build the waiting room, falling back to auto-return only.", t);
        }
    }

    /** 建目标运行态：每个目标一份状态机 / ping 缓存 / 队列；动作出口按配置装配。 */
    private void initTargets() {
        long now = System.currentTimeMillis();
        List<Config.Target> configured = config.targets;
        List<TargetRuntime> built = new ArrayList<>();
        // 先建看门狗（拿动作线程池 + 注册表），再建运行态（运行态需要它提交动作）
        LifecycleWatchdog wd = new LifecycleWatchdog(this);
        for (Config.Target t : configured) {
            if (t.server == null || t.server.isBlank()) {
                continue;
            }
            RegisteredServer server = proxy.getServer(t.server).orElse(null);
            if (server == null) {
                logger.warn("target '{}' 不在 velocity.toml 的 [servers] 里，跳过其启停策略", t.server);
                continue;
            }
            LifecycleAction wake = action(t.server, "wake", t.wake, server);
            LifecycleAction sleep = action(t.server, "sleep", t.sleep, server);
            TargetRuntime rt = new TargetRuntime(this, t, config.concurrency, server, wake, sleep, wd.actions(), now);
            built.add(rt);
            wd.register(rt);
            targets.put(t.server.toLowerCase(java.util.Locale.ROOT), rt);
            logger.info("target '{}': wake={} sleep={} idle={}min minUptime={}min crashWake={}",
                    t.server, wake.describe(), sleep.describe(), t.idle.emptyMinutes,
                    t.idle.minUptimeMinutes, t.idle.crashWake);
        }
        this.targetList.clear();
        this.targetList.addAll(built);
        this.defaultTarget = built.isEmpty() ? null : built.get(0);
        if (!built.isEmpty()) {
            this.watchdog = wd;
            wd.start();
        } else {
            wd.stop();
        }
    }

    private LifecycleAction action(String server, String kind, Config.Action spec, RegisteredServer registered) {
        if (spec == null || spec.isNone()) {
            return NoneAction.INSTANCE;
        }
        switch (spec.mode) {
            case "http" -> {
                List<String> raws = new ArrayList<>();
                raws.add(spec.url);
                raws.addAll(spec.headers.values());
                raws.add(spec.body);
                if (!secretsReady(server, kind, raws)) {
                    return NoneAction.INSTANCE;
                }
                sniffPlaintext(server, kind, spec.url);
                java.util.Map<String, String> headers = new java.util.LinkedHashMap<>();
                spec.headers.forEach((k, v) -> headers.put(k, Env.expand(v, secrets)));
                return new HttpAction(spec.method, Env.expand(spec.url, secrets),
                        headers, Env.expand(spec.body, secrets), spec.timeoutMs);
            }
            case "command" -> {
                if (!secretsReady(server, kind, spec.argv)) {
                    return NoneAction.INSTANCE;
                }
                List<String> argv = new ArrayList<>();
                for (String part : spec.argv) {
                    sniffPlaintext(server, kind, part);
                    argv.add(Env.expand(part, secrets));
                }
                return new CommandAction(argv, spec.timeoutMs);
            }
            case "rcon" -> {
                if (!secretsReady(server, kind, List.of(spec.password))) {
                    return NoneAction.INSTANCE;
                }
                String host = registered.getServerInfo().getAddress().getHostString();
                String password = Env.expand(spec.password, secrets);
                return new RconAction(host, spec.port, password, spec.command, spec.timeoutMs);
            }
            default -> {
                return NoneAction.INSTANCE;
            }
        }
    }

    /**
     * 凭据齐不齐。缺了就<b>禁用该方向</b>（fail-closed），而不是带着空串去认证 ——
     * 否则表现是"面板 403"，用户根本看不出是配置问题。
     */
    private boolean secretsReady(String server, String kind, List<String> raws) {
        List<String> missing = new ArrayList<>();
        for (String raw : raws) {
            for (String name : Env.findMissing(raw, secrets)) {
                if (!missing.contains(name)) {
                    missing.add(name);
                }
            }
        }
        if (missing.isEmpty()) {
            return true;
        }
        logger.error("[{}.{}] 缺少密钥 {}：请写入 {}（键名就是占位里的名字），该方向已禁用",
                server, kind, String.join(", ", missing), secrets.file());
        return false;
    }

    /** 明文密钥嗅探：URL/argv 里直接写了 key 就提醒（配置文件常被贴进 issue）。 */
    private void sniffPlaintext(String server, String kind, String raw) {
        if (Env.looksLikePlaintextSecret(raw)) {
            logger.warn("[{}.{}] 检测到疑似明文密钥（{}）。建议改成 ${{secret:名字}} 并从 {} 取值："
                            + "配置文件一旦被贴出来就会泄露",
                    server, kind, Env.redact(raw), secrets.file());
        }
    }

    // ---------------------------------------------------------------- 命令（status / reload）

    private void registerCommands() {
        if (commandsRegistered) {
            return;
        }
        try {
            var meta = proxy.getCommandManager().metaBuilder("orzmclobby")
                    .aliases("oml")
                    .plugin(this)
                    .build();
            proxy.getCommandManager().register(meta, new LobbyCommand(this));
            commandsRegistered = true;
            logger.info("/orzmclobby status|reload 已注册（权限 orzmclobby.admin）");
        } catch (Throwable t) {
            logger.warn("注册 /orzmclobby 命令失败（不影响启停功能）：{}", t.toString());
        }
    }

    /** 每个目标一行：状态机阶段、在线人数、等待/切服队列、出口描述。 */
    public net.kyori.adventure.text.Component statusReport() {
        var line = net.kyori.adventure.text.Component.text()
                .append(net.kyori.adventure.text.Component.text("OrzMC Lobby ")
                        .color(net.kyori.adventure.text.format.NamedTextColor.WHITE))
                .append(net.kyori.adventure.text.Component.text("secrets=" + secrets.size())
                        .color(net.kyori.adventure.text.format.NamedTextColor.GRAY))
                .append(net.kyori.adventure.text.Component.newline());
        if (targetList.isEmpty()) {
            return line.append(net.kyori.adventure.text.Component.text("（没有启用启停的目标）")
                    .color(net.kyori.adventure.text.format.NamedTextColor.GRAY)).build();
        }
        for (TargetRuntime rt : targetList) {
            line.append(net.kyori.adventure.text.Component.text(rt.config().server + ": ")
                            .color(net.kyori.adventure.text.format.NamedTextColor.AQUA))
                    .append(net.kyori.adventure.text.Component.text(rt.statusLine())
                            .color(net.kyori.adventure.text.format.NamedTextColor.WHITE))
                    .append(net.kyori.adventure.text.Component.newline());
        }
        return line.build();
    }

    /**
     * 重新读取 config.json 与 secrets.json（等待室的几何改动仍需重启代理）。
     *
     * <p>正在等待的玩家会被「迁移」到新的目标运行态，不会因为 reload 掉进黑洞。
     */
    public String reload() {
        try {
            Config fresh = Config.load(dataDirectory, logger);
            Secrets freshSecrets = Secrets.load(dataDirectory, logger);
            List<TargetRuntime> old = new ArrayList<>(targetList);
            if (watchdog != null) {
                watchdog.stop();
                watchdog = null;
            }
            this.secrets = freshSecrets;
            this.config = fresh;
            this.targets.clear();
            this.initTargets();

            int moved = 0;
            int dropped = 0;
            for (TargetRuntime prev : old) {
                TargetRuntime next = runtime(prev.config().server);
                for (WaitingSession session : prev.waitingSessions()) {
                    if (next != null) {
                        next.adopt(session);
                        moved++;
                    } else {
                        session.timeout();
                        dropped++;
                    }
                }
            }
            String result = "已重载：targets=[" + String.join(", ", targets.keySet())
                    + "] secrets=" + freshSecrets.size();
            if (moved > 0 || dropped > 0) {
                result += "，迁移等待中玩家 " + moved + (dropped > 0 ? "（" + dropped + " 个目标已移除）" : "");
            }
            logger.info(result);
            return result;
        } catch (Throwable t) {
            logger.error("reload 失败", t);
            return "reload 失败：" + t;
        }
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        if (autoReturnTask != null) {
            autoReturnTask.cancel();
            autoReturnTask = null;
        }
        if (watchdog != null) {
            watchdog.stop();
            watchdog = null;
        }
        if (limbo != null) {
            limbo.dispose();
            limbo = null;
        }
    }

    // ---------------------------------------------------------------- 展示用查询

    public String displayName(String server) {
        TargetRuntime rt = runtime(server);
        return rt == null ? server : rt.config().displayName();
    }

    /** 等待屋文案里的阶段说明。 */
    public String phaseLabel(String server) {
        TargetRuntime rt = runtime(server);
        if (rt == null) {
            return "上线";
        }
        return switch (rt.phase()) {
            case STARTING -> "启动中";
            case DRAINING -> "重启中";
            case SLEEPING -> "上线";
            case AWAKE -> "准备就绪";
        };
    }

    public void notifyHandoverSound(Player player) {
        String key = config.handoverSound;
        if (key == null || key.isBlank()) {
            return;
        }
        try {
            player.playSound(Sound.sound(
                    Key.key(key),
                    Sound.Source.MASTER,
                    Math.max(0.0f, config.handoverSoundVolume),
                    Math.max(0.1f, config.handoverSoundPitch)));
        } catch (RuntimeException e) {
            logger.warn("invalid handoverSound '{}': {}", key, e.toString());
        }
    }

    private TargetRuntime runtime(String server) {
        return server == null ? null : targets.get(server.toLowerCase(java.util.Locale.ROOT));
    }

    // ---------------------------------------------------------------- 事件

    /** Fired by LimboAPI during login, before Velocity routes the player to a backend. */
    @Subscribe
    public void onLoginLimboRegister(LoginLimboRegisterEvent event) {
        if (config == null || limbo == null || !config.waitingRoomEnabled || defaultTarget == null) {
            return;
        }
        Player player = event.getPlayer();
        TargetRuntime rt = defaultTarget;
        if (config.debug) {
            logger.info("[debug] login event for {} (target={})", player.getUsername(), rt.config().server);
        }
        // 登录时做一次同步 ping：错过它的代价是玩家被送进还没加载完的后端（卡"连接中"30 秒）
        if (rt.pingBlocking(1500L)) {
            return;
        }
        logger.info("{} tried to join while {} is offline, holding in the waiting room.",
                player.getUsername(), rt.config().server);
        event.addOnJoinCallback(() -> {
            try {
                WaitingSession session = new WaitingSession(this, player, rt.server());
                rt.addWaiting(session);
                limbo.spawnPlayer(player, session);
            } catch (Throwable t) {
                logger.error("Failed to spawn {} into the waiting room.", player.getUsername(), t);
                player.disconnect(Component.text("大厅暂时不可用，请稍后再试。").color(NamedTextColor.RED));
            }
        });
    }

    /**
     * 在线切服：目标服睡着就先拦住，让玩家留在原服，同时后台唤醒。
     *
     * <p>只在「玩家已经在某个后端里」时生效；登录时的首次连接走 {@link #onLoginLimboRegister}，
     * 两条路径不能互相打架（否则玩家会既没进等待屋、也没连上任何一个服）。
     */
    @Subscribe
    public void onServerPreConnect(ServerPreConnectEvent event) {
        Player player = event.getPlayer();
        if (player.getCurrentServer().isEmpty()) {
            return;
        }
        TargetRuntime rt = runtime(event.getOriginalServer().getServerInfo().getName());
        if (rt == null || !rt.wakeEnabled()) {
            return;
        }
        if (rt.isOnlineCached()) {
            return;
        }
        // 缓存可能落后 2 秒；切服是玩家主动的一次性动作，允许同步确认一次
        if (rt.pingBlocking(1200L)) {
            return;
        }
        event.setResult(ServerPreConnectEvent.ServerResult.denied());
        String name = rt.config().displayName();
        player.sendActionBar(Component.text("正在唤醒 " + name + "（约 1–2 分钟），就绪后自动送你过去；你先留在 "
                + displayName(player.getCurrentServer().map(c -> c.getServerInfo().getName()).orElse(""))
                + " 继续玩").color(NamedTextColor.YELLOW));
        logger.info("{} 想切到 {}，但它处于休眠：已拦下并请求唤醒", player.getUsername(), name);
        rt.requestSwitch(player);
    }

    /**
     * 后端崩溃/被外部停掉时的兜底。
     *
     * <p><b>这里不能「把玩家兜进等待屋」</b>：Velocity 的语义是
     * {@code KickedFromServerEvent.Notify} 在「被当前后端踢掉」时会直接
     * {@code disconnect(消息)}（见 v4.3.1 {@code ConnectedPlayer.handleKickEvent}），
     * 只有「切服途中的 kick」才会保留连接。后端没了，代理只能断开或转到另一个已注册后端，
     * 所以这里改为：<b>立刻请求唤醒</b> + 给一句能照着做的断开提示。
     *
     * <p>玩家重新连接时会走登录路径：目标服若还没起来 → 等待屋 → 就绪后自动送入。
     */
    @Subscribe
    public void onKicked(KickedFromServerEvent event) {
        TargetRuntime rt = runtime(event.getServer().getServerInfo().getName());
        if (rt == null) {
            return;
        }
        rt.noteCrash();
        if (!rt.wakeEnabled()) {
            return;
        }
        String name = rt.config().displayName();
        if (event.kickedDuringServerConnect()) {
            // 切服途中被踢：Velocity 会保留连接（Notify 走 sendMessage 分支），
            // 玩家仍在代理上，稍后重试即可，不要断开他。
            event.setResult(KickedFromServerEvent.Notify.create(Component.text()
                    .append(Component.text(name + " 还在启动，正在重试…\n").color(NamedTextColor.YELLOW))
                    .build()));
        } else {
            // 被当前后端踢掉：Velocity 无法保住连接（Notify 在这里等于 disconnect）。
            // 如果配了常驻 fallback 服（例如 NanoLimbo），就**重定向**过去，玩家不掉线；
            // 否则显式断开并给出可照着做的提示，重连会走等待屋路径。
            RegisteredServer fallback = config != null && config.fallbackServer != null
                    && !config.fallbackServer.isBlank()
                    ? proxy.getServer(config.fallbackServer).orElse(null)
                    : null;
            if (fallback != null && !fallback.getServerInfo().getName()
                    .equalsIgnoreCase(event.getServer().getServerInfo().getName())) {
                event.setResult(KickedFromServerEvent.RedirectPlayer.create(fallback, Component.text()
                        .append(Component.text(name + " 掉线了，正在自动重启。\n").color(NamedTextColor.YELLOW))
                        .append(Component.text("先送你到 " + config.fallbackServer + "，服务器起来后自动回去。")
                                .color(NamedTextColor.GRAY))
                        .build()));
            } else {
                event.setResult(KickedFromServerEvent.DisconnectPlayer.create(Component.text()
                        .append(Component.text(name + " 掉线了，正在自动重启。\n").color(NamedTextColor.YELLOW))
                        .append(Component.text("请重新连接：你会先进入等待厅，服务器起来后自动送你进去。")
                                .color(NamedTextColor.GRAY))
                        .build()));
            }
        }
        if (config != null && config.debug) {
            logger.info("[debug] {} kicked from {} (duringConnect={}), wake requested",
                    event.getPlayer().getUsername(), name, event.kickedDuringServerConnect());
        }
    }

    @Subscribe
    public void onServerConnected(ServerConnectedEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        String name = event.getServer().getServerInfo().getName();
        connectedTo.put(id, name);
        // 成功落到目标服：清空计数/放弃标记，避免后续轮询重复发起连接
        TargetRuntime rt = runtime(name);
        if (rt != null) {
            attempts.remove(id);
            gaveUp.remove(id);
        }
        if (config.targetServer != null && config.targetServer.equalsIgnoreCase(name)) {
            attempts.remove(id);
            gaveUp.remove(id);
        }
    }

    /** One tiny loop for the whole proxy instead of a task per player. */
    private void startAutoReturn() {
        long poll = Math.max(500L, config.autoReturnPollMs);
        this.autoReturnTask = proxy.getScheduler()
                .buildTask(this, this::pollAutoReturn)
                .repeat(poll, TimeUnit.MILLISECONDS)
                .schedule();
        logger.info("Auto-return armed: players on {} move to {} once it answers.",
                config.fallbackServer, config.targetServer);
    }

    private void pollAutoReturn() {
        if (config.fallbackServer == null || config.fallbackServer.isBlank()) {
            return;
        }
        try {
            RegisteredServer target = proxy.getServer(config.targetServer).orElse(null);
            if (target == null) {
                return;
            }
            Boolean online = null;
            int seen = 0;
            for (Player player : proxy.getAllPlayers()) {
                UUID id = player.getUniqueId();
                String current = player.getCurrentServer()
                        .map(connection -> connection.getServerInfo().getName())
                        .orElseGet(() -> connectedTo.getOrDefault(id, ""));
                seen++;
                if (config.debug) {
                    logger.info("[debug] auto-return sees {} on '{}'", player.getUsername(), current);
                }
                if (!current.equals(config.fallbackServer)) {
                    attempts.remove(id);
                    gaveUp.remove(id);
                    continue;
                }
                if (gaveUp.contains(id)) {
                    continue;
                }
                if (online == null) {
                    online = isServerOnline(target);
                }
                if (!online) {
                    // 玩家已经在 fallback 上等：这就是「有人要进」，把唤醒请求交给运行态
                    // （它负责去重、退避、限速交接）。没有配生命周期时保持旧行为。
                    TargetRuntime rt = runtime(config.targetServer);
                    if (rt != null && rt.wakeEnabled()) {
                        rt.requestSwitch(player);
                    }
                    return;
                }
                int max = Math.max(1, config.autoReturnMaxAttempts);
                int tries = attempts.merge(id, 1, Integer::sum);
                if (tries > max) {
                    gaveUp.add(id);
                    logger.info("Giving up auto-return for {} after {} attempts.", player.getUsername(), max);
                    continue;
                }
                logger.info("{} is back online, moving {} out of {} (attempt {}).",
                        config.targetServer, player.getUsername(), config.fallbackServer, tries);
                player.sendActionBar(Component.text("服务器已就绪，正在进入…").color(NamedTextColor.GREEN));
                notifyHandoverSound(player);
                player.createConnectionRequest(target).connect();
            }
            if (config.debug) {
                logger.info("[debug] auto-return poll done, {} player(s) seen", seen);
            }
        } catch (Throwable t) {
            logger.warn("auto-return poll failed: {}", t.toString());
        }
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        connectedTo.remove(id);
        attempts.remove(id);
        gaveUp.remove(id);
        for (TargetRuntime rt : targetList) {
            rt.removePlayer(event.getPlayer());
        }
    }

    /**
     * 判断目标服是否“真正可以进人”。
     *
     * <p>这里必须用协议层的状态查询（status ping），不能用 TCP 连通性：容器/端口在服务端还在加载插件时
     * 就已经监听，TCP 探测会提前返回 true，玩家被送进去后卡在“连接中”界面直到 30 秒超时。
     * 状态查询只有在服务端完成启动（日志里的 Done）之后才会应答——实测与 Done 时间误差 1 秒以内。
     */
    public boolean isServerOnline(RegisteredServer server) {
        if (server == null) {
            return false;
        }
        try {
            server.ping().get(1500L, java.util.concurrent.TimeUnit.MILLISECONDS);
            return true;
        } catch (Throwable t) {
            if (config != null && config.debug) {
                logger.info("[debug] {} not ready yet: {}", server.getServerInfo().getName(), t.toString());
            }
            return false;
        }
    }
}
