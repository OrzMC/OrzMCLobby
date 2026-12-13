package cn.jokerhub.orzmclobby.lifecycle;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * 通用 HTTP 出口：面板（MCSManager 的 {@code protected_instance/open|stop}）、自建 webhook、
 * systemd 网关……都只是「方法 + URL」。
 *
 * <p>刻意不带任何面板专属参数：URL 里需要什么就写什么（{@code ?apikey=${env:...}&uuid=...}）。
 */
public final class HttpAction implements LifecycleAction {

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL)
            // 必须显式 1.1：默认 HTTP_2 会对明文地址先试 h2c upgrade，
            // MCSManager（Koa）收到 Upgrade 头直接关连接 → "header parser received no bytes"
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    private final String verb;
    private final String url;
    private final int timeoutMs;

    public HttpAction(String verb, String url, int timeoutMs) {
        this.verb = verb == null || verb.isBlank() ? "GET" : verb.toUpperCase(java.util.Locale.ROOT);
        this.url = url;
        this.timeoutMs = Math.max(500, timeoutMs);
    }

    @Override
    public String mode() {
        return "http";
    }

    @Override
    public boolean perform() throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(timeoutMs));
        // POST/PUT 给个空 body：面板的 stop/open 都接受空 body
        b.method(verb, HttpRequest.BodyPublishers.noBody());
        HttpResponse<Void> resp = CLIENT.send(b.build(), HttpResponse.BodyHandlers.discarding());
        int code = resp.statusCode();
        if (code >= 200 && code < 300) {
            return true;
        }
        throw new HttpActionException(code);
    }

    @Override
    public String describe() {
        return "http " + verb + " " + cn.jokerhub.orzmclobby.Env.redact(url);
    }

    /** 非 2xx：packaged 成异常是为了让上层日志能带上状态码，同时保持接口只有布尔返回。 */
    public static final class HttpActionException extends Exception {
        private final int status;

        HttpActionException(int status) {
            super("HTTP " + status);
            this.status = status;
        }

        public int status() {
            return status;
        }

        /**
         * 认证/权限类错误重试也没用（key 过期、开错了实例）——上层应停止重试；
         * 其余错误（500「已经在运行」、502、超时）都是可重试的。
         */
        public boolean isPermanent() {
            return status == 401 || status == 403;
        }
    }
}
