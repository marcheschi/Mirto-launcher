package com.mirto.launcher;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bundle is what the user sends us after a crash, so the selection rules
 * (which files, which are too big) and the content of {@code info.txt} are
 * checked without touching a real installation.
 */
class DiagnosticsBundleTest {

    @TempDir
    Path tempDir;

    private File folder(String name) throws IOException {
        Path path = tempDir.resolve(name);
        Files.createDirectories(path);
        return path.toFile();
    }

    private static File write(File dir, String name, String content) throws IOException {
        File file = new File(dir, name);
        Files.writeString(file.toPath(), content, StandardCharsets.UTF_8);
        return file;
    }

    private static Map<String, String> entries(File zip) throws IOException {
        Map<String, String> map = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                map.put(entry.getName(), new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return map;
    }

    @Test
    void bundleHoldsTheLauncherClientAndCrashLogs() throws Exception {
        File appFolder = folder("app");
        File logsFolder = folder("app/data/logs");
        write(appFolder, "mirto-launcher.log", "launcher line");
        write(appFolder, "settings.json", "{\"a\":1}");
        write(logsFolder, "mirto-launcher.2026-12-07.0.log.gz", "old launcher log");
        write(logsFolder, "client-Prod-20261208-101500.log", "client line");
        write(logsFolder, "client-Prod-20261208-101500.log.1", "client rotated");
        write(logsFolder, "hs_err_pid4242.log", "# Problematic frame");
        write(logsFolder, "java_pid4242.hprof", "dump");
        write(logsFolder, "unrelated.txt", "not a log");

        DiagnosticsBundle.Result result = DiagnosticsBundle.collect(
                folder("out"), Arrays.asList(appFolder, logsFolder), "details here", 10_000L, 0L);

        Map<String, String> entries = entries(result.zip());
        assertTrue(entries.containsKey(DiagnosticsBundle.INFO_ENTRY), entries.keySet().toString());
        assertEquals("launcher line", entries.get("logs/mirto-launcher.log"));
        assertEquals("old launcher log", entries.get("logs/mirto-launcher.2026-12-07.0.log.gz"));
        assertEquals("client line", entries.get("logs/client-Prod-20261208-101500.log"));
        assertEquals("client rotated", entries.get("logs/client-Prod-20261208-101500.log.1"));
        assertEquals("# Problematic frame", entries.get("logs/hs_err_pid4242.log"));
        assertEquals("dump", entries.get("logs/java_pid4242.hprof"));
        assertFalse(entries.containsKey("logs/unrelated.txt"), "only log files belong in the bundle");
        assertFalse(entries.containsKey("logs/settings.json"), "settings are not logs");
        assertTrue(result.skipped().isEmpty());
        assertTrue(entries.get(DiagnosticsBundle.INFO_ENTRY).contains("details here"));
    }

    @Test
    void sameNameFromTwoFoldersIsKeptTwice() throws Exception {
        File first = folder("portable/logs");
        File second = folder("appdata/logs");
        write(first, "client-Prod.log", "from app folder");
        write(second, "client-Prod.log", "from appdata");

        DiagnosticsBundle.Result result = DiagnosticsBundle.collect(
                folder("out"), Arrays.asList(first, second), null, 10_000L, 0L);

        Map<String, String> entries = entries(result.zip());
        assertEquals("from app folder", entries.get("logs/client-Prod.log"));
        assertEquals("from appdata", entries.get("logs/dup2-client-Prod.log"));
        assertEquals(3, entries.size(), entries.keySet().toString());
    }

    @Test
    void aFileTooBigIsListedButNotZipped() throws Exception {
        File logsFolder = folder("logs");
        write(logsFolder, "java_pid99.hprof", "this dump is longer than the limit");
        write(logsFolder, "hs_err_pid99.log", "small");

        DiagnosticsBundle.Result result = DiagnosticsBundle.collect(
                folder("out"), List.of(logsFolder), null, 10L, 0L);

        Map<String, String> entries = entries(result.zip());
        assertFalse(entries.containsKey("logs/java_pid99.hprof"));
        assertTrue(entries.containsKey("logs/hs_err_pid99.log"));
        assertEquals(1, result.skipped().size());
        assertTrue(result.skipped().get(0).contains("java_pid99.hprof"));
        assertTrue(entries.get(DiagnosticsBundle.INFO_ENTRY).contains("Not included"));
    }

    @Test
    void anEmptyBundleStillExplainsItself() throws Exception {
        DiagnosticsBundle.Result result = DiagnosticsBundle.collect(
                folder("out"), List.of(folder("empty")), "no logs yet", 1_000L, 0L);

        Map<String, String> entries = entries(result.zip());
        assertEquals(1, entries.size(), entries.keySet().toString());
        String info = entries.get(DiagnosticsBundle.INFO_ENTRY);
        assertTrue(info.contains("no logs yet"));
        assertTrue(info.contains("no log file found"), info);
        assertTrue(result.zip().isFile());
    }

    @Test
    void aMissingSourceFolderIsSkippedQuietly() throws Exception {
        File missing = tempDir.resolve("does-not-exist").toFile();

        DiagnosticsBundle.Result result = DiagnosticsBundle.collect(
                folder("out"), Arrays.asList(missing, null), null, 1_000L, 0L);

        assertTrue(result.zip().isFile());
        assertTrue(result.skipped().isEmpty());
    }

    @Test
    void aTargetThatIsAPlainFileFails() throws Exception {
        File blocked = write(folder("out"), "blocked.zip", "x");

        assertThrows(IOException.class, () -> DiagnosticsBundle.collect(
                blocked, List.of(folder("logs")), null, 1_000L, 0L));
    }

    @Test
    void zipNameCarriesTheDateAndTime() {
        long timestamp = LocalDateTime.of(2026, 12, 8, 10, 15, 0)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();

        assertEquals("mirto-diagnostics-20261208-101500.zip", DiagnosticsBundle.zipName(timestamp));
    }

    @Test
    void onlyLogsCrashFilesAndDumpsAreCandidates() {
        assertTrue(DiagnosticsBundle.isCandidate("mirto-launcher.log"));
        assertTrue(DiagnosticsBundle.isCandidate("mirto-launcher.2026-12-07.0.log.gz"));
        assertTrue(DiagnosticsBundle.isCandidate("client-Prod-20261208-101500.log"));
        assertTrue(DiagnosticsBundle.isCandidate("client-Prod-20261208-101500.log.2"));
        assertTrue(DiagnosticsBundle.isCandidate("hs_err_pid4242.log"));
        assertTrue(DiagnosticsBundle.isCandidate("replay_pid4242.log"));
        assertTrue(DiagnosticsBundle.isCandidate("java_pid4242.hprof"));

        assertFalse(DiagnosticsBundle.isCandidate("connections.json"));
        assertFalse(DiagnosticsBundle.isCandidate("icon.png"));
        assertFalse(DiagnosticsBundle.isCandidate(null));
    }

    @Test
    void environmentTextShowsTheJvmOptionsAndNoCredentials() {
        Connection connection = new Connection.Builder()
                .name("Prod")
                .address("prod.example:8443")
                .heapSize("2g")
                .jvmOptions("-Dfoo=bar -Xss2m")
                .username("admin")
                .password("s3cret")
                .notes("private remark")
                .useCustomJavaHome(true)
                .customJavaHome("/opt/jdk17")
                .sshTunnelCommand("ssh -L 8443:mirth:8443 root@node01")
                .build();

        String text = DiagnosticsBundle.describeEnvironment("1.9.7", List.of(connection),
                List.of(new File("/tmp/logs")));

        assertTrue(text.contains("Launcher version: 1.9.7"), text);
        assertTrue(text.contains("Name: Prod"));
        assertTrue(text.contains("-Xmx2g"), text);
        assertTrue(text.contains("-Dfoo=bar -Xss2m"), text);
        assertTrue(text.contains("java choice: custom"), text);
        assertTrue(text.contains("ssh tunnel: configured"), text);
        assertTrue(text.contains("JAVA_HOME:"), "the overriding variables must be visible");
        assertTrue(text.contains("/tmp/logs"));

        assertFalse(text.contains("admin"), "the username must not leave the machine");
        assertFalse(text.contains("s3cret"), "the password must not leave the machine");
        assertFalse(text.contains("private remark"));
        assertFalse(text.contains("root@node01"), "the tunnel command can hold a password");
    }

    @Test
    void environmentWithoutConnectionsSaysNone() {
        String text = DiagnosticsBundle.describeEnvironment(null, List.of(), List.of());

        assertTrue(text.contains("Launcher version: unknown"));
        assertTrue(text.contains("(none)"), text);
    }
}
