package com.mirto.launcher;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Per-OS data folder resolution, writability probe and one-time migration. */
class AppDirsTest {

    private static Map<String, String> env(String key, String value) {
        Map<String, String> env = new HashMap<>();
        env.put(key, value);
        return env;
    }

    // ------------------------------------------------------- path resolution

    @Test
    void windowsUsesAppData() {
        Map<String, String> env = env("APPDATA", "/users/paolo/AppData/Roaming");
        assertEquals(new File("/users/paolo/AppData/Roaming/MirtoLauncher"),
                AppDirs.dataHome(env, "Windows 11", "/users/paolo"));
    }

    @Test
    void windowsFallsBackToRoamingWhenAppDataMissing() {
        File expected = new File("/users/paolo",
                "AppData" + File.separator + "Roaming" + File.separator + "MirtoLauncher");
        assertEquals(expected, AppDirs.dataHome(Collections.emptyMap(), "Windows 10", "/users/paolo"));
    }

    @Test
    void appDataLookupIsCaseInsensitive() {
        Map<String, String> env = env("appdata", "/data/roaming");
        assertEquals(new File("/data/roaming/MirtoLauncher"),
                AppDirs.dataHome(env, "Windows 11", "/users/paolo"));
    }

    @Test
    void macUsesApplicationSupport() {
        File expected = new File("/Users/paolo",
                "Library" + File.separator + "Application Support" + File.separator + "MirtoLauncher");
        assertEquals(expected, AppDirs.dataHome(Collections.emptyMap(), "Mac OS X", "/Users/paolo"));
    }

    @Test
    void linuxUsesXdgDataHome() {
        Map<String, String> env = env("XDG_DATA_HOME", "/home/paolo/.xdg");
        assertEquals(new File("/home/paolo/.xdg/mirto-launcher"),
                AppDirs.dataHome(env, "Linux", "/home/paolo"));
    }

    @Test
    void linuxIgnoresRelativeXdgDataHome() {
        Map<String, String> env = env("XDG_DATA_HOME", "relative/path");
        File expected = new File("/home/paolo",
                ".local" + File.separator + "share" + File.separator + "mirto-launcher");
        assertEquals(expected, AppDirs.dataHome(env, "Linux", "/home/paolo"));
    }

    @Test
    void linuxDefaultsToLocalShare() {
        File expected = new File("/home/paolo",
                ".local" + File.separator + "share" + File.separator + "mirto-launcher");
        assertEquals(expected, AppDirs.dataHome(Collections.emptyMap(), "Linux", "/home/paolo"));
    }

    @Test
    void legacyHomesListBothDotFolders() {
        List<File> homes = AppDirs.legacyDataHomes("/home/paolo");
        assertEquals(new File("/home/paolo", ".mirto-launcher"), homes.get(0));
        assertEquals(new File("/home/paolo", ".bridgelink-launcher"), homes.get(1));
    }

    // ------------------------------------------------------ writability probe

    @Test
    void writableProbeAcceptsAUsableDirectory(@TempDir Path tmp) {
        assertTrue(AppDirs.isWritableBase(tmp.toFile()));
        assertTrue(new File(tmp.toFile(), "data").isDirectory());
    }

    @Test
    void writableProbeRejectsAFile(@TempDir Path tmp) throws IOException {
        Path file = Files.write(tmp.resolve("not-a-dir"), new byte[]{1});
        assertFalse(AppDirs.isWritableBase(file.toFile()));
    }

    // ------------------------------------------------------------- migration

    @Test
    void migrationCopiesSettingsIntoEmptyTarget(@TempDir Path tmp) throws IOException {
        File src = Files.createDirectories(tmp.resolve("src")).toFile();
        File dst = tmp.resolve("dst").toFile();
        Files.write(new File(src, "connections.json").toPath(), "migrated".getBytes(StandardCharsets.UTF_8));

        AppDirs.migrateDataFolder(src, dst);

        assertEquals("migrated", read(new File(dst, "connections.json")));
    }

    @Test
    void migrationCopiesNestedFolders(@TempDir Path tmp) throws IOException {
        File src = Files.createDirectories(tmp.resolve("src")).toFile();
        File icons = Files.createDirectories(new File(src, "icons").toPath()).toFile();
        Files.write(new File(icons, "custom.png").toPath(), new byte[]{1, 2, 3});

        AppDirs.migrateDataFolder(src, tmp.resolve("dst").toFile());

        assertTrue(new File(new File(tmp.toFile(), "dst"), "icons/custom.png").isFile());
    }

    @Test
    void migrationKeepsNewerTargetSettings(@TempDir Path tmp) throws IOException {
        File src = Files.createDirectories(tmp.resolve("src")).toFile();
        File dst = Files.createDirectories(tmp.resolve("dst")).toFile();
        Files.write(new File(src, "connections.json").toPath(), "old".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(dst, "connections.json").toPath(), "current".getBytes(StandardCharsets.UTF_8));

        AppDirs.migrateDataFolder(src, dst);

        assertEquals("current", read(new File(dst, "connections.json")));
    }

    @Test
    void migrationIgnoresAMissingSource(@TempDir Path tmp) {
        File dst = tmp.resolve("dst").toFile();
        AppDirs.migrateDataFolder(tmp.resolve("missing").toFile(), dst);
        assertFalse(dst.exists());
    }

    private static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
