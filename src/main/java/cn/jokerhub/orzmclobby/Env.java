package cn.jokerhub.orzmclobby;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 密钥占位与日志脱敏。
 *
 * <p>支持两种占位，真实值都不进仓库：
 * <ul>
 *   <li>{@code ${env:NAME}} —— 容器环境变量（MCSM 实例的 {@code docker.env}）；</li>
 *   <li>{@code ${file:PATH}} —— 读一个文件并去掉首尾空白。相对路径按插件数据目录
 *       （{@code plugins/orzmclobby/}）解析；文件在实例目录里、随实例迁移、不进 git，
 *       也不会像环境变量那样出现在 {@code docker inspect} 里。</li>
 * </ul>
 */
public final class Env {

    private static final Pattern ENV_PLACEHOLDER = Pattern.compile("\\$\\{env:([A-Za-z_][A-Za-z0-9_]*)}");
    private static final Pattern FILE_PLACEHOLDER = Pattern.compile("\\$\\{file:([^}]+)}");
    /** 任意占位（用于判断"是否还有没展开的东西"）。 */
    private static final Pattern ANY_PLACEHOLDER = Pattern.compile("\\$\\{(?:env|file):[^}]+}");

    private static final Pattern SECRET_QUERY = Pattern.compile(
            "(?i)([?&](?:apikey|api_key|key|token|password|secret)=)([^&]*)");
    // 头/键值形式：允许 "Authorization: Bearer xxx"，但必须止于空白或 '&'，
    // 否则会把 "?apikey=x&daemonId=y" 的后续参数一起吃掉。
    private static final Pattern SECRET_HEADER = Pattern.compile(
            "(?i)((?:authorization|apikey|x-api-key)\\s*[:=]\\s*(?:bearer\\s+)?)([^&\\s]+)");

    private Env() {
    }

    /** 展开所有占位；缺失的占位替换成空串（随后由 {@link #findMissing} 报出来）。 */
    public static String expand(String raw, Path baseDir) {
        if (raw == null || raw.indexOf("${") < 0) {
            return raw;
        }
        String withEnv = replace(raw, ENV_PLACEHOLDER, group -> System.getenv(group));
        return replace(withEnv, FILE_PLACEHOLDER, group -> readSecretFile(baseDir, group));
    }

    private static String readSecretFile(Path baseDir, String spec) {
        if (spec == null || spec.isBlank()) {
            return "";
        }
        String trimmed = spec.trim();
        Path path;
        try {
            Path raw = Path.of(trimmed);
            path = raw.isAbsolute() ? raw : (baseDir == null ? raw : baseDir.resolve(trimmed));
        } catch (RuntimeException e) {
            return "";
        }
        try {
            if (!Files.isRegularFile(path)) {
                return "";
            }
            return Files.readString(path, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    private interface Lookup {
        String get(String key);
    }

    private static String replace(String raw, Pattern pattern, Lookup lookup) {
        Matcher m = pattern.matcher(raw);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String value = lookup.get(m.group(1));
            m.appendReplacement(out, Matcher.quoteReplacement(value == null ? "" : value));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** 展开后仍未解析（值为空）的占位，用于给出可执行的告警文本。 */
    public static List<String> findMissing(String raw, Path baseDir) {
        List<String> missing = new ArrayList<>();
        if (raw == null) {
            return missing;
        }
        Matcher env = ENV_PLACEHOLDER.matcher(raw);
        while (env.find()) {
            if (System.getenv(env.group(1)) == null) {
                missing.add("ENV " + env.group(1));
            }
        }
        Matcher file = FILE_PLACEHOLDER.matcher(raw);
        while (file.find()) {
            if (readSecretFile(baseDir, file.group(1)).isEmpty()) {
                missing.add("FILE " + file.group(1).trim());
            }
        }
        return missing;
    }

    /** 是否还含未展开的占位（正常情况下 {@link #expand} 之后不该再有）。 */
    public static boolean hasPlaceholder(String raw) {
        return raw != null && ANY_PLACEHOLDER.matcher(raw).find();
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
