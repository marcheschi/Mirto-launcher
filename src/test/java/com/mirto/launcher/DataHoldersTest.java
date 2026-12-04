package com.mirto.launcher;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The data holders are part of the public surface between the downloader, the
 * launcher and the UI; a silent regression here (swapped fields, lost argument)
 * changes what gets executed, so they are asserted explicitly.
 */
class DataHoldersTest {

    @Test
    void codeBaseCarriesEveryField() {
        List<String> classpath = Arrays.asList("/cache/a.jar", "/cache/b.jar");
        List<String> args = Arrays.asList("https://server:8443", "--flag");
        CodeBase codeBase = new CodeBase(classpath, "com.example.Main", "https://server:8443", "4.5.2", args);

        assertEquals(classpath, codeBase.getClasspath());
        assertEquals("com.example.Main", codeBase.getMainClass());
        assertEquals("https://server:8443", codeBase.getHost());
        assertEquals("4.5.2", codeBase.getVersion());
        assertEquals(args, codeBase.getArguments());

        codeBase.setClasspath(Collections.singletonList("/cache/c.jar"));
        codeBase.setMainClass("com.example.Other");
        codeBase.setHost("https://other");
        codeBase.setVersion("4.6.0");
        codeBase.setArguments(Collections.emptyList());

        assertEquals(Collections.singletonList("/cache/c.jar"), codeBase.getClasspath());
        assertEquals("com.example.Other", codeBase.getMainClass());
        assertEquals("https://other", codeBase.getHost());
        assertEquals("4.6.0", codeBase.getVersion());
        assertTrue(codeBase.getArguments().isEmpty());
    }

    @Test
    void extensionInfoCarriesNameAndJars() {
        Map<String, String> jars = new HashMap<>();
        jars.put("https://host/webstart/extensions/x.jar", "x.jar|AbC=");

        ExtensionInfo info = new ExtensionInfo("ext", jars);
        assertEquals("ext", info.getName());
        assertEquals(jars, info.getMapJars());

        // The default constructor is used when an extension JNLP cannot be read:
        // the name must then be null so the downloader can skip it explicitly.
        ExtensionInfo empty = new ExtensionInfo();
        assertNull(empty.getName());
        assertNull(empty.getMapJars());

        empty.setName("other");
        empty.setMapJars(jars);
        assertEquals("other", empty.getName());
        assertEquals(jars, empty.getMapJars());
    }

    @Test
    void launchRequestDefaultsToNotTrustingSelfSignedCertificates() {
        LaunchOrchestrator.Request legacy = new LaunchOrchestrator.Request(
                "https://s:8443", null, true, new File("/tmp/cache"), false,
                new JavaConfig("512m", "Java 17", "", null), new Credential("", ""),
                false, null, "Prod");

        // The 10-argument overload (used by older call sites) must never silently
        // enable the insecure TLS mode.
        assertFalse(legacy.trustSelfSignedCertificate);
        assertEquals("https://s:8443", legacy.address);
        assertEquals("Prod", legacy.connectionName);
        assertTrue(legacy.tunnelDisabled);
    }

    @Test
    void launchRequestCarriesTheExplicitTrustFlag() {
        LaunchOrchestrator.Request request = new LaunchOrchestrator.Request(
                "https://s:8443", "ssh -L 8443:h:8443 jump", false, new File("/tmp/cache"), true,
                new JavaConfig("1g", "Java 8", "-Dx=1", null), new Credential("u", "p"),
                true, "/icons/x.png", "Staging", true);

        assertTrue(request.trustSelfSignedCertificate);
        assertTrue(request.clearCacheJars);
        assertTrue(request.showConsole);
        assertEquals("/icons/x.png", request.iconPath);
        assertEquals("ssh -L 8443:h:8443 jump", request.sshTunnelCommand);
        assertEquals("u", request.credential.getUsername());
    }
}
