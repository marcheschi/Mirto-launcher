package com.mirto.launcher;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The launch command decides what actually runs on the user's machine, and its
 * flags differ per OS. The builder is exercised directly (no process is started)
 * with an explicit {@link ProcessLauncher.Platform}, so the macOS and Windows
 * branches are verified from any host.
 */
class ProcessLauncherCommandTest {

    private static final List<String> CLASSPATH = Arrays.asList(
            "/cache/4.5.2/core/a.jar", "/cache/4.5.2/core/b.jar");

    private static CodeBase codeBase() {
        return new CodeBase(new ArrayList<>(CLASSPATH), "com.mirth.connect.client.ui.Mirth",
                "https://prod:8443", "4.5.2", Arrays.asList("https://prod:8443", "--verbose"));
    }

    private static JavaConfig java17() {
        return new JavaConfig("512m", "Java 17", "-Dfoo=bar", null);
    }

    private static List<String> build(JavaConfig cfg, Credential cred, String icon, String name,
                                      ProcessLauncher.Platform platform) {
        return ProcessLauncher.buildCommand(cfg, cred, codeBase(), icon, name, platform);
    }

    private static int indexOf(List<String> command, String value) {
        return command.indexOf(value);
    }

    @Test
    void linuxJava17CommandCarriesHeapJvmOptionsAndModuleFlags() {
        List<String> command = build(java17(), new Credential("", ""), null, null,
                ProcessLauncher.Platform.LINUX);

        assertEquals(java17().getJavaHomeBuilder(), command.get(0));
        assertEquals("-Xmx512m", command.get(1));
        assertTrue(command.contains("-Dfoo=bar"));

        assertTrue(command.contains("--add-modules=java.sql.rowset"));
        assertTrue(command.contains("--add-opens=java.base/java.util=ALL-UNNAMED"));
        assertTrue(command.contains("--add-opens=java.desktop/java.awt=ALL-UNNAMED"));
        assertTrue(command.contains("--add-exports=java.base/sun.security.action=ALL-UNNAMED"));

        assertFalse(command.stream().anyMatch(p -> p.startsWith("-Xdock:")),
                "Linux must not receive macOS dock flags");
        assertFalse(command.stream().anyMatch(p -> p.startsWith("-Dbridgelink.icon.path")),
                "Linux must not receive Windows taskbar flags");
    }

    @Test
    void classpathIsJoinedWithThePlatformSeparatorAndFollowedByMainClass() {
        List<String> command = build(java17(), new Credential("", ""), null, null,
                ProcessLauncher.Platform.LINUX);

        int cpIndex = indexOf(command, "-cp");
        assertTrue(cpIndex > 0, "the command must contain -cp");
        assertEquals(String.join(File.pathSeparator, CLASSPATH), command.get(cpIndex + 1));
        assertEquals("com.mirth.connect.client.ui.Mirth", command.get(cpIndex + 2));
        assertEquals("https://prod:8443", command.get(cpIndex + 3));
        assertEquals("--verbose", command.get(cpIndex + 4));
    }

    @Test
    void macAddsDockIconNameAndAppleOpens() {
        List<String> command = build(java17(), new Credential("", ""),
                "/icons/prod.png", "Prod", ProcessLauncher.Platform.MAC);

        assertTrue(command.contains("-Xdock:icon=/icons/prod.png"));
        assertTrue(command.contains("-Xdock:name=Prod - BridgeLink Administrator"));
        assertTrue(command.contains("--add-opens=java.desktop/com.apple.eawt=ALL-UNNAMED"));
        assertFalse(command.stream().anyMatch(p -> p.startsWith("-Dbridgelink.icon.path")));
    }

    @Test
    void macFallsBackToDefaultIconAndApplicationName() {
        List<String> command = build(java17(), new Credential("", ""), "  ", "   ",
                ProcessLauncher.Platform.MAC);

        assertTrue(command.contains("-Xdock:icon=icon.png"));
        assertTrue(command.contains("-Xdock:name=BridgeLink Administrator"));
    }

    @Test
    void windowsConvertsTheIconPathToBackslashes() {
        List<String> command = build(java17(), new Credential("", ""),
                "/icons/prod.png", "Prod", ProcessLauncher.Platform.WINDOWS);

        assertTrue(command.contains("-Dbridgelink.icon.path=\\icons\\prod.png"),
                "expected a backslash path, got: " + command);
        assertFalse(command.stream().anyMatch(p -> p.startsWith("-Xdock:")));
    }

    @Test
    void windowsWithoutIconStillEmitsAnEmptyIconProperty() {
        List<String> command = build(java17(), new Credential("", ""), null, null,
                ProcessLauncher.Platform.WINDOWS);

        assertTrue(command.contains("-Dbridgelink.icon.path="));
    }

    @Test
    void java8SkipsTheModuleFlags() {
        JavaConfig java8 = new JavaConfig("512m", "Java 8", "", null);
        List<String> command = build(java8, new Credential("", ""), null, null,
                ProcessLauncher.Platform.LINUX);

        assertFalse(command.stream().anyMatch(p -> p.startsWith("--add-opens")),
                "Java 8 does not support the Java 17 module flags");
        assertFalse(command.stream().anyMatch(p -> p.startsWith("--add-modules")));
        assertTrue(command.contains("-cp"));
    }

    @Test
    void credentialsAreAppendedOnlyWhenPresent() {
        List<String> withoutCreds = build(java17(), new Credential("", ""), null, null,
                ProcessLauncher.Platform.LINUX);
        assertFalse(withoutCreds.contains(""));

        List<String> params = new ArrayList<>(withoutCreds);
        int mainIndex = params.indexOf("com.mirth.connect.client.ui.Mirth");
        assertEquals("--verbose", params.get(mainIndex + 2), "no credential should follow the arguments");

        List<String> withCreds = build(java17(), new Credential("admin", "secret"), null, null,
                ProcessLauncher.Platform.LINUX);
        assertEquals("admin", withCreds.get(withCreds.size() - 2));
        assertEquals("secret", withCreds.get(withCreds.size() - 1));
    }

    @Test
    void maskingReplacesCredentialsWithoutTouchingTheOriginalCommand() {
        List<String> command = new ArrayList<>(Arrays.asList(
                "java", "-cp", "a.jar", "Main", "admin", "secret", "--flag"));
        Credential credential = new Credential("admin", "secret");

        List<String> masked = ProcessLauncher.maskCredentials(command, credential);

        assertNotSame(command, masked);
        assertTrue(masked.contains("***"));
        assertFalse(masked.contains("admin"));
        assertFalse(masked.contains("secret"));
        assertTrue(masked.contains("--flag"));
        // the command handed to ProcessBuilder keeps the real values
        assertEquals("admin", command.get(4));
        assertEquals("secret", command.get(5));
    }

    @Test
    void maskingIsANoOpWhenThereIsNothingToHide() {
        List<String> command = new ArrayList<>(Collections.singletonList("java"));

        assertSame(command, ProcessLauncher.maskCredentials(command, null));
        assertSame(command, ProcessLauncher.maskCredentials(command, new Credential("", "")));
        assertSame(command, ProcessLauncher.maskCredentials(command, new Credential("  ", " ")));
    }

    @Test
    void crashLogAndHeapDumpGoToTheClientLogFolder(@TempDir Path tempDir) {
        File logsDir = tempDir.resolve("logs").toFile();
        List<String> command = ProcessLauncher.buildCommand(java17(), new Credential("", ""), codeBase(),
                null, null, ProcessLauncher.Platform.LINUX, logsDir);

        String errorFile = new File(logsDir, ProcessLauncher.ERROR_FILE_NAME).getAbsolutePath();
        String heapDump = new File(logsDir, ProcessLauncher.HEAP_DUMP_FILE_NAME).getAbsolutePath();

        assertTrue(command.contains("-XX:ErrorFile=" + errorFile), command.toString());
        assertTrue(command.contains("-XX:+HeapDumpOnOutOfMemoryError"));
        assertTrue(command.contains("-XX:HeapDumpPath=" + heapDump), command.toString());

        // after the user JVM options, so the crash log cannot be pointed elsewhere
        assertTrue(command.indexOf("-XX:ErrorFile=" + errorFile) > command.indexOf("-Dfoo=bar"));
        // and before the classpath, where the JVM expects the VM options
        assertTrue(command.indexOf("-XX:ErrorFile=" + errorFile) < command.indexOf("-cp"));
    }

    @Test
    void defaultBuildWritesTheCrashLogUnderTheDataFolder() {
        List<String> command = ProcessLauncher.buildCommand(java17(), new Credential("", ""), codeBase(),
                null, null, ProcessLauncher.Platform.LINUX);

        String errorFile = new File(new File(AppDirs.dataHome(), "logs"),
                ProcessLauncher.ERROR_FILE_NAME).getAbsolutePath();
        assertTrue(command.contains("-XX:ErrorFile=" + errorFile), command.toString());
    }

    @Test
    void theLogsFolderIsCreatedInsideTheDataFolder(@TempDir Path tempDir) {
        File logs = ProcessLauncher.logsDirectory(tempDir.toFile());

        assertEquals("logs", logs.getName());
        assertTrue(logs.isDirectory(), "the folder is created when it does not exist");
    }

    @Test
    void withoutALogFolderTheCrashFlagsAreOmitted() {
        List<String> command = ProcessLauncher.buildCommand(java17(), new Credential("", ""), codeBase(),
                null, null, ProcessLauncher.Platform.LINUX, null);

        assertFalse(command.stream().anyMatch(p -> p.startsWith("-XX:")),
                "no crash flags without a folder to write them to");
        assertTrue(command.contains("-Xmx512m"));
    }

    @Test
    void defaultOverloadUsesTheRunningPlatform() {
        List<String> viaDefault = ProcessLauncher.buildCommand(java17(), new Credential("", ""),
                codeBase(), null, null);
        List<String> explicit = ProcessLauncher.buildCommand(java17(), new Credential("", ""),
                codeBase(), null, null, ProcessLauncher.Platform.current());

        assertEquals(explicit, viaDefault);
    }
}
