package cn.jokerhub.orzmclobby;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 凭据占位与日志脱敏。
 *
 * <p><b>只有一种占位</b>：{@code ${secret:NAME}}，值来自插件数据目录的 {@code secrets.json}
 * （见 {@link Secrets}）。刻意不支持 {@code ${env:…}} / {@code ${file:…}} —— 通用插件只保留
 * 一套凭据写法，用户不用猜、错误也少；容器部署把机密挂成 {@code secrets.json} 即可。
 */
public final class Env {

    private static final Pattern SECRET_PLACEHOLDER = Pattern.compile("\\$\\{secret:([A-Za-z0-9_.-]+)}");
    private static final Pattern ANY_PLACEHOLDER = Pattern.compile("\\$\\{secret:[^}]+}");

    private static final Pattern SECRET_QUERY = Pattern.compile(
            "(?i)([?&](?:apikey|api_key|key|token|password|secret)=)([^&]*)");
    // 头/键值形式：允许 "Authorization: Bearer xxx"，但必须止于空白或 '&'，
    // 否则会把 "?apikey=x&daemonId=y" 的后续参数一起吃掉。
    private static final Pattern SECRET_HEADER = Pattern.compile(
            "(?i)((?:authorization|apikey|x-api-key|x-auth-token)\\s*[:=]\\s*(?:bearer\\s+)?)([^&\\s]+)");
    /** 疑似明文密钥：查询串里 apikey/token/secret 后面紧跟着一个不像占位的内容。 */
    private static final Pattern PLAINTEXT_QUERY = Pattern.compile(
            "(?i)[?&](?:apikey|api_key|token|secret|password)=([^&${*][^&]*)");

    private Env() {
    }

    /** 展开所有 {@code ${secret:NAME}}；未定义的替换为空串（由 {@link #findMissing} 告警）。 */
    public static String expand(String raw, Secrets secrets) {
        if (raw == null || raw.indexOf("${") < 0) {
            return raw;
        }
        Matcher m = SECRET_PLACEHOLDER.matcher(raw);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String value = secrets == null ? "" : secrets.get(m.group(1));
            m.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** 未定义的密钥名（去重），用于在启动/重载时给出可执行的告警。 */
    public static List<String> findMissing(String raw, Secrets secrets) {
        List<String> missing = new ArrayList<>();
        if (raw == null) {
            return missing;
        }
        Matcher m = SECRET_PLACEHOLDER.matcher(raw);
        while (m.find()) {
            String name = m.group(1);
            if ((secrets == null || !secrets.has(name)) && !missing.contains(name)) {
                missing.add(name);
            }
        }
        return missing;
    }

    /** 是否还含占位（展开后正常情况下应为 false）。 */
    public static boolean hasPlaceholder(String raw) {
        return raw != null && ANY_PLACEHOLDER.matcher(raw).find();
    }

    /** 查询串里疑似写了明文密钥（既不是 {@code ${secret:…}} 也不是已脱敏的 {@code ***}）。 */
    public static boolean looksLikePlaintextSecret(String raw) {
        return raw != null && PLAINTEXT_QUERY.matcher(raw).find();
    }

    /** 日志用：把 URL 查询串/头里的密钥替换成 {@code ***}。 */
    public static String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String masked = SECRET_QUERY.matcher(text).replaceAll("$1***");
        return SECRET_HEADER.matcher(masked).replaceAll("$1***");
    }
}
