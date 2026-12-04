package com.mirto.launcher;

import org.junit.jupiter.api.Test;
import org.xml.sax.SAXException;

import javax.xml.parsers.DocumentBuilder;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Hardening tests for the JNLP parser: a descriptor must never be able to
 * resolve DOCTYPE entities (XXE / SSRF), while normal descriptors keep parsing.
 */
class SecureXmlTest {

    private static DocumentBuilder builder() throws Exception {
        return DownloadJNLP.newSecureDocumentBuilder();
    }

    private static ByteArrayInputStream xml(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void rejectsDoctypeWithFileEntity() {
        String xxe = "<?xml version=\"1.0\"?>"
                + "<!DOCTYPE jnlp [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>"
                + "<jnlp>&xxe;</jnlp>";
        assertThrows(SAXException.class, () -> builder().parse(xml(xxe)));
    }

    @Test
    void rejectsDoctypeWithHttpEntity() {
        String ssrf = "<?xml version=\"1.0\"?>"
                + "<!DOCTYPE jnlp [<!ENTITY probe SYSTEM \"http://127.0.0.1:1/\">]>"
                + "<jnlp>&probe;</jnlp>";
        assertThrows(SAXException.class, () -> builder().parse(xml(ssrf)));
    }

    @Test
    void rejectsPlainDoctypeWithoutEntities() {
        String doctype = "<?xml version=\"1.0\"?><!DOCTYPE jnlp><jnlp/>";
        assertThrows(SAXException.class, () -> builder().parse(xml(doctype)));
    }

    @Test
    void parsesRealisticDescriptor() throws Exception {
        String jnlp = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<jnlp codebase=\"https://mirth.example.org:8443\" version=\"4.5.2\">"
                + "<information><title>Mirth Connect</title></information>"
                + "<security><all-permissions/></security>"
                + "<resources>"
                + "  <jar href=\"client-lib/mirth-client.jar\" sha256=\"AbC123==\"/>"
                + "  <jar href=\"client-lib/other.jar\" sha256=\"DeF456==\"/>"
                + "</resources>"
                + "<application-desc main-class=\"com.mirth.connect.client.ui.Mirth\">"
                + "  <argument>https://mirth.example.org:8443</argument>"
                + "</application-desc>"
                + "</jnlp>";

        org.w3c.dom.Document doc = builder().parse(xml(jnlp));
        assertEquals("4.5.2", doc.getDocumentElement().getAttribute("version"));
        assertEquals(2, doc.getElementsByTagName("jar").getLength());
        assertEquals(1, doc.getElementsByTagName("argument").getLength());
    }
}
