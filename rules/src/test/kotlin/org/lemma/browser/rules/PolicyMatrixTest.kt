// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.rules

internal object PolicyMatrixTest {
    private val mostRestrictiveFirst = listOf(
        Decision.BLOCKED,
        Decision.PASSKEY,
        Decision.ASK_EVERY_TIME,
        Decision.SESSION_ONLY,
        Decision.ALLOW,
    )
    private val fixedActions = setOf(
        ActionClass.SENSITIVE_INPUT,
        ActionClass.PAYMENT,
    )
    private val passkeyActions = setOf(
        ActionClass.SEND,
        ActionClass.ACCOUNT_CREATE,
        ActionClass.ORDER,
        ActionClass.DELETE,
        ActionClass.ACCOUNT_CHANGE,
        ActionClass.SECRET_FILL_CODE,
        ActionClass.SECRET_FILL_PASSWORD,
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
    // The original policy matrix uses v2 tables. B36 checks its conditional v4 baseline separately.
    private val v2Actions = ActionClass.entries.filterNot { it == ActionClass.MEDIA_SAVE }
    private val blocked = v2Actions.associateWith { Decision.BLOCKED }
    private val ceiling = v2Actions.associateWith { action ->
        mostRestrictiveFirst.last { accepts(action, it) }
    }
    private val readOnlyCeiling = ceiling + passkeyActions.associateWith { Decision.BLOCKED }
    private val summary = "Synthetic step".toByteArray()

    fun run() {
        check(mostRestrictiveFirst == Decision.entries)
        check(fixedActions == ActionClass.entries.filter { it.permanentlyBlocked }.toSet())
        check(passkeyActions == ActionClass.entries.filter { it.requiresPasskey }.toSet())
        check(origins.keys == SiteGroup.entries.toSet())
        bundledDecisionTable()
        configurationDecisionTable()
        scopedDecisionTable()
        overrideOnlyTightens()
    }

    private fun bundledDecisionTable() {
        val defaults = RuleDefaults.bundled()
        val engine = RuleEngine(defaults, passkeyEnabled = true)
        val classDefaults = blocked + passkeyActions.associateWith { Decision.PASSKEY } + mapOf(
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
            SiteGroup.GENERAL to ceiling,
            SiteGroup.REFERENCE to readOnly,
            SiteGroup.TRANSACTION to blocked + mapOf(
                ActionClass.NAVIGATE to Decision.ASK_EVERY_TIME,
                ActionClass.READ to Decision.ASK_EVERY_TIME,
                ActionClass.ORDER to Decision.PASSKEY,
                ActionClass.SECRET_FILL_CODE to Decision.PASSKEY,
                ActionClass.SECRET_FILL_PASSWORD to Decision.PASSKEY,
            ),
        )
        val presets = mapOf(Preset.STANDARD to ceiling, Preset.READ_ONLY to readOnly)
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
                    val combined = strictest(baseline, groupDecision, presetDecision)
                    check(engine.decision(request) == combined) {
                        "Bundled policy for $action in $group with $preset"
                    }
                    for (scope in RuleScope.entries) {
                        for (decision in mostRestrictiveFirst) {
                            val rule = request.rule(scope, decision)
                            val expected = withOverrides(action, combined, decision, null)
                            val actual = when (scope) {
                                RuleScope.SITE -> engine.decision(request, siteRule = rule)
                                RuleScope.SESSION -> engine.decision(request, sessionRule = rule)
                            }
                            check(actual == expected) { "$action in $group with $preset and $scope=$decision" }
                        }
                    }
                }
            }
        }
    }

    private fun configurationDecisionTable() {
        for (action in v2Actions) {
            for (decision in mostRestrictiveFirst) {
                val request = fixture.copy(action = action)
                val table = ceiling + (action to decision)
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
                    val presetTable = if (preset == Preset.READ_ONLY) readOnlyCeiling + (action to decision) else table
                    checkConfiguration(
                        "preset $preset", request.copy(preset = preset), decision,
                        policyYaml(presets = mapOf(preset to presetTable)),
                        readOnly = preset == Preset.READ_ONLY,
                    )
                }
            }
        }
    }

    private fun checkConfiguration(
        scope: String, request: RuleRequest, decision: Decision, yaml: String, readOnly: Boolean = false,
    ) {
        val result = runCatching { RuleDefaults.parse(yaml) }
        val row = "$scope row for ${request.action} and $decision"
        if (!accepts(request.action, decision) || (readOnly && request.action in passkeyActions && decision != Decision.BLOCKED)) {
            check(result.exceptionOrNull() is IllegalArgumentException) { "$row must be rejected" }
        } else {
            val engine = RuleEngine(result.getOrThrow(), passkeyEnabled = true)
            check(engine.decision(request) == decision) { "$row must return $decision" }
        }
    }

    private fun scopedDecisionTable() {
        val engine = RuleEngine(RuleDefaults.parse(policyYaml()), passkeyEnabled = true)
        for (action in v2Actions) {
            val request = fixture.copy(action = action)
            for (decision in mostRestrictiveFirst) {
                val expected = withOverrides(action, ceiling.getValue(action), decision, null)
                val site = request.rule(RuleScope.SITE, decision)
                val session = request.rule(RuleScope.SESSION, decision)
                check(engine.decision(request, siteRule = site) == expected) {
                    "Site rule for $action and $decision must return $expected"
                }
                check(engine.decision(request, sessionRule = session) == expected) {
                    "Session rule for $action and $decision must return $expected"
                }
            }
        }
    }

    private fun overrideOnlyTightens() {
        val optionalDecisions = listOf(null) + mostRestrictiveFirst
        for (action in v2Actions) {
            val request = fixture.copy(action = action)
            val baselines = mostRestrictiveFirst.filter { accepts(action, it) }
            for (baseline in baselines) {
                val defaults = RuleDefaults.parse(policyYaml(classes = ceiling + (action to baseline)))
                val engine = RuleEngine(defaults, passkeyEnabled = true)
                val withoutOverrides = engine.decision(request)
                check(withoutOverrides == baseline) { "Unmodified $action baseline must return $baseline" }
                for (site in optionalDecisions) {
                    val siteRule = site?.let { request.rule(RuleScope.SITE, it) }
                    val siteOnly = engine.decision(request, siteRule = siteRule)
                    for (session in optionalDecisions) {
                        val sessionRule = session?.let { request.rule(RuleScope.SESSION, it) }
                        val sessionOnly = engine.decision(request, sessionRule = sessionRule)
                        val merged = engine.decision(request, siteRule, sessionRule)
                        val row = "$action with baseline $baseline, site $site and session $session"
                        check(merged == withOverrides(action, baseline, site, session)) { "Unexpected result for $row" }
                        check(strictest(merged, withoutOverrides, siteOnly, sessionOnly) == merged) {
                            "Adding an override must only tighten the policy for $row"
                        }
                    }
                }
            }
        }
    }

    private fun strictest(vararg decisions: Decision?): Decision = mostRestrictiveFirst.first { it in decisions }

    private fun accepts(action: ActionClass, decision: Decision): Boolean = when (action) {
        in fixedActions -> decision == Decision.BLOCKED
        in passkeyActions -> decision in listOf(Decision.BLOCKED, Decision.PASSKEY)
        else -> true
    }

    private fun withOverrides(action: ActionClass, baseline: Decision, site: Decision?, session: Decision?): Decision =
        if ((site != null && !accepts(action, site)) || (session != null && !accepts(action, session))) Decision.BLOCKED
        else strictest(baseline, site, session)

    private fun RuleEngine.decision(request: RuleRequest, siteRule: ScopedRule? = null, sessionRule: ScopedRule? = null) =
        evaluateStep(request, summary, siteRule, sessionRule).decision

    private fun RuleRequest.rule(scope: RuleScope, decision: Decision) = ScopedRule(
        ownerId, origin, action, scope, if (scope == RuleScope.SESSION) sessionId else null, decision,
    )

    private fun policyYaml(
        classes: Map<ActionClass, Decision> = ceiling,
        groups: Map<SiteGroup, Map<ActionClass, Decision>> = emptyMap(),
        presets: Map<Preset, Map<ActionClass, Decision>> = emptyMap(),
    ): String = buildString {
        appendLine("version: 2")
        appendLine("classDefaults:")
        appendTable(classes, "  ")
        appendLine("groups:")
        for (group in SiteGroup.entries) {
            appendLine("  ${group.wireName}:")
            appendTable(groups[group] ?: ceiling, "    ")
        }
        appendLine("presets:")
        for (preset in Preset.entries) {
            appendLine("  ${preset.wireName}:")
            appendTable(presets[preset] ?: if (preset == Preset.READ_ONLY) readOnlyCeiling else ceiling, "    ")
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
