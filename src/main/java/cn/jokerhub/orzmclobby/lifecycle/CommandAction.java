package cn.jokerhub.orzmclobby.lifecycle;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 通用进程出口：{@code systemctl / docker / 自定义脚本} 都只是 argv。
 *
 * <p>故意不经过 shell（不用 {@code sh -c}）：配置里的 argv 是字符串数组，不存在拼接注入，
 * 出错时也不会把整条命令行（可能含密钥）写进日志。
 */
public final class CommandAction implements LifecycleAction {

    private final List<String> argv;
    private final int timeoutMs;

    public CommandAction(List<String> argv, int timeoutMs) {
        this.argv = List.copyOf(argv);
        this.timeoutMs = Math.max(500, timeoutMs);
    }

    @Override
    public String mode() {
        return "command";
    }

    @Override
    public boolean perform() throws Exception {
        ProcessBuilder pb = new ProcessBuilder(new ArrayList<>(argv))
                .redirectErrorStream(true);
        Process process = pb.start();
        // 必须把输出读干净：不读的话子进程写满管道会阻塞，waitFor 永远等不到
        StringBuilder out = new StringBuilder();
        Thread reader = new Thread(() -> drain(process.getInputStream(), out), "orzmc-command-reader");
        reader.setDaemon(true);
        reader.start();

        if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly();
            throw new IOException("命令超时（" + timeoutMs + "ms）");
        }
        int code = process.exitValue();
        if (code != 0) {
            throw new IOException("命令退出码 " + code);
        }
        return true;
    }

    private void drain(InputStream in, StringBuilder out) {
        byte[] buf = new byte[4096];
        try (in) {
            int n;
            while ((n = in.read(buf)) > 0) {
                if (out.length() < 4096) {
                    out.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                }
            }
        } catch (IOException ignored) {
            // 进程被 kill 时管道关闭，属正常
        }
    }

    @Override
    public String describe() {
        // argv 里可能带 token（curl -H "Authorization: …"），日志一律脱敏
        return "command " + cn.jokerhub.orzmclobby.Env.redact(String.join(" ", argv));
    }
}
