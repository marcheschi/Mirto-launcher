package com.mirto.launcher;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ordering rules of the client output: the console copy survives a closed window,
 * and the client log is closed once, after the last client line, with the exit code.
 */
class ProcessLauncherOutputTest {

    private static final long TIMESTAMP = 1765202400000L;

    @TempDir
    Path tempDir;

    private File logsDir() {
        return tempDir.resolve("logs").toFile();
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void aFailedConsoleWriteKeepsTheStream() {
        FlakyStream console = new FlakyStream(1);
        AtomicBoolean errorLogged = new AtomicBoolean(false);

        OutputStream afterFailure = ProcessLauncher.forward(console, bytes("first"), 5, errorLogged);
        assertSame(console, afterFailure, "the console stream must be kept, not dropped");
        assertTrue(errorLogged.get(), "the first failure must be reported");

        OutputStream afterRetry = ProcessLauncher.forward(afterFailure, bytes("second"), 6, errorLogged);
        assertSame(console, afterRetry);
        assertEquals("second", console.received.toString(StandardCharsets.UTF_8),
                "the output must reach the console again after a transient failure");
        assertEquals(2, console.attempts);
    }

    @Test
    void theConsoleErrorIsReportedOnlyOnce() {
        FlakyStream console = new FlakyStream(2);
        AtomicBoolean errorLogged = new AtomicBoolean(false);

        ProcessLauncher.forward(console, bytes("a"), 1, errorLogged);
        assertTrue(errorLogged.get());

        ProcessLauncher.forward(console, bytes("b"), 1, errorLogged);

        assertTrue(errorLogged.get(), "the flag stays set: further failures are not reported again");
        assertEquals(2, console.attempts, "the second write is still attempted");
    }

    @Test
    void withoutAConsoleTheOutputGoesOnlyToTheFile() {
        assertNull(ProcessLauncher.forward(null, bytes("x"), 1, new AtomicBoolean(false)));
    }

    @Test
    void theExitCodeIsWrittenAfterTheLastClientLine() throws Exception {
        ClientLogWriter writer = new ClientLogWriter(logsDir(), "prod", 1_000L, 20, TIMESTAMP);
        Thread drain = new Thread(() -> {
            sleep(60);
            writer.write(bytes("last line of the client"));
        }, "test-drain");

        drain.start();
        ProcessLauncher.finishClientLog(drain, writer, 1, 42L, 2_000L);

        String content = Files.readString(writer.currentFile().toPath(), StandardCharsets.UTF_8);
        int lastLine = content.indexOf("last line of the client");
        int footer = content.indexOf("exited with code 1 after 42 ms");
        assertTrue(lastLine >= 0, "the drain output must be in the file: " + content);
        assertTrue(footer > lastLine, "the exit code must come after the client output: " + content);
        assertEquals(1, countOccurrences(content, "=== BridgeLink client exited"), content);
    }

    @Test
    void aStuckDrainDoesNotHoldTheLogOpen() throws Exception {
        ClientLogWriter writer = new ClientLogWriter(logsDir(), "prod", 1_000L, 20, TIMESTAMP);
        Thread stuck = new Thread(() -> sleep(10_000), "test-stuck-drain");
        stuck.setDaemon(true);
        stuck.start();

        long begin = System.currentTimeMillis();
        ProcessLauncher.finishClientLog(stuck, writer, 3, 7L, 100L);

        assertTrue(System.currentTimeMillis() - begin < 5_000, "the wait must be bounded");
        String content = Files.readString(writer.currentFile().toPath(), StandardCharsets.UTF_8);
        assertTrue(content.contains("exited with code 3 after 7 ms"), content);
        stuck.interrupt();
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = text.indexOf(needle);
        while (index >= 0) {
            count++;
            index = text.indexOf(needle, index + needle.length());
        }
        return count;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Console stream that refuses the first writes and then works again. */
    private static final class FlakyStream extends OutputStream {
        private final ByteArrayOutputStream received = new ByteArrayOutputStream();
        private int failuresLeft;
        private int attempts;

        FlakyStream(int failuresLeft) {
            this.failuresLeft = failuresLeft;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[]{(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            attempts++;
            if (failuresLeft > 0) {
                failuresLeft--;
                throw new IOException("console window closed");
            }
            received.write(b, off, len);
        }
    }
}
