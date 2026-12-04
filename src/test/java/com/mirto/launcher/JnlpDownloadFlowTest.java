package com.mirto.launcher;

import com.mirto.launcher.interfaces.Progress;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end test of the JNLP download flow against a local HTTP server: the
 * descriptor is parsed, the core and extension JARs are fetched, verified and
 * laid out in the cache, and the resulting classpath/folder layout is asserted.
 */
class JnlpDownloadFlowTest {

    private static final byte[] CORE_JAR = "core-jar-content".getBytes(StandardCharsets.UTF_8);
    private static final byte[] EXT_JAR = "extension-jar-content".getBytes(StandardCharsets.UTF_8);

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    @TempDir
    Path temp;

    private static String sha256(byte[] bytes) {
        try {
            return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String startServer(String mainJnlp) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String extJnlp = "<?xml version=\"1.0\"?><jnlp version=\"1.0\"><resources>"
                + "<jar href=\"x.jar\" sha256=\"" + sha256(EXT_JAR) + "\"/>"
                + "</resources></jnlp>";

        serve("/webstart.jnlp", mainJnlp.getBytes(StandardCharsets.UTF_8));
        serve("/webstart/client-lib/a.jar", CORE_JAR);
        serve("/extensions/ext.jnlp", extJnlp.getBytes(StandardCharsets.UTF_8));
        serve("/webstart/extensions/x.jar", EXT_JAR);
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void serve(String path, byte[] body) {
        server.createContext(path, exchange -> respond(exchange, body));
    }

    private static void respond(HttpExchange exchange, byte[] body) throws IOException {
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static String descriptor(String version, String coreJarSha, String extensionHref) {
        String extension = extensionHref == null ? "" : "<extension href=\"" + extensionHref + "\"/>";
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<jnlp codebase=\"https://prod:8443\" version=\"" + version + "\">"
                + "<information><title>Mirth Connect</title></information>"
                + "<resources><jar href=\"client-lib/a.jar\" sha256=\"" + coreJarSha + "\"/></resources>"
                + extension
                + "<application-desc main-class=\"com.example.Main\">"
                + "<argument>https://prod:8443</argument>"
                + "</application-desc></jnlp>";
    }

    private static final class RecordingProgress implements Progress {
        double last = -1;
        int texts;

        @Override
        public void updateProgressBar(double progress) {
            last = progress;
        }

        @Override
        public void updateProgressText(String message) {
            texts++;
        }
    }

    @Test
    void downloadsCoreAndExtensionJarsAndBuildsTheClasspath() throws Exception {
        String host = startServer(descriptor("4.5.2", sha256(CORE_JAR), "extensions/ext.jnlp"));
        Path cache = temp.resolve("cache");
        RecordingProgress progress = new RecordingProgress();

        CodeBase codeBase = new DownloadJNLP(host, cache.toFile(), false).handle(progress);

        assertEquals("com.example.Main", codeBase.getMainClass());
        assertEquals("4.5.2", codeBase.getVersion());
        assertEquals(Collections.singletonList("https://prod:8443"), codeBase.getArguments());
        assertEquals(host, codeBase.getHost());

        Path coreJar = cache.resolve("4.5.2/core/a.jar");
        Path extJar = cache.resolve("4.5.2/extensions/ext/x.jar");
        assertTrue(Files.isRegularFile(coreJar), "core jar should be cached at " + coreJar);
        assertTrue(Files.isRegularFile(extJar), "extension jar should be cached at " + extJar);
        assertArrayEquals(CORE_JAR, Files.readAllBytes(coreJar));
        assertArrayEquals(EXT_JAR, Files.readAllBytes(extJar));

        assertEquals(2, codeBase.getClasspath().size());
        assertTrue(codeBase.getClasspath().contains(coreJar.toFile().getAbsolutePath()));
        assertTrue(codeBase.getClasspath().contains(extJar.toFile().getAbsolutePath()));

        assertEquals(1.0, progress.last, 1e-9, "progress should end at 100%");
        assertTrue(progress.texts > 0, "progress text should be reported");
    }

    @Test
    void hashMismatchRejectsTheJarAndDeletesIt() throws Exception {
        // The descriptor advertises the hash of different bytes: the JAR must be
        // rejected instead of being loaded into the BridgeLink classpath.
        String host = startServer(descriptor("4.5.2", sha256("tampered".getBytes(StandardCharsets.UTF_8)), null));
        Path cache = temp.resolve("cache2");

        CodeBase codeBase = new DownloadJNLP(host, cache.toFile(), false).handle(new RecordingProgress());

        assertTrue(codeBase.getClasspath().isEmpty());
        assertFalse(Files.exists(cache.resolve("4.5.2/core/a.jar")));
    }

    @Test
    void maliciousDescriptorWithExternalEntityIsRejected() throws Exception {
        String xxe = "<?xml version=\"1.0\"?>"
                + "<!DOCTYPE jnlp [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>"
                + "<jnlp><information><title>&xxe;</title></information></jnlp>";
        String host = startServer(xxe);

        assertThrows(SAXException.class,
                () -> new DownloadJNLP(host, temp.resolve("cache3").toFile(), false)
                        .handle(new RecordingProgress()));
    }

    @Test
    void cancelledDownloadAbortsBeforeTouchingTheNetwork() throws Exception {
        String host = startServer(descriptor("4.5.2", sha256(CORE_JAR), null));
        DownloadJNLP download = new DownloadJNLP(host, temp.resolve("cache4").toFile(), false);
        download.cancel();

        assertThrows(InterruptedException.class, () -> download.handle(new RecordingProgress()));
    }
}
