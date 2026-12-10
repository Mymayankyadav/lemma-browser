// SPDX-License-Identifier: MPL-2.0
package org.lemma.browser.lookups

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.lemma.browser.guard.AuditDestination
import org.lemma.browser.guard.GuardedDocuments

/** Host entry point. Register only trusted recipe definitions for the authorized lookup grant. */
class RecipeRuntime(context: Context, recipes: Collection<SiteRecipe>, audit: AuditDestination) {
    private val definitions = recipes.associateBy { it.id }
    private val reader = GuardedDocuments(context, audit)
    private val rate = RateBudget(AndroidRateStore(context.applicationContext))

    init {
        require(definitions.size == recipes.size)
        require(definitions.values.groupBy(SiteRecipe::origin).values.all { site ->
            site.map(SiteRecipe::rate).distinct().size == 1
        }) { "Recipes for a site must use the same rate budget" }
    }

    fun session(recipeId: String): RecipeSession {
        val recipe = requireNotNull(definitions[recipeId]) { "Unknown lookup recipe" }
        return RecipeSession(recipe, RecipeReader { profile, document, extraction ->
            val source = reader.read(profile, document, extraction.parameters())
            val page = source.thenApply { it.page(extraction) }
            page.whenComplete { _, _ -> if (page.isCancelled) source.cancel(false) }
            page
        }, rate)
    }

    private fun RecipeExtraction.parameters() = JSONObject()
        .put("publicReadability", publicReadability)
        .put("readySelector", readySelector)
        .put("timeoutMs", waitMs)
        .put("rowSelector", rowSelector)
        .put("maxRows", maxRows)
        .put("fields", JSONArray(fields.map { field ->
            JSONObject().put("name", field.name).put("selector", field.selector)
                .put("kind", if (field.kind == FieldKind.LINK) "link" else "text").put("maxLength", field.maxLength)
        }))

    private fun JSONObject.page(plan: RecipeExtraction): PageExtraction {
        if (plan.publicReadability) return PageExtraction(emptyList(), opt("publicText") as? String)
        val rows = getJSONArray("rows")
        return PageExtraction((0 until minOf(rows.length(), plan.maxRows)).map { index ->
            val row = rows.getJSONObject(index)
            plan.fields.mapNotNull { field -> (row.opt(field.name) as? String)?.let { field.name to it } }.toMap()
        }, null)
    }
}

internal class AndroidRateStore(context: Context) : RateStore {
    private val legacy = context.getSharedPreferences("lemma.recipe-rates", Context.MODE_PRIVATE)
    private val database = object : SQLiteOpenHelper(
        context.applicationContext, File(context.noBackupFilesDir, "lemma-recipe-rates.sqlite").absolutePath, null, 1,
    ) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE IF NOT EXISTS recipe_rates (origin TEXT PRIMARY KEY, day INTEGER NOT NULL, " +
                "count INTEGER NOT NULL, last INTEGER NOT NULL)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    override fun read(key: String): RateRecord? {
        database.readableDatabase.rawQuery("SELECT day, count, last FROM recipe_rates WHERE origin = ?", arrayOf(key)).use {
            if (it.moveToFirst()) return RateRecord(it.getLong(0), it.getInt(1), it.getLong(2))
        }
        // The first reservation imports the old allowance inside the same writer
        // transaction. Keep the preferences intact; later callers read SQLite.
        return legacy.getString(key, null)?.let { raw ->
            val (day, count, last) = raw.split(',')
            RateRecord(day.toLong(), count.toInt(), last.toLong())
        }
    }

    override fun write(key: String, value: RateRecord) {
        database.writableDatabase.execSQL("INSERT OR REPLACE INTO recipe_rates (origin, day, count, last) VALUES (?, ?, ?, ?)",
            arrayOf(key, value.day, value.count, value.last))
    }

    override fun <T> transaction(block: () -> T): T {
        // SQLite serializes the read/check/write across every authorized app
        // process. A process-local lock or cached SharedPreferences cannot do so.
        val db = database.writableDatabase
        db.beginTransaction()
        return try {
            block().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }
}
