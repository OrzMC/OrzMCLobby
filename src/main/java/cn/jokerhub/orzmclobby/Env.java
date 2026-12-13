package cn.jokerhub.orzmclobby;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 环境变量占位与日志脱敏。
 *
 * <p>配置里的密钥一律写 {@code ${env:NAME}}，真实值只留在宿主机的 {@code .env}/容器环境里，
 * 配置文件可以安全入库。
 */
public final class Env {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{env:([A-Za-z_][A-Za-z0-9_]*)}");
    private static final Pattern SECRET_QUERY = Pattern.compile(
            "(?i)([?&](?:apikey|api_key|key|token|password|secret)=)([^&]*)");
    // 头/键值形式：允许 "Authorization: Bearer xxx"，但必须止于空白或 '&'，
    // 否则会把 "?apikey=x&daemonId=y" 的后续参数一起吃掉。
    private static final Pattern SECRET_HEADER = Pattern.compile(
            "(?i)((?:authorization|apikey|x-api-key)\\s*[:=]\\s*(?:bearer\\s+)?)([^&\\s]+)");

    private Env() {
    }

    /** 展开 {@code ${env:NAME}}；缺失时返回空串并留一条调用方可读的痕迹（不做 I/O）。 */
    public static String expand(String raw) {
        if (raw == null || raw.indexOf("${env:") < 0) {
            return raw;
        }
        Matcher m = PLACEHOLDER.matcher(raw);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String value = System.getenv(m.group(1));
            m.appendReplacement(out, Matcher.quoteReplacement(value == null ? "" : value));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** 展开后是否仍然含未解析的占位（配置写错时用来给出可执行提示）。 */
    public static boolean hasPlaceholder(String raw) {
        return raw != null && PLACEHOLDER.matcher(raw).find();
    }

    /** 日志用：把 URL 查询串/头里的密钥替换成 {@code ***}。 */
    public static String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String masked = SECRET_QUERY.matcher(text).replaceAll("$1***");
        return SECRET_HEADER.matcher(masked).replaceAll("$1***");
    }

    /** 环境变量缺失时给出一条明确的告警文本（不含值）。 */
    public static String missingEnv(String raw) {
        Matcher m = PLACEHOLDER.matcher(raw == null ? "" : raw);
        StringBuilder names = new StringBuilder();
        while (m.find()) {
            if (names.length() > 0) {
                names.append(", ");
            }
            names.append(m.group(1).toUpperCase(Locale.ROOT));
        }
        return names.length() == 0 ? "" : names.toString();
    }
}
