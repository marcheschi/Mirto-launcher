package com.mirto.launcher;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Stores the stdout/stderr of the BridgeLink client in a rotating file under
 * {@code data/logs}.
 *
 * <p>The launcher must always drain the client pipes: an unread pipe fills up
 * after a few KB and blocks the client on its next write, which looks like a
 * freeze. This writer is the sink of that drain thread, so the output is kept
 * even when the "Show Java Console" window is closed, and it is capped so a
 * chatty client cannot fill the disk.
 *
 * <p>Rotation is size based: the active file is
 * {@code client-<name>-<yyyyMMdd-HHmmss>.log}; when it reaches
 * {@link #DEFAULT_MAX_BYTES} the following data goes to {@code .1}, {@code .2}
 * and so on, and the oldest files beyond {@link #DEFAULT_MAX_FILES} are deleted.
 *
 * <p>Every write flushes, so the last messages of a crashing client are on disk.
 * A write error (read-only folder, full disk) is logged once and never thrown:
 * diagnostics must not break the launch.
 */
final class ClientLogWriter implements Closeable {

    private static final Logger LOG = LoggerFactory.getLogger(ClientLogWriter.class);

    /** Size of one client log file before rotation. */
    static final long DEFAULT_MAX_BYTES = 10L * 1024 * 1024;
    /** Number of client log files kept in the folder (active file included). */
    static final int DEFAULT_MAX_FILES = 20;

    private static final String FILE_PREFIX = "client-";

    private final File dir;
    private final String baseName;
    private final long maxBytes;
    private final int maxFiles;
    private final long startedAt;

    private OutputStream out;
    private long written;
    private int part;
    private boolean closed;
    private boolean writeErrorReported;

    ClientLogWriter(File dir, String connectionName) {
        this(dir, connectionName, DEFAULT_MAX_BYTES, DEFAULT_MAX_FILES, System.currentTimeMillis());
    }

    /** Testable constructor: fixed size limits and a fixed timestamp in the name. */
    ClientLogWriter(File dir, String connectionName, long maxBytes, int maxFiles, long timestamp) {
        this.dir = dir;
        this.maxBytes = Math.max(1L, maxBytes);
        this.maxFiles = Math.max(1, maxFiles);
        this.startedAt = timestamp;
        this.baseName = baseName(connectionName, timestamp);
    }

    /** Name of the first file of a session, e.g. {@code client-Prod-20261208-101500.log}. */
    static String baseName(String connectionName, long timestamp) {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date(timestamp));
        return FILE_PREFIX + sanitize(connectionName) + "-" + stamp + ".log";
    }

    /** Keeps letters, digits, dot, dash and underscore so the name is safe on every OS. */
    static String sanitize(String connectionName) {
        if (connectionName == null) {
            return "client";
        }
        StringBuilder sb = new StringBuilder();
        for (char c : connectionName.trim().toCharArray()) {
            sb.append(Character.isLetterOrDigit(c) || c == '.' || c == '_' || c == '-' ? c : '_');
        }
        String safe = sb.toString();
        return safe.isEmpty() ? "client" : safe;
    }

    /** Folder that holds the client logs and the JVM crash files. */
    File directory() {
        return dir;
    }

    /** File that receives the next write (adds the rotation suffix when rotated). */
    synchronized File currentFile() {
        return new File(dir, part == 0 ? baseName : baseName + "." + part);
    }

    synchronized void writeLine(String line) {
        byte[] bytes = (line + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
        write(bytes, 0, bytes.length);
    }

    synchronized void write(byte[] data) {
        write(data, 0, data.length);
    }

    synchronized void write(byte[] data, int off, int len) {
        if (closed || data == null || len <= 0) {
            return;
        }
        try {
            if (out == null) {
                open();
            }
            if (written > 0 && written + len > maxBytes) {
                rotate();
            }
            out.write(data, off, len);
            written += len;
            out.flush();
        } catch (IOException e) {
            reportWriteError(e);
            closeCurrent();
        }
    }

    /**
     * Writes the exit code of the client at the end of the file and closes it.
     * The launcher log gets the same information; this copy keeps the client file
     * self-contained when it is sent for analysis.
     */
    synchronized void finish(int exitCode, long durationMillis) {
        if (closed) {
            return;
        }
        writeLine("=== BridgeLink client exited with code " + exitCode
                + " after " + durationMillis + " ms ===");
        closeCurrent();
        closed = true;
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        closeCurrent();
    }

    private void open() throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IOException("Cannot create the log directory " + dir);
        }
        File file = currentFile();
        long existing = file.length();
        out = new BufferedOutputStream(new FileOutputStream(file, true));
        written = existing;
        if (existing == 0) {
            byte[] header = ("=== BridgeLink client output, started "
                    + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date(startedAt))
                    + " ===\n").getBytes(StandardCharsets.UTF_8);
            out.write(header, 0, header.length);
            written += header.length;
        }
        prune();
    }

    private void rotate() {
        closeCurrent();
        part++;
        try {
            open();
        } catch (IOException e) {
            reportWriteError(e);
            closeCurrent();
        }
    }

    private void closeCurrent() {
        if (out == null) {
            return;
        }
        try {
            out.flush();
            out.close();
        } catch (IOException e) {
            LOG.debug("Cannot close the client log {}: {}", currentFile(), e.getMessage());
        }
        out = null;
    }

    /** Deletes the oldest client logs once the folder holds more than {@link #maxFiles}. */
    private void prune() {
        File[] files = dir.listFiles((d, name) -> name.startsWith(FILE_PREFIX) && name.contains(".log"));
        if (files == null || files.length <= maxFiles) {
            return;
        }
        List<File> sorted = new ArrayList<>(Arrays.asList(files));
        sorted.sort(Comparator.comparingLong(File::lastModified).reversed()
                .thenComparing(File::getName, Comparator.reverseOrder()));
        for (int i = maxFiles; i < sorted.size(); i++) {
            File old = sorted.get(i);
            if (old.equals(currentFile())) {
                continue;
            }
            if (!old.delete()) {
                LOG.debug("Cannot delete the old client log {}", old);
            }
        }
    }

    private void reportWriteError(IOException e) {
        if (writeErrorReported) {
            LOG.debug("Client log write failed again in {}: {}", dir, e.getMessage());
            return;
        }
        writeErrorReported = true;
        LOG.warn("Cannot write the client output to {}: {}", dir, e.getMessage());
    }
}
