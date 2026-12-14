package cn.jokerhub.orzmclobby;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SecretsAndEnvTest {

    @Test
    void loadsNamedSecretsAndOnlyExposesNames(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve(Secrets.FILE_NAME),
                "{\"paperPanelKey\":\" k-123 \", \"foliaPanelKey\":\"f-456\"}", StandardCharsets.UTF_8);
        Secrets secrets = Secrets.load(dir, org.slf4j.helpers.NOPLogger.NOP_LOGGER);
        assertEquals(2, secrets.size());
        assertEquals("k-123", secrets.get("paperPanelKey"));
        assertTrue(secrets.has("foliaPanelKey"));
        assertFalse(secrets.has("missing"));
        assertTrue(secrets.names().contains("paperPanelKey"));
    }

    @Test
    void missingFileIsEmptyNotFatal(@TempDir Path dir) {
        Secrets secrets = Secrets.load(dir, org.slf4j.helpers.NOPLogger.NOP_LOGGER);
        assertEquals(0, secrets.size());
        assertEquals("", secrets.get("any"));
    }

    @Test
    void expandsSecretPlaceholder(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve(Secrets.FILE_NAME), "{\"k\":\"s3cret\"}", StandardCharsets.UTF_8);
        Secrets secrets = Secrets.load(dir, org.slf4j.helpers.NOPLogger.NOP_LOGGER);
        assertEquals("http://h/open?apikey=s3cret&uuid=u",
                Env.expand("http://h/open?apikey=${secret:k}&uuid=u", secrets));
        assertEquals(List.of(), Env.findMissing("http://h/open?apikey=${secret:k}", secrets));
    }

    @Test
    void unknownSecretBecomesEmptyAndIsReported(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve(Secrets.FILE_NAME), "{\"k\":\"s3cret\"}", StandardCharsets.UTF_8);
        Secrets secrets = Secrets.load(dir, org.slf4j.helpers.NOPLogger.NOP_LOGGER);
        assertEquals("apikey=", Env.expand("apikey=${secret:nope}", secrets));
        assertEquals(List.of("nope"), Env.findMissing("apikey=${secret:nope}", secrets));
    }

    @Test
    void plaintextSecretIsDetected() {
        assertTrue(Env.looksLikePlaintextSecret("http://h/open?apikey=SECRET123&uuid=u"));
        assertFalse(Env.looksLikePlaintextSecret("http://h/open?apikey=${secret:k}&uuid=u"));
        assertFalse(Env.looksLikePlaintextSecret("http://h/open?apikey=***&uuid=u"));
        assertFalse(Env.looksLikePlaintextSecret("http://h/open?uuid=u"));
    }

    @Test
    void redactsQueryAndHeaderSecrets() {
        String url = "http://127.0.0.1:23333/api/protected_instance/open?apikey=SECRET123&daemonId=d&uuid=u";
        String masked = Env.redact(url);
        assertFalse(masked.contains("SECRET123"), masked);
        assertTrue(masked.contains("apikey=***"), masked);
        assertTrue(masked.contains("daemonId=d"), masked);

        String header = "Authorization: Bearer abc.def";
        assertEquals("Authorization: Bearer ***", Env.redact(header));
    }

}
