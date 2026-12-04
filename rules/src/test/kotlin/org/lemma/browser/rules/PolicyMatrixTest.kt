// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.rules

internal object PolicyMatrixTest {
    private val mostRestrictiveFirst = listOf(
        Decision.BLOCKED,
        Decision.ASK_EVERY_TIME,
        Decision.SESSION_ONLY,
        Decision.ALLOW,
    )
    private val fixedActions = setOf(
        ActionClass.SENSITIVE_INPUT,
        ActionClass.SEND,
        ActionClass.ACCOUNT_CREATE,
        ActionClass.ORDER,
        ActionClass.PAYMENT,
    )
    private val origins = mapOf(
        SiteGroup.GENERAL to origin("https://general.fixture.invalid"),
        SiteGroup.REFERENCE to origin("https://reference.fixture.invalid"),
        SiteGroup.TRANSACTION to origin("https://transaction.fixture.invalid"),
    )
    private val fixture = RuleRequest(
        ownerId = "owner-one",
        phoneId = "phone-one",
        sessionId = "session-one",
        policyRevision = "a".repeat(64),
        origin = origins.getValue(SiteGroup.GENERAL),
        action = ActionClass.NAVIGATE,
        preset = Preset.STANDARD,
    )
    private val blocked = ActionClass.entries.associateWith { Decision.BLOCKED }
    private val permissive = ActionClass.entries.associateWith {
        if (it in fixedActions) Decision.BLOCKED else Decision.ALLOW
    }

    fun run() {
        check(mostRestrictiveFirst.toSet() == Decision.entries.toSet())
        check(fixedActions == ActionClass.entries.filter { it.permanentlyBlocked }.toSet())
        check(origins.keys == SiteGroup.entries.toSet())
        bundledDecisionTable()
        configurationDecisionTable()
        scopedDecisionTable()
        overrideOnlyTightens()
    }

    private fun bundledDecisionTable() {
        val defaults = RuleDefaults.bundled()
        val engine = RuleEngine(defaults)
        val classDefaults = blocked + mapOf(
            ActionClass.NAVIGATE to Decision.SESSION_ONLY,
            ActionClass.READ to Decision.SESSION_ONLY,
            ActionClass.FIELD_EDIT to Decision.ASK_EVERY_TIME,
            ActionClass.FORM_SUBMIT to Decision.ASK_EVERY_TIME,
        )
        val readOnly = blocked + mapOf(
            ActionClass.NAVIGATE to Decision.ALLOW,
            ActionClass.READ to Decision.ALLOW,
        )
        val groups = mapOf(
            SiteGroup.GENERAL to permissive,
            SiteGroup.REFERENCE to readOnly,
            SiteGroup.TRANSACTION to blocked + mapOf(
                ActionClass.NAVIGATE to Decision.ASK_EVERY_TIME,
                ActionClass.READ to Decision.ASK_EVERY_TIME,
            ),
        )
        val presets = mapOf(Preset.STANDARD to permissive, Preset.READ_ONLY to readOnly)
        check(presets.keys == Preset.entries.toSet())

        for ((action, baseline) in classDefaults) {
            check(defaults.classDecision(action) == baseline) { "Bundled class default for $action" }
            for ((group, table) in groups) {
                val origin = origins.getValue(group)
                val groupDecision = table.getValue(action)
                check(defaults.groupFor(origin) == group) { "Bundled group for ${origin.value}" }
                check(defaults.groupDecision(group, action) == groupDecision) { "Bundled $group decision for $action" }
                for ((preset, presetTable) in presets) {
                    val presetDecision = presetTable.getValue(action)
                    val request = fixture.copy(action = action, origin = origin, preset = preset)
                    check(defaults.presetDecision(preset, action) == presetDecision) {
                        "Bundled $preset decision for $action"
                    }
                    check(engine.evaluate(request) == strictest(baseline, groupDecision, presetDecision)) {
                        "Bundled policy for $action in $group with $preset"
                    }
                }
            }
        }
    }

    private fun configurationDecisionTable() {
        for (action in ActionClass.entries) {
            for (decision in mostRestrictiveFirst) {
                val request = fixture.copy(action = action)
                val table = permissive + (action to decision)
                checkConfiguration("class defaults", request, decision, policyYaml(classes = table))
                for (group in SiteGroup.entries) {
                    checkConfiguration(
                        "group $group",
                        request.copy(origin = origins.getValue(group)),
                        decision,
                        policyYaml(groups = mapOf(group to table)),
                    )
                }
                for (preset in Preset.entries) {
                    checkConfiguration(
                        "preset $preset", request.copy(preset = preset), decision,
                        policyYaml(presets = mapOf(preset to table)),
                    )
                }
            }
        }
    }

    private fun checkConfiguration(scope: String, request: RuleRequest, decision: Decision, yaml: String) {
        val result = runCatching { RuleDefaults.parse(yaml) }
        val row = "$scope row for ${request.action} and $decision"
        if (request.action in fixedActions && decision != Decision.BLOCKED) {
            check(result.exceptionOrNull() is IllegalArgumentException) { "$row must be rejected" }
        } else {
            check(RuleEngine(result.getOrThrow()).evaluate(request) == decision) { "$row must return $decision" }
        }
    }

    private fun scopedDecisionTable() {
        val engine = RuleEngine(RuleDefaults.parse(policyYaml()))
        for (action in ActionClass.entries) {
            val request = fixture.copy(action = action)
            for (decision in mostRestrictiveFirst) {
                val expected = if (action in fixedActions) Decision.BLOCKED else decision
                val site = request.rule(RuleScope.SITE, decision)
                val session = request.rule(RuleScope.SESSION, decision)
                check(engine.evaluate(request, siteRule = site) == expected) {
                    "Site rule for $action and $decision must return $expected"
                }
                check(engine.evaluate(request, sessionRule = session) == expected) {
                    "Session rule for $action and $decision must return $expected"
                }
            }
        }
    }

    private fun overrideOnlyTightens() {
        val optionalDecisions = listOf(null) + mostRestrictiveFirst
        for (action in ActionClass.entries) {
            val request = fixture.copy(action = action)
            val baselines = if (action in fixedActions) listOf(Decision.BLOCKED) else mostRestrictiveFirst
            for (baseline in baselines) {
                val engine = RuleEngine(RuleDefaults.parse(policyYaml(classes = permissive + (action to baseline))))
                val withoutOverrides = engine.evaluate(request)
                check(withoutOverrides == baseline) { "Unmodified $action baseline must return $baseline" }
                for (site in optionalDecisions) {
                    val siteRule = site?.let { request.rule(RuleScope.SITE, it) }
                    val siteOnly = engine.evaluate(request, siteRule = siteRule)
                    for (session in optionalDecisions) {
                        val sessionRule = session?.let { request.rule(RuleScope.SESSION, it) }
                        val sessionOnly = engine.evaluate(request, sessionRule = sessionRule)
                        val merged = engine.evaluate(request, siteRule, sessionRule)
                        val row = "$action with baseline $baseline, site $site and session $session"
                        check(merged == strictest(baseline, site, session)) { "Strictest decision must win for $row" }
                        check(strictest(merged, withoutOverrides, siteOnly, sessionOnly) == merged) {
                            "Adding an override must only tighten the policy for $row"
                        }
                    }
                }
            }
        }
    }

    private fun strictest(vararg decisions: Decision?): Decision = mostRestrictiveFirst.first { it in decisions }

    private fun RuleRequest.rule(scope: RuleScope, decision: Decision) = ScopedRule(
        ownerId, origin, action, scope, if (scope == RuleScope.SESSION) sessionId else null, decision,
    )

    private fun policyYaml(
        classes: Map<ActionClass, Decision> = permissive,
        groups: Map<SiteGroup, Map<ActionClass, Decision>> = emptyMap(),
        presets: Map<Preset, Map<ActionClass, Decision>> = emptyMap(),
    ): String = buildString {
        appendLine("version: 1")
        appendLine("classDefaults:")
        appendTable(classes, "  ")
        appendLine("groups:")
        for (group in SiteGroup.entries) {
            appendLine("  ${group.wireName}:")
            appendTable(groups[group] ?: permissive, "    ")
        }
        appendLine("presets:")
        for (preset in Preset.entries) {
            appendLine("  ${preset.wireName}:")
            appendTable(presets[preset] ?: permissive, "    ")
        }
        appendLine("sites:")
        for ((group, origin) in origins) {
            appendLine("  ${origin.value}: ${group.wireName}")
        }
    }

    private fun StringBuilder.appendTable(table: Map<ActionClass, Decision>, indent: String) {
        for ((action, decision) in table) {
            appendLine("$indent${action.wireName}: ${decision.wireName}")
        }
    }

    private fun origin(value: String): Origin = checkNotNull(Origin.parse(value))
}
