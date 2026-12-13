package cn.jokerhub.orzmclobby;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class EnvTest {

    @Test
    void expandsExistingVariable() {
        // PATH 在所有平台上都存在
        String path = System.getenv("PATH");
        assertEquals(path, Env.expand("${env:PATH}"));
    }

    @Test
    void missingVariableBecomesEmpty() {
        assertEquals("", Env.expand("${env:ORZMC_NOT_SET_XYZ}"));
        assertEquals("http://h/api?k=", Env.expand("http://h/api?k=${env:ORZMC_NOT_SET_XYZ}"));
    }

    @Test
    void placeholderDetection() {
        assertTrue(Env.hasPlaceholder("x=${env:A}"));
        assertFalse(Env.hasPlaceholder("x=plain"));
        assertEquals("ORZMC_NOT_SET_XYZ", Env.missingEnv("x=${env:ORZMC_NOT_SET_XYZ}"));
    }

    @Test
    void redactsQuerySecrets() {
        String url = "http://127.0.0.1:23333/api/protected_instance/open?apikey=SECRET123&daemonId=d&uuid=u";
        String masked = Env.redact(url);
        assertFalse(masked.contains("SECRET123"), masked);
        assertTrue(masked.contains("apikey=***"), masked);
        // 非密钥参数保持可读，便于排障
        assertTrue(masked.contains("daemonId=d"), masked);
        assertTrue(masked.contains("uuid=u"), masked);
    }
}
