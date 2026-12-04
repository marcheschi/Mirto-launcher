package com.mirto.launcher;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the update checker: version comparison is pure-unit; API parsing
 * runs against a stub HTTP server started locally.
 */
class UpdateCheckerTest {

    private HttpServer server;
    private String base;

    @BeforeEach
    void startStub() throws Exception {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        base = "http://localhost:" + server.getAddress().getPort();
        server.start();
    }

    @AfterEach
    void stopStub() {
        server.stop(0);
    }

    private void serve(String path, int status, String body) {
        server.createContext(path, exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
    }

    // ------------------------------------------------------------ comparison

    @Test
    void newerVersionsAreDetected() {
        assertTrue(UpdateChecker.isNewerVersion("1.7.0", "1.6.0"));
        assertTrue(UpdateChecker.isNewerVersion("2.0.0", "1.9.9"));
        assertTrue(UpdateChecker.isNewerVersion("1.10.0", "1.9.0")); // numeric compare
        assertTrue(UpdateChecker.isNewerVersion("1.6.1", "1.6.0"));
    }

    @Test
    void sameAndOlderVersionsAreNotNewer() {
        assertFalse(UpdateChecker.isNewerVersion("1.6.0", "1.6.0"));
        assertFalse(UpdateChecker.isNewerVersion("1.5.0", "1.6.0"));
        assertFalse(UpdateChecker.isNewerVersion("", "1.6.0"));
        assertFalse(UpdateChecker.isNewerVersion("garbage", "1.6.0"));
    }

    // -------------------------------------------------------------- API flow

    @Test
    void newerReleaseIsReported() {
        // Always one patch above the running version, so this keeps working as
        // FALLBACK_VERSION moves forward.
        String[] p = MirtoLinkLauncher.FALLBACK_VERSION.split("\\.");
        String newer = p[0] + "." + p[1] + "." + (Integer.parseInt(p[p.length - 1]) + 1);
        serve("/api", 200,
                "{\"tag_name\":\"v" + newer + "\",\"html_url\":\"https://github.com/x/y/releases/tag/v" + newer + "\"}");
        UpdateChecker checker = new UpdateChecker(base + "/api");
        UpdateChecker.Result r = checker.checkNow();
        assertTrue(r.updateAvailable);
        assertEquals(newer, r.latestVersion);
        assertEquals("https://github.com/x/y/releases/tag/v" + newer, r.releaseUrl);
        assertEquals("", r.error);
    }

    @Test
    void httpErrorIsReportedAsError() {
        serve("/api", 500, "{}");
        UpdateChecker checker = new UpdateChecker(base + "/api");
        UpdateChecker.Result r = checker.checkNow();
        assertFalse(r.updateAvailable);
        assertFalse(r.error.isEmpty());
    }

    @Test
    void malformedJsonIsReportedAsError() {
        serve("/api", 200, "not json at all");
        UpdateChecker checker = new UpdateChecker(base + "/api");
        UpdateChecker.Result r = checker.checkNow();
        assertFalse(r.updateAvailable);
        assertFalse(r.error.isEmpty());
    }

    @Test
    void unreachableServerIsReportedAsError() {
        // port 1 is reserved and refuses connections in CI environments
        UpdateChecker checker = new UpdateChecker("http://localhost:1/api");
        UpdateChecker.Result r = checker.checkNow();
        assertFalse(r.updateAvailable);
        assertFalse(r.error.isEmpty());
    }

    @Test
    void currentVersionMatchesFallbackConstant() {
        String v = UpdateChecker.currentVersion();
        assertTrue(v.matches("\\d+\\.\\d+\\.\\d+.*"));
        // Single source of truth: FALLBACK_VERSION is kept in sync with pom.xml.
        assertEquals(MirtoLinkLauncher.FALLBACK_VERSION, v);
    }

    // -------------------------------------------------------- asset selection

    @Test
    void selectsTheInstallerForTheCurrentPlatform() {
        List<UpdateChecker.Asset> assets = Arrays.asList(
                new UpdateChecker.Asset("MirtoLauncher-1.9.6-windows-x64-setup.exe", "win"),
                new UpdateChecker.Asset("mirto-launcher_1.9.6_amd64.deb", "deb"),
                new UpdateChecker.Asset("Mirto-Launcher-1.9.6-x86_64.AppImage", "app"),
                new UpdateChecker.Asset("Mirto-Launcher-1.9.6-macos_x86_64.dmg", "macx"),
                new UpdateChecker.Asset("Mirto-Launcher-1.9.6-macos_arm64.dmg", "macarm"),
                new UpdateChecker.Asset("mirto-launcher-1.9.6.jar", "jar"));

        assertEquals("win", UpdateChecker.selectAsset("Windows 11", "amd64", assets).url);
        assertEquals("macx", UpdateChecker.selectAsset("Mac OS X", "x86_64", assets).url);
        assertEquals("macarm", UpdateChecker.selectAsset("Mac OS X", "aarch64", assets).url);
        // AppImage is distro-agnostic, so it wins over the .deb when both exist.
        assertEquals("app", UpdateChecker.selectAsset("Linux", "amd64", assets).url);
        assertEquals("app", UpdateChecker.selectAsset("Linux", "x86_64", assets).url);

        List<UpdateChecker.Asset> debOnly = Arrays.asList(
                new UpdateChecker.Asset("mirto-launcher_1.9.6_amd64.deb", "deb"),
                new UpdateChecker.Asset("mirto-launcher-1.9.6.jar", "jar"));
        assertEquals("deb", UpdateChecker.selectAsset("Linux", "amd64", debOnly).url);
    }

    @Test
    void armLinuxPrefersArmPackagesAndFallsBackToJar() {
        List<UpdateChecker.Asset> withArm = Arrays.asList(
                new UpdateChecker.Asset("mirto-launcher_1.9.6_amd64.deb", "deb"),
                new UpdateChecker.Asset("mirto-launcher_1.9.6_arm64.deb", "armdeb"),
                new UpdateChecker.Asset("Mirto-Launcher-1.9.6-x86_64.AppImage", "app"),
                new UpdateChecker.Asset("mirto-launcher-1.9.6.jar", "jar"));
        assertEquals("armdeb", UpdateChecker.selectAsset("Linux", "aarch64", withArm).url);

        List<UpdateChecker.Asset> withoutArm = Arrays.asList(
                new UpdateChecker.Asset("mirto-launcher_1.9.6_amd64.deb", "deb"),
                new UpdateChecker.Asset("mirto-launcher-1.9.6.jar", "jar"));
        // Never hand an x86_64 package to an ARM machine: use the portable jar.
        assertEquals("jar", UpdateChecker.selectAsset("Linux", "aarch64", withoutArm).url);
    }

    @Test
    void missingAssetsYieldNoDownload() {
        assertNull(UpdateChecker.selectAsset("Linux", "amd64", Collections.emptyList()));
        assertNull(UpdateChecker.selectAsset("Linux", "amd64", null));
        List<UpdateChecker.Asset> onlyWindows = Collections.singletonList(
                new UpdateChecker.Asset("MirtoLauncher-1.9.6-windows-x64-setup.exe", "win"));
        assertNull(UpdateChecker.selectAsset("Linux", "amd64", onlyWindows));
    }

    @Test
    void apiFlowReturnsTheMatchingAsset() {
        String[] p = MirtoLinkLauncher.FALLBACK_VERSION.split("\\.");
        String newer = p[0] + "." + p[1] + "." + (Integer.parseInt(p[p.length - 1]) + 1);
        String asset = "mirto-launcher-" + newer + ".jar";
        serve("/api", 200, "{\"tag_name\":\"v" + newer + "\",\"html_url\":\"https://github.com/x/y/releases/tag/v"
                + newer + "\",\"assets\":[{\"name\":\"" + asset
                + "\",\"browser_download_url\":\"https://dl/jar\"}]}");
        UpdateChecker.Result r = new UpdateChecker(base + "/api").checkNow();
        assertTrue(r.updateAvailable);
        assertEquals("https://dl/jar", r.downloadUrl);
        assertEquals(asset, r.assetName);
    }

    @Test
    void runningVersionIsNotReportedAsUpdate() {
        // Regression: the banner must not suggest an update to the version that
        // is already running (happened when the fallback constant drifted).
        serve("/api", 200, "{\"tag_name\":\"v" + MirtoLinkLauncher.FALLBACK_VERSION + "\",\"html_url\":\"u\"}");
        UpdateChecker checker = new UpdateChecker(base + "/api");
        assertFalse(checker.checkNow().updateAvailable);
    }
}
