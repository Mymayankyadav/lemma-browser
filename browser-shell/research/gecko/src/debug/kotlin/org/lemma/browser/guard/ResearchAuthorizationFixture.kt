// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.guard

import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Messenger
import org.lemma.browser.lookups.*
import org.lemma.browser.rules.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/** Exercise the real client and authorization Binder while holding service/guard startup. */
object ResearchAuthorizationFixture {
    @JvmStatic fun checkRecipeTemplates() {
        // Android's ICU regex parser must initialize the real B20 recipe class and retain its
        // bounded query placeholders. The desktop JVM accepts an unescaped literal end brace.
        val recipe = SiteRecipe("reference-search", "ai:public", SITE, "$SITE/search?q={topic}",
            mapOf("topic" to RecipeArgument(24, Regex("[a-z ]+"))), RecipeExtraction(publicReadability = true))
        check(recipe.resolve(mapOf("topic" to "annual report")) == "$SITE/search?q=annual%20report")
        check(runCatching { recipe.resolve(mapOf("topic" to "a".repeat(25))) }.isFailure)
        check(runCatching { recipe.resolve(mapOf("topic" to "report&write=true")) }.isFailure)
        check(runCatching { recipe.resolve(mapOf("other" to "report")) }.isFailure)
    }

    @JvmStatic fun run(context: Context, instrumentation: Instrumentation) {
        check(Looper.myLooper() != Looper.getMainLooper())
        val approved = AtomicBoolean(true)
        val defaults = RuleDefaults.bundled()
        val recipe = SiteRecipe("reference", "ai:public", SITE, URL,
            extraction = RecipeExtraction(publicReadability = true))
        val routes = PublicResearchReadRoutes(listOf(recipe)) { PublicResearchRecipeCall(recipe.id) }
        val access = PublicResearchAccess(RuleEngine(defaults), routes) { origin, action ->
            PublicResearchRuleInputs(RuleRequest("fixture-owner", "fixture-phone", "fixture-research",
                defaults.revision, origin, action, Preset.READ_ONLY), approvedInSetup = approved.get())
        }
        val messages = LinkedBlockingQueue<Bundle>()
        val service = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (message.what == DocumentProtocol.READ) messages.add(Bundle(message.data))
            true
        })
        fun request(held: HeldContext) = ResearchDocuments(held,
            AuditDestination("b38-authorization-fixture", NetworkAudit { })).read(URL, null, 1_000,
            PublicResearchReadPermit(URL, access))
        fun connect(held: HeldContext) {
            val connection = held.connection.await("research service binding")
            instrumentation.runOnMainSync {
                connection.onServiceConnected(ComponentName(context, ResearchDocumentService::class.java), service.binder)
            }
        }

        // Revoke after bindService accepted the request, before onServiceConnected can send READ.
        val connecting = HeldContext(context)
        val first = request(connecting)
        connecting.connection.await("initial research service binding")
        approved.set(false)
        connect(connecting)
        connecting.released.await("revoked research binding release")
        instrumentation.waitForIdleSync()
        check(first.isCompletedExceptionally && messages.isEmpty()) { "A revoked binding sent READ" }

        // Revoke after READ was sent while Gecko/guard startup is pending. Its actual Binder gate
        // must refuse the later navigation, and cancellation must permanently close that gate.
        approved.set(true)
        val starting = HeldContext(context)
        val second = request(starting)
        try {
            connect(starting)
            val data = checkNotNull(messages.poll(5, TimeUnit.SECONDS)) { "Authorized binding did not send READ" }
            val authorization = checkNotNull(data.getBinder("authorization"))
            fun allowed(): Boolean {
                val answer = CompletableFuture<Boolean>()
                // GeckoResult delivers listeners on the Looper that created it.
                instrumentation.runOnMainSync {
                    GuardChannel.call(authorization, GuardChannel.EVALUATE,
                        Bundle().apply { putString("document", URL) }).accept({
                        answer.complete(it?.getBoolean("allowed") == true)
                    }, answer::completeExceptionally)
                }
                return answer.await("research authorization reply")
            }
            check(allowed()) { "Current approval was not available at navigation" }
            approved.set(false)
            check(!allowed()) { "Guard startup retained a revoked approval" }
            second.cancel(false)
            approved.set(true)
            check(!allowed()) { "Cancelled request regained authorization" }
        } finally {
            second.cancel(false)
            starting.released.await("cancelled research binding release")
        }
    }

    private fun <T> CompletableFuture<T>.await(stage: String): T = try {
        get(5, TimeUnit.SECONDS)
    } catch (error: TimeoutException) {
        throw AssertionError("Timed out waiting for $stage", error)
    }

    private class HeldContext(context: Context) : ContextWrapper(context.applicationContext) {
        val connection = CompletableFuture<ServiceConnection>()
        val released = CompletableFuture<Unit>()
        override fun getApplicationContext(): Context = this
        override fun bindService(intent: Intent, candidate: ServiceConnection, flags: Int): Boolean =
            if (intent.component?.className == ResearchDocumentService::class.java.name) {
                connection.complete(candidate)
                true
            } else super.bindService(intent, candidate, flags)

        override fun unbindService(candidate: ServiceConnection) {
            if (candidate === connection.getNow(null)) released.complete(Unit) else super.unbindService(candidate)
        }
    }

    private const val SITE = "https://reference.fixture.invalid"
    private const val URL = "$SITE/article"
}
