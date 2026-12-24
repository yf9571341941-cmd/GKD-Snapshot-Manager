package com.yf.gkdmanager

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser

internal data class StagedRule(
    val id: String,
    val appId: String,
    val appName: String,
    val groupName: String,
    val mode: String,
    val activityId: String,
    val rule: JsonObject
)

internal object StagingStore {
    private const val PREFS = "snapshot_rule_staging"
    private const val KEY_RULES = "rules"
    private val gson = Gson()

    fun load(context: Context): List<StagedRule> = runCatching {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_RULES, "[]") ?: "[]"
        JsonParser.parseString(raw).asJsonArray.mapNotNull { element ->
            runCatching {
                val obj = element.asJsonObject
                StagedRule(
                    id = obj.get("id").asString,
                    appId = obj.get("appId").asString,
                    appName = obj.get("appName").asString,
                    groupName = obj.get("groupName").asString,
                    mode = obj.get("mode").asString,
                    activityId = obj.get("activityId").asString,
                    rule = obj.getAsJsonObject("rule").deepCopy()
                )
            }.getOrNull()
        }
    }.getOrDefault(emptyList())

    fun save(context: Context, rules: List<StagedRule>) {
        val array = com.google.gson.JsonArray()
        rules.forEach { item ->
            array.add(JsonObject().apply {
                addProperty("id", item.id)
                addProperty("appId", item.appId)
                addProperty("appName", item.appName)
                addProperty("groupName", item.groupName)
                addProperty("mode", item.mode)
                addProperty("activityId", item.activityId)
                add("rule", item.rule.deepCopy())
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_RULES, gson.toJson(array)).apply()
    }
}
