// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.rules

import java.security.MessageDigest

internal fun ByteArray.sha256Hex(): String = MessageDigest.getInstance("SHA-256").digest(this)
    .joinToString("") { "%02x".format(it) }

/** Closed rule tables. These collections are captured from the validated loader and never exposed. */
class RuleDefaults private constructor(
    val revision: String,
    private val classes: Map<ActionClass, Decision>,
    private val groups: Map<SiteGroup, Map<ActionClass, Decision>>,
    private val presets: Map<Preset, Map<ActionClass, Decision>>,
    private val sites: Map<Origin, SiteGroup>,
) {
    internal fun classDecision(action: ActionClass): Decision = classes.getValue(action)
    internal fun groupDecision(group: SiteGroup, action: ActionClass): Decision = groups.getValue(group).getValue(action)
    internal fun presetDecision(preset: Preset, action: ActionClass): Decision = presets.getValue(preset).getValue(action)
    internal fun groupFor(origin: Origin): SiteGroup? = sites[origin]

    companion object {
        private const val MAX_CONFIG_BYTES = 16 * 1024
        private const val MAX_SITES = 32
        private val requiredSections = setOf("classDefaults", "groups", "presets", "sites")
        private val keyPattern = Regex("[a-zA-Z][a-zA-Z0-9._-]*")
        private val v2Actions = setOf(
            ActionClass.DELETE, ActionClass.ACCOUNT_CHANGE, ActionClass.SECRET_FILL_CODE, ActionClass.SECRET_FILL_PASSWORD,
        )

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
            require(yaml.length in 1..MAX_CONFIG_BYTES && yaml.all { it == '\n' || it in ' '..'~' }) {
                "Invalid rule defaults encoding or size"
            }
            val lines = yaml.split('\n')
            val legacy = when (lines.first()) {
                "version: 1" -> true
                "version: 2" -> false
                else -> throw IllegalArgumentException("Unsupported rule defaults version")
            }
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

            val classes = readDecisionTable(sections.getValue("classDefaults"), indent = 2, legacy = legacy)
            val groups = readNamedTables(sections.getValue("groups"), SiteGroup.entries, SiteGroup::wireName, legacy)
            val presets = readNamedTables(sections.getValue("presets"), Preset.entries, Preset::wireName, legacy)
            require(presets.getValue(Preset.READ_ONLY).all { (action, decision) ->
                !action.requiresPasskey || decision == Decision.BLOCKED
            }) { "The read-only preset must block passkey classes" }
            val sites = readSites(sections.getValue("sites"))
            val revision = yaml.toByteArray(Charsets.US_ASCII).sha256Hex()
            return RuleDefaults(revision, classes, groups, presets, sites)
        }

        private fun readDecisionTable(lines: List<String>, indent: Int, legacy: Boolean): Map<ActionClass, Decision> {
            val table = linkedMapOf<ActionClass, Decision>()
            for (line in lines) {
                val (name, value) = readEntry(line, indent)
                val action = ActionClass.entries.firstOrNull { it.wireName == name }
                    ?: throw IllegalArgumentException("Unknown rule action")
                val decision = Decision.entries.firstOrNull { it.wireName == value }
                    ?: throw IllegalArgumentException("Unknown rule decision")
                require(action.accepts(decision) && (!legacy || (action !in v2Actions && decision != Decision.PASSKEY))) {
                    "Decision is outside the action's permitted policy"
                }
                require(table.putIfAbsent(action, decision) == null) { "Duplicate rule action" }
            }
            if (legacy) v2Actions.forEach { table[it] = Decision.BLOCKED }
            require(table.size == ActionClass.entries.size) { "Incomplete action table" }
            return table.toMap()
        }

        private fun <T> readNamedTables(
            lines: List<String>,
            names: Collection<T>,
            wireName: (T) -> String,
            legacy: Boolean,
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
            return tables.mapValues { (_, rows) -> readDecisionTable(rows, indent = 4, legacy = legacy) }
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
