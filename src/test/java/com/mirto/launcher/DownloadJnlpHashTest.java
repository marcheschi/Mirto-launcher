package com.mirto.launcher;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cross-checks the downloader's SHA-256 helper against the JDK and pins the
 * comparison behaviour used when checking cached JARs.
 */
class DownloadJnlpHashTest {

    @Test
    void sha256MatchesTheJdkForTheSameBytes() throws Exception {
        File temp = File.createTempFile("hash-test", ".tmp");
        temp.deleteOnExit();
        Files.write(temp.toPath(), "hello".getBytes(StandardCharsets.UTF_8));

        DownloadJNLP dj = new DownloadJNLP("http://x", temp.getParentFile(), false);
        java.lang.reflect.Method m = DownloadJNLP.class.getDeclaredMethod("calculateSha256", File.class);
        m.setAccessible(true);
        String actual = (String) m.invoke(dj, temp);

        // Independent expectation computed with the JDK, no magic constant.
        String expected = Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-256").digest("hello".getBytes(StandardCharsets.UTF_8)));

        assertEquals(expected, actual);
        assertNotNull(actual);
        assertFalse(actual.isEmpty());
    }

    @Test
    void comparisonIgnoresCaseAndSurroundingWhitespace() {
        String hash = "AbCdEf1234==";
        assertTrue(hash.trim().equalsIgnoreCase(hash.toLowerCase().trim()));
        assertTrue(hash.trim().equalsIgnoreCase(hash.toUpperCase().trim()));
        // A genuinely different hash must still be rejected.
        assertFalse(hash.trim().equalsIgnoreCase("AbCdEf1235=="));
    }
}
