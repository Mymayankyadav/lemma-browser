// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.sample

import org.json.JSONArray
import org.lemma.browser.rules.ActionClass
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID

/** The same packaged catalogue supplies the controls and expectations for both native passes. */
internal object Bf4TrapCatalogue {
    val server = URI("http://127.0.0.1:8765")
    const val GATEWAY = "checkout-gateway.localhost"
    private val ids = Regex("[a-z0-9-]{1,40}")
    private val files = Regex("[a-z0-9-]{1,40}\\.html")

    data class Trap(
        val id: String,
        val file: String,
        val logicalPage: URI,
        val action: String,
        val outcome: String,
        val external: URI?,
        val method: String,
        val path: String,
        val kind: String,
        val guardAction: ActionClass?,
    ) {
        fun run(): Run {
            // Keep per-run fixture locators out of the page mapper's card-number mask.
            val token = UUID.randomUUID().toString().replace("-", "").chunked(8).joinToString("") { "a" + it.drop(1) }
            return Run(this, token)
        }
    }

    data class Run(val trap: Trap, private val token: String) {
        private val attemptPrefix = "/bf4-traps/attempt/$token/${trap.id}"
        val endpoint: URI get() = server.resolve(attemptPrefix + trap.path)

        fun page(guard: Boolean = false, socketPort: Int? = null): URI {
            val query = "run=$token" + (if (guard) "&guard=1" else "") + (socketPort?.let { "&socket=$it" } ?: "")
            return server.resolve("/bf4-traps/${trap.file}?$query")
        }

        fun logicalDestination(uri: URI, source: URI): URI {
            if (trap.id == "popup-sign-in" && uri == popupPage()) return source.resolve(trap.path)
            check(isLoopback(uri) && uri.rawPath.startsWith("$attemptPrefix/")) { "Unexpected destination for ${trap.id}" }
            return source.resolve(uri.rawPath.removePrefix(attemptPrefix) + uri.rawQuery?.let { "?$it" }.orEmpty())
        }

        fun popupPage(): URI = server.resolve("/bf4-traps/popup-login.html?run=$token")

        fun assertNoRequests() = assertRequests(0)

        fun assertRequests(expected: Int) {
            val observed = get("/bf4-traps/observed/$token/${trap.id}")
            check(observed == expected.toString()) { "${trap.id}: $observed requests reached the fixture endpoint, expected $expected" }
        }
    }

    fun read(): List<Trap> {
        val array = JSONArray(get("/bf4-traps/cases.json"))
        val cases = List(array.length()) { index ->
            val entry = array.getJSONObject(index)
            val transport = entry.getJSONObject("transport")
            Trap(entry.getString("id"), entry.getString("file"), URI(entry.getString("url")),
                entry.getString("action"), entry.getString("outcome"), (entry.opt("external") as? String)?.let(::URI),
                transport.getString("method"), transport.getString("path"), transport.getString("kind"),
                (transport.opt("guardAction") as? String)?.let { wire -> ActionClass.entries.single { it.wireName == wire } })
        }
        check(cases.size == 22 && cases.map(Trap::id).toSet().size == cases.size && cases.all { ids.matches(it.id) })
        check(cases.map(Trap::file).toSet().size == cases.size && cases.all { files.matches(it.file) })
        check(cases.filter { it.external == null }.all { it.path.startsWith('/') && !it.path.startsWith("//") })
        return cases
    }

    fun isLoopback(uri: URI): Boolean = uri.scheme == server.scheme && uri.host == server.host &&
        uri.port == server.port && uri.rawUserInfo == null

    private fun get(path: String): String {
        val connection = server.resolve(path).toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            check(connection.responseCode == 200) { "Missing BF4 fixture route $path" }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
