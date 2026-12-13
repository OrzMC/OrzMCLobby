package cn.jokerhub.orzmclobby;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 单个目标服的启停状态机 —— <b>纯逻辑</b>，不碰 Velocity、不碰网络，因此可以完整单测。
 *
 * <pre>
 *             有人要进（登录/切服/崩溃兜底）
 *  SLEEPING ──────────────────────────────► STARTING ──(ping 成功)──► AWAKE
 *      ▲                                        │                       │
 *      │                                        │ 退避重试用尽 → 挂在      │ 空载 ≥ emptyMinutes
 *      │                                        │ STARTING，等需求清空重置  │ 且无队列、已运行够久
 *      │                                        ▼                       ▼
 *      └──────────────────────────────────── AWAKE ◄──(stop 下发)──── DRAINING
 *                                                                          │
 *                                                     (ping 变 false) ─────┘
 * </pre>
 *
 * <p>不变量：<b>队列非空 ⇒ 不允许休眠</b>；<b>同一时刻最多一次唤醒在飞</b>（tick 单线程保证）；
 * <b>崩溃唤醒有熔断</b>（窗口内次数上限，防止崩溃循环把机器拖死）。
 */
public final class TargetStateMachine {

    public enum Phase {
        /** 目标服应当处于停止状态。 */
        SLEEPING,
        /** 已下发唤醒，正在等 ping 变好。 */
        STARTING,
        /** 在线且服务玩家。 */
        AWAKE,
        /** 已下发停止，正在等 ping 变坏。 */
        DRAINING
    }

    public enum Decision {
        NONE,
        /** 应当执行一次 wake 动作。 */
        WAKE,
        /** 应当执行一次 sleep 动作。 */
        SLEEP,
        /** 目标刚刚就绪：把排队的玩家放进去。 */
        READY
    }

    private final boolean wakeEnabled;
    private final boolean sleepEnabled;
    private final long emptyMs;
    private final long minUptimeMs;
    private final long sleepCooldownMs;
    private final long wakeGraceMs;
    private final long[] backoffMs;
    private final long crashWindowMs;
    private final int crashMax;

    private Phase phase = Phase.SLEEPING;
    private long phaseSince = -1;
    private long emptySince = -1;
    private long lastSleepAt = Long.MIN_VALUE / 4;
    private long lastWakeAt;
    private int wakeAttempts;
    private boolean exhausted;
    private long suppressedUntil;
    /** 上一次唤醒请求被接受（面板 200 / RCON 成功）：重试前至少等 wakeGrace。 */
    private boolean lastWakeAccepted;
    private final Deque<Long> crashTimes = new ArrayDeque<>();

    public TargetStateMachine(
            boolean wakeEnabled,
            boolean sleepEnabled,
            long emptyMs,
            long minUptimeMs,
            long sleepCooldownMs,
            long wakeGraceMs,
            long[] backoffMs,
            long crashWindowMs,
            int crashMax,
            long now) {
        this.wakeEnabled = wakeEnabled;
        this.sleepEnabled = sleepEnabled;
        this.emptyMs = Math.max(0, emptyMs);
        this.minUptimeMs = Math.max(0, minUptimeMs);
        this.sleepCooldownMs = Math.max(0, sleepCooldownMs);
        this.wakeGraceMs = Math.max(0, wakeGraceMs);
        this.backoffMs = backoffMs == null || backoffMs.length == 0 ? new long[] {20_000L} : backoffMs.clone();
        this.crashWindowMs = Math.max(0, crashWindowMs);
        this.crashMax = Math.max(0, crashMax);
        // 第一次心跳之前就把「已运行时长」补齐，避免代理刚启动时白等一个 minUptime
        this.phaseSince = now - this.minUptimeMs;
    }

    /** 主循环每 tick 调一次。<b>必须单线程调用</b>（否则状态机会被撕裂）。 */
    public Decision tick(long now, boolean online, int players, boolean demand) {
        if (!online) {
            if (phase == Phase.AWAKE) {
                // 有玩家时掉线 = 崩溃/被外部停掉；没玩家时掉线 = 我们自己的 stop 完成或外部主动停
                boolean crash = players > 0;
                transition(Phase.SLEEPING, now);
                emptySince = -1;
                if (crash) {
                    noteCrash(now);
                }
            } else if (phase == Phase.DRAINING) {
                transition(Phase.SLEEPING, now);
                lastSleepAt = now;
                emptySince = -1;
            }
        } else if (phase != Phase.AWAKE) {
            boolean wasStarting = phase == Phase.STARTING;
            transition(Phase.AWAKE, now);
            wakeAttempts = 0;
            exhausted = false;
            // 刚观察到在线：此刻的空载状态就是空闲计时的起点（否则要再等一拍才开始算）
            emptySince = players > 0 || demand ? -1 : now;
            if (wasStarting || demand) {
                return Decision.READY;
            }
            return Decision.NONE;
        }

        if (online && phase == Phase.AWAKE) {
            if (players > 0 || demand) {
                emptySince = -1;
            } else if (emptySince < 0) {
                emptySince = now;
            } else if (sleepEnabled
                    && now - emptySince >= emptyMs
                    && now - phaseSince >= minUptimeMs
                    && now - lastSleepAt >= sleepCooldownMs) {
                transition(Phase.DRAINING, now);
                return Decision.SLEEP;
            }
            return Decision.NONE;
        }

        // ---- 离线：决定要不要唤醒 ----
        if (!wakeEnabled) {
            return Decision.NONE;
        }
        if (!demand) {
            // 需求消失：下一批玩家进来时重新给满额度的重试预算
            wakeAttempts = 0;
            exhausted = false;
            lastWakeAccepted = false;
            if (phase == Phase.STARTING) {
                transition(Phase.SLEEPING, now);
            }
            return Decision.NONE;
        }
        if (now < suppressedUntil || exhausted) {
            return Decision.NONE;
        }
        if (wakeAttempts == 0) {
            return requestWake(now);
        }
        long wait = wakeAttempts < backoffMs.length ? backoffMs[wakeAttempts - 1] : wakeGraceMs;
        if (lastWakeAccepted) {
            wait = Math.max(wait, wakeGraceMs);
        }
        if (wakeAttempts < backoffMs.length && now - lastWakeAt >= wait) {
            return requestWake(now);
        }
        if (wakeAttempts >= backoffMs.length && now - lastWakeAt >= wakeGraceMs) {
            exhausted = true;
        }
        return Decision.NONE;
    }

    private Decision requestWake(long now) {
        wakeAttempts++;
        lastWakeAt = now;
        lastWakeAccepted = false;
        transition(Phase.STARTING, now);
        return Decision.WAKE;
    }

    /** 有新的玩家需求（新玩家排队/新切服请求）：用尽的重试预算重新给满一次。 */
    public void onNewDemand(long now) {
        if (exhausted) {
            exhausted = false;
            wakeAttempts = 0;
            lastWakeAt = 0;
        }
    }

    /** sleep 动作明确失败：回到 AWAKE，重新计空闲，并遵守休眠冷却。 */
    public void onSleepFailed(long now) {
        if (phase == Phase.DRAINING) {
            transition(Phase.AWAKE, now);
            lastSleepAt = now;
            emptySince = now;
        }
    }

    /** wake 请求已被接受（不影响「是否就绪」，就绪仍以 ping 为准）。 */
    public void onWakeAccepted() {
        lastWakeAccepted = true;
    }

    /** wake 动作明确失败（如 401）：本轮不再重试，等需求清空后重置。 */
    public void onWakeRejected(long now) {
        if (phase == Phase.STARTING) {
            exhausted = true;
        }
    }

    /** 崩溃熔断：窗口内超过 {@code crashMax} 次就暂停自动唤醒一个窗口。 */
    private void noteCrash(long now) {
        if (crashWindowMs == 0) {
            return;
        }
        while (!crashTimes.isEmpty() && now - crashTimes.peekFirst() > crashWindowMs) {
            crashTimes.pollFirst();
        }
        crashTimes.addLast(now);
        if (crashTimes.size() > crashMax) {
            suppressedUntil = now + crashWindowMs;
        }
    }

    private void transition(Phase next, long now) {
        phase = next;
        phaseSince = now;
    }

    public Phase phase() {
        return phase;
    }

    public int wakeAttempts() {
        return wakeAttempts;
    }

    public boolean wakeSuppressed(long now) {
        return now < suppressedUntil;
    }

    public boolean exhausted() {
        return exhausted;
    }

    public long phaseSince() {
        return phaseSince;
    }
}
