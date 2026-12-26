package com.yf.gkdmanager

import android.util.Base64
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.gson.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.TimeUnit

private const val RM_API = "https://api.github.com/repos/yf9571341941-cmd/Personal-GKD-only-YF/contents/management/exclusions.json"
private const val RM_NAME_API = "https://api.github.com/repos/yf9571341941-cmd/Personal-GKD-only-YF/contents/management/group-name-overrides.json"
private const val RM_MERGE_API = "https://api.github.com/repos/yf9571341941-cmd/Personal-GKD-only-YF/contents/management/merge-operations.json"
private const val RM_DIST = "https://raw.githubusercontent.com/yf9571341941-cmd/Personal-GKD-only-YF/main/dist/gkd.json5"
private val rmHttp = OkHttpClient.Builder().connectTimeout(25, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()
private data class RMRule(val group: String, val displayGroup: String, val matches: String, val key: String, val fingerprint: String, val raw: JsonObject)
private data class RMGroup(val name: String, val originalName: String, val count: Int, val raw: JsonObject)
private data class RMExcludedGroup(val appId: String, val groupName: String)
private data class RMExcludedRule(val appId: String, val groupName: String, val fingerprint: String)
private data class RMRuleMergeCandidate(val groupName: String, val rules: List<RMRule>, val assessment: RMMergeAssessment)
private data class RMGroupCleanupCandidate(val groups: List<RMGroup>, val reason: String, val assessment: RMMergeAssessment)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RuleManagementScreen(token: String, onTokenChange: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val hapticFeedback = LocalHapticFeedback.current
    fun tapFeedback() { hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    // 避免每次输入都因父级 token 更新而重建输入状态，导致光标跳动和退格异常。
    var secret by remember { mutableStateOf(token) }
    var source by remember { mutableStateOf<String?>(null) }
    var configText by remember { mutableStateOf("{\"excludedApps\":[],\"excludedGroups\":[],\"excludedRules\":[]}") }
    var configSha by remember { mutableStateOf<String?>(null) }
    var nameOverridesText by remember { mutableStateOf("{\"overrides\":[]}") }
    var nameOverridesSha by remember { mutableStateOf<String?>(null) }
    var mergeOpsText by remember { mutableStateOf("{\"ruleMerges\":[],\"groupMerges\":[],\"selectorRepairs\":[]}") }
    var mergeOpsSha by remember { mutableStateOf<String?>(null) }
    var selectedGroupIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var groupMergeTarget by remember { mutableStateOf("") }
    var undoMergeConfirm by remember { mutableStateOf(false) }
    var groupMergePending by remember { mutableStateOf<List<RMGroup>>(emptyList()) }
    var mergeAssessment by remember { mutableStateOf<RMMergeAssessment?>(null) }
    var mergeKind by remember { mutableStateOf("") }
    var pendingMergeJson by remember { mutableStateOf<String?>(null) }
    var renameGroup by remember { mutableStateOf<RMGroup?>(null) }
    var renameText by remember { mutableStateOf("") }
    var appList by remember { mutableStateOf<List<Pair<String,String>>>(emptyList()) }
    var excludedApps by remember { mutableStateOf<List<Pair<String,String>>>(emptyList()) }
    var excludedGroups by remember { mutableStateOf<List<RMExcludedGroup>>(emptyList()) }
    var excludedRules by remember { mutableStateOf<List<RMExcludedRule>>(emptyList()) }
    var groups by remember { mutableStateOf<List<RMGroup>>(emptyList()) }
    var appId by remember { mutableStateOf("") }
    var rules by remember { mutableStateOf<List<RMRule>>(emptyList()) }
    var expanded by remember { mutableStateOf(false) }
    var appSearch by remember { mutableStateOf("") }
    var groupSearch by remember { mutableStateOf("") }
    var groupDisplayLimit by remember { mutableStateOf(40) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("读取完整主订阅后，可按应用管理规则。") }
    var confirmRule by remember { mutableStateOf<RMRule?>(null) }
    var confirmApp by remember { mutableStateOf(false) }
    var confirmGroup by remember { mutableStateOf<String?>(null) }
    var expandedGroup by remember { mutableStateOf<String?>(null) }
    var selectedRuleIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var mergeCandidates by remember { mutableStateOf<List<RMRuleMergeCandidate>>(emptyList()) }
    var mergeScanDone by remember { mutableStateOf(false) }
    var groupCleanupCandidates by remember { mutableStateOf<List<RMGroupCleanupCandidate>>(emptyList()) }
    var groupCleanupScanDone by remember { mutableStateOf(false) }
    var duplicateRuleGroups by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var emptyGroupNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var pending by remember { mutableStateOf<String?>(null) }
    // 与永久删除操作一起提交的改名配置清理内容；普通排除/恢复不触碰改名记录。
    var pendingNameOverrides by remember { mutableStateOf<String?>(null) }
    var pendingMergeOperations by remember { mutableStateOf<String?>(null) }
    var pendingInfo by remember { mutableStateOf("") }
    var buildProgress by remember { mutableStateOf<SubscriptionBuildProgress?>(null) }
    var healthReport by remember { mutableStateOf<RuleHealthReport?>(null) }
    var healthAllApps by remember { mutableStateOf(true) }
    var pendingHealthRepair by remember { mutableStateOf<String?>(null) }
    var healthRepairSummary by remember { mutableStateOf("") }

    fun refresh(text: String, config: String, id: String, nameConfig: String = nameOverridesText) {
        val root = JsonParser.parseString(text).asJsonObject
        val cfg = JSONObject(config)
        val hiddenGroups = cfg.optJSONArray("excludedGroups") ?: JSONArray()
        val hiddenRules = cfg.optJSONArray("excludedRules") ?: JSONArray()
        val deletedApps = cfg.optJSONArray("deletedApps") ?: JSONArray()
        val deletedGroups = cfg.optJSONArray("deletedGroups") ?: JSONArray()
        val deletedRules = cfg.optJSONArray("deletedRules") ?: JSONArray()
        val overrideArray = JSONObject(nameConfig).optJSONArray("overrides") ?: JSONArray()
        val reverseNames = mutableMapOf<String, String>()
        for (i in 0 until overrideArray.length()) {
            val item = overrideArray.optJSONObject(i) ?: continue
            if (item.optString("appId") == id) {
                val original = item.optString("originalName")
                val renamed = item.optString("newName")
                if (original.isNotBlank() && renamed.isNotBlank()) reverseNames[renamed] = original
            }
        }
        val app = root.getAsJsonArray("apps")?.firstOrNull { it.asJsonObject.get("id")?.asString == id }?.asJsonObject
        val visibleGroups = mutableListOf<RMGroup>()
        rules = buildList {
            (app?.getAsJsonArray("groups") ?: JsonArray()).forEach { ge ->
                val group = ge.asJsonObject
                val sourceGroupName = group.get("name")?.asString ?: "未命名规则组"
                val originalGroupName = reverseNames[sourceGroupName] ?: sourceGroupName
                val groupName = (0 until overrideArray.length()).asSequence()
                    .mapNotNull { overrideArray.optJSONObject(it) }
                    .firstOrNull { it.optString("appId") == id && it.optString("originalName") == originalGroupName }
                    ?.optString("newName")?.takeIf { it.isNotBlank() } ?: sourceGroupName
                val groupHidden = (0 until hiddenGroups.length()).any { i ->
                    val x = hiddenGroups.optJSONObject(i)
                    x?.optString("appId") == id && x.optString("groupName") == originalGroupName
                }
                val groupDeleted = (0 until deletedGroups.length()).any { i ->
                    val x = deletedGroups.optJSONObject(i)
                    x?.optString("appId") == id && x.optString("groupName") == originalGroupName
                }
                if (groupHidden || groupDeleted) return@forEach
                val visibleRules = group.getAsJsonArray("rules") ?: JsonArray()
                visibleGroups += RMGroup(groupName, originalGroupName, visibleRules.size(), group.deepCopy())
                visibleRules.forEach { re ->
                    val fp = rmFingerprint(re)
                    val hidden = (0 until hiddenRules.length()).any { i ->
                        val x = hiddenRules.optJSONObject(i)
                        x?.optString("appId") == id && x.optString("groupName") == originalGroupName && x.optString("fingerprint") == fp
                    }
                    val deleted = (0 until deletedRules.length()).any { i ->
                        val x = deletedRules.optJSONObject(i)
                        x?.optString("appId") == id && x.optString("groupName") == originalGroupName && x.optString("fingerprint") == fp
                    }
                    if (!hidden && !deleted) {
                        val rule = re.asJsonObject
                        val matches = rule.get("matches")?.let { if (it.isJsonPrimitive) it.asString else it.toString() }
                            ?: rule.get("anyMatches")?.toString() ?: "(无 matches)"
                        add(RMRule(originalGroupName, groupName, matches, rule.get("key")?.toString() ?: "—", fp, rule.deepCopy()))
                    }
                }
            }
        }
        groups = visibleGroups
    }

    fun refreshAppLists(text: String, config: String) {
        val root = JsonParser.parseString(text).asJsonObject
        val cfg = JSONObject(config)
        val hiddenApps = cfg.optJSONArray("excludedApps") ?: JSONArray()
        val deletedApps = cfg.optJSONArray("deletedApps") ?: JSONArray()
        val excludedIds = (0 until hiddenApps.length()).map { hiddenApps.optString(it) }.filter { it.isNotBlank() }.toSet()
        val hiddenIds = (excludedIds + (0 until deletedApps.length()).map { deletedApps.optString(it) })
            .filter { it.isNotBlank() }.toSet()
        val allApps = (root.getAsJsonArray("apps") ?: JsonArray()).mapNotNull { e ->
            runCatching {
                val a = e.asJsonObject
                val id = a.get("id").asString
                val name = a.get("name")?.asString?.takeIf { it.isNotBlank() } ?: id
                name to id
            }.getOrNull()
        }
        excludedApps = allApps.filter { it.second in excludedIds }.sortedBy { it.first.lowercase() }
        appList = allApps.filterNot { it.second in hiddenIds }.sortedBy { it.first.lowercase() }
        excludedGroups = (cfg.optJSONArray("excludedGroups") ?: JSONArray()).let { a ->
            (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { RMExcludedGroup(it.optString("appId"), it.optString("groupName")) } }
        }
        excludedRules = (cfg.optJSONArray("excludedRules") ?: JSONArray()).let { a ->
            (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { RMExcludedRule(it.optString("appId"), it.optString("groupName"), it.optString("fingerprint")) } }
        }
    }

    fun prepareRestore(appIdToRestore: String? = null) {
        try {
            val cfg = JSONObject(configText)
            val old = cfg.optJSONArray("excludedApps") ?: JSONArray()
            val restoreIds = if (appIdToRestore == null) excludedApps.map { it.second }.toSet()
                else setOf(appIdToRestore)
            if (restoreIds.isEmpty()) { error = "没有需要恢复的订阅"; return }
            val kept = JSONArray()
            for (i in 0 until old.length()) {
                val id = old.optString(i)
                if (id !in restoreIds) kept.put(id)
            }
            cfg.put("excludedApps", kept)
            val restoredNames = excludedApps.filter { it.second in restoreIds }.map { it.first }
            pendingInfo = if (appIdToRestore == null) {
                "全部恢复 ${restoredNames.size} 个订阅：${restoredNames.joinToString("、")}"
            } else {
                "恢复订阅：${restoredNames.firstOrNull() ?: appIdToRestore}（${appIdToRestore}）"
            }
            pending = cfg.toString(2) + "\n"
        } catch (t: Throwable) { error = t.message ?: "无法生成恢复预览" }
    }

    fun prepareRestoreGroup(app: String, group: String) {
        try {
            val cfg = JSONObject(configText)
            val old = cfg.optJSONArray("excludedGroups") ?: JSONArray()
            val kept = JSONArray()
            for (i in 0 until old.length()) {
                val x = old.optJSONObject(i) ?: continue
                if (!(x.optString("appId") == app && x.optString("groupName") == group)) kept.put(x)
            }
            if (kept.length() == old.length()) { error = "没有找到该排除规则组"; return }
            cfg.put("excludedGroups", kept)
            pendingInfo = "恢复规则组：$group（$app）"
            pending = cfg.toString(2) + "\n"
        } catch (t: Throwable) { error = t.message ?: "无法生成恢复预览" }
    }

    fun prepareRestoreRule(item: RMExcludedRule) {
        try {
            val cfg = JSONObject(configText)
            val old = cfg.optJSONArray("excludedRules") ?: JSONArray()
            val kept = JSONArray()
            for (i in 0 until old.length()) {
                val x = old.optJSONObject(i) ?: continue
                if (!(x.optString("appId") == item.appId && x.optString("groupName") == item.groupName &&
                    x.optString("fingerprint") == item.fingerprint)) kept.put(x)
            }
            if (kept.length() == old.length()) { error = "没有找到该排除规则"; return }
            cfg.put("excludedRules", kept)
            pendingInfo = "恢复单条规则：${item.groupName}（${item.appId}，${item.fingerprint.take(12)}）"
            pending = cfg.toString(2) + "\n"
        } catch (t: Throwable) { error = t.message ?: "无法生成恢复预览" }
    }

    fun prepareRestoreAllExclusions() {
        try {
            val cfg = JSONObject(configText)
            val count = (cfg.optJSONArray("excludedApps")?.length() ?: 0) +
                (cfg.optJSONArray("excludedGroups")?.length() ?: 0) +
                (cfg.optJSONArray("excludedRules")?.length() ?: 0)
            if (count == 0) { error = "没有可恢复的排除项"; return }
            cfg.put("excludedApps", JSONArray())
            cfg.put("excludedGroups", JSONArray())
            cfg.put("excludedRules", JSONArray())
            pendingInfo = "恢复全部排除项（应用、规则组、单条规则共 $count 项）；永久删除记录保持不变"
            pending = cfg.toString(2) + "\n"
        } catch (t: Throwable) { error = t.message ?: "无法生成恢复预览" }
    }

    fun prepareChangeGroup(groupName: String, permanent: Boolean) {
        try {
            if (permanent) {
                val docs = RuleManagementIntegrity.cleanup(
                    configText, nameOverridesText, mergeOpsText, appId, groupName
                )
                pending = docs.exclusions + "\n"
                pendingNameOverrides = if (JsonParser.parseString(docs.nameOverrides).toString() !=
                    JsonParser.parseString(nameOverridesText).toString()) docs.nameOverrides + "\n" else null
                pendingMergeOperations = if (JsonParser.parseString(docs.mergeOperations).toString() !=
                    JsonParser.parseString(mergeOpsText).toString()) docs.mergeOperations + "\n" else null
                pendingInfo = "永久删除规则组：$groupName（$appId）；同步清理改名、合并和选择器修复引用，共清理 ${docs.removedReferences} 条关联记录。"
            } else {
                val cfg = JSONObject(configText)
                val a = cfg.optJSONArray("excludedGroups") ?: JSONArray()
                val exists = (0 until a.length()).any { i ->
                    val x = a.optJSONObject(i)
                    x?.optString("appId") == appId && x.optString("groupName") == groupName
                }
                if (!exists) a.put(JSONObject().put("appId", appId).put("groupName", groupName))
                cfg.put("excludedGroups", a)
                pending = cfg.toString(2) + "\n"
                pendingNameOverrides = null
                pendingMergeOperations = null
                pendingInfo = "排除规则组：$groupName（$appId）；保留改名和合并记录，之后可以恢复。"
            }
        } catch (t: Throwable) { error = t.message ?: "无法生成规则组变更预览" }
    }

    fun load() {
        if (secret.isBlank()) { error = "请填写 GitHub Token"; return }
        busy = true; error = null
        scope.launch {
            try {
                val dist = withContext(Dispatchers.IO) { RMApi.readDist() }
                val cfg = withContext(Dispatchers.IO) { RMApi.readConfig(secret.trim()) }
                val names = withContext(Dispatchers.IO) { RMApi.readNameConfig(secret.trim()) }
                val merges = withContext(Dispatchers.IO) { RMApi.readMergeConfig(secret.trim()) }
                val root = JsonParser.parseString(dist).asJsonObject
                source = dist; configText = cfg.first; configSha = cfg.second
                nameOverridesText = names.first; nameOverridesSha = names.second
                mergeOpsText = merges.first; mergeOpsSha = merges.second
                refreshAppLists(dist, configText)
                if (appId !in appList.map { it.second }) appId = appList.firstOrNull()?.second.orEmpty()
                if (appId.isNotBlank()) refresh(dist, configText, appId, nameOverridesText) else rules = emptyList()
                onTokenChange(secret)
                status = "已读取完整主订阅：${appList.size} 个可管理应用。当前应用 ${rules.size} 条规则。"
            } catch (t: Throwable) { error = t.message ?: "读取完整主订阅失败" }
            finally { busy = false }
        }
    }


    fun runHealthCheck(allApps: Boolean) {
        val text = source ?: run { error = "请先读取完整主订阅"; return }
        try {
            val report = RuleHealthChecker.inspect(text, if (allApps) null else appId)
            healthReport = report
            healthAllApps = allApps
            status = (if (allApps) "全部应用体检完成" else "当前应用体检完成") +
                "：检查 ${report.rulesChecked} 条规则，发现 ${report.issues.size} 项问题；${report.repairable} 项可安全修复。"
        } catch (t: Throwable) {
            error = t.message ?: "规则体检失败"
        }
    }

    fun prepareHealthRepairs() {
        val issues = healthReport?.issues?.filter {
            it.repairable && !it.appId.isNullOrBlank() && !it.groupName.isNullOrBlank() &&
                !it.fingerprint.isNullOrBlank() && !it.repairedFingerprint.isNullOrBlank()
        }.orEmpty().distinctBy { listOf(it.appId, it.groupName, it.fingerprint) }
        if (issues.isEmpty()) { error = "当前体检报告没有可自动修复的已知问题"; return }
        try {
            val cfg = JSONObject(mergeOpsText)
            val operations = cfg.optJSONArray("selectorRepairs") ?: JSONArray()
            val overrides = JSONObject(nameOverridesText).optJSONArray("overrides") ?: JSONArray()
            fun sourceGroupName(issue: RuleHealthIssue): String {
                for (i in 0 until overrides.length()) {
                    val item = overrides.optJSONObject(i) ?: continue
                    if (item.optString("appId") == issue.appId && item.optString("newName") == issue.groupName) {
                        return item.optString("originalName", issue.groupName.orEmpty())
                    }
                }
                return issue.groupName.orEmpty()
            }
            var added = 0
            issues.forEach { issue ->
                val originalGroupName = sourceGroupName(issue)
                val exists = (0 until operations.length()).any { i ->
                    val old = operations.optJSONObject(i)
                    old?.optString("appId") == issue.appId &&
                        old.optString("groupName") == originalGroupName &&
                        old.optString("sourceFingerprint") == issue.fingerprint
                }
                if (!exists) {
                    operations.put(JSONObject()
                        .put("appId", issue.appId)
                        .put("groupName", originalGroupName)
                        .put("sourceFingerprint", issue.fingerprint)
                        .put("repairedFingerprint", issue.repairedFingerprint)
                        .put("createdAt", Instant.now().toString()))
                    added++
                }
            }
            cfg.put("selectorRepairs", operations)
            pendingHealthRepair = cfg.toString(2) + "\n"
            healthRepairSummary = "将修复 ${issues.size} 条规则中的已知非法 bounds 选择器；新增修复记录 ${added} 条。提交前会按应用、规则组和规则指纹重新核对，源规则变化或无法唯一定位时构建会停止，不会改错规则。"
        } catch (t: Throwable) {
            error = t.message ?: "无法生成修复预览"
        }
    }

    fun prepareChange(rule: RMRule?, permanent: Boolean) {
        try {
            if (permanent) {
                val docs = if (rule == null) {
                    RuleManagementIntegrity.cleanup(configText, nameOverridesText, mergeOpsText, appId)
                } else {
                    RuleManagementIntegrity.cleanup(
                        configText, nameOverridesText, mergeOpsText, appId, rule.group, setOf(rule.fingerprint)
                    )
                }
                pending = docs.exclusions + "\n"
                pendingNameOverrides = if (JsonParser.parseString(docs.nameOverrides).toString() !=
                    JsonParser.parseString(nameOverridesText).toString()) docs.nameOverrides + "\n" else null
                pendingMergeOperations = if (JsonParser.parseString(docs.mergeOperations).toString() !=
                    JsonParser.parseString(mergeOpsText).toString()) docs.mergeOperations + "\n" else null
                pendingInfo = if (rule == null) {
                    "永久删除应用：${appList.firstOrNull { it.second == appId }?.first ?: appId}（$appId）及其全部规则；同步清理改名、合并和修复记录，共清理 ${docs.removedReferences} 条关联记录。"
                } else {
                    "永久删除规则：「${rule.group}」\n${rule.matches}；同步清理相关合并/修复记录，共清理 ${docs.removedReferences} 条关联记录。"
                }
                return
            }
            val cfg = JSONObject(configText)
            if (rule == null) {
                val a = cfg.optJSONArray("excludedApps") ?: JSONArray()
                if ((0 until a.length()).none { a.optString(it) == appId }) a.put(appId)
                cfg.put("excludedApps", a)
                pendingInfo = "排除应用：${appList.firstOrNull { it.second == appId }?.first ?: appId}（$appId）及其全部规则。"
            } else {
                val a = cfg.optJSONArray("excludedRules") ?: JSONArray()
                val exists = (0 until a.length()).any { i ->
                    val x = a.optJSONObject(i)
                    x?.optString("appId") == appId && x.optString("groupName") == rule.group && x.optString("fingerprint") == rule.fingerprint
                }
                if (!exists) a.put(JSONObject().put("appId", appId).put("groupName", rule.group).put("fingerprint", rule.fingerprint))
                cfg.put("excludedRules", a)
                pendingInfo = "排除规则：「${rule.group}」\n${rule.matches}"
            }
            pending = cfg.toString(2) + "\n"
            pendingNameOverrides = null
            pendingMergeOperations = null
        } catch (t: Throwable) { error = t.message ?: "无法生成变更预览" }
    }

    fun prepareChangeMany(items: List<RMRule>, permanent: Boolean) {
        if (items.isEmpty()) { error = "请先选择规则"; return }
        try {
            if (permanent) {
                var exclusions = configText
                var names = nameOverridesText
                var merges = mergeOpsText
                items.groupBy { it.group }.forEach { (group, groupRules) ->
                    val docs = RuleManagementIntegrity.cleanup(
                        exclusions, names, merges, appId, group, groupRules.map { it.fingerprint }.toSet()
                    )
                    exclusions = docs.exclusions
                    names = docs.nameOverrides
                    merges = docs.mergeOperations
                }
                pending = exclusions + "\n"
                pendingNameOverrides = if (JsonParser.parseString(names).toString() !=
                    JsonParser.parseString(nameOverridesText).toString()) names + "\n" else null
                pendingMergeOperations = if (JsonParser.parseString(merges).toString() !=
                    JsonParser.parseString(mergeOpsText).toString()) merges + "\n" else null
                pendingInfo = "永久删除所选细分规则：${items.size} 条；已同步检查并清理受影响的合并与修复引用。"
            } else {
                val cfg = JSONObject(configText)
                val a = cfg.optJSONArray("excludedRules") ?: JSONArray()
                var added = 0
                items.forEach { rule ->
                    val exists = (0 until a.length()).any { i ->
                        val x = a.optJSONObject(i)
                        x?.optString("appId") == appId && x.optString("groupName") == rule.group &&
                            x.optString("fingerprint") == rule.fingerprint
                    }
                    if (!exists) {
                        a.put(JSONObject().put("appId", appId).put("groupName", rule.group)
                            .put("fingerprint", rule.fingerprint))
                        added++
                    }
                }
                cfg.put("excludedRules", a)
                pending = cfg.toString(2) + "\n"
                pendingNameOverrides = null
                pendingMergeOperations = null
                pendingInfo = "排除所选规则：${items.size} 条（新增记录 $added 条）；保留合并记录，之后可以恢复。"
            }
            selectedRuleIds = emptySet()
        } catch (t: Throwable) { error = t.message ?: "无法生成批量规则变更预览" }
    }

    fun commit() {
        val body = pending ?: return
        busy = true; error = null
        scope.launch {
            try {
                val namesBody = pendingNameOverrides ?: nameOverridesText
                val mergesBody = pendingMergeOperations ?: mergeOpsText
                val integrity = RuleManagementIntegrity.validate(body, namesBody, mergesBody)
                if (!integrity.valid) {
                    throw IllegalStateException("提交前配置完整性检查未通过：\n" + integrity.errors.joinToString("\n") { "• $it" })
                }
                val result = withContext(Dispatchers.IO) {
                    RMApi.writeManagementBundle(
                        secret.trim(), body, namesBody, mergesBody,
                        configSha, nameOverridesSha, mergeOpsSha, pendingInfo
                    )
                }
                configText = body
                nameOverridesText = namesBody
                mergeOpsText = mergesBody
                configSha = result.configSha
                nameOverridesSha = result.nameSha
                mergeOpsSha = result.mergeSha
                pending = null
                pendingNameOverrides = null
                pendingMergeOperations = null
                source?.let { refreshAppLists(it, configText) }
                if (appId !in appList.map { it.second }) {
                    appId = appList.firstOrNull()?.second.orEmpty()
                    rules = emptyList()
                }
                if (appId.isNotBlank()) refresh(source ?: "", configText, appId, nameOverridesText)
                status = "管理配置已通过完整性检查，并以单个 Git 提交原子保存；正在重新生成完整主订阅。"
                buildProgress = SubscriptionBuildProgress("等待构建启动", "管理配置已提交，正在等待 GitHub Actions…")
                launch { SubscriptionBuildMonitor.watch(result.commitSha, secret.trim()) { buildProgress = it } }
            } catch (t: Throwable) {
                error = t.message ?: "提交失败"
                if (error.orEmpty().contains("非快进") || error.orEmpty().contains("reference update failed")) {
                    error = "检测到仓库同时发生了其他更新，本次未覆盖对方修改。请重新读取主订阅后再提交。"
                }
            } finally { busy = false }
        }
    }

    fun saveMergeOperations(body: String, info: String) {
        busy = true; error = null
        scope.launch {
            try {
                val integrity = RuleManagementIntegrity.validate(configText, nameOverridesText, body)
                if (!integrity.valid) throw IllegalStateException(
                    "提交前配置完整性检查未通过：\\n" + integrity.errors.joinToString("\n") { "• $it" }
                )
                val latest = withContext(Dispatchers.IO) { RMApi.readMergeConfig(secret.trim()) }
                if (latest.second != mergeOpsSha) throw IllegalStateException("合并配置已被其他操作更新，请重新读取后再操作。")
                val result = withContext(Dispatchers.IO) { RMApi.writeMergeConfig(secret.trim(), body, mergeOpsSha, info) }
                mergeOpsText = body; mergeOpsSha = result.second
                pendingMergeJson = null; mergeAssessment = null; groupMergePending = emptyList()
                selectedRuleIds = emptySet(); selectedGroupIds = emptySet()
                status = "合并操作已保存，正在重新生成完整主订阅。"
                buildProgress = SubscriptionBuildProgress("等待构建启动", "合并配置已提交，正在等待 GitHub Actions…")
                launch { SubscriptionBuildMonitor.watch(result.first, secret.trim()) { buildProgress = it } }
            } catch (t: Throwable) { error = t.message ?: "保存合并操作失败" }
            finally { busy = false }
        }
    }

    fun prepareSelectedRuleMerge() {
        val selected = rules.filter { "${it.group}|${it.fingerprint}" in selectedRuleIds }
        if (selected.size < 2) { error = "请至少选择两条细分规则"; return }
        if (selected.map { it.group }.distinct().size != 1) { error = "细分规则合并暂不支持跨规则组"; return }
        val sameGroup = rules.filter { it.group == selected.first().group }.map { it.raw }
        val assessment = rmAssessRuleMerge(selected.map { it.raw }, sameGroup)
        if (!assessment.compatible || assessment.mergedRule == null) { error = assessment.reasons.joinToString("\n"); return }
        val cfg = JSONObject(mergeOpsText)
        val ops = cfg.optJSONArray("ruleMerges") ?: JSONArray()
        val operation = JSONObject().put("appId", appId).put("groupName", selected.first().group)
            .put("createdAt", Instant.now().toString())
            .put("sourceFingerprints", JSONArray(selected.map { it.fingerprint }))
            .put("sourceRules", JSONArray(selected.map { JSONObject(it.raw.toString()) }))
            .put("mergedRule", JSONObject(assessment.mergedRule.toString()))
        ops.put(operation); cfg.put("ruleMerges", ops)
        pendingMergeJson = cfg.toString(2) + "\n"
        mergeAssessment = assessment; mergeKind = "细分规则合并"
    }

    fun scanMergeCandidates() {
        val found = mutableListOf<RMRuleMergeCandidate>()
        var skipped = 0
        rules.groupBy { it.group }.forEach { (groupName, groupRules) ->
            val buckets = groupRules.filter { rule ->
                val raw = rule.raw
                raw.has("matches") && raw.get("matches").isJsonPrimitive &&
                    raw.getAsJsonPrimitive("matches").isString &&
                    listOf("anyMatches", "allMatches", "excludeMatches", "preKeys").none(raw::has)
            }.groupBy { rule ->
                rule.raw.deepCopy().apply {
                    listOf("key", "name", "desc", "snapshotUrls", "excludeSnapshotUrls", "exampleUrls", "matches").forEach(::remove)
                }.toString()
            }
            groupRules.forEach { rule ->
                if (!rule.raw.has("matches") || !rule.raw.get("matches").isJsonPrimitive ||
                    !rule.raw.getAsJsonPrimitive("matches").isString ||
                    listOf("anyMatches", "allMatches", "excludeMatches", "preKeys").any(rule.raw::has)) skipped++
            }
            buckets.values.filter { it.size >= 2 }.forEach { bucket ->
                val assessment = rmAssessRuleMerge(bucket.map { it.raw }, groupRules.map { it.raw })
                if (assessment.compatible && assessment.mergedRule != null) {
                    found += RMRuleMergeCandidate(groupName, bucket, assessment)
                }
            }
        }
        mergeCandidates = found
        mergeScanDone = true
        selectedRuleIds = emptySet()
        status = if (found.isEmpty()) {
            "检测完成：当前应用没有发现可安全合并的细分规则。跳过复杂选择器或存在风险的规则 $skipped 条。"
        } else {
            "检测完成：发现 ${found.size} 组可安全合并候选，涉及 ${found.sumOf { it.rules.size }} 条规则；另跳过复杂或不适用规则 $skipped 条。"
        }
    }

    fun scanGroupCleanup() {
        val found = mutableListOf<RMGroupCleanupCandidate>()
        val duplicateCounts = mutableMapOf<String, Int>()
        val empties = groups.filter { it.count == 0 }.map { it.name }
        fun normalized(value: String): String = value.lowercase()
            .replace(Regex("[\\s\\p{Punct}，。！？、；：（）【】《》·_-]+"), "")
            .replace("规则组", "").replace("规则", "")
        fun related(a: String, b: String): Boolean {
            val x = normalized(a); val y = normalized(b)
            if (x.isBlank() || y.isBlank()) return false
            if (x == y || x.contains(y) || y.contains(x)) return true
            val shorter = minOf(x.length, y.length)
            if (shorter < 2) return false
            val grams = x.windowed(2).toSet(); val other = y.windowed(2).toSet()
            val overlap = grams.intersect(other).size
            return overlap >= 2 && overlap.toFloat() / minOf(grams.size, other.size).coerceAtLeast(1) >= 0.6f
        }
        for (i in groups.indices) for (j in i + 1 until groups.size) {
            val a = groups[i]; val b = groups[j]
            val assessment = rmAssessGroupMerge(listOf(a.raw, b.raw), groups.map { it.raw })
            if (assessment.compatible && assessment.reasons.any { it.contains("执行配置完全一致") } && related(a.name, b.name)) {
                found += RMGroupCleanupCandidate(listOf(a, b), "名称相似，且执行配置完全一致", assessment)
            }
        }
        rules.groupBy { it.group }.forEach { (name, items) ->
            val duplicates = items.groupBy { it.fingerprint }.values.filter { it.size > 1 }.sumOf { it.size - 1 }
            if (duplicates > 0) duplicateCounts[name] = duplicates
        }
        groupCleanupCandidates = found
        duplicateRuleGroups = duplicateCounts
        emptyGroupNames = empties
        groupCleanupScanDone = true
        status = "规则组整理扫描完成：${found.size} 组可安全合并候选，${duplicateCounts.values.sum()} 条疑似重复细分规则，${empties.size} 个空规则组。仅提供建议，不会自动删除或修改规则。"
    }
    fun prepareUndoLatestMerge() {
        val cfg = JSONObject(mergeOpsText)
        val ruleOps = cfg.optJSONArray("ruleMerges") ?: JSONArray()
        val groupOps = cfg.optJSONArray("groupMerges") ?: JSONArray()
        var latestType = ""
        var latestIndex = -1
        var latestTime = ""
        for (i in 0 until ruleOps.length()) {
            val time = ruleOps.optJSONObject(i)?.optString("createdAt").orEmpty()
            if (time >= latestTime) { latestTime = time; latestType = "ruleMerges"; latestIndex = i }
        }
        for (i in 0 until groupOps.length()) {
            val time = groupOps.optJSONObject(i)?.optString("createdAt").orEmpty()
            if (time >= latestTime) { latestTime = time; latestType = "groupMerges"; latestIndex = i }
        }
        if (latestIndex < 0) { error = "没有可撤销的合并记录"; return }
        if (latestType == "ruleMerges") ruleOps.remove(latestIndex) else groupOps.remove(latestIndex)
        cfg.put("ruleMerges", ruleOps); cfg.put("groupMerges", groupOps)
        pendingMergeJson = cfg.toString(2) + "\n"
        mergeKind = "撤销最近一次合并（重新构建后恢复原规则）"
    }
    fun prepareSelectedGroupMerge(items: List<RMGroup>) {
        if (items.size < 2) { error = "请至少选择两个规则组"; return }
        val sourceNames = items.map { it.originalName }
        val nameArray = JSONObject(nameOverridesText).optJSONArray("overrides") ?: JSONArray()
        val conflictingOverrides = (0 until nameArray.length()).mapNotNull { nameArray.optJSONObject(it) }
            .filter { it.optString("appId") == appId && it.optString("originalName") in sourceNames }
        if (conflictingOverrides.isNotEmpty()) {
            error = "所选规则组中存在已改名的规则组。请先恢复全部源规则组的原名称，再执行合并。"
            return
        }
        val assessment = rmAssessGroupMerge(items.map { it.raw }, groups.map { it.raw })
        if (!assessment.compatible) { error = assessment.reasons.joinToString("\n"); return }
        groupMergePending = items
        groupMergeTarget = items.first().originalName
        mergeAssessment = assessment
    }
    confirmRule?.let { r ->
        AlertDialog(onDismissRequest = { confirmRule = null }, title = { Text("选择规则操作") },
            text = { Text("${r.group}\n${r.matches}\n\n排除后可在已排除列表恢复；永久删除会持续从整合订阅中移除。") },
            confirmButton = { Row {
                TextButton(onClick = { prepareChange(r, false); confirmRule = null }) { Text("排除") }
                TextButton(onClick = { prepareChange(r, true); confirmRule = null }) { Text("永久删除") }
            } },
            dismissButton = { TextButton(onClick = { confirmRule = null }) { Text("取消") } })
    }
    confirmGroup?.let { groupName ->
        AlertDialog(onDismissRequest = { confirmGroup = null }, title = { Text("选择规则组操作") },
            text = { Text("规则组「$groupName」及其中全部规则。排除后可单独恢复；永久删除会持续从整合订阅中移除。") },
            confirmButton = { Row {
                TextButton(onClick = { prepareChangeGroup(groupName, false); confirmGroup = null }) { Text("排除") }
                TextButton(onClick = { prepareChangeGroup(groupName, true); confirmGroup = null }) { Text("永久删除") }
            } },
            dismissButton = { TextButton(onClick = { confirmGroup = null }) { Text("取消") } })
    }
    if (confirmApp) AlertDialog(onDismissRequest = { confirmApp = false }, title = { Text("选择应用操作") },
        text = { Text("排除可恢复；永久删除会持续从整合订阅中移除该应用及其全部规则。") },
        confirmButton = { Row {
            TextButton(onClick = { prepareChange(null, false); confirmApp = false }) { Text("排除") }
            TextButton(onClick = { prepareChange(null, true); confirmApp = false }) { Text("永久删除") }
        } },
        dismissButton = { TextButton(onClick = { confirmApp = false }) { Text("取消") } })
            renameGroup?.let { target ->
            AlertDialog(
                onDismissRequest = { renameGroup = null },
                title = { Text("修改规则组名称") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("原名称：${target.originalName}")
                        OutlinedTextField(value = renameText, onValueChange = { renameText = it }, label = { Text("新规则组名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Text("只修改规则组名称，不改变规则条件、动作或 Key。", style = MaterialTheme.typography.bodySmall)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val newName = renameText.trim()
                        val duplicate = groups.any { it.originalName != target.originalName && it.name.equals(newName, true) }
                        if (newName.isBlank()) error = "规则组名称不能为空"
                        else if (duplicate) error = "该应用中已有同名规则组，请更换名称"
                        else {
                            val cfg = JSONObject(nameOverridesText)
                            val old = cfg.optJSONArray("overrides") ?: JSONArray()
                            val kept = JSONArray()
                            for (i in 0 until old.length()) {
                                val item = old.optJSONObject(i) ?: continue
                                if (!(item.optString("appId") == appId && item.optString("originalName") == target.originalName)) kept.put(item)
                            }
                            if (newName != target.originalName) kept.put(JSONObject().put("appId", appId).put("originalName", target.originalName).put("newName", newName))
                            cfg.put("overrides", kept)
                            val body = cfg.toString(2) + "\n"
                            renameGroup = null
                            busy = true
                            scope.launch {
                                try {
                                    val integrity = RuleManagementIntegrity.validate(configText, body, mergeOpsText)
                                    if (!integrity.valid) throw IllegalStateException(
                                        "提交前配置完整性检查未通过：\\n" + integrity.errors.joinToString("\n") { "• $it" }
                                    )
                                    val latest = withContext(Dispatchers.IO) { RMApi.readNameConfig(secret.trim()) }
                                    if (latest.second != nameOverridesSha) throw IllegalStateException("改名配置已被其他操作更新，请重新读取后再操作。")
                                    val result = withContext(Dispatchers.IO) { RMApi.writeNameConfig(secret.trim(), body, nameOverridesSha, "rename group ${target.originalName}") }
                                    nameOverridesText = body; nameOverridesSha = result.second
                                    source?.let { refresh(it, configText, appId, nameOverridesText) }
                                    status = "规则组名称已保存，正在重新生成主订阅。"
                                    buildProgress = SubscriptionBuildProgress("等待构建启动", "改名配置已提交，正在等待 GitHub Actions…")
                                    launch { SubscriptionBuildMonitor.watch(result.first, secret.trim()) { buildProgress = it } }
                                } catch (t: Throwable) { error = t.message ?: "规则组改名提交失败" }
                                finally { busy = false }
                            }
                        }
                    }, enabled = !busy) { Text("保存改名") }
                },
                dismissButton = { TextButton(onClick = { renameGroup = null }) { Text("取消") } }
            )
        }
        if (groupMergePending.isNotEmpty()) {
            AlertDialog(
                onDismissRequest = { groupMergePending = emptyList(); mergeAssessment = null },
                title = { Text("规则组合并风险评估") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("风险：${mergeAssessment?.risk ?: "未知"}")
                        Text(mergeAssessment?.reasons?.joinToString("\n").orEmpty())
                        Text("所选规则组：${groupMergePending.joinToString("、") { it.name }}")
                        OutlinedTextField(value = groupMergeTarget, onValueChange = { groupMergeTarget = it }, label = { Text("合并后的规则组名称") }, singleLine = true)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val target = groupMergeTarget.trim()
                        val sources = groupMergePending.map { it.originalName }
                        val collision = groups.any { it.originalName !in sources && it.name.equals(target, true) }
                        if (target.isBlank()) error = "合并后的规则组名称不能为空"
                        else if (collision) error = "该应用中已有同名规则组"
                        else {
                            val cfg = JSONObject(mergeOpsText)
                            val ops = cfg.optJSONArray("groupMerges") ?: JSONArray()
                            ops.put(JSONObject().put("appId", appId).put("sourceGroupNames", JSONArray(sources))
                                .put("targetName", target).put("createdAt", Instant.now().toString())
                                .put("sourceGroups", JSONArray(groupMergePending.map { JSONObject(it.raw.toString()) })))
                            cfg.put("groupMerges", ops)
                            val body = cfg.toString(2) + "\n"
                            saveMergeOperations(body, "merge groups: ${sources.joinToString(",")}")
                        }
                    }, enabled = !busy) { Text("确认合并") }
                },
                dismissButton = { TextButton(onClick = { groupMergePending = emptyList(); mergeAssessment = null }) { Text("取消") } }
            )
        }
        if (pendingMergeJson != null && groupMergePending.isEmpty() && mergeAssessment != null) {
            AlertDialog(
                onDismissRequest = { pendingMergeJson = null; mergeAssessment = null },
                title = { Text("细分规则合并风险评估") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("风险：${mergeAssessment?.risk ?: "未知"}")
                        Text(mergeAssessment?.reasons?.joinToString("\n").orEmpty())
                        Text("合并后会将多个简单 matches 选择器转换为 anyMatches（OR）；不兼容规则已禁止提交。")
                    }
                },
                confirmButton = { TextButton(onClick = { pendingMergeJson?.let { saveMergeOperations(it, mergeKind) } }, enabled = !busy && mergeAssessment?.compatible == true) { Text("确认提交") } },
                dismissButton = { TextButton(onClick = { pendingMergeJson = null; mergeAssessment = null }) { Text("取消") } }
            )
        }
        if (undoMergeConfirm) {
            AlertDialog(
                onDismissRequest = { undoMergeConfirm = false },
                title = { Text("撤销最近一次合并？") },
                text = { Text("将移除最近一条合并操作记录，并重新构建主订阅。原规则数据已保存在合并记录中；撤销后会从原始订阅规则重新生成。") },
                confirmButton = {
                    TextButton(onClick = {
                        undoMergeConfirm = false
                        prepareUndoLatestMerge()
                        pendingMergeJson?.let { saveMergeOperations(it, mergeKind) }
                    }, enabled = !busy) { Text("确认撤销") }
                },
                dismissButton = { TextButton(onClick = { undoMergeConfirm = false }) { Text("取消") } }
            )
        }

    pendingHealthRepair?.let { body ->
        AlertDialog(
            onDismissRequest = { pendingHealthRepair = null },
            title = { Text("规则安全修复预览") },
            text = { Text(healthRepairSummary + "\n\n只修复已确认不受支持的 [bounds=...] 选择器格式，不修改订阅 ID、version、checkUpdateUrl、规则 Key 或其他规则行为。") },
            confirmButton = {
                TextButton(onClick = {
                    val content = pendingHealthRepair
                    pendingHealthRepair = null
                    if (content != null) saveMergeOperations(content, "修复已知非法 bounds 选择器")
                }, enabled = !busy) { Text("确认提交修复") }
            },
            dismissButton = { TextButton(onClick = { pendingHealthRepair = null }) { Text("取消") } }
        )
    }

    pending?.let {
        AlertDialog(onDismissRequest = { pending = null }, title = { Text("变更预览") },
            text = { Text("${pendingInfo}\n\n写入管理变更记录。排除可恢复，永久删除持续生效；不会手动修改订阅 ID、version 或 checkUpdateUrl。") },
            confirmButton = { TextButton(onClick = { commit() }, enabled = !busy) { Text("确认提交") } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("取消") } })
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("规则管理", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        OutlinedTextField(secret, { secret = it; onTokenChange(it) }, modifier = Modifier.fillMaxWidth(), label = { Text("GitHub Token") }, singleLine = true)
        Button(onClick = { load() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "读取 / 提交中…" else "读取 / 刷新完整主订阅") }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())

        if (source != null) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("规则体检中心", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    Text("基于完整 dist 主订阅检查全部应用或当前应用：重复 Key、空/无效选择器、preKeys 引用和已知非法 bounds。静态检查不能替代 GKD 实机运行验证。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { tapFeedback(); runHealthCheck(false) }, enabled = !busy && appId.isNotBlank(), modifier = Modifier.weight(1f)) { Text("检查当前应用") }
                        Button(onClick = { tapFeedback(); runHealthCheck(true) }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("检查全部应用") }
                    }
                    healthReport?.let { report ->
                        Text((if (healthAllApps) "全部应用" else "当前应用") + "：已检查 ${report.rulesChecked} 条 · 问题 ${report.issues.size} 项 · 可修复 ${report.repairable} 项", fontWeight = FontWeight.SemiBold)
                        if (report.repairable > 0) {
                            OutlinedButton(onClick = { tapFeedback(); prepareHealthRepairs() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("预览并修复 ${report.repairable} 项已知问题") }
                        }
                        val duplicateIssues = report.issues.filter { it.key != null && it.message.contains("重复 Key") }
                        if (duplicateIssues.isNotEmpty()) {
                            Text("重复 Key：${duplicateIssues.size} 组", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                            duplicateIssues.take(30).forEach { issue ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(issue.location, fontWeight = FontWeight.Medium)
                                        Text(issue.message, style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (issue.appId == appId) {
                                        val duplicateRules = rules.filter { it.group == issue.groupName && it.key == issue.key.toString() }
                                        TextButton(onClick = {
                                            tapFeedback()
                                            selectedRuleIds = selectedRuleIds + duplicateRules.map { "${it.group}|${it.fingerprint}" }
                                        }, enabled = !busy && duplicateRules.isNotEmpty()) { Text("选择处理") }
                                    } else {
                                        TextButton(onClick = {
                                            tapFeedback()
                                            issue.appId?.let { target ->
                                                appId = target
                                                groupDisplayLimit = 40
                                                source?.let { refresh(it, configText, target, nameOverridesText) }
                                                selectedRuleIds = emptySet()
                                            }
                                        }, enabled = !busy && !issue.appId.isNullOrBlank()) { Text("切换应用") }
                                    }
                                }
                            }
                            Text("切换到对应应用后，可在细分规则列表中勾选要删除的规则，再使用“删除”生成预览并确认。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (duplicateIssues.size > 30) Text("另有 ${duplicateIssues.size - 30} 组重复 Key 未展开。", style = MaterialTheme.typography.labelSmall)
                        }
                        report.issues.filterNot { it.key != null && it.message.contains("重复 Key") }.take(30).forEach { issue ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("[${issue.level}] ${issue.location}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                    Text(issue.message, style = MaterialTheme.typography.bodySmall)
                                }
                                if (!issue.appId.isNullOrBlank() && issue.appId != appId) {
                                    TextButton(onClick = {
                                        appId = issue.appId
                                        groupDisplayLimit = 40
                                        source?.let { refresh(it, configText, issue.appId, nameOverridesText) }
                                    }, enabled = !busy) { Text("查看") }
                                }
                            }
                        }
                        if (report.issues.size > 30) Text("另有 ${report.issues.size - 30} 项问题未展开。", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }

        if (excludedApps.isNotEmpty() || excludedGroups.isNotEmpty() || excludedRules.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("已排除项目：应用 ${excludedApps.size} · 规则组 ${excludedGroups.size} · 单条规则 ${excludedRules.size}", fontWeight = FontWeight.Bold)
                        TextButton(onClick = { prepareRestoreAllExclusions() }, enabled = !busy) { Text("全部恢复") }
                    }
                    excludedApps.forEach { (name, id) ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column(Modifier.weight(1f)) {
                                Text(name, fontWeight = FontWeight.Medium)
                                Text(id, style = MaterialTheme.typography.labelSmall)
                            }
                            TextButton(onClick = { prepareRestore(id) }, enabled = !busy) { Text("恢复") }
                        }
                    }
                    excludedGroups.forEach { item ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column(Modifier.weight(1f)) {
                                Text("规则组：${item.groupName}", fontWeight = FontWeight.Medium)
                                Text(item.appId, style = MaterialTheme.typography.labelSmall)
                            }
                            TextButton(onClick = { prepareRestoreGroup(item.appId, item.groupName) }, enabled = !busy) { Text("恢复") }
                        }
                    }
                    excludedRules.forEach { item ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Column(Modifier.weight(1f)) {
                                Text("单条规则：${item.groupName}", fontWeight = FontWeight.Medium)
                                Text("${item.appId} · ${item.fingerprint.take(12)}", style = MaterialTheme.typography.labelSmall)
                            }
                            TextButton(onClick = { prepareRestoreRule(item) }, enabled = !busy) { Text("恢复") }
                        }
                    }
                    Text("恢复只移除对应排除标记；永久删除记录不会被恢复操作清除。", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (appList.isNotEmpty()) {
            ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
                OutlinedTextField(
                    value = appSearch,
                    onValueChange = { appSearch = it; expanded = true },
                    label = { Text("搜索应用（共 ${appList.size} 个）") },
                    placeholder = { Text("输入应用名称或包名") },
                    modifier = Modifier.menuAnchor().fillMaxWidth(), singleLine = true
                )
                ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    appList.filter { appSearch.isBlank() || it.first.contains(appSearch, true) || it.second.contains(appSearch, true) }
                        .take(100).forEach { (name, id) ->
                            DropdownMenuItem(text = { Text("$name · $id") }, onClick = {
                                appId = id; appSearch = ""; groupDisplayLimit = 40; source?.let { refresh(it, configText, id, nameOverridesText) }; expanded = false
                            })
                        }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                OutlinedButton(onClick = { confirmApp = true }, enabled = !busy && rules.isNotEmpty()) { Text("管理该应用（排除 / 删除）") }
                Text("${rules.size} 条规则", modifier = Modifier.padding(top = 12.dp))
            }
            val mergeCount = (JSONObject(mergeOpsText).optJSONArray("ruleMerges")?.length() ?: 0) +
                (JSONObject(mergeOpsText).optJSONArray("groupMerges")?.length() ?: 0)
            if (mergeCount > 0) {
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("已保存合并记录：$mergeCount 条")
                        TextButton(onClick = { undoMergeConfirm = true }, enabled = !busy) { Text("撤销最近一次") }
                    }
                }
            }
            if (groups.isNotEmpty()) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("规则组整理", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                        Text("扫描名称相似且执行配置一致的规则组，并检查重复细分规则和空规则组。扫描只读，不会自动改动订阅。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(onClick = { tapFeedback(); scanGroupCleanup() }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("扫描并整理规则组") }
                        if (groupCleanupScanDone) {
                            Text("可安全合并：${groupCleanupCandidates.size} 组", fontWeight = FontWeight.SemiBold)
                            groupCleanupCandidates.forEachIndexed { index, candidate ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("${index + 1}. ${candidate.groups.joinToString(" + ") { it.name }}", fontWeight = FontWeight.Medium)
                                    Text(candidate.reason + "；共 ${candidate.groups.sumOf { it.count }} 条细分规则", style = MaterialTheme.typography.bodySmall)
                                    Text(candidate.assessment.reasons.joinToString("；"), style = MaterialTheme.typography.labelSmall)
                                    TextButton(onClick = { tapFeedback(); prepareSelectedGroupMerge(candidate.groups) }, enabled = !busy) { Text("检查并合并这两个规则组") }
                                }
                                if (index < groupCleanupCandidates.lastIndex) HorizontalDivider()
                            }
                            Text("疑似重复细分规则：${duplicateRuleGroups.values.sum()} 条", fontWeight = FontWeight.SemiBold)
                            duplicateRuleGroups.forEach { (name, count) -> Text("• $name：多出 $count 条相同规则指纹", style = MaterialTheme.typography.bodySmall) }
                            Text("空规则组：${emptyGroupNames.size} 个", fontWeight = FontWeight.SemiBold)
                            if (emptyGroupNames.isNotEmpty()) Text(emptyGroupNames.joinToString("、"), style = MaterialTheme.typography.bodySmall)
                            Text("重复规则和空组目前只标记提示，不会自动删除；合并前仍会再次执行安全检查。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                val query = groupSearch.trim()
                val filteredGroups = if (query.isBlank()) groups else groups.filter { group ->
                    group.name.contains(query, ignoreCase = true) ||
                        group.originalName.contains(query, ignoreCase = true) ||
                        rules.any { rule ->
                            rule.group == group.originalName &&
                                (rule.matches.contains(query, ignoreCase = true) ||
                                    rule.key.contains(query, ignoreCase = true) ||
                                    rule.displayGroup.contains(query, ignoreCase = true) ||
                                    rule.raw.toString().contains(query, ignoreCase = true))
                        }
                }
                val visibleGroups = filteredGroups.take(groupDisplayLimit)
                Text("规则组（点击展开查看组内细分规则）", fontWeight = FontWeight.Bold)
                OutlinedButton(
                    onClick = { scanMergeCandidates() },
                    enabled = !busy && rules.size >= 2,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("一键检测可合并规则") }
                if (mergeScanDone) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("检测结果：${mergeCandidates.size} 组安全候选", fontWeight = FontWeight.SemiBold)
                            if (mergeCandidates.isEmpty()) {
                                Text("没有发现符合当前安全条件的候选。复杂 matches、anyMatches、allMatches、excludeMatches、preKeys 不会被自动推荐。", style = MaterialTheme.typography.bodySmall)
                            } else {
                                mergeCandidates.forEachIndexed { index, candidate ->
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("${index + 1}. ${candidate.groupName} · ${candidate.rules.size} 条规则", fontWeight = FontWeight.Medium)
                                        candidate.rules.forEach { rule ->
                                            Text("• ${rule.matches}", style = MaterialTheme.typography.bodySmall)
                                        }
                                        Text(candidate.assessment.reasons.joinToString("；"), style = MaterialTheme.typography.labelSmall)
                                        TextButton(
                                            onClick = {
                                                selectedRuleIds = selectedRuleIds + candidate.rules.map { "${it.group}|${it.fingerprint}" }
                                            },
                                            enabled = !busy
                                        ) { Text("选择这组规则") }
                                    }
                                    if (index < mergeCandidates.lastIndex) HorizontalDivider()
                                }
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = groupSearch,
                    onValueChange = { groupSearch = it; groupDisplayLimit = 40 },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("搜索规则组 / 规则关键词") },
                    placeholder = { Text("输入规则名称、matches、Key 等关键词") },
                    trailingIcon = {
                        if (groupSearch.isNotEmpty()) TextButton(onClick = { groupSearch = ""; groupDisplayLimit = 40 }) { Text("清空") }
                    }
                )
                Text(
                    if (query.isBlank()) "显示 " + visibleGroups.size + " / " + groups.size + " 个规则组"
                    else "显示 " + visibleGroups.size + " / " + filteredGroups.size + " 个匹配规则组",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (visibleGroups.size < filteredGroups.size) {
                    OutlinedButton(onClick = { groupDisplayLimit += 40 }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text("加载更多规则组（再显示 40 个）")
                    }
                }
                if (selectedRuleIds.isNotEmpty()) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("已选择 ${selectedRuleIds.size} 条规则", fontWeight = FontWeight.SemiBold)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = {
                                    prepareChangeMany(rules.filter { "${it.group}|${it.fingerprint}" in selectedRuleIds }, false)
                                }, enabled = !busy) { Text("排除") }
                                TextButton(onClick = {
                                    prepareChangeMany(rules.filter { "${it.group}|${it.fingerprint}" in selectedRuleIds }, true)
                                }, enabled = !busy) { Text("删除") }
                                TextButton(onClick = { prepareSelectedRuleMerge() }, enabled = !busy) { Text("安全合并") }
                                TextButton(onClick = { selectedRuleIds = emptySet() }) { Text("清空") }
                            }
                        }
                    }
                }
                if (selectedGroupIds.isNotEmpty()) {
                    Card(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text("已选择 ${selectedGroupIds.size} 个规则组")
                            TextButton(onClick = { prepareSelectedGroupMerge(groups.filter { it.originalName in selectedGroupIds }) }, enabled = !busy) { Text("安全合并所选组") }
                            TextButton(onClick = { selectedGroupIds = emptySet() }) { Text("清空") }
                        }
                    }
                }
                visibleGroups.forEach { group ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Checkbox(
                                    checked = group.originalName in selectedGroupIds,
                                    onCheckedChange = { checked ->
                                        tapFeedback()
                                        selectedGroupIds = if (checked) selectedGroupIds + group.originalName else selectedGroupIds - group.originalName
                                    },
                                    enabled = !busy
                                )
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(group.name, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
                                    Text("${group.count} 条规则", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                TextButton(onClick = {
                                    tapFeedback()
                                    expandedGroup = if (expandedGroup == group.name) null else group.name
                                }, enabled = !busy) {
                                    Text(if (expandedGroup == group.name) "收起" else "展开", maxLines = 1)
                                }
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                            ) {
                                TextButton(
                                    onClick = { tapFeedback(); expandedGroup = if (expandedGroup == group.name) null else group.name },
                                    enabled = !busy,
                                    modifier = Modifier.weight(1f)
                                ) { Text("查看规则", maxLines = 1) }
                                TextButton(
                                    onClick = { tapFeedback(); confirmGroup = group.originalName },
                                    enabled = !busy,
                                    modifier = Modifier.weight(1.25f)
                                ) { Text("排除 / 删除", maxLines = 1) }
                                TextButton(
                                    onClick = { tapFeedback(); renameGroup = group; renameText = group.name },
                                    enabled = !busy,
                                    modifier = Modifier.weight(0.8f)
                                ) { Text("改名", maxLines = 1) }
                            }
                            if (expandedGroup == group.name) {
                                val allGroupRules = rules.filter { it.group == group.originalName }
                                val groupRules = if (query.isBlank()) allGroupRules else allGroupRules.filter { rule ->
                                    rule.matches.contains(query, ignoreCase = true) ||
                                        rule.key.contains(query, ignoreCase = true) ||
                                        rule.displayGroup.contains(query, ignoreCase = true) ||
                                        rule.raw.toString().contains(query, ignoreCase = true) ||
                                        group.name.contains(query, ignoreCase = true) ||
                                        group.originalName.contains(query, ignoreCase = true)
                                }
                                val groupIds = allGroupRules.map { "${it.group}|${it.fingerprint}" }.toSet()
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(
                                        if (query.isBlank()) "组内细分规则（" + groupRules.size + " 条）"
                                        else "匹配的细分规则（" + groupRules.size + " 条）",
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                    TextButton(onClick = {
                                        tapFeedback()
                                        selectedRuleIds = if (groupIds.all { it in selectedRuleIds }) selectedRuleIds - groupIds
                                            else selectedRuleIds + groupIds
                                    }, enabled = !busy) {
                                        Text(if (groupIds.all { it in selectedRuleIds }) "取消全选" else "全选本组")
                                    }
                                }
                                groupRules.forEachIndexed { index, rule ->
                                    if (index > 0) HorizontalDivider()
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.Top) {
                                        Checkbox(
                                            checked = "${rule.group}|${rule.fingerprint}" in selectedRuleIds,
                                            onCheckedChange = { checked ->
                                                tapFeedback()
                                                val id = "${rule.group}|${rule.fingerprint}"
                                                selectedRuleIds = if (checked) selectedRuleIds + id else selectedRuleIds - id
                                            },
                                            enabled = !busy
                                        )
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text("${rule.displayGroup} · 规则 ${index + 1} · Key ${rule.key}", fontWeight = FontWeight.Medium)
                                            Text(rule.matches, style = MaterialTheme.typography.bodySmall)
                                            Text("指纹：${rule.fingerprint.take(16)}", style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        TextButton(onClick = { tapFeedback(); confirmRule = rule }, enabled = !busy) { Text("管理") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        buildProgress?.let { p ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(p.phase, fontWeight = FontWeight.Bold); Text(p.detail, style = MaterialTheme.typography.bodySmall)
                    p.fraction?.let { LinearProgressIndicator(progress = { it.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth()) }
                    if (p.finished && p.success == true) Text("完整主订阅已重新生成，现在可以到 GKD 中更新订阅。", color = MaterialTheme.colorScheme.primary)
                    p.runUrl?.let { TextButton(onClick = { uriHandler.openUri(it) }) { Text("查看 GitHub 构建详情") } }
                }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Text(status, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
        if (source != null && rules.isEmpty()) Text("该应用没有可管理的规则，或规则已被排除。")

    }
}

internal fun rmFingerprint(element: JsonElement): String {
    val behavior = if (element.isJsonPrimitive && element.asJsonPrimitive.isString) {
        JsonObject().apply { addProperty("matches", element.asString.trim()) }
    } else element.asJsonObject.deepCopy().apply {
        listOf("key", "name", "desc", "snapshotUrls", "excludeSnapshotUrls", "exampleUrls").forEach { remove(it) }
    }
    val bytes = MessageDigest.getInstance("SHA-256").digest(rmCanonical(behavior).toByteArray(Charsets.UTF_8))
    return bytes.joinToString("") { "%02x".format(it) }
}

private fun rmCanonical(e: JsonElement): String = when {
    e.isJsonObject -> e.asJsonObject.keySet().sorted().joinToString(",", "{", "}") { k ->
        com.google.gson.GsonBuilder().disableHtmlEscaping().create().toJson(k) + ":" + rmCanonical(e.asJsonObject.get(k))
    }
    e.isJsonArray -> e.asJsonArray.joinToString(",", "[", "]") { rmCanonical(it) }
    else -> com.google.gson.GsonBuilder().disableHtmlEscaping().create().toJson(e)
}

private object RMApi {
    fun readDist(): String {
        val req = Request.Builder().url(RM_DIST).get().build()
        rmHttp.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) error("完整主订阅读取失败 HTTP ${res.code}")
            return body
        }
    }
    fun readNameConfig(token: String): Pair<String, String?> {
        val req = Request.Builder().url(RM_NAME_API).header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token").get().build()
        rmHttp.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (res.code == 404) return "{\"overrides\":[]}" to null
            if (!res.isSuccessful) error("改名配置读取失败 HTTP ${res.code}: ${msg(body)}")
            val json = JSONObject(body)
            val raw = Base64.decode(json.getString("content").replace("\n", ""), Base64.DEFAULT)
            return raw.toString(Charsets.UTF_8) to json.getString("sha")
        }
    }
    fun writeNameConfig(token: String, content: String, sha: String?, info: String): Pair<String, String> {
        val body = JSONObject().put("message", "chore: rule manager - $info")
            .put("content", Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
        if (sha != null) body.put("sha", sha)
        val req = Request.Builder().url(RM_NAME_API).header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .put(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        rmHttp.newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) error("改名配置提交失败 HTTP ${res.code}: ${msg(text)}")
            val json = JSONObject(text)
            return json.getJSONObject("commit").getString("sha") to json.getJSONObject("content").getString("sha")
        }
    }
    fun readMergeConfig(token: String): Pair<String, String?> {
        val req = Request.Builder().url(RM_MERGE_API).header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token").get().build()
        rmHttp.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (res.code == 404) return "{\"ruleMerges\":[],\"groupMerges\":[],\"selectorRepairs\":[]}" to null
            if (!res.isSuccessful) error("合并配置读取失败 HTTP ${res.code}: ${msg(body)}")
            val json = JSONObject(body)
            val raw = Base64.decode(json.getString("content").replace("\n", ""), Base64.DEFAULT)
            return raw.toString(Charsets.UTF_8) to json.getString("sha")
        }
    }
    fun writeMergeConfig(token: String, content: String, sha: String?, info: String): Pair<String, String> {
        val body = JSONObject().put("message", "chore: rule manager - $info")
            .put("content", Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
        if (sha != null) body.put("sha", sha)
        val req = Request.Builder().url(RM_MERGE_API).header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .put(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        rmHttp.newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) error("合并配置提交失败 HTTP ${res.code}: ${msg(text)}")
            val json = JSONObject(text)
            return json.getJSONObject("commit").getString("sha") to json.getJSONObject("content").getString("sha")
        }
    }
    data class ManagementBundleResult(
        val commitSha: String,
        val configSha: String,
        val nameSha: String,
        val mergeSha: String
    )

    fun writeManagementBundle(
        token: String,
        exclusions: String,
        names: String,
        merges: String,
        expectedExclusionsSha: String?,
        expectedNamesSha: String?,
        expectedMergesSha: String?,
        info: String
    ): ManagementBundleResult {
        val latestExclusions = readConfig(token)
        val latestNames = readNameConfig(token)
        val latestMerges = readMergeConfig(token)
        if (latestExclusions.second != expectedExclusionsSha ||
            latestNames.second != expectedNamesSha ||
            latestMerges.second != expectedMergesSha) {
            error("管理配置已被其他操作更新，请重新读取后再提交；本次未写入任何文件。")
        }

        fun api(url: String, method: String = "GET", payload: JSONObject? = null): JSONObject {
            val builder = Request.Builder().url(url)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("Authorization", "Bearer ${token.trim()}")
            when (method) {
                "POST" -> builder.post((payload ?: JSONObject()).toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                "PATCH" -> builder.patch((payload ?: JSONObject()).toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                else -> builder.get()
            }
            rmHttp.newCall(builder.build()).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) error("GitHub 原子提交失败 HTTP ${response.code}: ${msg(text)}")
                return JSONObject(text)
            }
        }
        val baseRef = api("https://api.github.com/repos/yf9571341941-cmd/Personal-GKD-only-YF/git/ref/heads/main")
        val parentSha = baseRef.getJSONObject("object").getString("sha")
        // Recheck after resolving the parent commit: a concurrent write between the
        // initial read and ref lookup must never be overwritten by this bundle.
        val confirmedExclusions = readConfig(token)
        val confirmedNames = readNameConfig(token)
        val confirmedMerges = readMergeConfig(token)
        if (confirmedExclusions.second != expectedExclusionsSha ||
            confirmedNames.second != expectedNamesSha ||
            confirmedMerges.second != expectedMergesSha) {
            error("准备原子提交期间检测到管理配置变化，本次未写入任何文件；请重新读取后重试。")
        }
        val parent = api("https://api.github.com/repos/yf9571341941-cmd/Personal-GKD-only-YF/git/commits/$parentSha")
        val baseTree = parent.getJSONObject("tree").getString("sha")

        fun blob(content: String): String = api(
            "https://api.github.com/repos/yf9571341941-cmd/Personal-GKD-only-YF/git/blobs",
            "POST", JSONObject().put("content", content).put("encoding", "utf-8")
        ).getString("sha")

        val treeEntries = JSONArray()
            .put(JSONObject().put("path", "management/exclusions.json").put("mode", "100644").put("type", "blob").put("sha", blob(exclusions)))
            .put(JSONObject().put("path", "management/group-name-overrides.json").put("mode", "100644").put("type", "blob").put("sha", blob(names)))
            .put(JSONObject().put("path", "management/merge-operations.json").put("mode", "100644").put("type", "blob").put("sha", blob(merges)))
        val treeSha = api(
            "https://api.github.com/repos/yf9571341941-cmd/Personal-GKD-only-YF/git/trees",
            "POST", JSONObject().put("base_tree", baseTree).put("tree", treeEntries)
        ).getString("sha")
        val commitSha = api(
            "https://api.github.com/repos/yf9571341941-cmd/Personal-GKD-only-YF/git/commits",
            "POST", JSONObject().put("message", "chore: rule manager - $info").put("tree", treeSha)
                .put("parents", JSONArray().put(parentSha))
        ).getString("sha")
        api(
            "https://api.github.com/repos/yf9571341941-cmd/Personal-GKD-only-YF/git/refs/heads/main",
            "PATCH", JSONObject().put("sha", commitSha).put("force", false)
        )
        return ManagementBundleResult(
            commitSha,
            blobSha(exclusions), blobSha(names), blobSha(merges)
        )
    }

    private fun blobSha(content: String): String {
        // GitHub's Git Blob SHA-1 is computed over the canonical blob header and UTF-8 bytes.
        val bytes = content.toByteArray(Charsets.UTF_8)
        val header = "blob ${bytes.size}\u0000".toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-1").digest(header + bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun readConfig(token: String): Pair<String, String?> {
        val req = Request.Builder().url(RM_API).header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token").get().build()
        rmHttp.newCall(req).execute().use { res ->
            val body = res.body?.string().orEmpty()
            if (res.code == 404) return "{\"excludedApps\":[],\"excludedGroups\":[],\"excludedRules\":[]}" to null
            if (!res.isSuccessful) error("管理配置读取失败 HTTP ${res.code}: ${msg(body)}")
            val json = JSONObject(body)
            val raw = Base64.decode(json.getString("content").replace("\n", ""), Base64.DEFAULT)
            return raw.toString(Charsets.UTF_8) to json.getString("sha")
        }
    }
    fun write(token: String, content: String, sha: String?, info: String): Pair<String, String> {
        val body = JSONObject().put("message", "chore: rule manager - $info")
            .put("content", Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
        if (sha != null) body.put("sha", sha)
        val req = Request.Builder().url(RM_API).header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .put(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        rmHttp.newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) error("管理配置提交失败 HTTP ${res.code}: ${msg(text)}")
            val json = JSONObject(text)
            return json.getJSONObject("commit").getString("sha") to json.getJSONObject("content").getString("sha")
        }
    }
    private fun msg(body: String) = runCatching { JSONObject(body).optString("message", body.take(200)) }.getOrDefault(body.take(200))
}