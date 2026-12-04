package com.mirto.launcher;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** PATH lookup of the OpenSSH client used by the tunnel feature. */
class SshSupportTest {

    private static Map<String, String> path(String value) {
        Map<String, String> env = new HashMap<>();
        env.put("PATH", value);
        return env;
    }

    @Test
    void findsSshInPath(@TempDir Path tmp) throws IOException {
        Path bin = Files.createDirectories(tmp.resolve("bin"));
        Path ssh = Files.write(bin.resolve("ssh"), new byte[]{1});
        assumeTrue(ssh.toFile().setExecutable(true) && ssh.toFile().canExecute(),
                "filesystem does not support the executable bit");

        Map<String, String> env = path(bin + File.pathSeparator + tmp.resolve("missing"));
        assertEquals(ssh.toFile().getAbsolutePath(), SshSupport.findSsh(env, "Linux"));
    }

    @Test
    void windowsLooksForSshExe(@TempDir Path tmp) throws IOException {
        Path bin = Files.createDirectories(tmp.resolve("bin"));
        Path ssh = Files.write(bin.resolve("ssh.exe"), new byte[]{1});
        assumeTrue(ssh.toFile().setExecutable(true) && ssh.toFile().canExecute(),
                "filesystem does not support the executable bit");

        assertEquals(ssh.toFile().getAbsolutePath(),
                SshSupport.findSsh(path(bin.toString()), "Windows 11"));
    }

    @Test
    void missingSshYieldsEmptyString(@TempDir Path tmp) {
        assertEquals("", SshSupport.findSsh(path(tmp.toString()), "Linux"));
        assertEquals("", SshSupport.findSsh(path(tmp.toString()), "Windows 11"));
    }

    @Test
    void emptyOrAbsentPathYieldsEmptyString() {
        assertEquals("", SshSupport.findSsh(Collections.emptyMap(), "Linux"));
        assertEquals("", SshSupport.findSsh(path(""), "Linux"));
        assertEquals("", SshSupport.findSsh(path("   "), "Linux"));
    }

    @Test
    void directoriesAreNotMistakenForTheExecutable(@TempDir Path tmp) throws IOException {
        // A directory named "ssh" in PATH must be skipped: only regular files count.
        Files.createDirectories(tmp.resolve("ssh"));
        assertEquals("", SshSupport.findSsh(path(tmp.toString()), "Linux"));
    }
}
