package cn.jokerhub.orzmclobby;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EnvTest {

    @Test
    void expandsExistingVariable(@TempDir Path dir) {
        // PATH 在所有平台上都存在
        String path = System.getenv("PATH");
        assertEquals(path, Env.expand("${env:PATH}", dir));
    }

    @Test
    void missingVariableBecomesEmpty(@TempDir Path dir) {
        assertEquals("", Env.expand("${env:ORZMC_NOT_SET_XYZ}", dir));
        assertEquals("http://h/api?k=", Env.expand("http://h/api?k=${env:ORZMC_NOT_SET_XYZ}", dir));
        assertEquals(java.util.List.of("ENV ORZMC_NOT_SET_XYZ"),
                Env.findMissing("http://h/api?k=${env:ORZMC_NOT_SET_XYZ}", dir));
    }

    @Test
    void readsSecretFileRelativeToDataDir(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("panel.key"), "  s3cret-token\n", java.nio.charset.StandardCharsets.UTF_8);
        String url = Env.expand("http://h/open?apikey=${file:panel.key}&uuid=u", dir);
        assertEquals("http://h/open?apikey=s3cret-token&uuid=u", url);
        assertTrue(Env.findMissing("http://h/open?apikey=${file:panel.key}", dir).isEmpty());
    }

    @Test
    void missingSecretFileIsReportedNotThrown(@TempDir Path dir) {
        assertEquals("http://h/open?apikey=&uuid=u", Env.expand("http://h/open?apikey=${file:nope.key}&uuid=u", dir));
        assertEquals(java.util.List.of("FILE nope.key"), Env.findMissing("${file:nope.key}", dir));
    }

    @Test
    void placeholderDetection(@TempDir Path dir) {
        assertTrue(Env.hasPlaceholder("x=${env:A}"));
        assertTrue(Env.hasPlaceholder("x=${file:a.key}"));
        assertFalse(Env.hasPlaceholder("x=plain"));
    }

    @Test
    void redactsQuerySecrets(@TempDir Path dir) {
        String url = "http://127.0.0.1:23333/api/protected_instance/open?apikey=SECRET123&daemonId=d&uuid=u";
        String masked = Env.redact(url);
        assertFalse(masked.contains("SECRET123"), masked);
        assertTrue(masked.contains("apikey=***"), masked);
        // 非密钥参数保持可读，便于排障
        assertTrue(masked.contains("daemonId=d"), masked);
        assertTrue(masked.contains("uuid=u"), masked);
    }
}
