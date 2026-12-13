package cn.jokerhub.orzmclobby;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import java.util.concurrent.TimeUnit;
import net.elytrium.limboapi.api.Limbo;
import net.elytrium.limboapi.api.LimboSessionHandler;
import net.elytrium.limboapi.api.player.LimboPlayer;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.slf4j.Logger;

/**
 * Keeps a single player inside the virtual waiting room until the target server answers a ping,
 * then hands them straight over to it.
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
    private ScheduledTask pollTask;
    private ScheduledTask barTask;
    private volatile boolean handedOver;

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
        // enableFalling() 才是我们想要的：清掉 flying 位 + 恢复默认速度（0.05 / 0.1），
        // 也就是"正常站在地上走"。玩家出生在大厅地面上（floor 在 y0，spawn 在 y0+1），不会掉下去。
        limboPlayer.enableFalling();

        this.bossBar = BossBar.bossBar(
                Component.text("正在等待 " + targetName + " 启动…").color(NamedTextColor.AQUA),
                0.0f, BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
        player.showBossBar(bossBar);
        player.sendActionBar(Component.text("服务器还没上线，先在这里等一会儿").color(NamedTextColor.GRAY));

        logger.info("{} is waiting in the virtual waiting room for {}.", player.getUsername(), targetName);

        long maxWaitMs = Math.max(10L, plugin.getConfig().waitingRoomMaxWaitSeconds) * 1000L;

        this.pollTask = proxy.getScheduler().buildTask(plugin, () -> {
            if (handedOver || !player.isActive()) {
                cleanup();
                return;
            }
            if (System.currentTimeMillis() - startedAt > maxWaitMs) {
                cleanup();
                player.disconnect(Component.text("等待 " + targetName + " 超时，请稍后再试。")
                        .color(NamedTextColor.RED));
                return;
            }
            boolean online;
            try {
                online = plugin.isServerOnline(target);
            } catch (Throwable t) {
                logger.warn("waiting-room ping failed for {}: {}", targetName, t.toString());
                return;
            }
            if (!online) {
                if (plugin.getConfig().debug) {
                    logger.info("[debug] still waiting for {} ({}s)", targetName,
                            (System.currentTimeMillis() - startedAt) / 1000L);
                }
                return;
            }
            handOver();
        }).repeat(Math.max(500L, plugin.getConfig().autoReturnPollMs), TimeUnit.MILLISECONDS).schedule();

        this.barTask = proxy.getScheduler().buildTask(plugin, () -> {
            if (handedOver || bossBar == null || !player.isActive()) {
                return;
            }
            long elapsed = System.currentTimeMillis() - startedAt;
            float progress = Math.min(0.95f, elapsed / (float) maxWaitMs);
            bossBar.progress(progress);
            bossBar.name(Component.text("正在等待 " + targetName + " 启动… " + (elapsed / 1000L) + "s")
                    .color(NamedTextColor.AQUA));
        }).repeat(1L, TimeUnit.SECONDS).schedule();
    }

    private void handOver() {
        if (handedOver) {
            return;
        }
        handedOver = true;
        logger.info("{} is being moved from the waiting room to {}.", player.getUsername(), targetName);
        if (bossBar != null) {
            bossBar.progress(1.0f);
            bossBar.color(BossBar.Color.GREEN);
            player.hideBossBar(bossBar);
        }
        player.sendActionBar(Component.text("服务器已就绪，正在进入…").color(NamedTextColor.GREEN));
        cleanup();
        limboPlayer.disconnect(target);
    }

    private void cleanup() {
        if (pollTask != null) {
            pollTask.cancel();
            pollTask = null;
        }
        if (barTask != null) {
            barTask.cancel();
            barTask = null;
        }
    }

    @Override
    public void onDisconnect() {
        cleanup();
        if (bossBar != null && player.isActive()) {
            player.hideBossBar(bossBar);
        }
    }
}
