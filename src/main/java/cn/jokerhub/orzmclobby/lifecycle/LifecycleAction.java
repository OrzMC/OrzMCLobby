package cn.jokerhub.orzmclobby.lifecycle;

/**
 * 一条「启停动作」。插件本身不认识任何平台：面板、systemd、docker、RCON 都只是这里的实现。
 *
 * <p>实现必须是<b>幂等可重试</b>的：状态机在失败后会按退避重试（例如面板返回 500），
 * 所以「启动一个已经启动的实例」不能变成灾难性操作。
 */
public interface LifecycleAction {

    /** none | http | command | rcon —— 仅用于日志。 */
    String mode();

    /**
     * 执行动作。
     *
     * @return true = 请求已被接受（不代表目标已经能用，就绪仍以 ping 为准）；
     *         false = 明确失败（例如 401/非零退出码），上层会按退避重试或放弃
     * @throws Exception 传输层异常，等同 false
     */
    boolean perform() throws Exception;

    /** 日志用的安全描述（绝不能包含密钥）。 */
    String describe();
}
