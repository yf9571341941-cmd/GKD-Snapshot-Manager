package com.yf.gkdmanager

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.UUID

private const val TARGET_REPO = "yf9571341941-cmd/My-GKD-Subscription"
private const val TARGET_PATH = "custom/gkd.json5"
private const val PUBLISHED_DIST = "https://raw.githubusercontent.com/yf9571341941-cmd/My-GKD-Subscription/main/dist/gkd.json5"
private const val API_FILE = "https://api.github.com/repos/$TARGET_REPO/contents/$TARGET_PATH"
private val http = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS).build()

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { SnapshotManagerScreen() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SnapshotManagerScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<SnapshotResult?>(null) }
    var selectedNodeIds by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var focusedNodeId by remember { mutableStateOf<Int?>(null) }
    var expandedNodeIds by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var showUnselectedNodes by remember { mutableStateOf(false) }
    var coordinateMode by remember { mutableStateOf(false) }
    var coordinatePoint by remember { mutableStateOf<CoordinatePoint?>(null) }
    var token by remember { mutableStateOf(TokenVault.load(context).orEmpty()) }
    var rememberToken by remember { mutableStateOf(TokenVault.hasSaved(context)) }
    var arkApiKey by remember { mutableStateOf(ArkApiKeyVault.load(context).orEmpty()) }
    var arkBusy by remember { mutableStateOf(false) }
    var arkStatus by remember { mutableStateOf(if (ArkApiKeyVault.hasSaved(context)) "API Key 已在本机加密保存。" else "尚未配置火山方舟 API Key。") }
    var arkAnalysis by remember { mutableStateOf<String?>(null) }
    var showArkAnalysisDialog by remember { mutableStateOf(false) }
    var arkEnabled by remember {
        mutableStateOf(context.getSharedPreferences("ark_settings", Context.MODE_PRIVATE).getBoolean("enabled", true))
    }
    var mode by remember { mutableStateOf("new") }
    var newTitle by remember { mutableStateOf("") }
    var existingTitle by remember { mutableStateOf("") }
    var groupNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var safeMergeTitles by remember { mutableStateOf<List<String>>(emptyList()) }
    var mergeTitleStatus by remember { mutableStateOf("读取主订阅后自动筛选可安全添加规则的标题组。") }
    var mergeTitleBusy by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var subscriptionText by remember { mutableStateOf<String?>(null) }
    var publishedSubscriptionText by remember { mutableStateOf<String?>(null) }
    var groupSourceNote by remember { mutableStateOf("尚未读取已发布订阅。") }
    var contentSha by remember { mutableStateOf<String?>(null) }
    var pendingText by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var buildProgress by remember { mutableStateOf<SubscriptionBuildProgress?>(null) }
    var status by remember { mutableStateOf("导入 GKD 快照后，选择要点击的控件。") }
    var showManager by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var stagedRules by remember { mutableStateOf(StagingStore.load(context)) }
    var selectedStagedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showClearSnapshotConfirm by remember { mutableStateOf(false) }
    var showClearStagingConfirm by remember { mutableStateOf(false) }
    var stagedCandidate by remember { mutableStateOf<List<StagedRule>?>(null) }
    var certificationReport by remember { mutableStateOf<GkdCertificationReport?>(null) }
    var certificationBusy by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            busy = true
            error = null
            preview = null
            pendingText = null
            scope.launch {
                try {
                    val parsed = withContext(Dispatchers.IO) {
                        SnapshotParser.parse(context, uri, uri.lastPathSegment ?: "snapshot.zip").also {
                            // 预热选择器匹配统计，避免首次滚动/点选时在主线程执行全量计算。
                            it.selectorChecks
                        }
                    }
                    snapshot = parsed
                    // 不再自动勾选第一个 View，避免误把弹窗背景当成目标控件。
                    selectedNodeIds = emptySet()
                    focusedNodeId = null
                    expandedNodeIds = emptySet()
                    showUnselectedNodes = false
                    coordinatePoint = null
                    coordinateMode = false
                    status = "快照解析成功：${parsed.nodes.size} 个可点击控件；截图${if (parsed.screenshot != null) "已加载" else "不可用"}。"
                } catch (t: Throwable) {
                    error = t.message ?: "快照解析失败"
                    snapshot = null
                } finally { busy = false }
            }
        }
    }

    fun refreshSafeMergeTitles() {
        val snap = snapshot ?: return
        val customText = subscriptionText ?: return
        val publishedText = publishedSubscriptionText
        mergeTitleBusy = true
        safeMergeTitles = emptyList()
        mergeTitleStatus = "正在进行本地安全审核…"
        scope.launch {
            try {
                val candidates = withContext(Dispatchers.Default) {
                    RuleTitleMergeSafety.collectCandidates(snap.packageName, snap.activityId, publishedText, customText)
                }
                val safe = candidates.filter { it.assessment.verdict == RuleTitleMergeVerdict.SAFE }
                    .map { it.name }.toMutableList()
                val uncertain = candidates.filter { it.assessment.verdict == RuleTitleMergeVerdict.NEEDS_AI }
                val savedKey = arkApiKey.trim().ifBlank { ArkApiKeyVault.load(context).orEmpty() }
                var aiChecked = 0
                var aiRejected = 0
                if (uncertain.isNotEmpty() && arkEnabled && savedKey.isNotBlank()) {
                    mergeTitleStatus = "本地审核完成；${uncertain.size} 个边界情况交由方舟 AI 复核…"
                    for (candidate in uncertain) {
                        try {
                            val result = withContext(Dispatchers.IO) {
                                ArkResponsesClient.auditRuleTitleMerge(
                                    savedKey, snap.packageName, snap.activityId,
                                    candidate.group, candidate.allGroups, emptyList()
                                )
                            }
                            aiChecked++
                            val decision = RuleTitleMergeSafety.parseAiDecision(result.text)
                            val hardCheck = RuleTitleMergeSafety.assess(candidate.group, candidate.allGroups, snap.activityId)
                            if (decision.first == "SAFE" && hardCheck.verdict != RuleTitleMergeVerdict.BLOCKED) {
                                if (candidate.name !in safe) safe += candidate.name
                            } else {
                                aiRejected++
                            }
                        } catch (_: Throwable) {
                            aiRejected++
                        }
                    }
                }
                safeMergeTitles = safe.distinct()
                if (existingTitle !in safeMergeTitles) existingTitle = safeMergeTitles.firstOrNull().orEmpty()
                if (safeMergeTitles.isEmpty() && mode == "merge") mode = "new"
                mergeTitleStatus = when {
                    safeMergeTitles.isNotEmpty() -> "找到 ${safeMergeTitles.size} 个可安全添加规则的标题组。选中后仍会进行第二次审核。"
                    uncertain.isNotEmpty() && (!arkEnabled || savedKey.isBlank()) ->
                        "没有本地可直接确认的标题组；另有 ${uncertain.size} 个标题组需要方舟 AI 复核，但 AI 未配置或已关闭。请新建独立标题。"
                    uncertain.isNotEmpty() && aiRejected > 0 ->
                        "没有通过安全审核的标题组（AI 已复核 ${aiChecked} 个，${aiRejected} 个未获通过）。请新建独立标题。"
                    else -> "没有通过安全审核的可添加标题组，请新建独立标题。"
                }
            } catch (t: Throwable) {
                safeMergeTitles = emptyList()
                mergeTitleStatus = "标题组安全审核失败：${t.message ?: "未知错误"}。为避免误合并，请新建独立标题。"
                if (mode == "merge") mode = "new"
            } finally {
                mergeTitleBusy = false
            }
        }
    }

    fun loadSubscription() {
        val secret = token.trim()
        if (secret.isBlank()) { error = "请先填写具有目标仓库 Contents: Read and write 权限的 GitHub Token。"; return }
        busy = true
        error = null
        preview = null
        pendingText = null
        scope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) { GitHubFiles.read(secret) }
                subscriptionText = loaded.first
                contentSha = loaded.second
                // GKD 展示的是 dist 完整整合订阅；custom 文件只包含用户自定义规则。
                // 先读取 dist 作为已有标题目录，再合并 custom 中尚未发布的标题。
                val publishedText = runCatching {
                    withContext(Dispatchers.IO) {
                        val request = Request.Builder().url(PUBLISHED_DIST).get().build()
                        http.newBuilder().readTimeout(90, TimeUnit.SECONDS).build()
                            .newCall(request).execute().use { response ->
                                val body = response.body?.string().orEmpty()
                                if (!response.isSuccessful) {
                                    throw IllegalStateException("读取已发布订阅失败 HTTP ${response.code}")
                                }
                                body
                            }
                    }
                }.getOrNull()
                publishedSubscriptionText = publishedText
                val customRoot = JsonParser.parseString(loaded.first).asJsonObject
                val customApp = customRoot.getAsJsonArray("apps")?.firstOrNull {
                    it.asJsonObject.get("id")?.asString == snapshot?.packageName
                }?.asJsonObject
                val customNames = customApp?.getAsJsonArray("groups")?.mapNotNull {
                    runCatching { it.asJsonObject.get("name")?.asString }.getOrNull()
                } ?: emptyList()
                val publishedApp = publishedText?.let { text ->
                    runCatching {
                        JsonParser.parseString(text).asJsonObject.getAsJsonArray("apps")?.firstOrNull {
                            it.asJsonObject.get("id")?.asString == snapshot?.packageName
                        }?.asJsonObject
                    }.getOrNull()
                }
                val publishedNames = publishedApp?.getAsJsonArray("groups")?.mapNotNull {
                    runCatching { it.asJsonObject.get("name")?.asString }.getOrNull()
                } ?: emptyList()
                groupNames = (publishedNames + customNames).filter { it.isNotBlank() }.distinct()
                groupSourceNote = if (publishedText != null) {
                    "标题目录来自已发布 dist 完整订阅，并补充 custom 自定义标题。"
                } else {
                    "未能读取 dist 完整订阅；当前仅显示 custom 自定义标题，请检查网络后重新读取。"
                }
                safeMergeTitles = emptyList()
                mergeTitleStatus = "订阅已读取，正在筛选可安全添加规则的标题组…"
                val tokenSaveNote = if (rememberToken) {
                    runCatching { TokenVault.save(context, secret) }
                        .fold({ "；Token 已在本机加密保存。" }, { "；本次读取成功，但本机加密保存失败，请检查设备安全存储。" })
                } else {
                    TokenVault.clear(context)
                    ""
                }
                status = "已读取主订阅 custom/gkd.json5；${groupSourceNote} 订阅 ID、version、checkUpdateUrl 不会被修改。$tokenSaveNote"
                refreshSafeMergeTitles()
            } catch (t: Throwable) {
                error = t.message ?: "读取主订阅失败"
            } finally { busy = false }
        }
    }

    fun buildPreview(
        aiAncestorOverrides: Map<Int, Int> = emptyMap(),
        aiAttempted: Boolean = false,
        mergeAuditApproved: Boolean = false
    ) {
        val snap = snapshot ?: run { error = "请先导入快照"; return }
        val selectedNodes = snap.nodes.filter { it.id in selectedNodeIds }
        val nodeById = snap.allNodes.associateBy { it.id }
        fun isAncestor(candidate: SnapshotNode, node: SnapshotNode): Boolean {
            var parent = node.parentId?.let { nodeById[it] }
            val visited = mutableSetOf<Int>()
            while (parent != null && visited.add(parent.id)) {
                if (parent.id == candidate.id) return true
                parent = parent.parentId?.let { nodeById[it] }
            }
            return false
        }
        fun clickableParentOf(node: SnapshotNode): SnapshotNode? {
            val recommendedId = aiAncestorOverrides[node.id]
            if (recommendedId != null) {
                val candidate = nodeById[recommendedId]
                return candidate?.takeIf { it.clickable && isAncestor(it, node) }
            }
            var parent = node.parentId?.let { nodeById[it] }
            while (parent != null) {
                if (parent.clickable) return parent
                parent = parent.parentId?.let { nodeById[it] }
            }
            return null
        }
        if (!coordinateMode && selectedNodes.isEmpty()) { error = "请至少选择一个可点击控件"; return }
        if (coordinateMode && coordinatePoint == null) { error = "请先在截图上点选坐标位置"; return }
        if (coordinateMode && selectedNodeIds.isEmpty()) { error = "坐标位置没有命中可用节点，请点击控件内部后再生成规则。"; return }
        if (coordinateMode && snap.allNodes.isEmpty()) { error = "该快照没有任何可匹配的无障碍节点。GKD 坐标动作仍需要一个规则匹配节点作为触发条件，当前无法生成可靠的自动触发规则。"; return }
        val source = subscriptionText ?: run { error = "请先读取主订阅"; return }
        val title = if (mode == "new") newTitle.trim() else existingTitle.trim()
        if (title.isBlank()) { error = "规则标题不能为空"; return }
        if (mode == "new" && title in groupNames) { error = "该标题已存在，请选择添加到已有标题组或修改标题"; return }
        if (mode == "merge" && title !in safeMergeTitles) {
            error = "该标题组未通过安全审核，不能添加规则。请重新读取主订阅或新建独立标题。"
            return
        }
        try {
            val root = JsonParser.parseString(source).asJsonObject
            val apps = root.getAsJsonArray("apps") ?: JsonArray().also { root.add("apps", it) }
            val app = apps.firstOrNull { it.asJsonObject.get("id")?.asString == snap.packageName }?.asJsonObject
                ?: JsonObject().apply { addProperty("id", snap.packageName); addProperty("name", snap.appName); add("groups", JsonArray()) }.also { apps.add(it) }
            val groups = app.getAsJsonArray("groups") ?: JsonArray().also { app.add("groups", it) }
            // 已发布标题可能只存在于 dist，不存在于 custom。
            // 此时在 custom 中创建同包名、同标题的补充组，由订阅整合器按 appId + groupName 合并。
            val group = if (mode == "merge") groups.firstOrNull {
                it.asJsonObject.get("name")?.asString == title
            }?.asJsonObject else null
            val snapshotUrl = snap.snapshotId?.let { "https://i.gkd.li/i/$it" }
            val duplicateSelections = mutableListOf<String>()
            val selectorChecks = selectedNodes.associateWith { node ->
                val parent = if (node.clickable) null else clickableParentOf(node)
                if (parent == null) snap.selectorChecks[node.id] ?: node.bestSelector(snap.allNodes)
                else node.bestSelectorWithClickableAncestor(parent, snap.allNodes)
            }
            if (!coordinateMode) {
                val invalid = selectedNodes.filter { node ->
                    if (node.clickable) selectorChecks[node]?.second != 1
                    else {
                        val parent = clickableParentOf(node)
                        parent == null || node.bestSelectorWithClickableAncestor(parent, snap.allNodes).second != 1
                    }
                }
                if (invalid.isNotEmpty()) {
                    if (!aiAttempted) {
                        val savedKey = arkApiKey.trim().ifBlank { ArkApiKeyVault.load(context).orEmpty() }
                        if (arkEnabled && savedKey.isNotBlank()) {
                            val requestedIds = invalid.map { it.id }.toSet()
                            val selectedAtRequest = selectedNodeIds.toSet()
                            arkBusy = true
                            error = null
                            arkAnalysis = "本地定位存在歧义，正在请求火山方舟推荐真实可点击祖先…"
                            scope.launch {
                                try {
                                    val result = withContext(Dispatchers.IO) {
                                        ArkResponsesClient.analyzeAmbiguity(savedKey, snap.packageName, snap.allNodes, requestedIds)
                                    }
                                    val raw = result.text.substringAfter("JSON", result.text).trim()
                                    val jsonText = raw.substring(raw.indexOf('{').coerceAtLeast(0))
                                    val root = JsonParser.parseString(jsonText).asJsonObject
                                    val analysis = root.get("analysis")?.asString ?: "AI 未提供文字分析。"
                                    val recommendations = root.getAsJsonArray("recommendations") ?: JsonArray()
                                    val overrides = mutableMapOf<Int, Int>()
                                    recommendations.forEach { element ->
                                        runCatching {
                                            val item = element.asJsonObject
                                            val targetId = item.get("targetNodeId").asInt
                                            val ancestorId = item.get("clickableAncestorId").asInt
                                            val target = snap.allNodes.firstOrNull { it.id == targetId }
                                            val ancestor = snap.allNodes.firstOrNull { it.id == ancestorId }
                                            if (targetId in requestedIds && target != null && ancestor != null &&
                                                ancestor.clickable && isAncestor(ancestor, target) && targetId !in overrides) {
                                                overrides[targetId] = ancestorId
                                            }
                                        }
                                    }
                                    ArkApiKeyVault.save(context, savedKey)
                                    if (snapshot !== snap || selectedNodeIds != selectedAtRequest) {
                                        arkAnalysis = "$analysis\n\n快照或所选节点已变化，未应用本次建议。"
                                        showArkAnalysisDialog = true
                                        return@launch
                                    }
                                    if (overrides.isEmpty()) {
                                        arkAnalysis = "$analysis\n\n没有可通过本地验证的可点击祖先建议，未生成规则。"
                                        showArkAnalysisDialog = true
                                        arkStatus = "AI 未给出可验证的祖先建议。"
                                        return@launch
                                    }
                                    arkAnalysis = "$analysis\n\n正在逐条执行本地唯一性复核（${overrides.size} 条候选）…"
                                    buildPreview(overrides, true)
                                    val rejected = requestedIds - overrides.keys
                                    val verifiedText = if (rejected.isEmpty()) {
                                        "本地复核已完成；只有唯一匹配的候选才会进入预览。"
                                    } else {
                                        "未获得有效建议的目标节点：${rejected.joinToString()}。"
                                    }
                                    arkAnalysis = "$analysis\n\n$verifiedText"
                                    showArkAnalysisDialog = true
                                    arkStatus = verifiedText
                                } catch (t: Throwable) {
                                    arkAnalysis = "AI 推荐解析失败，未使用任何 AI 建议生成规则：${t.message ?: "未知错误"}"
                                    showArkAnalysisDialog = true
                                    arkStatus = arkAnalysis.orEmpty()
                                } finally { arkBusy = false }
                            }
                        } else {
                            error = "有 ${invalid.size} 个所选节点无法唯一定位；请配置并启用火山方舟，或调整节点。"
                        }
                    } else {
                        error = "AI 推荐的祖先经过本地复核后仍存在非唯一匹配（${invalid.size} 个）。为避免误点，已阻止生成。"
                        arkAnalysis = "${arkAnalysis.orEmpty()}\n\n本地唯一性复核未通过：${invalid.map { it.id }.joinToString()}。"
                        showArkAnalysisDialog = true
                    }
                    return
                }
            }
            val newRules = if (coordinateMode) {
                val point = requireNotNull(coordinatePoint)
                val anchor = snap.allNodes.firstOrNull { it.id in selectedNodeIds } ?: throw IllegalArgumentException("坐标位置没有对应的已选节点，请重新点选。")
                    ?: throw IllegalArgumentException("快照中没有可用的触发锚点节点，无法生成坐标规则")
                val anchorCheck = anchor.bestSelector(snap.allNodes)
                if (anchorCheck.second != 1) {
                    error = "坐标规则的触发锚点也无法唯一匹配（${anchorCheck.second} 个）。请选择具有唯一属性的节点后再使用坐标模式。"
                    return
                }
                val px = (point.x * 10000f).toInt() / 10000f
                val py = (point.y * 10000f).toInt() / 10000f
                listOf(JsonObject().apply {
                    addProperty("matches", anchorCheck.first)
                    addProperty("matchRoot", true)
                    addProperty("action", "clickCenter")
                    add("position", JsonObject().apply {
                        addProperty("x", "screenWidth*$px")
                        addProperty("y", "screenHeight*$py")
                    })
                    if (snapshotUrl != null) addProperty("snapshotUrls", snapshotUrl)
                })
            } else selectedNodes.map { node ->
                val childSelector = selectorChecks[node]?.first ?: node.bestSelector(snap.allNodes).first
                val parent = if (node.clickable) null else clickableParentOf(node)
                val matches = if (parent == null) childSelector else node.bestSelectorWithClickableAncestor(parent, snap.allNodes).first
                val duplicateGroups = groups.mapNotNull { ge -> runCatching {
                    val g = ge.asJsonObject; val activity = g.get("activityIds")
                    val activityMatches = snap.activityId.isBlank() || activity == null || activity.isJsonNull ||
                        (activity.isJsonArray && activity.asJsonArray.any { it.asString == snap.activityId }) ||
                        (!activity.isJsonArray && activity.asString == snap.activityId)
                    val exists = activityMatches && (g.getAsJsonArray("rules") ?: JsonArray()).any { e ->
                        val r = e.asJsonObject
                        r.get("matches")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.trim() == matches.trim() &&
                            (r.get("action")?.asString ?: "click") == "click"
                    }
                    if (exists) g.get("name")?.asString ?: "未命名规则组" else null
                }.getOrNull() }.distinct()
                if (duplicateGroups.isNotEmpty()) duplicateSelections += "${node.displayName} → ${duplicateGroups.joinToString("、")}"
                JsonObject().apply {
                    addProperty("matches", matches)
                    if (parent != null) addProperty("matchRoot", true)
                    addProperty("action", "click")
                    if (snapshotUrl != null) addProperty("snapshotUrls", snapshotUrl)
                }
            }
            if (mode == "merge") {
                val candidate = RuleTitleMergeSafety.collectCandidates(
                    snap.packageName, snap.activityId, publishedSubscriptionText, source
                ).firstOrNull { it.name == title }
                    ?: run { error = "目标标题组已无法定位，请重新读取主订阅。"; return }
                val assessment = RuleTitleMergeSafety.assess(candidate.group, candidate.allGroups, snap.activityId, newRules)
                if (assessment.verdict == RuleTitleMergeVerdict.BLOCKED) {
                    error = "二次安全审核未通过，已阻止添加：${assessment.reasons.joinToString("；")}"
                    return
                }
                if (assessment.verdict == RuleTitleMergeVerdict.NEEDS_AI && !mergeAuditApproved) {
                    val savedKey = arkApiKey.trim().ifBlank { ArkApiKeyVault.load(context).orEmpty() }
                    if (!arkEnabled || savedKey.isBlank()) {
                        error = "本地二次审核存在不确定项，且方舟 AI 未配置或已关闭。为避免误添加，请新建独立标题。"
                        return
                    }
                    arkBusy = true
                    mergeTitleStatus = "目标标题组二次安全审核中，正在请求方舟 AI…"
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) {
                                ArkResponsesClient.auditRuleTitleMerge(
                                    savedKey, snap.packageName, snap.activityId,
                                    candidate.group, candidate.allGroups, newRules
                                )
                            }
                            val decision = RuleTitleMergeSafety.parseAiDecision(result.text)
                            val hardCheck = RuleTitleMergeSafety.assess(candidate.group, candidate.allGroups, snap.activityId, newRules)
                            if (decision.first == "SAFE" && hardCheck.verdict != RuleTitleMergeVerdict.BLOCKED) {
                                mergeTitleStatus = "方舟 AI 复核通过；正在重新执行本地硬性检查…"
                                buildPreview(aiAncestorOverrides, aiAttempted, true)
                            } else {
                                error = "方舟 AI 未能确认该标题组可以安全添加规则，已阻止操作。\n${decision.second.joinToString("；").ifBlank { "审核结果不明确或存在风险" }}"
                                mergeTitleStatus = "二次安全审核未通过，请新建独立标题。"
                            }
                        } catch (t: Throwable) {
                            error = "方舟 AI 复核失败，已阻止添加：${t.message ?: "未知错误"}。请新建独立标题。"
                            mergeTitleStatus = "AI 复核失败，未放行合并。"
                        } finally {
                            arkBusy = false
                        }
                    }
                    return
                }
            }
            val staged = newRules.map { rule ->
                StagedRule(
                    id = UUID.randomUUID().toString(),
                    appId = snap.packageName,
                    appName = snap.appName,
                    groupName = title,
                    mode = mode,
                    activityId = snap.activityId,
                    rule = rule.deepCopy()
                )
            }
            stagedCandidate = staged
            certificationReport = null
            preview = buildString {
                appendLine("暂存预览（尚未写入 GitHub）")
                appendLine("应用：${snap.appName} (${snap.packageName})")
                appendLine("规则组：$title（${if (mode == "new") "新建独立标题" else "添加到已有标题组"}）")
                appendLine("本次准备暂存：${staged.size} 条规则")
                if (coordinateMode) {
                    val point = requireNotNull(coordinatePoint)
                    val anchor = snap.allNodes.firstOrNull { it.id in selectedNodeIds } ?: throw IllegalArgumentException("坐标位置没有对应的已选节点，请重新点选。")
                    ?: throw IllegalArgumentException("快照中没有可用的触发锚点节点，无法生成坐标规则")
                    val previewAnchorCheck = anchor.bestSelector(snap.allNodes)
                    appendLine("屏幕坐标比例：X=${(point.x * 10000f).toInt() / 10000f}，Y=${(point.y * 10000f).toInt() / 10000f}")
                    appendLine("触发锚点：${anchor.className} · node ${anchor.id}；选择器：${previewAnchorCheck.first}")
                    appendLine("动作：clickCenter + position；matchRoot=true")
                } else selectedNodes.forEachIndexed { index, node ->
                    val check = selectorChecks[node] ?: (node.toSelector() to 0)
                    appendLine("${index + 1}. ${node.displayName} · node ${node.id}")
                    appendLine("   选择器：${check.first}")
                    appendLine("   快照内匹配数：${check.second}")
                    if (!node.clickable) appendLine("   文字节点：将关联到最近的可点击父节点执行点击")
                }
                appendLine("Activity：${snap.activityId.ifBlank { "未指定" }}")
                appendLine("快照：${snapshotUrl ?: "无"}")
                if (duplicateSelections.isNotEmpty()) {
                    appendLine()
                    appendLine("重复提示（加入暂存前请确认）：")
                    duplicateSelections.forEach { appendLine("• $it") }
                }
                appendLine()
                appendLine("加入暂存后可以继续导入其他应用快照；所有暂存规则将在最后统一检查并上传。")
                appendLine("订阅 ID、version、checkUpdateUrl 不会被修改。")
            }
            status = "已生成 ${staged.size} 条规则的暂存预览，请确认后加入暂存区。"
        } catch (t: Throwable) { error = t.message ?: "生成预览失败" }
    }
    fun runCandidateCertification() {
        val candidate = stagedCandidate ?: run { error = "当前没有可认证的规则"; return }
        certificationBusy = true
        certificationReport = null
        scope.launch {
            val report = withContext(Dispatchers.IO) { GkdRuleCertification.certify(candidate) }
            certificationReport = report
            certificationBusy = false
            status = if (report.passed) "联网认证通过：${report.checkedRules} 条规则，可以加入暂存区。" else "联网认证未通过：请查看认证报告，修正后重新认证。"
        }
    }

    fun addCandidateToStaging() {
        val candidate = stagedCandidate ?: run { error = "当前没有可暂存的规则"; return }
        if (certificationReport?.passed != true) { error = "请先完成联网认证；认证未通过的规则不能加入暂存区。"; return }
        val existingFingerprints = stagedRules.map { "${it.appId}|${it.groupName}|${it.rule.get("matches")?.toString()}|${it.rule.get("action")?.toString()}" }.toSet()
        val additions = candidate.filter { item ->
            "${item.appId}|${item.groupName}|${item.rule.get("matches")?.toString()}|${item.rule.get("action")?.toString()}" !in existingFingerprints
        }
        if (additions.isEmpty()) {
            error = "这些规则已在暂存区中，未重复添加。"
            return
        }
        stagedRules = stagedRules + additions
        StagingStore.save(context, stagedRules)
        selectedStagedIds = emptySet()
        stagedCandidate = null
        certificationReport = null
        preview = null
        pendingText = null
        status = "已加入暂存区：新增 ${additions.size} 条，当前共 ${stagedRules.size} 条规则。"
    }

    fun deleteStaged(ids: Set<String>) {
        stagedRules = stagedRules.filterNot { it.id in ids }
        selectedStagedIds = selectedStagedIds - ids
        StagingStore.save(context, stagedRules)
    }

    fun commitChanges() {
        val secret = token.trim()
        if (stagedRules.isEmpty()) { error = "暂存区没有规则"; return }
        val source = subscriptionText ?: run { error = "请先读取主订阅"; return }
        val publishedSource = publishedSubscriptionText.orEmpty()
        val sha = contentSha ?: run { error = "缺少文件 SHA，请重新读取主订阅"; return }
        busy = true
        error = null
        scope.launch {
            try {
                val mergedContent = withContext(Dispatchers.Default) {
                    val root = JsonParser.parseString(source).asJsonObject
                    val apps = root.getAsJsonArray("apps") ?: JsonArray().also { root.add("apps", it) }
                    stagedRules.forEach { item ->
                        val app = apps.firstOrNull { it.asJsonObject.get("id")?.asString == item.appId }?.asJsonObject
                            ?: JsonObject().apply {
                                addProperty("id", item.appId)
                                addProperty("name", item.appName)
                                add("groups", JsonArray())
                            }.also { apps.add(it) }
                        val groups = app.getAsJsonArray("groups") ?: JsonArray().also { app.add("groups", it) }
                        // Multiple staged rules may target the same newly-created group.
                        // Reuse the group added by the first staged rule instead of creating one group per rule.
                        val group = groups.firstOrNull {
                            it.asJsonObject.get("name")?.asString == item.groupName
                        }?.asJsonObject
                        val publishedTarget = if (item.mode == "merge") {
                            publishedSource.takeIf { it.isNotBlank() }?.let { published ->
                                runCatching {
                                    JsonParser.parseString(published).asJsonObject.getAsJsonArray("apps")
                                        ?.firstOrNull { it.asJsonObject.get("id")?.asString == item.appId }
                                        ?.asJsonObject?.getAsJsonArray("groups")
                                        ?.firstOrNull { it.asJsonObject.get("name")?.asString == item.groupName }
                                        ?.asJsonObject
                                }.getOrNull()
                            }
                        } else null
                        val target = group ?: (publishedTarget?.deepCopy() ?: JsonObject()).apply {
                            val nextGroupKey = (groups.mapNotNull { entry -> runCatching { entry.asJsonObject.get("key")?.asInt }.getOrNull() }.maxOrNull() ?: -1) + 1
                            if (get("key") == null || get("key").isJsonNull) addProperty("key", nextGroupKey)
                            addProperty("name", item.groupName)
                            if (get("enable") == null) addProperty("enable", true)
                            if (get("desc") == null) addProperty("desc", "由 GKD 快照管理器依据用户导入的真实快照生成；提交前由用户确认。")
                            add("rules", JsonArray())
                        }
                        if (target.get("key") == null || target.get("key").isJsonNull) {
                            val nextGroupKey = (groups.mapNotNull { entry -> runCatching { entry.asJsonObject.get("key")?.asInt }.getOrNull() }.maxOrNull() ?: -1) + 1
                            target.addProperty("key", nextGroupKey)
                        }
                        val rules = target.getAsJsonArray("rules") ?: JsonArray().also { target.add("rules", it) }
                        val candidate = item.rule.deepCopy()
                        val matches = candidate.get("matches")?.toString()
                        val action = candidate.get("action")?.asString ?: "click"
                        val duplicate = rules.any { old ->
                            old.isJsonObject &&
                                old.asJsonObject.get("matches")?.toString() == matches &&
                                (old.asJsonObject.get("action")?.asString ?: "click") == action
                        }
                        if (!duplicate) {
                            // Rule keys are unique across the app, not merely within the destination group.
                            val allRuleKeys = linkedSetOf<Int>()
                            listOf(source, publishedSource).forEach { text ->
                                runCatching {
                                    val appGroups = JsonParser.parseString(text).asJsonObject.getAsJsonArray("apps")
                                        ?.firstOrNull { it.asJsonObject.get("id")?.asString == item.appId }
                                        ?.asJsonObject?.getAsJsonArray("groups")
                                    appGroups?.forEach { groupElement ->
                                        groupElement.asJsonObject.getAsJsonArray("rules")?.forEach { ruleElement ->
                                            runCatching { ruleElement.asJsonObject.get("key")?.asInt }
                                                .getOrNull()?.let(allRuleKeys::add)
                                        }
                                    }
                                }
                            }
                            val nextKey = (allRuleKeys.maxOrNull() ?: -1) + 1
                            candidate.addProperty("key", nextKey)
                            rules.add(candidate)
                        }
                        if (group == null) groups.add(target)
                        // Never mutate a destination group's Activity restriction while appending a rule.
                        // Doing so would silently broaden or narrow every existing rule in that group.
                    }
                    GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root) + "\n"
                }
                val uploadCertification = withContext(Dispatchers.IO) {
                    GkdRuleCertification.certifyMergedSubscription(stagedRules, mergedContent)
                }
                if (!uploadCertification.passed) {
                    throw IllegalStateException("上传前联网认证未通过，已阻止写入主订阅。\n" + uploadCertification.displayText())
                }
                val commitSha = withContext(Dispatchers.IO) { GitHubFiles.write(secret, mergedContent, sha) }
                subscriptionText = mergedContent
                contentSha = null
                stagedRules = emptyList()
                StagingStore.save(context, stagedRules)
                selectedStagedIds = emptySet()
                stagedCandidate = null
                preview = "提交成功。所有暂存规则已写入 $TARGET_PATH。\n\n正在跟踪主订阅构建进度。"
                status = "GitHub 提交成功，暂存区已清空，正在等待主订阅构建。"
                buildProgress = SubscriptionBuildProgress("等待构建启动", "源文件已提交，正在等待 GitHub Actions…")
                launch {
                    SubscriptionBuildMonitor.watch(commitSha, secret) { progress -> buildProgress = progress }
                }
            } catch (t: Throwable) {
                error = t.message ?: "提交失败"
            } finally { busy = false }
        }
    }


    MaterialTheme(colorScheme = lightColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF087E8B))) {
        Scaffold(topBar = { TopAppBar(title = { Text(if (showManager) "规则管理" else "规则添加", fontWeight = FontWeight.Bold) }, actions = { TextButton(onClick = { showManager = !showManager }) { Text(if (showManager) "规则添加" else "规则管理") } }) }) { padding ->
            if (showManager) {
                Box(Modifier.padding(padding)) {
                    RuleManagementScreen(token = token, onTokenChange = { token = it })
                }
            } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    Card {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("快照批次", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                TextButton(onClick = { showClearSnapshotConfirm = true }, enabled = snapshot != null && !busy) { Text("清理快照") }
                            }
                            Text(if (snapshot == null) "当前没有载入快照" else "当前快照：${snapshot?.appName} · ${snapshot?.packageName}", style = MaterialTheme.typography.bodySmall)
                            HorizontalDivider()
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column {
                                    Text("规则暂存区", fontWeight = FontWeight.Bold)
                                    Text("${stagedRules.map { it.appId }.distinct().size} 个应用 · ${stagedRules.size} 条规则", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                }
                                TextButton(onClick = { showClearStagingConfirm = true }, enabled = stagedRules.isNotEmpty() && !busy) { Text("清空暂存") }
                            }
                            if (stagedRules.isNotEmpty()) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = {
                                        selectedStagedIds = if (selectedStagedIds.size == stagedRules.size) emptySet() else stagedRules.map { it.id }.toSet()
                                    }, modifier = Modifier.weight(1f)) { Text(if (selectedStagedIds.size == stagedRules.size) "取消全选" else "全选") }
                                    OutlinedButton(onClick = { deleteStaged(selectedStagedIds) }, enabled = selectedStagedIds.isNotEmpty(), modifier = Modifier.weight(1f)) { Text("删除所选") }
                                }
                                stagedRules.groupBy { it.appId }.forEach { (appId, appRules) ->
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Text("${appRules.first().appName} · ${appRules.size} 条", fontWeight = FontWeight.SemiBold)
                                            TextButton(onClick = { deleteStaged(appRules.map { it.id }.toSet()) }) { Text("删除此应用") }
                                        }
                                        appRules.forEach { item ->
                                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                                                Checkbox(checked = item.id in selectedStagedIds, onCheckedChange = { checked ->
                                                    selectedStagedIds = if (checked) selectedStagedIds + item.id else selectedStagedIds - item.id
                                                }, enabled = !busy)
                                                Column(Modifier.weight(1f).padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    Text(item.groupName, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                                                    Text(item.rule.get("matches")?.toString()?.trim('"') ?: "无 matches", style = MaterialTheme.typography.bodySmall)
                                                }
                                                TextButton(onClick = { deleteStaged(setOf(item.id)) }, enabled = !busy) { Text("删除") }
                                            }
                                        }
                                    }
                                }
                                Button(onClick = { commitChanges() }, enabled = !busy && subscriptionText != null && contentSha != null, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (busy) "正在上传…" else "统一检查并上传全部暂存规则（${stagedRules.size}）")
                                }
                                if (subscriptionText == null) Text("请先导入一个快照并读取主订阅，随后即可统一上传暂存规则。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                            } else {
                                Text("暂存区为空。每次选好规则后加入暂存，可清理快照继续处理下一个应用。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                            }
                        }
                    }
                }
                item {
                    Card {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("1. 导入快照", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text("选择 GKD 导出的 ZIP，解析应用信息、Activity 和控件节点。")
                            Button(
                                onClick = { picker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
                                enabled = !busy, modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.CloudUpload, null)
                                Spacer(Modifier.width(8.dp))
                                Text("选择 GKD 快照 ZIP")
                            }
                            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }
                snapshot?.let { snap ->
                    item {
                        Card {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text("快照识别", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                Text("${snap.appName} · ${snap.packageName}")
                                Text("Activity：${snap.activityId.ifBlank { "未提供" }}", style = MaterialTheme.typography.bodySmall)
                                Text("快照 ID：${snap.snapshotId ?: "未提供"}", style = MaterialTheme.typography.bodySmall)
                                Text("选择真正需要点击的控件；不要选择广告图片主体。", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    item {
                        SnapshotVisualPicker(
                            snapshot = snap,
                            selectedNodeIds = selectedNodeIds,
                            onSelectionChange = { selectedNodeIds = it },
                            focusedNodeId = focusedNodeId,
                            onFocusedNodeChange = { focusedNodeId = it },
                            coordinateMode = coordinateMode,
                            coordinatePoint = coordinatePoint,
                            onCoordinateChange = { point ->
                                coordinatePoint = point
                                val bitmap = snap.screenshot
                                if (bitmap != null) {
                                    val px = point.x * bitmap.width
                                    val py = point.y * bitmap.height
                                    val hit = snap.allNodes.asSequence().filter { node ->
                                        node.visible && node.bounds?.contains(px, py) == true
                                    }.minByOrNull { it.bounds?.area ?: Long.MAX_VALUE }
                                    if (hit != null) {
                                        val target = if (hit.clickable) hit else {
                                            var parent = hit.parentId?.let { id -> snap.allNodes.firstOrNull { it.id == id } }
                                            while (parent != null && !parent.clickable) {
                                                parent = parent.parentId?.let { id -> snap.allNodes.firstOrNull { it.id == id } }
                                            }
                                            parent
                                        }
                                        val selectedTarget = target ?: hit
                                        focusedNodeId = selectedTarget.id
                                        selectedNodeIds = setOf(selectedTarget.id)
                                        status = if (target != null && target.id != hit.id) "已自动勾选 N${target.id}（由子节点 N${hit.id} 关联到可点击父节点）。" else "已自动勾选 N${hit.id}。"
                                    } else {
                                        focusedNodeId = null
                                        selectedNodeIds = emptySet()
                                        status = "该位置没有命中带 bounds 的无障碍节点，请调整点击位置。"
                                    }
                                }
                            },
                            selectorChecks = snap.selectorChecks
                        )
                    }
                    item {
                        if (arkAnalysis != null) {
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("AI 结构分析结果", fontWeight = FontWeight.Bold)
                                    Text(arkAnalysis!!, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                val key = arkApiKey.trim().ifBlank { ArkApiKeyVault.load(context).orEmpty() }
                                if (!arkEnabled) {
                                    arkStatus = "AI 总开关已关闭；当前仅使用本地解析。"
                                } else if (key.isBlank()) {
                                    arkStatus = "请先在火山方舟 AI 辅助区域填写并保存 API Key。"
                                } else if (selectedNodeIds.isEmpty()) {
                                    arkStatus = "请先选择需要分析的节点。"
                                } else {
                                    arkBusy = true
                                    arkAnalysis = null
                                    scope.launch {
                                        try {
                                            val result = withContext(Dispatchers.IO) {
                                                ArkResponsesClient.analyzeAmbiguity(key, snap.packageName, snap.allNodes, selectedNodeIds)
                                            }
                                            arkAnalysis = result.text
                                            showArkAnalysisDialog = true
                                            ArkApiKeyVault.save(context, key)
                                            arkStatus = "AI 结构分析完成；规则仍需通过本地唯一性检查。"
                                        } catch (t: Throwable) {
                                            arkStatus = t.message ?: "AI 分析失败；请继续使用本地解析。"
                                            arkAnalysis = arkStatus
                                            showArkAnalysisDialog = true
                                        } finally { arkBusy = false }
                                    }
                                }
                            },
                            enabled = arkEnabled && !arkBusy && selectedNodeIds.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(if (!arkEnabled) "AI 已关闭" else if (arkBusy) "AI 正在分析…" else "AI 分析已选节点及关联结构") }
                    }
                    item {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("2. 控件选择模式", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { selectedNodeIds = snap.nodes.map { it.id }.toSet() }) { Text("全选") }
                                TextButton(onClick = { selectedNodeIds = emptySet() }) { Text("清空") }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(selected = !coordinateMode, onClick = { coordinateMode = false; coordinatePoint = null }, label = { Text("无障碍节点模式") })
                            Spacer(Modifier.width(8.dp))
                            FilterChip(selected = coordinateMode, onClick = { coordinateMode = true; selectedNodeIds = emptySet() }, label = { Text("坐标强制点击") })
                        }
                        Text(if (coordinateMode) "在截图点选目标位置，将自动命中并高亮对应节点。坐标按屏幕宽高比例保存。" else "已选择 ${selectedNodeIds.size} 个节点（含文字节点）；文字节点会关联最近的可点击父节点。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        if (!coordinateMode) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { showUnselectedNodes = !showUnselectedNodes }) {
                                    Text(if (showUnselectedNodes) "仅显示已选控件" else "展开其余 ${snap.nodes.count { it.id !in selectedNodeIds }} 个控件")
                                }
                                TextButton(onClick = { expandedNodeIds = snap.nodes.map { it.id }.toSet() }) { Text("展开详情") }
                                TextButton(onClick = { expandedNodeIds = emptySet() }) { Text("折叠详情") }
                            }
                        }
                    }
                    val visibleNodes = if (showUnselectedNodes) snap.nodes else snap.nodes.filter { it.id in selectedNodeIds }
                    if (!showUnselectedNodes && visibleNodes.size < snap.nodes.size) {
                        item {
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("已折叠 ${snap.nodes.size - visibleNodes.size} 个未勾选控件", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    TextButton(onClick = { showUnselectedNodes = true }) { Text("展开") }
                                }
                            }
                        }
                    }
                    items(visibleNodes, key = { it.id }) { node ->
                        val checked = node.id in selectedNodeIds
                        val focused = node.id == focusedNodeId
                        Card(
                            colors = CardDefaults.cardColors(containerColor = if (checked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth().selectable(
                                selected = checked,
                                onClick = {
                                    focusedNodeId = node.id
                                    selectedNodeIds = if (checked) selectedNodeIds - node.id else selectedNodeIds + node.id
                                }
                            )
                        ) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = checked, onCheckedChange = null)
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        Text(node.displayName, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                        Text("${node.className} · node ${node.id}", style = MaterialTheme.typography.bodySmall, maxLines = 1)
                                    }
                                    TextButton(
                                        onClick = {
                                            expandedNodeIds = if (node.id in expandedNodeIds) expandedNodeIds - node.id else expandedNodeIds + node.id
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                    ) { Text(if (node.id in expandedNodeIds) "收起" else "展开") }
                                }
                                Text("ID：${node.viewId ?: "无"} · 文本：${node.text?.takeIf { it.isNotBlank() } ?: node.desc?.takeIf { it.isNotBlank() } ?: "无"}", style = MaterialTheme.typography.bodySmall, maxLines = 2)
                                if (node.id in expandedNodeIds) {
                                    if (!node.desc.isNullOrBlank()) Text("描述：${node.desc}", style = MaterialTheme.typography.bodySmall)
                                    if (!node.text.isNullOrBlank()) Text("文本：${node.text}", style = MaterialTheme.typography.bodySmall)
                                    Text("坐标：${node.bounds ?: "快照未提供"}", style = MaterialTheme.typography.bodySmall)
                                    Text("父节点：${node.parentId ?: "未知"} · 子节点：${node.childCount} · 长按：${node.longClickable} · 可用：${node.enabled}", style = MaterialTheme.typography.bodySmall)
                                    val selectorCheck = snap.selectorChecks[node.id] ?: (node.toSelector() to 0)
                                    Text("实际规则选择器：${selectorCheck.first}", style = MaterialTheme.typography.labelSmall)
                                    Text("完整选择器路径匹配：${selectorCheck.second} 个${if (selectorCheck.second == 1) "（唯一）" else "（有歧义）"}", style = MaterialTheme.typography.labelSmall,
                                        color = if (selectorCheck.second == 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
                item {
                    Card {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("火山方舟 AI 辅助", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text("模型：Doubao-Seed-2.2-turbo（预置推理接入点）", style = MaterialTheme.typography.bodySmall)
                            Text("本地解析始终优先。仅发送已选节点及相关祖先链、同级节点、子节点和必要的容器上下文，不上传整份快照；AI 不会直接生成或绕过唯一性校验。", style = MaterialTheme.typography.bodySmall)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Switch(
                                    checked = arkEnabled,
                                    onCheckedChange = { enabled ->
                                        arkEnabled = enabled
                                        context.getSharedPreferences("ark_settings", Context.MODE_PRIVATE)
                                            .edit().putBoolean("enabled", enabled).apply()
                                        if (!enabled) {
                                            arkAnalysis = null
                                            arkStatus = "AI 已关闭；所有识别仅使用本地解析。"
                                        } else {
                                            arkStatus = "AI 已开启；本地无法可靠定位时才调用方舟。"
                                        }
                                    }
                                )
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text("AI 总开关")
                                    Text(if (arkEnabled) "开启：分析选中节点及关联结构" else "关闭：完全不调用云端 AI", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            OutlinedTextField(
                                value = arkApiKey,
                                onValueChange = { arkApiKey = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("火山方舟 API Key") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Button(
                                    onClick = {
                                        if (arkApiKey.isBlank()) {
                                            ArkApiKeyVault.clear(context)
                                            arkStatus = "请先填写 API Key。"
                                        } else {
                                            runCatching { ArkApiKeyVault.save(context, arkApiKey.trim()) }
                                                .onSuccess { arkStatus = "API Key 已加密保存在本机。" }
                                                .onFailure { arkStatus = it.message ?: "API Key 保存失败。" }
                                        }
                                    },
                                    modifier = Modifier.weight(1f)
                                ) { Text("加密保存") }
                                OutlinedButton(
                                    onClick = {
                                        ArkApiKeyVault.clear(context)
                                        arkApiKey = ""
                                        arkStatus = "已清除本机保存的 API Key。"
                                    },
                                    modifier = Modifier.weight(1f)
                                ) { Text("清除密钥") }
                            }
                            OutlinedButton(
                                onClick = {
                                    val key = arkApiKey.trim()
                                    if (key.isBlank()) {
                                        arkStatus = "请先填写 API Key。"
                                    } else {
                                        arkBusy = true
                                        arkStatus = "正在测试方舟连接…"
                                        scope.launch {
                                            try {
                                                val result = withContext(Dispatchers.IO) { ArkResponsesClient.testConnection(key) }
                                                ArkApiKeyVault.save(context, key)
                                                arkStatus = "连接成功，API Key 已加密保存。模型响应：${result.text.take(100)}"
                                            } catch (t: Throwable) {
                                                arkStatus = t.message ?: "连接失败；本地解析不受影响。"
                                            } finally { arkBusy = false }
                                        }
                                    }
                                },
                                enabled = arkEnabled && !arkBusy,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(if (!arkEnabled) "AI 已关闭" else if (arkBusy) "正在连接…" else "测试连接并保存") }
                            Text(arkStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                            Text("接口：火山方舟 Responses API · 额度受限时不自动切换其他服务。", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                item {
                    Card {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("3. 连接主订阅仓库", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text("需要 GitHub Fine-grained Token，并授予目标仓库 Contents: Read and write。勾选后会使用 Android Keystore 在本机加密保存。")
                            OutlinedTextField(
                                value = token, onValueChange = { token = it }, modifier = Modifier.fillMaxWidth(),
                                label = { Text("GitHub Token") }, singleLine = true,
                                visualTransformation = PasswordVisualTransformation()
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = rememberToken,
                                    onCheckedChange = { checked ->
                                        rememberToken = checked
                                        if (!checked) TokenVault.clear(context)
                                    }
                                )
                                Text("记住 Token（本机加密保存）")
                            }
                            Button(
                                onClick = { loadSubscription() }, enabled = !busy && snapshot != null,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("读取主订阅规则") }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        TokenVault.clear(context)
                                        token = ""
                                        rememberToken = false
                                        status = "已清除本机保存的 Token，请重新输入。"
                                    },
                                    modifier = Modifier.weight(1f)
                                ) { Text("清除已保存 Token") }
                                OutlinedButton(
                                    onClick = { token = ""; TokenVault.clear(context); rememberToken = false },
                                    modifier = Modifier.weight(1f)
                                ) { Text("更换 Token") }
                            }
                            Text("仓库：$TARGET_REPO", style = MaterialTheme.typography.bodySmall)
                            Text("文件：$TARGET_PATH", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (subscriptionText != null) {
                    item {
                        Card {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("4. 规则标题", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                Text(groupSourceNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(mode == "new", { mode = "new" }); Text("新建独立标题")
                                    Spacer(Modifier.width(14.dp))
                                    RadioButton(
                                        selected = mode == "merge",
                                        onClick = { if (safeMergeTitles.isNotEmpty()) mode = "merge" },
                                        enabled = safeMergeTitles.isNotEmpty()
                                    )
                                    Text("添加到已有标题组")
                                }
                                Text(
                                    if (mergeTitleBusy) "正在审核可添加标题组…" else mergeTitleStatus,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (safeMergeTitles.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary
                                )
                                if (mode == "new") {
                                    OutlinedTextField(
                                        value = newTitle,
                                        onValueChange = { newTitle = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        label = { Text("新规则标题") },
                                        placeholder = { Text("例如：其它-快照导入-弹窗关闭") },
                                        singleLine = true
                                    )
                                } else {
                                    ExposedDropdownMenuBox(
                                        expanded = menuExpanded, onExpandedChange = { menuExpanded = it }
                                    ) {
                                        OutlinedTextField(
                                            value = existingTitle, onValueChange = {}, readOnly = true,
                                            label = { Text("选择已有规则标题") },
                                            modifier = Modifier.menuAnchor().fillMaxWidth()
                                        )
                                        ExposedDropdownMenu(
                                            expanded = menuExpanded, onDismissRequest = { menuExpanded = false }
                                        ) {
                                            safeMergeTitles.forEach { name ->
                                                DropdownMenuItem(text = { Text(name) }, onClick = {
                                                    existingTitle = name
                                                    menuExpanded = false
                                                })
                                            }
                                        }
                                    }
                                    if (safeMergeTitles.isEmpty()) Text(
                                        "没有通过安全审核的可添加标题组。请新建独立标题；不会提供强制添加入口。",
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                                Button(
                                    onClick = { buildPreview() },
                                    enabled = !busy && snapshot != null && (if (coordinateMode) coordinatePoint != null && selectedNodeIds.isNotEmpty() else selectedNodeIds.isNotEmpty()) &&
                                        (mode == "new" || (safeMergeTitles.isNotEmpty() && existingTitle in safeMergeTitles)),
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text(if (coordinateMode) "生成坐标点击规则预览" else if (selectedNodeIds.size > 1) "生成批量预览（${selectedNodeIds.size} 条）" else "生成修改预览") }
                            }
                        }
                    }
                }
                preview?.let { text ->
                    item {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("5. 检查并确认", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                Text(text, style = MaterialTheme.typography.bodySmall)
                                if (stagedCandidate != null) {
                                    OutlinedButton(
                                        onClick = { runCandidateCertification() },
                                        enabled = !busy && !certificationBusy,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(if (certificationBusy) "正在联网认证…" else "联网认证规则")
                                    }
                                    certificationReport?.let { report ->
                                        Text(
                                            report.displayText(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (report.passed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                        )
                                    }
                                    Button(
                                        onClick = { addCandidateToStaging() },
                                        enabled = !busy && !certificationBusy && certificationReport?.passed == true,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("加入暂存区（${stagedCandidate?.size ?: 0} 条）")
                                    }
                                }
                            }
                        }
                    }
                }
        buildProgress?.let { p ->
                    item {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("主订阅构建：${p.phase}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text(p.detail, style = MaterialTheme.typography.bodySmall)
                                p.fraction?.let { LinearProgressIndicator(progress = { it.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth()) }
                                if (p.finished && p.success == true) {
                                    Text("GitHub Actions 构建已完成。请到 GKD 更新订阅；实际加载和点击效果仍需在 GKD 中验证。", color = MaterialTheme.colorScheme.primary)
                                }
                                p.runUrl?.let { url ->
                                    TextButton(onClick = { uriHandler.openUri(url) }) { Text("查看 GitHub 构建详情") }
                                }
                            }
                        }
                    }
                }
                item {
                    Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
                item {
                    Text(
                        "提交只写入自定义规则源文件；主订阅构建仍由原仓库 GitHub Actions 负责。",
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
                if (showArkAnalysisDialog) {
            AlertDialog(
                onDismissRequest = { showArkAnalysisDialog = false },
                title = { Text("AI 结构分析结果") },
                text = { Text(arkAnalysis.orEmpty(), style = MaterialTheme.typography.bodyMedium) },
                confirmButton = { TextButton(onClick = { showArkAnalysisDialog = false }) { Text("知道了") } }
            )
        }
        if (showClearSnapshotConfirm) {
            AlertDialog(
                onDismissRequest = { showClearSnapshotConfirm = false },
                title = { Text("清理当前快照？") },
                text = { Text("只清理当前快照、节点和预览数据；规则暂存区及主订阅内容不会受到影响。") },
                confirmButton = {
                    TextButton(onClick = {
                        snapshot = null
                        selectedNodeIds = emptySet()
                        focusedNodeId = null
                        coordinateMode = false
                        coordinatePoint = null
                        stagedCandidate = null
                        preview = null
                        pendingText = null
                        showClearSnapshotConfirm = false
                        status = "当前快照已清理；暂存区规则已保留，可以导入下一批快照。"
                    }) { Text("确认清理") }
                },
                dismissButton = { TextButton(onClick = { showClearSnapshotConfirm = false }) { Text("取消") } }
            )
        }
        if (showClearStagingConfirm) {
            AlertDialog(
                onDismissRequest = { showClearStagingConfirm = false },
                title = { Text("清空全部暂存规则？") },
                text = { Text("这只会删除本机暂存区中的规则，不会影响已经上传到主订阅的内容。") },
                confirmButton = {
                    TextButton(onClick = {
                        stagedRules = emptyList()
                        selectedStagedIds = emptySet()
                        StagingStore.save(context, stagedRules)
                        showClearStagingConfirm = false
                    }) { Text("清空暂存") }
                },
                dismissButton = { TextButton(onClick = { showClearStagingConfirm = false }) { Text("取消") } }
            )
        }
            }
        }
    }
}

private object GitHubFiles {
    fun read(token: String): Pair<String, String> {
        val request = Request.Builder().url(API_FILE)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("Authorization", "Bearer $token").get().build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(
                "GitHub 读取失败 HTTP ${response.code}：${apiMessage(body)}"
            )
            val json = JSONObject(body)
            val raw = Base64.decode(json.getString("content").replace("\n", ""), Base64.DEFAULT)
            return raw.toString(Charsets.UTF_8) to json.getString("sha")
        }
    }

    fun write(token: String, content: String, sha: String): String {
        val payload = JSONObject()
            .put("message", "feat: import GKD snapshot rule via Snapshot Manager")
            .put("content", Base64.encodeToString(content.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
            .put("sha", sha)
        val request = Request.Builder().url(API_FILE)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("Authorization", "Bearer $token")
            .put(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(
                "GitHub 提交失败 HTTP ${response.code}：${apiMessage(body)}"
            )
            return JSONObject(body).getJSONObject("commit").getString("sha")
        }
    }
    private fun apiMessage(body: String): String =
        runCatching { JSONObject(body).optString("message", body.take(300)) }.getOrDefault(body.take(300))
}
