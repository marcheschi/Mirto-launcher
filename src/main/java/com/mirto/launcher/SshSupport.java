package com.mirto.launcher;

import java.io.File;
import java.util.Locale;
import java.util.Map;

/**
 * Locates the OpenSSH client used by the SSH tunnel feature.
 *
 * <p>On Windows the client is an optional feature, so it is frequently missing
 * even though the tunnel is a core launcher function. Checking PATH up front lets
 * the UI warn immediately instead of failing only when the tunnel is started.
 */
public final class SshSupport {

    private SshSupport() {
    }

    /** True when an {@code ssh} executable is available in PATH. */
    public static boolean isAvailable() {
        return !findSsh().isEmpty();
    }

    /** Absolute path of the ssh executable found in PATH, or "" when missing. */
    public static String findSsh() {
        return findSsh(System.getenv(), System.getProperty("os.name", ""));
    }

    static String findSsh(Map<String, String> env, String osName) {
        String path = envValue(env, "PATH");
        if (path == null || path.trim().isEmpty()) {
            return "";
        }
        boolean windows = osName != null && osName.toLowerCase(Locale.ROOT).contains("win");
        String[] names = windows
                ? new String[]{"ssh.exe", "ssh"}
                : new String[]{"ssh", "ssh.exe"};
        for (String entry : path.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
            if (entry.trim().isEmpty()) {
                continue;
            }
            for (String name : names) {
                File candidate = new File(entry, name);
                if (candidate.isFile() && candidate.canExecute()) {
                    return candidate.getAbsolutePath();
                }
            }
        }
        return "";
    }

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
}
