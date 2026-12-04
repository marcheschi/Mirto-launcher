package com.mirto.launcher;

import java.io.File;
import java.io.IOException;
import java.util.regex.Pattern;

/**
 * Validates icon file names coming from {@code connections.json} or from an
 * imported profile.
 *
 * <p>Icon names are user-controllable data: without validation a value such as
 * {@code ../../jre/bin/java} would let an imported profile read (or overwrite,
 * via the import copy) files outside the icons folder. Only plain file names
 * made of letters, digits, dot, dash and underscore are accepted.
 */
public final class IconNames {

    private static final Pattern SAFE = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");

    private IconNames() {
    }

    /** @return the name unchanged when it is a safe plain file name, otherwise null. */
    public static String safe(String name) {
        if (name == null) {
            return null;
        }
        String candidate = name.trim();
        if (candidate.isEmpty() || !SAFE.matcher(candidate).matches()) {
            return null;
        }
        // "." and ".." match the character class but are directory entries.
        if (candidate.equals(".") || candidate.equals("..")) {
            return null;
        }
        // A leading dot would create hidden files; icon files are regular assets.
        if (candidate.startsWith(".")) {
            return null;
        }
        return candidate;
    }

    /**
     * Resolves an icon name inside the given folder, refusing anything that is
     * not a direct child of that folder.
     *
     * @return the resolved file, or null when the name is unsafe
     */
    public static File resolve(File iconsFolder, String name) {
        String validated = safe(name);
        if (validated == null || iconsFolder == null) {
            return null;
        }
        File candidate = new File(iconsFolder, validated);
        try {
            String base = iconsFolder.getCanonicalPath() + File.separator;
            if (!candidate.getCanonicalPath().startsWith(base)) {
                return null; // belt and braces: still inside the icons folder?
            }
        } catch (IOException e) {
            return null;
        }
        return candidate;
    }
}
