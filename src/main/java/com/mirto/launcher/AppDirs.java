package com.mirto.launcher;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Per-user locations for the launcher data and cache folders.
 *
 * <p>A writable install folder is still used as-is (portable and per-user installs
 * keep their data next to the app, which is what the Windows installer and the
 * AppImage expect). When the install folder is read-only, data moves to the
 * platform's conventional per-user location:
 *
 * <ul>
 *   <li>Windows: {@code %APPDATA%\MirtoLauncher}</li>
 *   <li>macOS: {@code ~/Library/Application Support/MirtoLauncher}</li>
 *   <li>Linux/other: {@code $XDG_DATA_HOME/mirto-launcher} (default
 *       {@code ~/.local/share/mirto-launcher})</li>
 * </ul>
 *
 * <p>Settings written by older builds in {@code ~/.mirto-launcher} and
 * {@code ~/.bridgelink-launcher} are copied once on first launch.
 */
public final class AppDirs {

    private static final Logger LOG = LoggerFactory.getLogger(AppDirs.class);

    /** Folder used on Windows (%APPDATA%) and macOS (~/Library/Application Support). */
    static final String APP_FOLDER = "MirtoLauncher";
    /** Lower-case folder used under XDG_DATA_HOME. */
    static final String XDG_FOLDER = "mirto-launcher";

    private AppDirs() {
    }

    /** Resolves the per-user base folder for the current platform. */
    public static File dataHome() {
        return dataHome(System.getenv(), System.getProperty("os.name", ""),
                System.getProperty("user.home", ""));
    }

    static File dataHome(Map<String, String> env, String osName, String userHome) {
        String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            String appData = envValue(env, "APPDATA");
            File root = isBlank(appData)
                    ? new File(userHome, "AppData" + File.separator + "Roaming")
                    : new File(appData);
            return new File(root, APP_FOLDER);
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return new File(new File(userHome, "Library" + File.separator + "Application Support"), APP_FOLDER);
        }
        String xdg = envValue(env, "XDG_DATA_HOME");
        // The XDG spec requires a relative XDG_DATA_HOME to be ignored. A
        // POSIX-style absolute path is honoured even when the host JVM runs on
        // Windows (tests and cross-platform tooling exercise this branch).
        if (!isBlank(xdg) && (xdg.startsWith("/") || new File(xdg).isAbsolute())) {
            return new File(xdg, XDG_FOLDER);
        }
        return new File(userHome, ".local" + File.separator + "share" + File.separator + XDG_FOLDER);
    }

    /** Old dot-folders used by this app and by its pre-rename BridgeLink builds. */
    static List<File> legacyDataHomes() {
        return legacyDataHomes(System.getProperty("user.home", ""));
    }

    static List<File> legacyDataHomes(String userHome) {
        List<File> homes = new ArrayList<>();
        homes.add(new File(userHome, ".mirto-launcher"));
        homes.add(new File(userHome, ".bridgelink-launcher"));
        return homes;
    }

    /** True when a "data" folder can be created and written inside the given directory. */
    public static boolean isWritableBase(File dir) {
        try {
            File data = new File(dir, "data");
            if (!data.exists() && !data.mkdirs()) {
                return false;
            }
            File probe = File.createTempFile("mirto-probe", ".tmp", data);
            return probe.delete();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * One-time copy of existing settings into {@code target}. Does nothing when the
     * source is missing or the target already holds a connections file, so the
     * newest location always wins and a failed copy is retried on the next launch.
     */
    static void migrateDataFolder(File source, File target) {
        if (!source.isDirectory() || new File(target, "connections.json").exists()) {
            return;
        }
        try {
            copyDirectory(source, target);
            LOG.info("Migrated existing settings from {} to {}", source, target);
        } catch (Exception e) {
            LOG.warn("Could not migrate settings from {}: {}", source, e.getMessage());
        }
    }

    private static void copyDirectory(File src, File dst) throws IOException {
        if (!dst.exists() && !dst.mkdirs()) {
            throw new IOException("Cannot create directory: " + dst);
        }
        File[] children = src.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            File out = new File(dst, child.getName());
            if (child.isDirectory()) {
                copyDirectory(child, out);
            } else {
                Files.copy(child.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** Environment lookup that tolerates Windows' case-insensitive variable names. */
    private static String envValue(Map<String, String> env, String name) {
        if (env == null) {
            return null;
        }
        String value = env.get(name);
        if (value != null) {
            return value;
        }
        for (Map.Entry<String, String> e : env.entrySet()) {
            if (e.getKey().equalsIgnoreCase(name)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
