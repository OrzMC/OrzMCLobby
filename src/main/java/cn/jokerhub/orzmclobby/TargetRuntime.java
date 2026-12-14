package cn.jokerhub.orzmclobby;

import cn.jokerhub.orzmclobby.lifecycle.LifecycleAction;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerPing;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 一个目标服的运行态：状态机 + ping 缓存 + 等待队列 + 交接限速。
 *
 * <p><b>线程约定</b>（很重要）：
 * <ul>
 *   <li>事件线程（登录/连接/断开）只把动作丢进 {@link #inbox}，不直接改内部状态；</li>
 *   <li>内部状态（{@code waiting} / {@code pending} / 状态机）<b>只有 tick 线程</b>能改；</li>
 *   <li>ping 结果由 netty 线线程写 {@code volatile} 字段，tick 线程只读；</li>
 *   <li>启停动作在独立单线程池执行，结果再丢回 {@link #inbox}。</li>
 * </ul>
 * 这样并发正确性由「只有一条线程改状态」保证，不需要任何锁。
 */
public final class TargetRuntime {

    private final OrzMCLobby plugin;
    private final Config.Target cfg;
    private final Config.Concurrency concurrency;
    private final RegisteredServer server;
    private final LifecycleAction wakeAction;
    private final LifecycleAction sleepAction;
    private final TargetStateMachine machine;
    private final ExecutorService actions;

    private final Queue<Runnable> inbox = new ConcurrentLinkedQueue<>();
    /** 等待屋里的玩家（tick 线程独占）。 */
    private final Deque<WaitingSession> waiting = new ArrayDeque<>();
    /** 在线切服排队（tick 线程独占）。 */
    private final Map<UUID, Pending> pending = new LinkedHashMap<>();
    /** 等待屋里的玩家 id（事件线程也要读，用并发集合；写入仍只在 tick 线程）。 */
    private final java.util.Set<UUID> waitingIds = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private volatile Boolean online;
    private volatile int players;
    private volatile long lastPingAt;
    private volatile long lastPingStartedAt;
    private final AtomicBoolean pingInFlight = new AtomicBoolean(false);

    private long nextHandoverAt;
    private long lastErrorLogAt;
    private long lastSuppressLogAt;
    /**
     * 后端崩溃后的「主动唤醒」窗口：崩溃时玩家必然被断开（见 {@link OrzMCLobby#onKicked}），
     * 所以不能靠等待队列产生需求，这里给一个短期需求，让它立刻重启、玩家重连时不用现等。
     */
    private long crashWakeUntil;

    public TargetRuntime(
            OrzMCLobby plugin,
            Config.Target cfg,
            Config.Concurrency concurrency,
            RegisteredServer server,
            LifecycleAction wakeAction,
            LifecycleAction sleepAction,
            ExecutorService actions,
            long now) {
        this.plugin = plugin;
        this.cfg = cfg;
        this.concurrency = concurrency;
        this.server = server;
        this.wakeAction = wakeAction;
        this.sleepAction = sleepAction;
        this.actions = actions;
        long[] backoff = concurrency.wakeBackoffSeconds.stream().mapToLong(Long::longValue).toArray();
        for (int i = 0; i < backoff.length; i++) {
            backoff[i] = Math.max(1, backoff[i]) * 1000L;
        }
        boolean wakeOn = !wakeAction.mode().equals("none");
        boolean sleepOn = cfg.idle.enabled && !sleepAction.mode().equals("none");
        this.machine = new TargetStateMachine(
                wakeOn,
                sleepOn,
                cfg.idle.emptyMinutes * 60_000L,
                cfg.idle.minUptimeMinutes * 60_000L,
                concurrency.sleepCooldownSeconds * 1000L,
                concurrency.wakeGraceSeconds * 1000L,
                backoff,
                concurrency.crashWakeWindowSeconds * 1000L,
                concurrency.crashWakeMaxPerWindow,
                now);
    }

    // ---------------------------------------------------------------- 事件线程入口

    /** 玩家进入等待屋（登录时目标服离线）。 */
    public void addWaiting(WaitingSession session) {
        inbox.add(() -> {
            waiting.addLast(session);
            waitingIds.add(session.playerId());
            machine.onNewDemand(System.currentTimeMillis());
        });
    }

    /** 玩家在线上发起切服，但目标服睡着/离线。 */
    public void requestSwitch(Player player) {
        UUID id = player.getUniqueId();
        inbox.add(() -> {
            if (pending.size() >= concurrency.maxPendingPerTarget) {
                player.sendActionBar(net.kyori.adventure.text.Component.text(
                        "服务器唤醒中，请稍候再试").color(net.kyori.adventure.text.format.NamedTextColor.YELLOW));
                return;
            }
            Pending p = pending.get(id);
            if (p == null) {
                pending.put(id, new Pending(id, System.currentTimeMillis()));
                machine.onNewDemand(System.currentTimeMillis());
            }
            // 重复点 /server 时只提示，不重复排队
        });
    }

    /**
     * 后端崩溃/被外部停掉：立刻请求唤醒（窗口内算作「有需求」），并记一次崩溃供熔断用。
     *
     * <p>玩家的连接<b>保不住</b>（Velocity 在后端消失时只能断开或转去别的后端），
     * 但可以让他们重连时目标服已经在启动，甚至已经就绪。
     */
    public void noteCrash() {
        inbox.add(() -> {
            long now = System.currentTimeMillis();
            if (cfg.idle.crashWake) {
                // 窗口够玩家看到断开提示、重新进服
                crashWakeUntil = now + Math.max(60_000L, concurrency.crashWakeWindowSeconds * 1000L);
            }
            machine.onNewDemand(now);
        });
    }

    /** 玩家离开（断开/去了别的服）：从等待队列与切服队列里摘掉。 */
    public void removePlayer(Player player) {
        UUID id = player.getUniqueId();
        inbox.add(() -> {
            waiting.removeIf(s -> s.playerId().equals(id));
            waitingIds.remove(id);
            pending.remove(id);
        });
    }

    private record Pending(UUID id, long addedAt, int attempts) {
        Pending(UUID id, long addedAt) {
            this(id, addedAt, 0);
        }

        Pending withAttempt() {
            return new Pending(id, addedAt, attempts + 1);
        }
    }

    // ---------------------------------------------------------------- tick 线程

    public void drainInbox() {
        Runnable r;
        while ((r = inbox.poll()) != null) {
            try {
                r.run();
            } catch (Throwable t) {
                plugin.getLogger().warn("[{}] inbox task failed: {}", cfg.server, t.toString());
            }
        }
    }

    /** 非阻塞 ping：结果由回调写 volatile，tick 线程下一拍读。 */
    public void pingIfDue(long now) {
        if (server == null) {
            online = false;
            return;
        }
        if (pingInFlight.get() || now - lastPingStartedAt < concurrency.pingIntervalMs) {
            return;
        }
        pingInFlight.set(true);
        lastPingStartedAt = now;
        server.ping().orTimeout(1500L, TimeUnit.MILLISECONDS).whenComplete((p, err) -> {
            try {
                if (err == null && p != null) {
                    online = true;
                    players = p.getPlayers().map(ServerPing.Players::getOnline).orElse(0);
                } else {
                    online = false;
                    players = 0;
                }
                lastPingAt = System.currentTimeMillis();
            } finally {
                pingInFlight.set(false);
            }
        });
    }

    /** 登录/切服时需要「现在」的答案：同步 ping 一次（最多 timeoutMs），并顺手刷新缓存。 */
    public boolean pingBlocking(long timeoutMs) {
        if (server == null) {
            online = false;
            return false;
        }
        lastPingStartedAt = System.currentTimeMillis();
        try {
            ServerPing p = server.ping().get(Math.max(300L, timeoutMs), TimeUnit.MILLISECONDS);
            online = true;
            players = p.getPlayers().map(ServerPing.Players::getOnline).orElse(0);
            lastPingAt = System.currentTimeMillis();
            return true;
        } catch (Throwable t) {
            online = false;
            players = 0;
            lastPingAt = System.currentTimeMillis();
            return false;
        }
    }

    public boolean isOnlineCached() {
        return Boolean.TRUE.equals(online);
    }

    public void tick(long now) {
        if (crashWakeUntil > 0 && now > crashWakeUntil) {
            crashWakeUntil = 0;
        }
        boolean demand = !waiting.isEmpty() || !pending.isEmpty() || crashWakeUntil > 0;
        TargetStateMachine.Decision decision = machine.tick(now, isOnlineCached(), players, demand);
        switch (decision) {
            case WAKE -> {
                plugin.getLogger().info("[{}] 唤醒目标服（第 {} 次尝试）：{}",
                        cfg.server, machine.wakeAttempts(), wakeAction.describe());
                submit(wakeAction, "wake");
            }
            case SLEEP -> {
                plugin.getLogger().info("[{}] 空载 {} 分钟，进入休眠：{}",
                        cfg.server, cfg.idle.emptyMinutes, sleepAction.describe());
                submit(sleepAction, "sleep");
            }
            case READY -> {
                crashWakeUntil = 0;
                plugin.getLogger().info("[{}] 目标服已就绪，开始交接排队玩家（等待屋 {} / 切服 {}）",
                        cfg.server, waiting.size(), pending.size());
            }
            default -> {
                if (machine.wakeSuppressed(now) && now - lastSuppressLogAt > 60_000L) {
                    lastSuppressLogAt = now;
                    plugin.getLogger().warn("[{}] 崩溃唤醒熔断中（{} 秒内已唤醒 {} 次），暂停自动唤醒",
                            cfg.server, concurrency.crashWakeWindowSeconds, concurrency.crashWakeMaxPerWindow);
                }
            }
        }
        expireWaiting(now);
        expirePending(now);
        drainHandovers(now);
    }

    private void submit(LifecycleAction action, String kind) {
        actions.execute(() -> {
            boolean ok;
            boolean permanent = false;
            try {
                ok = action.perform();
            } catch (Throwable t) {
                ok = false;
                if (t instanceof cn.jokerhub.orzmclobby.lifecycle.HttpAction.HttpActionException http
                        && http.isPermanent()) {
                    permanent = true;
                }
                logErrorThrottled(kind, t, permanent);
            }
            boolean success = ok;
            boolean hard = permanent;
            inbox.add(() -> {
                long at = System.currentTimeMillis();
                if (success) {
                    machine.onWakeAccepted();
                    return;
                }
                if ("sleep".equals(kind)) {
                    machine.onSleepFailed(at);
                } else if (hard) {
                    // key 过期/权限错：重试没意义，本轮直接放弃，等需求清空后重新申请
                    machine.onWakeRejected(at);
                }
                // 其余失败：什么都不做 —— 状态机仍在 STARTING，会按退避继续重试
            });
        });
    }

    /**
     * 失败日志：认证/权限类（重试无意义）记 WARN；可重试的（例如启动中重复 open 返回 500）
     * 记 INFO —— 否则「目标还在启动」会看起来像故障。
     */
    private void logErrorThrottled(String kind, Throwable t, boolean permanent) {
        long now = System.currentTimeMillis();
        if (now - lastErrorLogAt < 60_000L) {
            return;
        }
        lastErrorLogAt = now;
        String msg = Env.redact(String.valueOf(t));
        if (permanent) {
            plugin.getLogger().warn("[{}] {} 动作被拒绝（60 秒内只记一次）：{}", cfg.server, kind, msg);
        } else {
            plugin.getLogger().info("[{}] {} 动作暂未成功（可重试，60 秒内只记一次）：{}", cfg.server, kind, msg);
        }
    }

    private void expireWaiting(long now) {
        long maxMs = Math.max(10L, plugin.getConfig().waitingRoomMaxWaitSeconds) * 1000L;
        waiting.removeIf(session -> {
            if (session.isFinished()) {
                waitingIds.remove(session.playerId());
                return true;
            }
            if (session.expired(now, maxMs)) {
                waitingIds.remove(session.playerId());
                session.timeout();
                return true;
            }
            return false;
        });
    }

    private void expirePending(long now) {
        long maxMs = Math.max(60L, plugin.getConfig().waitingRoomMaxWaitSeconds) * 1000L;
        pending.entrySet().removeIf(e -> {
            Player player = plugin.getProxy().getPlayer(e.getKey()).orElse(null);
            if (player == null || !player.isActive()) {
                return true;
            }
            if (now - e.getValue().addedAt() > maxMs) {
                player.sendActionBar(net.kyori.adventure.text.Component.text(
                        "服务器唤醒超时，请稍后再试").color(net.kyori.adventure.text.format.NamedTextColor.RED));
                return true;
            }
            return false;
        });
    }

    /** 按 {@code handoverPerSecond} 限速交接：先等待屋（更着急），再切服队列。 */
    private void drainHandovers(long now) {
        long interval = Math.max(1L, 1000L / Math.max(1, concurrency.handoverPerSecond));
        if (now < nextHandoverAt) {
            return;
        }
        // 就绪判定只有一个来源（状态机/AWAKE）。缺了这一条，目标还没起来就会被「送过去」，
        // 玩家看到的是连接失败/卡在"连接中"。
        if (!isOnlineCached()) {
            return;
        }
        for (WaitingSession session : new ArrayList<>(waiting)) {
            if (session.isFinished()) {
                waiting.remove(session);
                waitingIds.remove(session.playerId());
                continue;
            }
            if (session.beginHandover()) {
                nextHandoverAt = now + interval;
                return;
            }
        }
        if (pending.isEmpty()) {
            return;
        }
        UUID id = pending.keySet().iterator().next();
        Pending entry = pending.get(id);
        Player player = plugin.getProxy().getPlayer(id).orElse(null);
        if (player == null || !player.isActive()) {
            pending.remove(id);
            return;
        }
        String current = player.getCurrentServer()
                .map(c -> c.getServerInfo().getName()).orElse("");
        if (cfg.server.equalsIgnoreCase(current)) {
            pending.remove(id);
            return;
        }
        if (!isOnlineCached()) {
            return;
        }
        nextHandoverAt = now + interval;
        plugin.notifyHandoverSound(player);
        player.sendActionBar(net.kyori.adventure.text.Component.text(
                "服务器已就绪，正在进入 " + cfg.displayName() + "…")
                .color(net.kyori.adventure.text.format.NamedTextColor.GREEN));
        plugin.getLogger().info("[{}] 把 {} 送到目标服（切服队列，第 {} 次尝试）",
                cfg.server, player.getUsername(), entry.attempts() + 1);
        Pending next = entry.withAttempt();
        pending.put(id, next);
        player.createConnectionRequest(server).connectWithIndication().whenComplete((ok, err) -> {
            boolean success = err == null && Boolean.TRUE.equals(ok);
            inbox.add(() -> onTransferResult(id, success));
        });
    }

    private void onTransferResult(UUID id, boolean success) {
        Pending entry = pending.get(id);
        if (entry == null) {
            return;
        }
        if (success) {
            pending.remove(id);
            return;
        }
        int max = Math.max(1, concurrency.switchMaxAttempts);
        if (entry.attempts() >= max) {
            pending.remove(id);
            plugin.getProxy().getPlayer(id).ifPresent(p -> p.sendActionBar(
                    net.kyori.adventure.text.Component.text(
                            cfg.displayName() + " 仍不可用，请稍后再试")
                            .color(net.kyori.adventure.text.format.NamedTextColor.RED)));
            plugin.getLogger().warn("[{}] 切服 {} 次仍失败，放弃这次排队", cfg.server, max);
        }
        // 未到上限：留在队列里，下一轮限速窗口再试
    }

    // ---------------------------------------------------------------- 查询

    public Config.Target config() {
        return cfg;
    }

    public RegisteredServer server() {
        return server;
    }

    public boolean wakeEnabled() {
        return !wakeAction.mode().equals("none");
    }

    public boolean sleepEnabled() {
        return !sleepAction.mode().equals("none");
    }

    public TargetStateMachine.Phase phase() {
        return machine.phase();
    }

    public int playersOnline() {
        return players;
    }

    public List<WaitingSession> waitingSessions() {
        return List.copyOf(waiting);
    }

    public int waitingCount() {
        return waiting.size();
    }

    public boolean isWaiting(UUID id) {
        return waitingIds.contains(id);
    }

    /** 玩家已经在该目标服上：把切服队列里的残留条目清掉（兜底去重）。 */
    public void completePending(UUID id) {
        inbox.add(() -> pending.remove(id));
    }

    /** reload 时把还在等待的会话迁移到新的运行态（队列交接由新看门狗继续驱动）。 */
    public void adopt(WaitingSession session) {
        addWaiting(session);
    }

    /** 一行状态（/orzmclobby status 用）。 */
    public String statusLine() {
        return machine.phase()
                + " players=" + players
                + " waiting=" + waiting.size()
                + " pending=" + pending.size()
                + " wake=" + wakeAction.mode()
                + " sleep=" + sleepAction.mode();
    }
}
