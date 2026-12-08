package com.mirto.launcher;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The client log is the only record of what BridgeLink printed before a crash,
 * so its file name, its rotation and its exit-code footer are checked here
 * without starting a client.
 */
class ClientLogWriterTest {

    private static final long TIMESTAMP = 1765202400000L;

    @TempDir
    Path tempDir;

    private File logsDir() {
        return tempDir.resolve("logs").toFile();
    }

    private static String read(File file) throws IOException {
        return Files.readString(file.toPath(), StandardCharsets.UTF_8);
    }

    @Test
    void writesTheClientOutputIntoTheLogsFolder() throws Exception {
        ClientLogWriter writer = new ClientLogWriter(logsDir(), "Prod", 1_000L, 20, TIMESTAMP);

        writer.write("Loading extensions...".getBytes(StandardCharsets.UTF_8));
        writer.close();

        File file = writer.currentFile();
        assertEquals(logsDir(), file.getParentFile());
        assertTrue(file.isFile(), "the client log must exist after a write");

        String content = read(file);
        assertTrue(content.startsWith("=== BridgeLink client output, started"),
                "the file must open with a header, got: " + content);
        assertTrue(content.contains("Loading extensions..."));
    }

    @Test
    void connectionNameIsSanitizedForFileNames() {
        assertEquals("Prod", ClientLogWriter.sanitize(" Prod "));
        assertEquals("a_b_c", ClientLogWriter.sanitize("a/b:c"));
        assertEquals("client", ClientLogWriter.sanitize("   "));
        assertEquals("client", ClientLogWriter.sanitize(null));

        String name = ClientLogWriter.baseName("Prod 1", TIMESTAMP);
        assertTrue(name.startsWith("client-Prod_1-"), name);
        assertTrue(name.endsWith(".log"), name);
        assertFalse(name.contains(" "), name);
    }

    @Test
    void rotatesWhenTheActiveFileReachesItsSizeLimit() throws Exception {
        String base = ClientLogWriter.baseName("prod", TIMESTAMP);
        ClientLogWriter writer = new ClientLogWriter(logsDir(), "prod", 100L, 20, TIMESTAMP);

        for (int i = 0; i < 5; i++) {
            writer.write("0123456789".getBytes(StandardCharsets.UTF_8));
        }
        writer.close();

        assertTrue(new File(logsDir(), base).isFile(), "first file missing: " + listDir());
        assertTrue(new File(logsDir(), base + ".1").isFile(), "no rotation happened: " + listDir());
        assertTrue(read(new File(logsDir(), base + ".1")).contains("0123456789"));
    }

    @Test
    void filesBeyondTheLimitAreDeleted() throws Exception {
        File[] old = new File[5];
        for (int i = 0; i < old.length; i++) {
            old[i] = new File(logsDir(), "client-old-" + i + ".log");
            Files.createDirectories(logsDir().toPath());
            Files.writeString(old[i].toPath(), "old");
            assertTrue(old[i].setLastModified(TIMESTAMP - (i + 1) * 10_000L));
        }

        ClientLogWriter writer = new ClientLogWriter(logsDir(), "prod", 1_000L, 2, TIMESTAMP);
        writer.write("new".getBytes(StandardCharsets.UTF_8));
        writer.close();

        File[] remaining = logsDir().listFiles((d, name) -> name.startsWith("client-"));
        assertEquals(2, remaining == null ? 0 : remaining.length, "only the newest files must survive: " + listDir());
        assertTrue(writer.currentFile().isFile(), "the active file must never be deleted");
    }

    @Test
    void exitCodeIsWrittenAtTheEndOfTheLog() throws Exception {
        ClientLogWriter writer = new ClientLogWriter(logsDir(), "prod", 1_000L, 20, TIMESTAMP);

        writer.write("Exception in thread \"main\"".getBytes(StandardCharsets.UTF_8));
        writer.finish(1, 2_500L);

        String content = read(writer.currentFile());
        assertTrue(content.contains("Exception in thread \"main\""));
        assertTrue(content.contains("exited with code 1 after 2500 ms"), content);
    }

    @Test
    void theFileIsClosedOnceEvenIfFinishIsCalledTwice() throws Exception {
        ClientLogWriter writer = new ClientLogWriter(logsDir(), "prod", 1_000L, 20, TIMESTAMP);

        writer.write("crash".getBytes(StandardCharsets.UTF_8));
        writer.finish(1, 100L);
        long size = writer.currentFile().length();
        writer.finish(1, 100L);
        writer.close();

        assertEquals(size, writer.currentFile().length(), "a second close must not add anything");
        String content = read(writer.currentFile());
        assertEquals(1, content.split("exited with code", -1).length - 1, content);
    }

    @Test
    void nothingIsWrittenAfterFinish() throws Exception {
        ClientLogWriter writer = new ClientLogWriter(logsDir(), "prod", 1_000L, 20, TIMESTAMP);

        writer.finish(0, 10L);
        File file = writer.currentFile();
        long size = file.length();
        writer.write("late".getBytes(StandardCharsets.UTF_8));
        writer.writeLine("late line");

        assertEquals(size, file.length(), "the log must stay closed after the exit footer");
        assertFalse(read(file).contains("late"));
    }

    @Test
    void anUnwritableFolderNeverBreaksTheLaunch() throws Exception {
        File notAFolder = tempDir.resolve("blocked").toFile();
        Files.writeString(notAFolder.toPath(), "x");

        ClientLogWriter writer = new ClientLogWriter(notAFolder, "prod", 100L, 5, TIMESTAMP);
        writer.write("test".getBytes(StandardCharsets.UTF_8));
        writer.finish(3, 20L);
        writer.close();

        assertFalse(writer.currentFile().isFile(), "no file can be created under a plain file");
    }

    private String listDir() {
        String[] names = logsDir().list();
        return names == null ? "[]" : String.join(", ", names);
    }
}
