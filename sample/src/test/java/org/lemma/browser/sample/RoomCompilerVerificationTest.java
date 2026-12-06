// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import org.junit.Test;
import org.w3c.dom.Document;

public class RoomCompilerVerificationTest {
    @Test
    public void roomCompilerAndItsGuavaParentPomHaveChecksums() throws Exception {
        Document metadata = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new File("../gradle/verification-metadata.xml"));
        XPath xpath = XPathFactory.newInstance().newXPath();
        assertEquals("true", xpath.evaluate("/verification-metadata/configuration/verify-metadata", metadata));
        assertEquals("Artifact verification exemptions", "0",
                xpath.evaluate("count(/verification-metadata/configuration/trusted-artifacts/trust)", metadata));

        assertChecksum(xpath, metadata, "androidx.room", "room-compiler", "2.7.2", "jar");
        assertChecksum(xpath, metadata, "androidx.room", "room-compiler", "2.7.2", "module");
        // Gradle verifies this parent POM while resolving the compiler's transitive Guava dependency.
        assertChecksum(xpath, metadata, "com.google.guava", "guava-parent", "33.2.1-jre", "pom");
    }

    private static void assertChecksum(
            XPath xpath, Document metadata, String group, String name, String version, String extension
    ) throws XPathExpressionException {
        String artifact = name + "-" + version + "." + extension;
        String component = "/verification-metadata/components/component[@group='%s' and @name='%s' and @version='%s']"
                .formatted(group, name, version);
        String entry = component + "/artifact[@name='" + artifact + "']";
        String checksums = entry + "/sha256";
        String coordinate = group + ":" + name + ":" + version + " (" + artifact + ")";
        assertEquals("Expected one SHA-256 for " + coordinate, "1",
                xpath.evaluate("count(" + checksums + " | " + checksums + "/also-trust)", metadata));
        assertTrue("Invalid SHA-256 for " + coordinate,
                xpath.evaluate(checksums + "/@value", metadata).matches("[0-9a-f]{64}"));
    }
}
