package cn.jokerhub.orzmclobby;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 模板漂移守卫：打包的 config.yml 必须能被解析，且解析结果与内置默认值**逐字段一致**。
 * 少了这个测试，改了 Config 默认值却忘了改模板，用户拿到的就是"文档与行为不符"。
 */
class ConfigYamlTest {

    private static final Gson GSON = new Gson();

    @Test
    void shippedTemplateMatchesBuiltInDefaults(@TempDir Path dir) throws Exception {
        String template = new String(getClass().getResourceAsStream("/config.yml").readAllBytes(),
                StandardCharsets.UTF_8);
        Path withTemplate = Files.createDirectories(dir.resolve("tpl"));
        Path minimal = Files.createDirectories(dir.resolve("min"));
        Files.writeString(withTemplate.resolve(Config.FILE_NAME), template, StandardCharsets.UTF_8);
        // 只写一个键：其余全部走内置默认值
        Files.writeString(minimal.resolve(Config.FILE_NAME), "enabled: true\n", StandardCharsets.UTF_8);

        assertEquals(GSON.toJson(Config.load(minimal)), GSON.toJson(Config.load(withTemplate)),
                "config.yml 模板与 Config 默认值不一致（改了默认值/新增字段记得同步模板）");
    }

    @Test
    void firstRunWritesCommentedTemplate(@TempDir Path dir) {
        Config cfg = Config.load(dir);
        assertTrue(Files.exists(dir.resolve(Config.FILE_NAME)));
        assertEquals(new Config().targetServer, cfg.targetServer);
    }

    @Test
    void jsonIsMigratedToYaml(@TempDir Path dir) throws Exception {
        // 旧格式：targets 为空 + targetServer=folia
        Files.writeString(dir.resolve("config.json"),
                "{\"targetServer\":\"folia\",\"tag\":\"ignored\"}".replace("\"tag\":\"ignored\"", "\"debug\":true"),
                StandardCharsets.UTF_8);
        Config cfg = Config.load(dir);
        assertEquals("folia", cfg.targetServer);
        assertTrue(cfg.debug);
        assertTrue(Files.exists(dir.resolve(Config.FILE_NAME)), "应自动生成 config.yml");
    }

    @Test
    void yamlValuesOverrideDefaults(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve(Config.FILE_NAME), """
                targetServer: folia
                waitingRoomMaxWaitSeconds: 120
                concurrency:
                  handoverPerSecond: 5
                  wakeBackoffSeconds: [5, 10]
                targets:
                  - server: paper
                    idle:
                      emptyMinutes: 3
                """, StandardCharsets.UTF_8);
        Config cfg = Config.load(dir);
        assertEquals("folia", cfg.targetServer);
        assertEquals(120L, cfg.waitingRoomMaxWaitSeconds);
        assertEquals(5, cfg.concurrency.handoverPerSecond);
        assertEquals(2, cfg.concurrency.wakeBackoffSeconds.size());
        assertEquals(1, cfg.targets.size());
        assertEquals("paper", cfg.targets.get(0).server);
        assertEquals(3, cfg.targets.get(0).idle.emptyMinutes);
        assertEquals(10, cfg.targets.get(0).idle.minUptimeMinutes, "未写的字段保留默认值");
    }

    @Test
    void secretsTemplateAndMigration(@TempDir Path dir) throws Exception {
        // 首次：写出带注释的模板，解析为空
        assertTrue(Secrets.load(dir).size() == 0);
        assertTrue(Files.exists(dir.resolve(Secrets.FILE_NAME)));

        // 写入真实键
        Files.writeString(dir.resolve(Secrets.FILE_NAME), "panelKey: \"abc\"\npaperRcon: def\n",
                StandardCharsets.UTF_8);
        Secrets s = Secrets.load(dir);
        assertEquals(2, s.size());
        assertEquals("abc", s.get("panelKey"));
        assertEquals("def", s.get("paperRcon"));

        // 旧 json 自动迁移
        Path other = Files.createDirectories(dir.resolve("legacy"));
        Files.writeString(other.resolve("secrets.json"), "{\"oldKey\":\"v\"}", StandardCharsets.UTF_8);
        Secrets migrated = Secrets.load(other);
        assertEquals("v", migrated.get("oldKey"));
        assertTrue(Files.exists(other.resolve(Secrets.FILE_NAME)));
    }
}
