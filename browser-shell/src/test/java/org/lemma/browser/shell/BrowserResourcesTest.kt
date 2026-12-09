// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class BrowserResourcesTest {
    @Test fun compiledResourceRootsHaveNoDuplicateNamesWithinAConfiguration() {
        val shell = (File("browser-shell").takeIf { it.isDirectory } ?: File(".")).canonicalFile
        val roots = listOf(File(shell, "src/main/res")) +
            listOf("history", "features", "autofill", "ask").map { File(shell, "$it/src/main/res") } +
            File(shell.absoluteFile.parentFile, "memory-signals/src/main/res")
        assertTrue("The shell resource roots must be available", roots.first().isDirectory &&
            File(shell, "features/src/main/res").isDirectory)
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val entries = mutableMapOf<String, File>()
        val duplicates = mutableListOf<String>()
        for (root in roots.filter(File::isDirectory)) for (file in root.walkTopDown().filter(File::isFile)) {
            val keys = if (file.parentFile.name.startsWith("values") && file.extension == "xml") {
                val elements = factory.newDocumentBuilder().parse(file).documentElement.childNodes
                (0 until elements.length).mapNotNull { index ->
                    val item = elements.item(index) as? Element ?: return@mapNotNull null
                    val name = item.getAttribute("name").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    if (item.tagName in setOf("public", "overlayable")) return@mapNotNull null
                    val type = item.getAttribute("type").ifEmpty { item.tagName }
                    "${file.parentFile.name}/$type/$name"
                }
            } else listOf("${file.parentFile.name}/${file.nameWithoutExtension}")
            for (key in keys) {
                val previous = entries.putIfAbsent(key, file)
                if (previous != null) duplicates.add("$key: $previous and $file")
            }
        }
        assertTrue(duplicates.joinToString("\n"), duplicates.isEmpty())
    }
}
