package com.mirto.launcher;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Builds the zip file that a user sends us after a crash: launcher log, client
 * logs, JVM crash files, heap dumps and the JVM options actually used.
 *
 * <p>Everything is written into one archive so the reporter copies one file
 * instead of hunting for logs in several folders. The archive always contains
 * {@code info.txt}, which says which folders were searched and what was left out,
 * so an empty bundle is still an answer ("there was no hs_err anywhere").
 *
 * <p>Credentials are never written: connection names, heap size and JVM options
 * are included, usernames, passwords and notes are not.
 */
public final class DiagnosticsBundle {

    private static final Logger LOG = LoggerFactory.getLogger(DiagnosticsBundle.class);

    static final String INFO_ENTRY = "info.txt";
    /** Files bigger than this (a heap dump can be gigabytes) are listed, not zipped. */
    static final long DEFAULT_MAX_FILE_BYTES = 200L * 1024 * 1024;

    private DiagnosticsBundle() {
    }

    /** What was put in the archive and what was left out. */
    public record Result(File zip, List<String> included, List<String> skipped) {
    }

    /** Collects the bundle in {@code targetDir} with the default size limit. */
    public static Result collect(File targetDir, List<File> sourceDirs, String details) throws IOException {
        return collect(targetDir, sourceDirs, details, DEFAULT_MAX_FILE_BYTES, System.currentTimeMillis());
    }

    /** Testable variant: explicit size limit and timestamp for the file name. */
    static Result collect(File targetDir, List<File> sourceDirs, String details, long maxFileBytes,
                          long nowMillis) throws IOException {
        if (targetDir == null || (!targetDir.isDirectory() && !targetDir.mkdirs() && !targetDir.isDirectory())) {
            throw new IOException("Cannot create the folder for the bundle: " + targetDir);
        }

        File zip = new File(targetDir, zipName(nowMillis));
        List<String> included = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        List<File> dirs = uniqueFolders(sourceDirs);

        try (ZipOutputStream out = new ZipOutputStream(
                new BufferedOutputStream(new FileOutputStream(zip)))) {
            Set<String> usedNames = new LinkedHashSet<>();
            for (File dir : dirs) {
                for (File file : candidates(dir)) {
                    String entry = uniqueEntryName(usedNames, file.getName());
                    if (file.length() > maxFileBytes) {
                        skipped.add(file.getAbsolutePath() + " (" + file.length()
                                + " bytes: too big for the bundle, copy it separately)");
                        continue;
                    }
                    writeFileEntry(out, entry, file);
                    included.add(entry + " (" + file.length() + " bytes)");
                }
            }
            writeTextEntry(out, INFO_ENTRY, infoText(details, included, skipped, dirs, nowMillis));
            included.add(0, INFO_ENTRY);
        }
        LOG.info("Diagnostics bundle written to {} ({} entries, {} skipped)", zip, included.size(), skipped.size());
        return new Result(zip, included, skipped);
    }

    /** Name of the archive, e.g. {@code mirto-diagnostics-20261208-101500.zip}. */
    static String zipName(long nowMillis) {
        return "mirto-diagnostics-"
                + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date(nowMillis)) + ".zip";
    }

    /** True for the files that belong in a diagnostic bundle. */
    static boolean isCandidate(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.equals("mirto-launcher.log")) {
            return true;
        }
        if (lower.startsWith("mirto-launcher.") && (lower.endsWith(".log") || lower.endsWith(".log.gz"))) {
            return true;
        }
        if (lower.startsWith("client-") && lower.contains(".log")) {
            return true;
        }
        if (lower.startsWith("hs_err_pid") || lower.startsWith("replay_pid")) {
            return true;
        }
        return lower.endsWith(".hprof");
    }

    /**
     * Text header of the bundle: environment, resolved JVM options per connection
     * and the folders that were searched. Usernames and passwords are not included.
     */
    static String describeEnvironment(String launcherVersion, Collection<Connection> connections,
                                      List<File> folders) {
        StringBuilder sb = new StringBuilder();
        sb.append("Mirto-Launcher diagnostics\n");
        sb.append("Generated: ")
                .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date())).append('\n');
        sb.append("Launcher version: ").append(StringUtils.defaultIfBlank(launcherVersion, "unknown")).append('\n');
        sb.append("OS: ").append(System.getProperty("os.name", "?")).append(' ')
                .append(System.getProperty("os.version", "?")).append(" (")
                .append(System.getProperty("os.arch", "?")).append(")\n");
        sb.append("Launcher Java: ").append(System.getProperty("java.version", "?")).append(" (")
                .append(System.getProperty("java.vendor", "?")).append(", ")
                .append(System.getProperty("sun.arch.data.model", "?")).append(" bit)\n");
        sb.append("Working folder: ").append(System.getProperty("user.dir", "?")).append('\n');
        sb.append("Free RAM: ").append(Runtime.getRuntime().freeMemory() / (1024 * 1024)).append(" MB\n\n");

        sb.append("--- Variables that can change the client JVM options ---\n");
        for (String name : Arrays.asList("JAVA_HOME", "_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS")) {
            String value = System.getenv(name);
            sb.append(name).append(": ")
                    .append(StringUtils.isBlank(value) ? "(not set)" : value).append('\n');
        }

        sb.append("\n--- Connections ---\n");
        if (connections == null || connections.isEmpty()) {
            sb.append("(none)\n");
        } else {
            for (Connection connection : connections) {
                appendConnection(sb, connection);
            }
        }

        sb.append("\n--- Folders searched for logs ---\n");
        if (folders == null || folders.isEmpty()) {
            sb.append("(none)\n");
        } else {
            for (File folder : folders) {
                sb.append(folder.getAbsolutePath()).append(folder.isDirectory() ? "" : " (missing)")
                        .append('\n');
            }
        }
        return sb.toString();
    }

    private static void appendConnection(StringBuilder sb, Connection connection) {
        if (connection == null) {
            return;
        }
        boolean custom = connection.isUseCustomJavaHome();
        String bundled = StringUtils.defaultIfBlank(connection.getJavaHomeBundledValue(), "Java 17");
        JavaConfig javaConfig = new JavaConfig(
                StringUtils.defaultIfBlank(connection.getHeapSize(), "512m"),
                bundled,
                StringUtils.defaultIfBlank(connection.getJvmOptions(), ""),
                custom ? connection.getCustomJavaHome() : null);
        List<String> options = javaConfig.getJvmOptionsList();

        sb.append("Name: ").append(StringUtils.defaultIfBlank(connection.getName(), "(unnamed)")).append('\n');
        sb.append("  address: ").append(StringUtils.defaultIfBlank(connection.getAddress(), "(none)")).append('\n');
        sb.append("  heap: ").append(javaConfig.getMaxHeapSizeBuilder()).append('\n');
        sb.append("  jvm options: ").append(options.isEmpty() ? "(none)" : String.join(" ", options)).append('\n');
        sb.append("  java executable: ").append(javaConfig.getJavaHomeBuilder()).append('\n');
        sb.append("  java choice: ").append(custom ? "custom" : "bundled").append(" (").append(bundled).append(")\n");
        if (custom) {
            sb.append("  custom java home: ").append(StringUtils.defaultIfBlank(connection.getCustomJavaHome(), "(none)"))
                    .append('\n');
        }
        sb.append("  show java console: ").append(connection.isShowJavaConsole()).append('\n');
        sb.append("  clear cached jars: ").append(connection.isClearCacheJars()).append('\n');
        sb.append("  ssh tunnel: ")
                .append(connection.isTunnelDisabled() ? "disabled"
                        : (StringUtils.isBlank(connection.getSshTunnelCommand()) ? "not configured" : "configured"))
                .append('\n');
        sb.append('\n');
    }

    private static String infoText(String details, List<String> included, List<String> skipped,
                                   List<File> dirs, long nowMillis) {
        StringBuilder sb = new StringBuilder();
        sb.append(StringUtils.defaultString(details));
        sb.append("\n--- Bundle content ---\n");
        sb.append(INFO_ENTRY).append('\n');
        for (String entry : included) {
            sb.append(entry).append('\n');
        }
        if (!skipped.isEmpty()) {
            sb.append("\n--- Not included ---\n");
            for (String entry : skipped) {
                sb.append(entry).append('\n');
            }
        }
        if (included.isEmpty()) {
            sb.append("(no log file found in the folders above: the client never ran, "
                    + "or the files are somewhere else)\n");
        }
        sb.append("\nBundle created: ")
                .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date(nowMillis)))
                .append('\n');
        if (dirs.isEmpty()) {
            sb.append("No folder was searched.\n");
        }
        return sb.toString();
    }

    private static List<File> candidates(File dir) {
        List<File> result = new ArrayList<>();
        if (dir == null || !dir.isDirectory()) {
            return result;
        }
        File[] files = dir.listFiles(File::isFile);
        if (files == null) {
            return result;
        }
        for (File file : files) {
            if (isCandidate(file.getName())) {
                result.add(file);
            }
        }
        result.sort(Comparator.comparing(File::getName));
        return result;
    }

    private static List<File> uniqueFolders(List<File> dirs) {
        List<File> result = new ArrayList<>();
        if (dirs == null) {
            return result;
        }
        Set<String> seen = new LinkedHashSet<>();
        for (File dir : dirs) {
            if (dir == null) {
                continue;
            }
            String key = dir.getAbsolutePath();
            if (seen.add(key)) {
                result.add(dir);
            }
        }
        return result;
    }

    private static String uniqueEntryName(Set<String> used, String name) {
        String entry = "logs/" + name;
        int suffix = 2;
        while (!used.add(entry)) {
            entry = "logs/dup" + suffix + "-" + name;
            suffix++;
        }
        return entry;
    }

    private static void writeFileEntry(ZipOutputStream out, String entryName, File file) throws IOException {
        ZipEntry entry = new ZipEntry(entryName);
        entry.setTime(file.lastModified());
        out.putNextEntry(entry);
        try (InputStream in = new FileInputStream(file)) {
            copy(in, out);
        }
        out.closeEntry();
    }

    private static void writeTextEntry(ZipOutputStream out, String entryName, String text) throws IOException {
        ZipEntry entry = new ZipEntry(entryName);
        out.putNextEntry(entry);
        out.write(text.getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
    }

    private static void copy(InputStream in, ZipOutputStream out) throws IOException {
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            out.write(buffer, 0, read);
        }
    }
}
