package com.mirto.launcher;

import org.junit.jupiter.api.Test;

import javax.net.ssl.HttpsURLConnection;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The per-connection TLS relaxation must be opt-in and scoped to the connection:
 * every other request keeps the JVM default verification.
 */
class TlsSupportTest {

    @Test
    void defaultConnectionsNeverGetTheTrustAllVerifier() throws Exception {
        HttpsURLConnection conn = (HttpsURLConnection) TlsSupport.open(new URL("https://example.invalid/x"), false);
        // The connection keeps the JVM default verification: the trust-all verifier
        // used by opted-in connections must not be installed here.
        assertNotSame(TlsSupport.trustAllHostnameVerifier(), conn.getHostnameVerifier());
    }

    @Test
    void optedInConnectionsGetTheirOwnTrustAllFactory() throws Exception {
        HttpsURLConnection conn = (HttpsURLConnection) TlsSupport.open(new URL("https://example.invalid/x"), true);
        assertNotNull(conn.getSSLSocketFactory());
        assertSame(TlsSupport.trustAllHostnameVerifier(), conn.getHostnameVerifier());
        // Trust-all means every host verifies, including a host that does not match.
        assertTrue(conn.getHostnameVerifier().verify("some-unrelated-host", null));
    }

    @Test
    void trustIsNotLeakedToTheProcessWideDefaults() throws Exception {
        TlsSupport.open(new URL("https://example.invalid/x"), true);
        assertNotSame(TlsSupport.trustAllHostnameVerifier(),
                HttpsURLConnection.getDefaultHostnameVerifier());
    }

    @Test
    void plainHttpIsUnaffected() throws Exception {
        HttpURLConnection conn = TlsSupport.open(new URL("http://example.invalid/x"), true);
        assertEquals("http", conn.getURL().getProtocol());
    }

    @Test
    void timeoutsAreAlwaysSet() throws Exception {
        HttpURLConnection conn = TlsSupport.open(new URL("http://example.invalid/x"), false);
        assertEquals(TlsSupport.DEFAULT_CONNECT_TIMEOUT_MS, conn.getConnectTimeout());
        assertEquals(TlsSupport.DEFAULT_READ_TIMEOUT_MS, conn.getReadTimeout());

        HttpURLConnection custom = TlsSupport.open(new URL("http://example.invalid/x"), false, 1234, 5678);
        assertEquals(1234, custom.getConnectTimeout());
        assertEquals(5678, custom.getReadTimeout());
    }

    @Test
    void rejectsNonHttpProtocols() {
        // A JNLP that points at file:// must not be readable through this path.
        assertThrows(IOException.class,
                () -> TlsSupport.open(new URL("file:///etc/passwd"), false));
    }
}
