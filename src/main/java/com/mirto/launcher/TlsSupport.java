package com.mirto.launcher;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;

/**
 * Opens HTTP(S) connections with explicit timeouts and an optional, strictly
 * per-connection "trust self-signed" mode.
 *
 * <p>The JVM-wide default SSL configuration is never modified: a connection that
 * opts in gets its own trust-all {@link SSLContext} and hostname verifier, every
 * other connection keeps normal certificate and hostname verification.
 *
 * <p>Timeouts are mandatory here: without them a misbehaving (or malicious)
 * server can hang the launcher forever.
 */
public final class TlsSupport {

    /** Connect timeout for launcher-initiated requests. */
    static final int DEFAULT_CONNECT_TIMEOUT_MS = 15_000;
    /** Read timeout for launcher-initiated requests. */
    static final int DEFAULT_READ_TIMEOUT_MS = 30_000;

    private static final HostnameVerifier TRUST_ALL_HOSTS = (hostname, session) -> true;

    private static volatile SSLContext trustAllContext;

    private TlsSupport() {
    }

    /** Package-private accessor so tests can assert the trust-all verifier is scoped. */
    static HostnameVerifier trustAllHostnameVerifier() {
        return TRUST_ALL_HOSTS;
    }

    /** Opens a connection with the default launcher timeouts. */
    static HttpURLConnection open(URL url, boolean trustSelfSigned) throws IOException {
        return open(url, trustSelfSigned, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS);
    }

    /**
     * Opens a connection to the given URL.
     *
     * @param trustSelfSigned when true, skip certificate and hostname
     *                        verification for this connection only
     * @return a configured {@link HttpURLConnection} (never connected yet)
     */
    static HttpURLConnection open(URL url, boolean trustSelfSigned,
                                  int connectTimeoutMs, int readTimeoutMs) throws IOException {
        if (url == null) {
            throw new IOException("No URL to open");
        }
        URLConnection raw = url.openConnection();
        if (!(raw instanceof HttpURLConnection)) {
            throw new IOException("Unsupported protocol: " + url.getProtocol());
        }
        raw.setConnectTimeout(connectTimeoutMs);
        raw.setReadTimeout(readTimeoutMs);
        raw.setUseCaches(false);
        if (raw instanceof HttpsURLConnection) {
            HttpsURLConnection https = (HttpsURLConnection) raw;
            if (trustSelfSigned) {
                https.setSSLSocketFactory(trustAllContext().getSocketFactory());
                https.setHostnameVerifier(TRUST_ALL_HOSTS);
            }
        }
        return (HttpURLConnection) raw;
    }

    /**
     * Lazily created trust-all context, shared by every opted-in connection.
     * Only used when the connection explicitly opted in.
     */
    static SSLContext trustAllContext() throws IOException {
        SSLContext ctx = trustAllContext;
        if (ctx != null) {
            return ctx;
        }
        synchronized (TlsSupport.class) {
            if (trustAllContext == null) {
                try {
                    TrustManager[] trustAll = new TrustManager[]{
                            new X509TrustManager() {
                                @Override
                                public void checkClientTrusted(X509Certificate[] certs, String authType) {
                                    // deliberately permissive: the user opted in for this connection
                                }

                                @Override
                                public void checkServerTrusted(X509Certificate[] certs, String authType) {
                                    // deliberately permissive: the user opted in for this connection
                                }

                                @Override
                                public X509Certificate[] getAcceptedIssuers() {
                                    return new X509Certificate[0];
                                }
                            }
                    };
                    SSLContext sc = SSLContext.getInstance("TLS");
                    sc.init(null, trustAll, new SecureRandom());
                    trustAllContext = sc;
                } catch (Exception e) {
                    throw new IOException("Cannot initialize the trust-all SSL context: " + e.getMessage(), e);
                }
            }
            return trustAllContext;
        }
    }
}
