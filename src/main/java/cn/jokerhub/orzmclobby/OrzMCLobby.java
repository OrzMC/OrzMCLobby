package cn.jokerhub.orzmclobby;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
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
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import net.elytrium.limboapi.api.Limbo;
import net.elytrium.limboapi.api.LimboFactory;
import net.elytrium.limboapi.api.event.LoginLimboRegisterEvent;
import net.elytrium.limboapi.api.player.GameMode;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.slf4j.Logger;

/**
 * Two related jobs:
 * 1. Waiting room: while the target server is offline, hold incoming players in a tiny in-memory
 *    room served by LimboAPI, then hand them over as soon as the target answers a ping.
 * 2. Auto return: players that already fell back to the fallback server are moved to the target
 *    once it becomes reachable.
 */
@Plugin(
        id = "orzmclobby",
        name = "OrzMC Lobby",
        version = "1.0.0",
        description = "Virtual waiting room + auto-return for the OrzMC network.",
        authors = {"OrzMC"},
        dependencies = {@Dependency(id = "limboapi", optional = true)}
)
public final class OrzMCLobby {

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDirectory;

    private Config config;
    private LimboFactory factory;
    private Limbo limbo;

    private final Set<UUID> held = ConcurrentHashMap.newKeySet();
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
        if (!config.enabled) {
            logger.info("OrzMC Lobby is disabled in config.json.");
            return;
        }
        if (config.waitingRoomEnabled) {
            initWaitingRoom();
        }
        boolean hasFallback = config.fallbackServer != null && !config.fallbackServer.isBlank();
        logger.info("OrzMC Lobby enabled: target={}, fallback={}, autoReturn={}, waitingRoom={}",
                config.targetServer, hasFallback ? config.fallbackServer : "none",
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
            this.factory = limboFactory;
            this.limbo = limboFactory.createLimbo(WaitingRoom.build(limboFactory, config))
                    .setName("OrzMC Waiting Room")
                    .setGameMode(GameMode.ADVENTURE)
                    // 客户端在等待屋里几乎不发包，读超时按“最长等待时间”给足，不能被 60s 踢掉
                    .setReadTimeout((int) Math.min(3_600_000L, Math.max(60L, config.waitingRoomMaxWaitSeconds) * 1000L))
                    .setViewDistance(4)
                    .setSimulationDistance(4);
            logger.info("Waiting room built ({}x{} interior).", config.roomRadius * 2 + 3, config.roomRadius * 2 + 3);
        } catch (Throwable t) {
            this.limbo = null;
            logger.error("Failed to build the waiting room, falling back to auto-return only.", t);
        }
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        if (autoReturnTask != null) {
            autoReturnTask.cancel();
            autoReturnTask = null;
        }
        if (limbo != null) {
            limbo.dispose();
            limbo = null;
        }
    }

    /** Fired by LimboAPI during login, before Velocity routes the player to a backend. */
    @Subscribe
    public void onLoginLimboRegister(LoginLimboRegisterEvent event) {
        if (config == null || limbo == null || !config.waitingRoomEnabled) {
            return;
        }
        Player player = event.getPlayer();
        RegisteredServer target = proxy.getServer(config.targetServer).orElse(null);
        if (config.debug) {
            logger.info("[debug] login event for {} (limbo={}, target={})",
                    player.getUsername(), limbo != null, target == null ? "MISSING" : config.targetServer);
        }
        if (target == null) {
            return;
        }
        if (isServerOnline(target)) {
            return;
        }
        logger.info("{} tried to join while {} is offline, holding in the waiting room.",
                player.getUsername(), config.targetServer);
        event.addOnJoinCallback(() -> {
            try {
                limbo.spawnPlayer(player, new WaitingSession(this, player, target));
            } catch (Throwable t) {
                logger.error("Failed to spawn {} into the waiting room.", player.getUsername(), t);
                player.disconnect(Component.text("大厅暂时不可用，请稍后再试。").color(NamedTextColor.RED));
            }
        });
    }

    /** 反射调用 EaglerXServer 的 API，避免对该插件产生硬依赖；插件不存在时返回 false。 */
    private boolean isEaglerClient(Player player) {
        try {
            Class<?> apiClass = Class.forName("net.lax1dude.eaglercraft.backend.server.api.velocity.EaglerXServerAPI");
            Object api = apiClass.getMethod("instance").invoke(null);
            if (api == null) {
                return false;
            }
            for (java.lang.reflect.Method m : api.getClass().getMethods()) {
                if (!"getEaglerPlayer".equals(m.getName()) || m.getParameterCount() != 1) {
                    continue;
                }
                if (!m.getParameterTypes()[0].isInstance(player)) {
                    continue;
                }
                return m.invoke(api, player) != null;
            }
        } catch (Throwable ignored) {
            // EaglerXServer 未安装或 API 变更：按普通客户端处理
        }
        return false;
    }

    @Subscribe
    public void onServerConnected(ServerConnectedEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        String name = event.getServer().getServerInfo().getName();
        connectedTo.put(id, name);
        // 成功落到目标服：清空计数/放弃标记，避免后续轮询重复发起连接
        if (config.targetServer.equalsIgnoreCase(name)) {
            attempts.remove(id);
            held.remove(id);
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
        held.remove(id);
        connectedTo.remove(id);
        attempts.remove(id);
        gaveUp.remove(id);
    }

    /**
     * "Is it listening?" check.
     *
     * <p>A plain DNS name lookup is not enough on this host: when a backend container is stopped,
     * Docker DNS forwards the name upstream to Clash, which answers with a fake-ip in
     * 198.18.0.0/15 and happily accepts every TCP connection. Those addresses are filtered out, and
     * what is left is probed with a real TCP connect.
     */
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

    /** Clash TUN fake-ip range: reserved addresses that accept every connection. */
    private static boolean isFakeIp(InetAddress address) {
        byte[] b = address.getAddress();
        if (b.length != 4) {
            return false;
        }
        int first = b[0] & 0xFF;
        int second = b[1] & 0xFF;
        return first == 198 && (second == 18 || second == 19);
    }

    void recordHeld(UUID uuid) {
        held.add(uuid);
    }

    void forgetHeld(UUID uuid) {
        held.remove(uuid);
    }
}
