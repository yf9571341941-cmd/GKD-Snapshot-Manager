package com.yf.gkdmanager

import com.google.gson.JsonParser

object SubscriptionRuleValidator {
    fun validate(content: String) {
        val root = JsonParser.parseString(content).asJsonObject
        val apps = root.getAsJsonArray("apps") ?: error("订阅缺少 apps 数组")
        val appIds = mutableSetOf<String>()
        apps.forEach { ae ->
            val app = ae.asJsonObject
            val id = app.get("id")?.asString.orEmpty()
            require(id.isNotBlank() && appIds.add(id)) { "应用 id 缺失或重复：$id" }
            val groups = app.getAsJsonArray("groups") ?: error("应用 $id 缺少 groups")
            val groupNames = mutableSetOf<String>()
            groups.forEach { ge ->
                val group = ge.asJsonObject
                val name = group.get("name")?.asString.orEmpty()
                require(name.isNotBlank() && groupNames.add(name)) { "规则组名称缺失或重复：$name" }
                val rules = group.getAsJsonArray("rules") ?: error("规则组 $name 缺少 rules")
                val keys = mutableSetOf<Int>()
                rules.forEach { re ->
                    val rule = re.asJsonObject
                    val key = rule.get("key")?.asInt ?: error("规则组 $name 存在非数字或缺失 key")
                    require(keys.add(key)) { "规则组 $name 存在重复 key=$key" }
                    require(!rule.get("matches")?.asString.isNullOrBlank()) { "规则组 $name 的规则 $key 缺少 matches" }
                    val actionElement = rule.get("action")
                    require(actionElement == null || (actionElement.isJsonPrimitive && actionElement.asJsonPrimitive.isString && actionElement.asString.isNotBlank())) { "规则组 $name 的规则 $key action 类型错误" }
                    if (actionElement?.asString == "clickCenter" && rule.has("position")) {
                        val pos = rule.getAsJsonObject("position")
                        require(pos.has("x") && pos.has("y")) { "规则组 $name 的坐标规则缺少 position.x/y" }
                    }
                }
            }
        }
    }
}