// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.shell

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class LineStringResourcesTest {
    @Test fun shellTextCannotShadowSharedAccessibilityLabels() {
        val shared = strings(listOf(File("../approvals-ui/res")))
        val shell = strings(buildList {
            add(File("src/main/res"))
            add(File("../memory-signals/src/main/res"))
            File(".").listFiles().orEmpty().filter { it.isDirectory && it.name != "build" }.forEach {
                add(File(it, "src/main/res"))
            }
        })
        assertTrue("shared values missing", shared.containsAll(listOf("line_pages", "line_one_page", "line_change")))
        assertTrue("shell values missing", shell.containsAll(listOf("line_list_pages", "line_list_one_page", "line_home_change")))
        val overlap = shared.intersect(shell)
        assertTrue("shared strings redefined by browser-shell: ${overlap.sorted()}", overlap.isEmpty())
    }

    private fun strings(roots: List<File>): Set<String> {
        val parser = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder()
        return buildSet {
            for (root in roots) {
                val folders = root.listFiles().orEmpty().filter { it.name == "values" || it.name.startsWith("values-") }
                for (folder in folders) for (file in folder.listFiles().orEmpty()) {
                    if (!file.isFile || file.extension != "xml") continue
                    val children = parser.parse(file).documentElement.childNodes
                    for (i in 0 until children.length) {
                        val item = children.item(i) as? Element ?: continue
                        if (item.tagName == "string" || item.tagName == "item" && item.getAttribute("type") == "string") {
                            add(item.getAttribute("name"))
                        }
                    }
                }
            }
        }
    }
}
