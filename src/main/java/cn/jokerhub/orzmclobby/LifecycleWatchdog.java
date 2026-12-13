package cn.jokerhub.orzmclobby;

import com.velocitypowered.api.scheduler.ScheduledTask;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 唯一的驱动循环：每 {@code tickMs} 走一拍，<b>所有目标</b>共用。
 *
 * <p>这样做的两个理由：
 * <ul>
 *   <li>ping 次数从「玩家数 × 0.5/秒」降到「目标数 × 1/秒」；</li>
 *   <li>状态机只被一条线程推进，不需要锁；事件线程只往 inbox 丢意图。</li>
 * </ul>
 * 启停动作（HTTP/命令/RCON）放到独立线程，避免 5 秒超时把交接卡住。
 */
public final class LifecycleWatchdog {

    private final OrzMCLobby plugin;
    private final List<TargetRuntime> runtimes = new java.util.ArrayList<>();
    private final ExecutorService actions;
    private ScheduledTask task;

    public LifecycleWatchdog(OrzMCLobby plugin) {
        this.plugin = plugin;
        this.actions = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "orzmc-lifecycle");
            t.setDaemon(true);
            return t;
        });
    }

    public ExecutorService actions() {
        return actions;
    }

    /** 注册一个目标运行态（在看门狗启动之前调用）。 */
    public void register(TargetRuntime runtime) {
        runtimes.add(runtime);
    }

    public void start() {
        long tick = Math.max(100L, plugin.getConfig().concurrency.tickMs);
        this.task = plugin.getProxy().getScheduler()
                .buildTask(plugin, this::tick)
                .repeat(tick, TimeUnit.MILLISECONDS)
                .schedule();
        plugin.getLogger().info("Lifecycle watchdog armed: {} target(s), tick={}ms", runtimes.size(), tick);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        actions.shutdownNow();
    }

    /**
     * 一拍。**整体包 Throwable**：repeating task 抛一次就静默停止，之后整个插件像「没启用」，
     * 极难排查（见 AGENTS.md 硬约束 4）。
     */
    private void tick() {
        try {
            long now = System.currentTimeMillis();
            for (TargetRuntime rt : runtimes) {
                rt.drainInbox();
                rt.pingIfDue(now);
                rt.tick(now);
            }
        } catch (Throwable t) {
            plugin.getLogger().warn("lifecycle tick failed: {}", t.toString());
        }
    }
}
