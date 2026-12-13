package cn.jokerhub.orzmclobby;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.elytrium.limboapi.api.Limbo;
import net.elytrium.limboapi.api.LimboSessionHandler;
import net.elytrium.limboapi.api.player.LimboPlayer;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.slf4j.Logger;

/**
 * Keeps a single player inside the virtual waiting room until the lifecycle watchdog says the
 * target is ready, then hands them straight over.
 *
 * <p>本类<b>不再自己 ping</b>：目标服的就绪判定由 {@link TargetRuntime} 统一做（每个目标一份），
 * 否则 N 个玩家就是 N 份 2 秒一次的 ping，打在正在启动的后端上。会话只负责展示与交接。
 */
public final class WaitingSession implements LimboSessionHandler {

    private final OrzMCLobby plugin;
    private final ProxyServer proxy;
    private final Logger logger;
    private final Player player;
    private final RegisteredServer target;
    private final String targetName;
    private final long startedAt = System.currentTimeMillis();

    private LimboPlayer limboPlayer;
    private BossBar bossBar;
    private ScheduledTask barTask;
    private ScheduledTask noticeTask;
    private volatile boolean handedOver;
    private volatile boolean noticeGiven;

    public WaitingSession(OrzMCLobby plugin, Player player, RegisteredServer target) {
        this.plugin = plugin;
        this.proxy = plugin.getProxy();
        this.logger = plugin.getLogger();
        this.player = player;
        this.target = target;
        this.targetName = target.getServerInfo().getName();
    }

    @Override
    public void onSpawn(Limbo server, LimboPlayer limboPlayer) {
        this.limboPlayer = limboPlayer;
        // 注意：**不能**用 disableFalling()。LimboAPI 的实现是发一个 abilities 包
        //   flying = 1, allowFlying = 1, flySpeed = 0, walkSpeed = 0
        // 两个速度都是 0 → 玩家进等待屋后**走不动也飞不动**（真机反馈"刚进等待屋无法移动"）。
        // enableFalling() 才是我们想要的：清掉 flying 位 + 恢复默认速度（0.05 / 0.1）。
        limboPlayer.enableFalling();

        this.bossBar = BossBar.bossBar(
                Component.text(waitingText(0)).color(NamedTextColor.AQUA),
                0.0f, BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
        player.showBossBar(bossBar);
        player.sendActionBar(Component.text("服务器还没上线，先在这里等一会儿").color(NamedTextColor.GRAY));

        logger.info("{} is waiting in the virtual waiting room for {}.", player.getUsername(), targetName);

        long maxWaitMs = Math.max(10L, plugin.getConfig().waitingRoomMaxWaitSeconds) * 1000L;
        this.barTask = proxy.getScheduler().buildTask(plugin, () -> {
            // noticeGiven 之后 bossbar 已经切成绿色的"即将进入"，别再被等待进度覆盖
            if (handedOver || noticeGiven || bossBar == null || !player.isActive()) {
                return;
            }
            long elapsed = System.currentTimeMillis() - startedAt;
            float progress = Math.min(0.95f, elapsed / (float) maxWaitMs);
            bossBar.progress(progress);
            bossBar.name(Component.text(waitingText(elapsed)).color(NamedTextColor.AQUA));
        }).repeat(1L, TimeUnit.SECONDS).schedule();
    }

    private String waitingText(long elapsedMs) {
        String phase = plugin.phaseLabel(targetName);
        String base = "正在等待 " + plugin.displayName(targetName) + " " + phase;
        return elapsedMs <= 0 ? base : base + "… " + (elapsedMs / 1000L) + "s";
    }

    /**
     * 目标服刚就绪：先"提醒"（音效 + 屏幕提示 + bossbar 变绿），等 {@code handoverNoticeMs}
     * 再真正送进去。由看门狗按限速调用；返回 true 表示这次调用真的发起了交接。
     */
    public boolean beginHandover() {
        if (noticeGiven || handedOver) {
            return false;
        }
        noticeGiven = true;

        Config cfg = plugin.getConfig();
        player.sendActionBar(Component.text("服务器已就绪，即将进入 " + plugin.displayName(targetName) + "…")
                .color(NamedTextColor.GREEN));
        plugin.notifyHandoverSound(player);
        if (cfg.handoverTitle) {
            player.showTitle(Title.title(
                    Component.text("服务器已就绪").color(NamedTextColor.GREEN),
                    Component.text("正在进入 " + plugin.displayName(targetName) + "…").color(NamedTextColor.WHITE),
                    Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(1500), Duration.ofMillis(400))));
        }
        if (bossBar != null) {
            bossBar.progress(1.0f);
            bossBar.color(BossBar.Color.GREEN);
            bossBar.name(Component.text("服务器已就绪，即将进入…").color(NamedTextColor.GREEN));
        }
        logger.info("{} noticed {} is ready, handing over in {}ms.", player.getUsername(), targetName,
                Math.max(0L, cfg.handoverNoticeMs));

        long delay = Math.max(0L, cfg.handoverNoticeMs);
        if (delay == 0L) {
            handOver();
            return true;
        }
        noticeTask = proxy.getScheduler()
                .buildTask(plugin, this::handOver)
                .delay(delay, TimeUnit.MILLISECONDS)
                .schedule();
        return true;
    }

    private void handOver() {
        if (handedOver) {
            return;
        }
        handedOver = true;
        if (!player.isActive()) {
            cleanup();
            return;
        }
        logger.info("{} is being moved from the waiting room to {}.", player.getUsername(), targetName);
        if (bossBar != null) {
            player.hideBossBar(bossBar);
        }
        cleanup();
        limboPlayer.disconnect(target);
    }

    /** 等待超时：断开并说明原因（由看门狗统一驱动，避免每会话一个计时器）。 */
    public void timeout() {
        cleanup();
        if (player.isActive()) {
            player.disconnect(Component.text("等待 " + plugin.displayName(targetName) + " 超时，请稍后再试。")
                    .color(NamedTextColor.RED));
        }
    }

    private void cleanup() {
        if (barTask != null) {
            barTask.cancel();
            barTask = null;
        }
        if (noticeTask != null) {
            noticeTask.cancel();
            noticeTask = null;
        }
    }

    @Override
    public void onDisconnect() {
        cleanup();
        if (bossBar != null && player.isActive()) {
            player.hideBossBar(bossBar);
        }
    }

    // ---------------------------------------------------------------- 查询（tick 线程用）

    public UUID playerId() {
        return player.getUniqueId();
    }

    public boolean isFinished() {
        return handedOver || !player.isActive();
    }

    public boolean expired(long now, long maxWaitMs) {
        return !handedOver && now - startedAt > maxWaitMs;
    }

    public boolean isHandingOver() {
        return noticeGiven;
    }
}
