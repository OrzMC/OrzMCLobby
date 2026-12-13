package cn.jokerhub.orzmclobby;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * 状态机是纯逻辑：所有并发语义（去重、退避、熔断、空闲判定）都在这里被钉死。
 *
 * <p>时间用毫秒「虚拟时钟」推进，不依赖真实等待。
 */
class TargetStateMachineTest {

    private static final long MIN = 60_000L;
    private static final long T0 = 1_000_000L;

    private static TargetStateMachine machine(long now) {
        return new TargetStateMachine(
                true, true,
                5 * MIN,      // emptyMinutes
                10 * MIN,     // minUptime
                60_000L,      // sleepCooldown
                30_000L,      // wakeGrace
                new long[] {20_000L, 40_000L, 80_000L},
                300_000L,     // crash window
                2,            // crash max
                now);
    }

    @Test
    void idleTargetSleepsAfterEmptyWindow() {
        TargetStateMachine m = machine(T0);
        // 上线，空载
        assertEquals(TargetStateMachine.Decision.NONE, m.tick(T0, true, 0, false));
        assertEquals(TargetStateMachine.Phase.AWAKE, m.phase());

        // 空闲计时从第一个空载 tick（T0）起步；但要同时满足 minUptime（10 分钟）
        assertEquals(TargetStateMachine.Decision.NONE, m.tick(T0 + 10 * MIN - 1, true, 0, false));
        assertEquals(TargetStateMachine.Decision.SLEEP, m.tick(T0 + 10 * MIN, true, 0, false));
        assertEquals(TargetStateMachine.Phase.DRAINING, m.phase());
    }

    @Test
    void playersOnlineBlockSleep() {
        TargetStateMachine m = machine(T0);
        m.tick(T0, true, 3, false);
        assertEquals(TargetStateMachine.Decision.NONE, m.tick(T0 + 60 * MIN, true, 1, false));
        assertEquals(TargetStateMachine.Phase.AWAKE, m.phase());
    }

    @Test
    void queuedDemandBlocksSleep() {
        TargetStateMachine m = machine(T0);
        m.tick(T0, true, 0, false);
        // 切服队列里有人（还没进去）：不许睡
        assertEquals(TargetStateMachine.Decision.NONE, m.tick(T0 + 60 * MIN, true, 0, true));
        assertEquals(TargetStateMachine.Phase.AWAKE, m.phase());
    }

    @Test
    void minUptimeDelaysSleep() {
        TargetStateMachine m = machine(T0);
        // 刚被唤醒：AWAKE 才 1 分钟，虽然空载已久也不许睡
        assertEquals(TargetStateMachine.Decision.READY, m.tick(T0, true, 0, true));
        assertEquals(TargetStateMachine.Decision.NONE, m.tick(T0 + 3 * MIN, true, 0, false));
        assertEquals(TargetStateMachine.Phase.AWAKE, m.phase());
    }

    @Test
    void sleepIsRateLimitedByCooldown() {
        TargetStateMachine m = machine(T0);
        m.tick(T0, true, 0, false);
        assertEquals(TargetStateMachine.Decision.SLEEP, m.tick(T0 + 10 * MIN, true, 0, false));
        // stop 下发失败 → 回到 AWAKE，空闲重新计时（冷却期内更不许睡）
        m.onSleepFailed(T0 + 10 * MIN);
        assertEquals(TargetStateMachine.Phase.AWAKE, m.phase());
        assertEquals(TargetStateMachine.Decision.NONE, m.tick(T0 + 10 * MIN + 30_000L, true, 0, false));
    }

    @Test
    void wakeIsIssuedOnceThenBacksOff() {
        TargetStateMachine m = machine(T0);
        assertEquals(TargetStateMachine.Decision.WAKE, m.tick(T0, false, 0, true));
        assertEquals(TargetStateMachine.Phase.STARTING, m.phase());
        assertEquals(1, m.wakeAttempts());

        // 20 秒内不重复
        assertEquals(TargetStateMachine.Decision.NONE, m.tick(T0 + 1000, false, 0, true));
        assertEquals(1, m.wakeAttempts());

        // 到第一个退避点再试一次
        assertEquals(TargetStateMachine.Decision.WAKE, m.tick(T0 + 20_000L, false, 0, true));
        assertEquals(2, m.wakeAttempts());

        // 第三次（第二次退避 40 秒）
        assertEquals(TargetStateMachine.Decision.WAKE, m.tick(T0 + 60_000L, false, 0, true));
        assertEquals(3, m.wakeAttempts());

        // 预算用尽：不再发
        assertEquals(TargetStateMachine.Decision.NONE, m.tick(T0 + 10 * MIN, false, 0, true));
        assertTrue(m.exhausted());
    }

    @Test
    void exhaustedBudgetResetsWhenDemandGoesAway() {
        TargetStateMachine m = machine(T0);
        m.tick(T0, false, 0, true);
        m.tick(T0 + 20_000L, false, 0, true);
        m.tick(T0 + 60_000L, false, 0, true);
        m.tick(T0 + 10 * MIN, false, 0, true);
        assertTrue(m.exhausted());

        // 玩家全走了
        assertEquals(TargetStateMachine.Decision.NONE, m.tick(T0 + 11 * MIN, false, 0, false));
        assertFalse(m.exhausted());
        assertEquals(TargetStateMachine.Phase.SLEEPING, m.phase());

        // 新玩家进来：重新给满额度
        assertEquals(TargetStateMachine.Decision.WAKE, m.tick(T0 + 12 * MIN, false, 0, true));
    }

    @Test
    void becomingOnlineEmitsReady() {
        TargetStateMachine m = machine(T0);
        m.tick(T0, false, 0, true);
        assertEquals(TargetStateMachine.Decision.READY, m.tick(T0 + 90_000L, true, 0, true));
        assertEquals(TargetStateMachine.Phase.AWAKE, m.phase());
        // 就绪之后不再重复 READY
        assertEquals(TargetStateMachine.Decision.NONE, m.tick(T0 + 91_000L, true, 0, true));
    }

    @Test
    void drainCompletesWhenTargetStopsAnswering() {
        TargetStateMachine m = machine(T0);
        m.tick(T0, true, 0, false);
        assertEquals(TargetStateMachine.Decision.SLEEP, m.tick(T0 + 10 * MIN, true, 0, false));
        assertEquals(TargetStateMachine.Phase.DRAINING, m.phase());
        assertEquals(TargetStateMachine.Decision.NONE, m.tick(T0 + 10 * MIN + 20_000L, false, 0, false));
        assertEquals(TargetStateMachine.Phase.SLEEPING, m.phase());
    }

    @Test
    void crashWithPlayersOnlineIsSuppressedAfterBudget() {
        TargetStateMachine m = machine(T0);
        // 三次「有玩家在线时掉线」
        for (int i = 0; i < 3; i++) {
            long at = T0 + i * 10_000L;
            m.tick(at, true, 5, false);
            m.tick(at + 1000, false, 5, false);
        }
        // 熔断生效：即使有人要进也不唤醒
        assertTrue(m.wakeSuppressed(T0 + 40_000L));
        assertEquals(TargetStateMachine.Decision.NONE, m.tick(T0 + 40_000L, false, 0, true));
    }

    @Test
    void wakeRejectedStopsRetryingUntilDemandResets() {
        TargetStateMachine m = machine(T0);
        assertEquals(TargetStateMachine.Decision.WAKE, m.tick(T0, false, 0, true));
        m.onWakeRejected(T0 + 1000);
        assertTrue(m.exhausted());
        assertEquals(TargetStateMachine.Decision.NONE, m.tick(T0 + 30_000L, false, 0, true));

        // 需求清空 → 预算恢复，下一批玩家能再唤醒
        assertEquals(TargetStateMachine.Decision.NONE, m.tick(T0 + 40_000L, false, 0, false));
        assertFalse(m.exhausted());
        assertEquals(TargetStateMachine.Decision.WAKE, m.tick(T0 + 50_000L, false, 0, true));
    }

    @Test
    void disabledDirectionsNeverAct() {
        TargetStateMachine noLifecycle = new TargetStateMachine(
                false, false, 5 * MIN, 0, 0, 30_000L, new long[] {20_000L}, 300_000L, 2, T0);
        assertEquals(TargetStateMachine.Decision.NONE, noLifecycle.tick(T0, false, 0, true));
        assertEquals(TargetStateMachine.Decision.NONE, noLifecycle.tick(T0 + 60 * MIN, true, 0, false));
        assertEquals(TargetStateMachine.Phase.AWAKE, noLifecycle.phase());
    }
}
