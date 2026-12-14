package cn.jokerhub.orzmclobby;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;

/**
 * 唯一的凭据来源：插件数据目录下的 {@code secrets.json}。
 *
 * <pre>
 * plugins/orzmclobby/secrets.json
 * {
 *   "paperPanelKey": "…",
 *   "foliaPanelKey": "…",
 *   "webhookToken": "…"
 * }
 * </pre>
 *
 * <p>设计取舍：
 * <ul>
 *   <li><b>只有一个文件</b>：不支持任意路径读取（过去那套 {@code ${file:/any/path}} 会把配置变成
 *       本地文件读取原语），也只认这一种凭据来源，避免"三套写法都有人用"。</li>
 *   <li><b>值不进日志</b>：{@link #names()} 只暴露键名，值永远不出现在日志里；
 *       引用方式是 {@code ${secret:paperPanelKey}}。</li>
 *   <li><b>可轮换</b>：{@code /orzmclobby reload} 重新读取本文件，不需要重启代理。</li>
 *   <li><b>权限体检</b>：POSIX 上 group/other 可读时告警一次（Windows 由实例目录 ACL 决定）。</li>
 * </ul>
 */
public final class Secrets {

    public static final String FILE_NAME = "secrets.yml";
    private static final String LEGACY_JSON = "secrets.json";
    private static final String TEMPLATE = "/secrets.yml";

    private static final Gson GSON = new Gson();

    private final Path file;
    private final Map<String, String> values;

    private Secrets(Path file, Map<String, String> values) {
        this.file = file;
        this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    /** 空集合（文件不存在或解析失败）：调用方据此关闭需要凭据的方向，而不是带着空串去认证。 */
    public static Secrets empty(Path dataDir) {
        return new Secrets(dataDir.resolve(FILE_NAME), Map.of());
    }

    /** 不带日志的加载（单测用；生产走 {@link #load(Path, Logger)}）。 */
    public static Secrets load(Path dataDir) {
        return load(dataDir, null);
    }

    public static Secrets load(Path dataDir, Logger logger) {
        Path file = dataDir.resolve(FILE_NAME);
        Path legacy = dataDir.resolve(LEGACY_JSON);
        try {
            if (!Files.isRegularFile(file) && Files.isRegularFile(legacy)) {
                Secrets migrated = readJson(legacy, logger);
                YamlFile.writeMap(file, new LinkedHashMap<>(migrated.values));
                if (logger != null) {
                    logger.warn("已把 {} 迁移为 {}（旧文件保留，确认无误后可删除）", LEGACY_JSON, FILE_NAME);
                }
                return migrated;
            }
            if (!Files.isRegularFile(file)) {
                YamlFile.copyResource(TEMPLATE, file);
                return new Secrets(file, Map.of());
            }
            checkPermissions(file, logger);
            Map<String, Object> raw = YamlFile.readMap(file);
            Map<String, String> cleaned = new LinkedHashMap<>();
            raw.forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null && !String.valueOf(v).isBlank()) {
                    cleaned.put(k.trim(), String.valueOf(v).trim());
                }
            });
            if (logger != null && !cleaned.isEmpty()) {
                logger.info("Loaded {} secret(s) from {}: {}", cleaned.size(), file,
                        String.join(", ", cleaned.keySet()));
            }
            return new Secrets(file, cleaned);
        } catch (IOException | RuntimeException e) {
            if (logger != null) {
                logger.error("Failed to read {} ({}), treating as empty.", file, e.toString());
            }
            return new Secrets(file, Map.of());
        }
    }

    private static Secrets readJson(Path legacy, Logger logger) throws IOException {
        String json = Files.readString(legacy, StandardCharsets.UTF_8);
        Map<String, String> parsed = GSON.fromJson(json, new TypeToken<Map<String, String>>() {
        }.getType());
        Map<String, String> cleaned = new LinkedHashMap<>();
        if (parsed != null) {
            parsed.forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null && !v.isBlank()) {
                    cleaned.put(k.trim(), v.trim());
                }
            });
        }
        if (logger != null && !cleaned.isEmpty()) {
            logger.info("Loaded {} secret(s) from {}", cleaned.size(), legacy);
        }
        return new Secrets(legacy, cleaned);
    }

    private static void checkPermissions(Path file, Logger logger) {
        try {
            Set<PosixFilePermission> perms = Files.getPosixFilePermissions(file);
            boolean loose = perms.contains(PosixFilePermission.GROUP_READ)
                    || perms.contains(PosixFilePermission.OTHERS_READ)
                    || perms.contains(PosixFilePermission.GROUP_WRITE)
                    || perms.contains(PosixFilePermission.OTHERS_WRITE);
            if (loose && logger != null) {
                logger.warn("{} 对同组/其他用户可读写，建议 chmod 600 {}", file, FILE_NAME);
            }
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows / 非 POSIX 文件系统：权限由实例目录 ACL 决定，这里不做判断
        }
    }

    public boolean has(String name) {
        return name != null && !values.getOrDefault(name, "").isEmpty();
    }

    public String get(String name) {
        return values.getOrDefault(name, "");
    }

    /** 只有键名，绝不含值。 */
    public Set<String> names() {
        return values.keySet();
    }

    public int size() {
        return values.size();
    }

    public Path file() {
        return file;
    }
}
