package com.mirto.launcher;
import com.mirto.launcher.interfaces.Progress;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.InputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.FileInputStream;

import java.net.HttpURLConnection;
import java.net.URL;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Downloads the Mirth/BridgeLink client from the server's JNLP descriptors.
 *
 * <p>Hardening notes:
 * <ul>
 *   <li>Every HTTP(S) request goes through {@link TlsSupport}, so it has explicit
 *       connect/read timeouts and only gets a relaxed TLS configuration when the
 *       connection explicitly opted into "trust self-signed".</li>
 *   <li>XML parsing rejects DOCTYPE declarations and external entities, which
 *       closes the XXE/SSRF hole a malicious or spoofed server could exploit to
 *       read local files or probe internal endpoints.</li>
 *   <li>The open connection is published through {@link #currentConnection()} so
 *       a cancelled launch can close it and unblock a stalled read.</li>
 * </ul>
 *
 * @author Thaitran,Zi-Min (Jim) Weng
 */
public class DownloadJNLP {
    private static final Logger LOG = LoggerFactory.getLogger(DownloadJNLP.class);

    /** JNLP attribute carrying the expected SHA-256 (base64) of a JAR. */
    private final File cacheFolder;
    private String host = "";
    private volatile boolean cancelled = false;
    private boolean clearCacheJars = false;
    /** Trust self-signed certificates for this connection only. */
    private final boolean trustSelfSigned;
    /** Track the currently open connection so a cancel can close it. */
    private volatile HttpURLConnection currentConnection;

    public DownloadJNLP(String host, File cacheFolder, boolean clearCacheJars) {
        this(host, cacheFolder, clearCacheJars, false);
    }

    public DownloadJNLP(String host, File cacheFolder, boolean clearCacheJars, boolean trustSelfSigned) {
        if (host.endsWith("/")) {
            host = host.substring(0, host.length() - 1);
        }
        this.host = host;
        this.cacheFolder = cacheFolder;
        this.clearCacheJars = clearCacheJars;
        this.trustSelfSigned = trustSelfSigned;
    }

    /** @return the connection currently being read, or null. Used by the cancel path. */
    public java.net.URLConnection currentConnection() {
        return currentConnection;
    }

    public CodeBase handle(Progress progress) throws  Exception{
        progress.updateProgressText("Requesting main JNLP...");
        checkCancelled("handle start");

        String jnlpUrl = host + "/" + "webstart.jnlp";

        log(" Fetching main JNLP from: " + jnlpUrl);

        List<File> localJars = new ArrayList<>();
        List<String> arguments = new ArrayList<>();
        String bridgeVersion = "unknown";
        String mainClass = "com.mirth.connect.client.ui.Mirth";
        try {
            URL url = new URL(jnlpUrl);
            Document doc = parseSecure(url);

            // Extract core JARs with their SHA-256 hashes
            List<JarInfo> coreJarInfos = new ArrayList<>();
            NodeList jarList = doc.getElementsByTagName("jar");
            for (int i = 0; i < jarList.getLength(); i++) {
                checkCancelled("core JAR extraction");
                Element jarElement = (Element) jarList.item(i);
                String href = jarElement.getAttribute("href");
                String jarElementSha256 = jarElement.getAttribute("sha256");
                coreJarInfos.add(new JarInfo(href, jarElementSha256));
            }

            // Detect Mirth version
            NodeList versionNodes = doc.getElementsByTagName("title");
            if (versionNodes.getLength() > 0) {
                bridgeVersion = versionNodes.item(0).getTextContent().replaceAll("[^0-9.]", "");
            }
            bridgeVersion = doc.getDocumentElement().getAttribute("version");
            log(" Detected BridgeLink Version: " + bridgeVersion);

            // Extract extension JNLPs
            progress.updateProgressText("Requesting JNLP for extensions...");
            checkCancelled("extension JNLP extraction");

            NodeList extensionNodes = doc.getElementsByTagName("extension");
            List<String> extensionJnlpUrls = new ArrayList<>();

            String baseUrl = jnlpUrl.replace("webstart.jnlp", "");
            for (int i = 0; i < extensionNodes.getLength(); i++) {
                Element extElement = (Element) extensionNodes.item(i);
                String extJnlpPath = extElement.getAttribute("href");
                String extJnlpUrl = baseUrl + extJnlpPath;
                extensionJnlpUrls.add(extJnlpUrl);
            }

            log(" Found extension JNLPs: " + extensionJnlpUrls);

            //  Fetch extension JARs
            List<ExtensionInfo> listExtensions = new ArrayList<>();
            for (String extJnlpUrl : extensionJnlpUrls) {
                checkCancelled("parseExtensionJnlp");
                listExtensions.add(parseExtensionJnlp(extJnlpUrl));
            }

            // Download & Launch Mirth
            localJars = download(jnlpUrl, coreJarInfos, bridgeVersion, listExtensions, progress, clearCacheJars);


            // Extract program arguments from application-desc
            NodeList appDescNodes = doc.getElementsByTagName("application-desc");
            if (appDescNodes.getLength() > 0) {
                Element appDescElement = (Element) appDescNodes.item(0);
                NodeList argNodes = appDescElement.getElementsByTagName("argument");
                for (int i = 0; i < argNodes.getLength(); i++) {
                    arguments.add(argNodes.item(i).getTextContent());
                }

                String mainClassAttr = appDescElement.getAttribute("main-class");
                if (mainClassAttr != null && !mainClassAttr.isEmpty()) {
                    mainClass = mainClassAttr;
                }
            }
        } catch (Exception e) {
            log(" ERROR in handle(): " + e.getMessage());

            throw e;
        }

        // prepare code base
        List<String> classpath = new ArrayList<>();
        for (File jar : localJars) {
            classpath.add(jar.getAbsolutePath());
        }

        return new CodeBase(classpath, mainClass, host, bridgeVersion, arguments);
    }

    private ExtensionInfo parseExtensionJnlp(String extJnlpUrl) {
        log(" Fetching Extension JNLP: " + extJnlpUrl);

        try {
            URL url = new URL(extJnlpUrl);
            Document doc = parseSecure(url);

            String extensionName = new File(new URL(extJnlpUrl).getPath()).getName().replace(".jnlp", "");
            Map<String, String> mapJars = new HashMap<>();

            NodeList jarList = doc.getElementsByTagName("jar");
            for (int i = 0; i < jarList.getLength(); i++) {
                Element jarElement = (Element) jarList.item(i);
                String jarPath = jarElement.getAttribute("href");
                String jarElementSha256 = jarElement.getAttribute("sha256");
                String jarUrl = this.host + "/webstart/extensions/" + jarPath;
                mapJars.put(jarUrl, new File(jarPath).getName() + "|" + jarElementSha256);
            }

            log(" Extension JARs for " + extensionName + ": " + mapJars.toString());

            return new ExtensionInfo(extensionName, mapJars);
        } catch (Exception e) {
            log(" ERROR fetching extension JNLP: " + e.getMessage());
        }

        return new ExtensionInfo();
    }

    private List<File> download(String jnlpUrl, List<JarInfo> coreJarInfos, String bridgeVersion,
                                List<ExtensionInfo> listExtensions, Progress progress, boolean clearCacheJars) throws  Exception{
        log(" Starting download process for BridgeLink version: " + bridgeVersion);
        checkCancelled("download start");

        String baseUrl = jnlpUrl.substring(0, jnlpUrl.indexOf("/webstart") + 9); // Ensure base URL includes `/webstart`

        String path = bridgeVersion + "/core";
        File coreFolder = new File(cacheFolder, path);
        if (!coreFolder.exists()) {
            coreFolder.mkdirs(); // Ensure core directory exists
        }

        List<File> localJars = new ArrayList<>();
        // Progress is measured in JARs, not in extensions: counting extensions made
        // the bar jump past 100% or stall in the middle of a large extension.
        int numOfJars = coreJarInfos.size() + countExtensionJars(listExtensions);
        if (numOfJars == 0) {
            numOfJars = 1; // avoid a division by zero on an empty descriptor
        }
        int cntNum = 0;

        //  Download Core JARs
        for (JarInfo jarInfo : coreJarInfos) {
            checkCancelled("core JAR download");
            String correctedJarUrl = baseUrl + "/client-lib/" + new File(jarInfo.getHref()).getName();
            File localFile = new File(coreFolder, new File(jarInfo.getHref()).getName());

            progress.updateProgressText("Downloading Core JAR " + jarInfo.getHref() + "...");
            log(" Checking Core JAR: " + correctedJarUrl);

            cntNum += 1;

            // Check if clearCacheJars is enabled - if so, always download
            if (clearCacheJars) {
                log(" Clear cache enabled - downloading core JAR: " + localFile.getName());
            } else {
                // Check if file exists and compare SHA-256 hash from JNLP
                if (localFile.exists() && jarInfo.getSha256() != null && !jarInfo.getSha256().trim().isEmpty()) {
                    try {
                        String localHash = calculateSha256(localFile);
                        log(" Local file SHA-256:    '" + localHash + "'");
                        log(" Expected SHA-256:      '" + jarInfo.getSha256() + "'");
                        if (jarInfo.getSha256().trim().equalsIgnoreCase(localHash)) {
                            log(" Skipping core JAR (hash matches): " + localFile.getName());
                            localJars.add(localFile);
                            progress.updateProgressBar((double) cntNum/numOfJars);
                            continue;
                        } else {
                            log(" Hash differs, re-downloading core JAR: " + localFile.getName());
                            log(" Local:    " + localHash);
                            log(" Expected: " + jarInfo.getSha256());
                        }
                    } catch (Exception e) {
                        log(" ERROR calculating local hash for " + localFile.getName() + ": " + e.getMessage());
                    }
                } else {
                    log(" Core JAR info - exists: " + localFile.exists() + ", getSha256: '" + jarInfo.getSha256() + "'");
                }
            }

            // Download if file doesn't exist or hashes don't match
            if (!downloadFile(correctedJarUrl, localFile, jarInfo.getSha256())) {
                log(" WARNING: Failed to download core JAR: " + correctedJarUrl);
                continue;
            }

            localJars.add(localFile);

            progress.updateProgressBar((double) cntNum/numOfJars);
        }

        //  Download Extension JARs
        for (ExtensionInfo jar : listExtensions) {
            checkCancelled("extension JAR download");

            String extensionName = jar.getName();
            String extPath = bridgeVersion + "/extensions/" + extensionName;
            File extensionFolder = new File(cacheFolder, extPath);
            if (!extensionFolder.exists()) {
                extensionFolder.mkdirs(); // Create the "extensionFolder" folder if it doesn't exist
            }

            Map<String, String> mapJars = jar.getMapJars();

            if (mapJars == null) {
                log(" WARNING: Failed to download Extension JAR: mapJars is null - extensionName: " + extensionName);
                continue;
            }

            for (Map.Entry<String, String> entry : mapJars.entrySet()) {
                checkCancelled("extension JAR download loop");
                String jarUrl = entry.getKey();
                String jarInfo = entry.getValue();

                // Split jarName and getSha256 (format: "jarName|getSha256")
                String[] parts = jarInfo.split("\\|", 2);
                String jarName = parts[0];
                String expectedSha256 = parts.length > 1 ? parts[1] : null;

                File localFile = new File(extensionFolder, jarName);

                progress.updateProgressText("Downloading JARs for extension " + jarName + "...");
                log(" Checking Extension JAR: " + jarUrl + " -> " + localFile.getAbsolutePath());

                // Check if clearCacheJars is enabled - if so, always download
                if (clearCacheJars) {
                    log(" Clear cache enabled - downloading extension JAR: " + localFile.getName());
                } else {
                    // Check if file exists and compare SHA-256 hash from JNLP
                    if (localFile.exists() && expectedSha256 != null && !expectedSha256.trim().isEmpty()) {
                        try {
                            String localHash = calculateSha256(localFile);
                            log(" Extension Local SHA-256:    '" + localHash + "'");
                            log(" Extension Expected SHA-256:  '" + expectedSha256 + "'");
                            if (expectedSha256.trim().equalsIgnoreCase(localHash)) {
                                log(" Skipping extension JAR (hash matches): " + localFile.getName());
                                localJars.add(localFile);
                                cntNum += 1;
                                progress.updateProgressBar((double) cntNum/numOfJars);
                                continue;
                            } else {
                                log(" Hash differs, re-downloading extension JAR: " + localFile.getName());
                            }
                        } catch (Exception e) {
                            log(" ERROR calculating local hash for " + localFile.getName() + ": " + e.getMessage());
                        }
                    }
                }

                // Download if file doesn't exist or hashes don't match
                if (!downloadFile(jarUrl, localFile, expectedSha256)) {
                    log(" WARNING: Missing extension JAR: " + jarUrl);
                    continue;
                }
                localJars.add(localFile);
                cntNum += 1;
                progress.updateProgressBar((double) cntNum/numOfJars);
            }
        }

        progress.updateProgressBar(1.0);
        return localJars;
    }

    /** Total number of extension JARs (used to size the progress bar). */
    private static int countExtensionJars(List<ExtensionInfo> extensions) {
        int total = 0;
        for (ExtensionInfo e : extensions) {
            Map<String, String> jars = e.getMapJars();
            if (jars != null) {
                total += jars.size();
            }
        }
        return total;
    }

    private boolean downloadFile(String urlStr, File destination, String expectedSha256) throws InterruptedException {
        if (Thread.interrupted() || cancelled){
            throw new InterruptedException("Download cancelled");
        }

        try {
            // Skip file existence check if clearCacheJars is enabled
            if (!clearCacheJars && destination.exists() && expectedSha256 != null) {
                String actualSha256 = calculateSha256(destination);
                if (expectedSha256.trim().equalsIgnoreCase(actualSha256)) {
                    log(" Skipping already downloaded file: " + destination.getName());
                    return true;
                }
            }

            log(" Downloading: " + urlStr);
            URL url = new URL(urlStr);
            HttpURLConnection conn = TlsSupport.open(url, trustSelfSigned);
            currentConnection = conn;
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(destination)) {
                byte[] buffer = new byte[8192];
                int bytesRead;
                while ((bytesRead = in.read(buffer)) != -1) {
                    if (cancelled || Thread.currentThread().isInterrupted()) {
                        throw new InterruptedException("Download cancelled");
                    }
                    out.write(buffer, 0, bytesRead);
                }
            } finally {
                currentConnection = null;
            }

            if (expectedSha256 != null && !expectedSha256.trim().isEmpty()) {
                String actualSha256 = calculateSha256(destination);
                log(" Expected SHA-256: '" + expectedSha256.trim() + "'");
                log(" Actual SHA-256:   '" + actualSha256 + "'");
                log(" Hash lengths - Expected: " + expectedSha256.length() + ", Actual: " + actualSha256.length());

                if (!expectedSha256.trim().equalsIgnoreCase(actualSha256)) {
                    log(" ERROR: SHA-256 mismatch for " + destination.getName());
                    log(" Expected: " + expectedSha256.trim());
                    log(" Actual:   " + actualSha256);
                    destination.delete();
                    return false;
                }
                log(" SHA-256 verification passed for " + destination.getName());
            }

            log(" Saved: " + destination.getAbsolutePath());
            return true;
        } catch (InterruptedException e) {
            throw e; // cancellation must reach the orchestrator unchanged
        } catch (Exception e) {
            log(" ERROR downloading file: " + urlStr + " - " + e.getMessage());
            return false;
        }
    }

    /**
     * Parses a JNLP descriptor with an XXE-safe builder and the launcher timeouts.
     * Package-private so the hardening can be unit-tested.
     */
    Document parseSecure(URL url) throws Exception {
        try (InputStream in = openStream(url)) {
            return newSecureDocumentBuilder().parse(in);
        } finally {
            currentConnection = null;
        }
    }

    private InputStream openStream(URL url) throws IOException {
        HttpURLConnection conn = TlsSupport.open(url, trustSelfSigned);
        currentConnection = conn;
        return conn.getInputStream();
    }

    /**
     * Builds a {@link DocumentBuilder} that refuses DOCTYPE declarations and
     * external entities.
     *
     * <p>Without this, a malicious (or spoofed, in trust-self-signed mode) server
     * could point an entity at {@code file:///...} and read local files, or at an
     * internal URL to perform SSRF, with the parser error surfacing the content
     * back to the user.
     */
    static DocumentBuilder newSecureDocumentBuilder() throws ParserConfigurationException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(false);
        factory.setValidating(false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        // Critical: without DOCTYPE support no entity can be declared at all.
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        // Defence in depth for parsers that still resolve external references.
        setFeatureQuietly(factory, "http://xml.org/sax/features/external-general-entities", false);
        setFeatureQuietly(factory, "http://xml.org/sax/features/external-parameter-entities", false);
        setFeatureQuietly(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        setFeatureQuietly(factory, XMLConstants.FEATURE_SECURE_PROCESSING, true);
        DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setEntityResolver((publicId, systemId) -> {
            throw new SAXException("External entities are not allowed in JNLP descriptors");
        });
        return builder;
    }

    private static void setFeatureQuietly(DocumentBuilderFactory factory, String feature, boolean value) {
        try {
            factory.setFeature(feature, value);
        } catch (ParserConfigurationException e) {
            // Parser without that optional feature: the DOCTYPE rejection above still applies.
            LOG.debug("XML feature not supported by this parser: {}", feature);
        }
    }

    private String calculateSha256(File file) throws IOException, NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream fis = new FileInputStream(file);
             DigestInputStream dis = new DigestInputStream(fis, digest)) {
            byte[] buffer = new byte[8192];
            while (dis.read(buffer) != -1) {
            }
        }
        byte[] hashBytes = digest.digest();
        return java.util.Base64.getEncoder().encodeToString(hashBytes);
    }

    /** Thin alias over SLF4J so existing call sites keep working unchanged. */
    private void log(String message) {
        LOG.debug(message);
    }

    public void cancel() {
        cancelled = true;
        HttpURLConnection conn = currentConnection;
        if (conn != null) {
            try {
                conn.disconnect();
            } catch (RuntimeException ignored) {
                // best effort: the goal is to unblock the read
            }
        }
    }

    private void checkCancelled(String context) throws InterruptedException {
        if (Thread.interrupted() || cancelled) {
            log(" Cancelled at: " + context);
            throw new InterruptedException("Download cancelled");
        }
    }
}
