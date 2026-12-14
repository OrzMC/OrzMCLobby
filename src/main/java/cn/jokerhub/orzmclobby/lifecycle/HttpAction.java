package cn.jokerhub.orzmclobby.lifecycle;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * 通用 HTTP 出口：面板（MCSManager 的 {@code protected_instance/open|stop}）、自建 webhook、
 * systemd 网关……都只是「方法 + URL + 头 + 可选 body」。
 *
 * <p>凭据放头部优先（{@code X-Api-Key} / {@code Authorization}），因为 URL 更容易被贴进 issue；
 * 也因此 {@link #describe()} 对头值一律打码。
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
    private final Map<String, String> headers;
    private final String body;
    private final int timeoutMs;

    public HttpAction(String verb, String url, Map<String, String> headers, String body, int timeoutMs) {
        this.verb = verb == null || verb.isBlank() ? "GET" : verb.toUpperCase(java.util.Locale.ROOT);
        this.url = url;
        this.headers = headers == null ? Map.of() : Map.copyOf(headers);
        this.body = body == null ? "" : body;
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
        this.headers.forEach(b::header);
        HttpRequest.BodyPublisher publisher = body.isEmpty()
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body, java.nio.charset.StandardCharsets.UTF_8);
        b.method(verb, publisher);
        HttpResponse<Void> resp = CLIENT.send(b.build(), HttpResponse.BodyHandlers.discarding());
        int code = resp.statusCode();
        if (code >= 200 && code < 300) {
            return true;
        }
        throw new HttpActionException(code);
    }

    @Override
    public String describe() {
        StringBuilder sb = new StringBuilder("http ").append(verb).append(' ')
                .append(cn.jokerhub.orzmclobby.Env.redact(url));
        if (!headers.isEmpty()) {
            sb.append(" headers=").append(String.join(",", headers.keySet()));
        }
        return sb.toString();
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
         * 认证/权限类错误重试也没用（密钥过期、开错实例）——上层应停止重试；
         * 其余错误（500「已经在运行」、502、超时）都是可重试的。
         */
        public boolean isPermanent() {
            return status == 401 || status == 403;
        }
    }
}
