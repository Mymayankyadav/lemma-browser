// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.rules

import java.security.MessageDigest

internal fun ByteArray.sha256Hex(): String = MessageDigest.getInstance("SHA-256").digest(this)
    .joinToString("") { "%02x".format(it) }

/** Closed rule tables. These collections are captured from the validated loader and never exposed. */
class RuleDefaults private constructor(
    val revision: String,
    internal val supportsMediaSave: Boolean,
    private val classes: Map<ActionClass, Decision>,
    private val groups: Map<SiteGroup, Map<ActionClass, Decision>>,
    private val presets: Map<Preset, Map<ActionClass, Decision>>,
    private val sites: Map<Origin, SiteGroup>,
    private val neverAsk: Set<String>,
) {
    internal fun classDecision(action: ActionClass): Decision = classes.getValue(action)
    internal fun groupDecision(group: SiteGroup, action: ActionClass): Decision = groups.getValue(group).getValue(action)
    internal fun presetDecision(preset: Preset, action: ActionClass): Decision = presets.getValue(preset).getValue(action)
    internal fun groupFor(origin: Origin): SiteGroup? = sites[origin]

    internal fun requestable(origin: Origin): Boolean {
        val host = origin.host
        return neverAsk.none { host == it || host.endsWith(".$it") }
    }

    companion object {
        private const val MAX_CONFIG_BYTES = 16 * 1024
        private const val MAX_NEVER_ASK_CONFIG_BYTES = 32 * 1024
        private const val MAX_SITES = 32
        private const val MAX_NEVER_ASK_NAMES = 64
        private val baseSections = setOf("classDefaults", "groups", "presets", "sites")
        private val dnsNamePattern = Regex("""(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)*[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?""")
        private val keyPattern = Regex("[a-zA-Z][a-zA-Z0-9._-]*")
        private val v2Actions = setOf(
            ActionClass.DELETE, ActionClass.ACCOUNT_CHANGE, ActionClass.SECRET_FILL_CODE, ActionClass.SECRET_FILL_PASSWORD,
        )
        private val archiveHosts = setOf(
            "archive.org", "commons.wikimedia.org", "nptel.ac.in", "ocw.mit.edu", "arxiv.org",
        )

        fun isMediaArchiveHost(host: String): Boolean = archiveHosts.any { host == it || host.endsWith(".$it") }

        fun bundled(): RuleDefaults {
            val file = RuleDefaults::class.java.getResourceAsStream("/site-rules.defaults.yaml")
                ?: throw IllegalArgumentException("Missing bundled rule defaults")
            return parse(file.use { it.bufferedReader(Charsets.US_ASCII).readText() })
        }

        /**
         * Reads trusted installation defaults in the schema's indentation-only YAML profile.
         * Callers must stop initialization on rejection. Supply per-request rules through
         * [RuleEngine.evaluate].
         */
        fun parse(yaml: String): RuleDefaults {
            val maxBytes = if (yaml.startsWith("version: 3\n") || yaml.startsWith("version: 4\n")) {
                MAX_NEVER_ASK_CONFIG_BYTES
            } else MAX_CONFIG_BYTES
            require(yaml.length in 1..maxBytes && yaml.all { it == '\n' || it in ' '..'~' }) {
                "Invalid rule defaults encoding or size"
            }
            val lines = yaml.split('\n')
            val version = when (lines.first()) {
                "version: 1" -> 1
                "version: 2" -> 2
                "version: 3" -> 3
                "version: 4" -> 4
                else -> throw IllegalArgumentException("Unsupported rule defaults version")
            }
            val requiredSections = if (version >= 3) baseSections + "neverAsk" else baseSections
            val sections = linkedMapOf<String, MutableList<String>>()

            for (line in lines.drop(1)) {
                if (line.isEmpty() || line.startsWith("# ")) continue
                require(line == line.trimEnd()) { "Trailing whitespace in rule defaults" }
                if (!line.startsWith(' ')) {
                    val section = line.removeSuffix(":")
                    require(line == "$section:" && section in requiredSections && section !in sections) {
                        "Unknown or duplicate rule defaults section"
                    }
                    sections[section] = mutableListOf()
                } else {
                    val list = sections.values.lastOrNull()
                        ?: throw IllegalArgumentException("Rule entry outside a section")
                    list.add(line)
                }
            }
            require(sections.keys == requiredSections) { "Missing rule defaults section" }

            val classes = readDecisionTable(sections.getValue("classDefaults"), indent = 2, version)
            val groups = readNamedTables(sections.getValue("groups"), SiteGroup.entries, SiteGroup::wireName, version)
            val presets = readNamedTables(sections.getValue("presets"), Preset.entries, Preset::wireName, version)
            require(presets.getValue(Preset.READ_ONLY).all { (action, decision) ->
                !(action.requiresPasskey || action == ActionClass.MEDIA_SAVE) || decision == Decision.BLOCKED
            }) { "The read-only preset must block passkey classes and media saving" }
            val sites = readSites(sections.getValue("sites"))
            val neverAsk = sections["neverAsk"]?.let(::readNeverAsk) ?: emptySet()
            val revision = yaml.toByteArray(Charsets.US_ASCII).sha256Hex()
            return RuleDefaults(revision, version >= 4, classes, groups, presets, sites, neverAsk)
        }

        private fun readDecisionTable(lines: List<String>, indent: Int, version: Int): Map<ActionClass, Decision> {
            val table = linkedMapOf<ActionClass, Decision>()
            for (line in lines) {
                val (name, value) = readEntry(line, indent)
                val action = ActionClass.entries.firstOrNull { it.wireName == name }
                    ?: throw IllegalArgumentException("Unknown rule action")
                val decision = Decision.entries.firstOrNull { it.wireName == value }
                    ?: throw IllegalArgumentException("Unknown rule decision")
                require(action.accepts(decision) &&
                    (version >= 2 || action !in v2Actions && decision != Decision.PASSKEY) &&
                    (version >= 4 || action != ActionClass.MEDIA_SAVE)
                ) {
                    "Decision is outside the action's permitted policy"
                }
                require(table.putIfAbsent(action, decision) == null) { "Duplicate rule action" }
            }
            if (version == 1) v2Actions.forEach { table[it] = Decision.BLOCKED }
            if (version < 4) table[ActionClass.MEDIA_SAVE] = Decision.BLOCKED
            require(table.size == ActionClass.entries.size) { "Incomplete action table" }
            return table.toMap()
        }

        private fun <T> readNamedTables(
            lines: List<String>,
            names: Collection<T>,
            wireName: (T) -> String,
            version: Int,
        ): Map<T, Map<ActionClass, Decision>> {
            val tables = linkedMapOf<T, MutableList<String>>()
            for (line in lines) {
                if (line.startsWith("    ")) {
                    val table = tables.values.lastOrNull() ?: throw IllegalArgumentException("Missing rule table name")
                    table.add(line)
                } else {
                    val name = line.removePrefix("  ").removeSuffix(":")
                    val key = names.firstOrNull { wireName(it) == name }
                        ?: throw IllegalArgumentException("Unknown rule table")
                    require(line == "  $name:" && key !in tables) { "Invalid or duplicate rule table" }
                    tables[key] = mutableListOf()
                }
            }
            require(tables.size == names.size) { "Missing named rule table" }
            return tables.mapValues { (_, rows) -> readDecisionTable(rows, indent = 4, version) }
        }

        private fun readSites(lines: List<String>): Map<Origin, SiteGroup> {
            require(lines.size in 1..MAX_SITES) { "Invalid site count" }
            val sites = linkedMapOf<Origin, SiteGroup>()
            for (line in lines) {
                val (key, value) = readEntry(line, indent = 2, siteKey = true)
                val origin = Origin.parse(key) ?: throw IllegalArgumentException("Invalid site origin")
                val group = SiteGroup.entries.firstOrNull { it.wireName == value }
                    ?: throw IllegalArgumentException("Unknown site group")
                require(sites.putIfAbsent(origin, group) == null) { "Duplicate site origin" }
            }
            return sites.toMap()
        }

        private fun readNeverAsk(lines: List<String>): Set<String> {
            require(lines.size in 1..MAX_NEVER_ASK_NAMES) { "Invalid never-ask name count" }
            val names = mutableSetOf<String>()
            for (line in lines) {
                require(line.startsWith("  - ")) { "Invalid never-ask list entry" }
                val name = line.removePrefix("  - ")
                require(name.length <= 253 && dnsNamePattern.matches(name)) { "Invalid never-ask DNS name" }
                require(names.add(name)) { "Duplicate never-ask DNS name" }
            }
            return names
        }

        private fun readEntry(line: String, indent: Int, siteKey: Boolean = false): Pair<String, String> {
            require(line.takeWhile { it == ' ' }.length == indent) { "Invalid rule indentation" }
            val pieces = line.drop(indent).split(": ", limit = 2)
            require(pieces.size == 2 && (siteKey || keyPattern.matches(pieces[0])) && keyPattern.matches(pieces[1])) {
                "Invalid rule entry"
            }
            return pieces[0] to pieces[1]
        }
    }
}
