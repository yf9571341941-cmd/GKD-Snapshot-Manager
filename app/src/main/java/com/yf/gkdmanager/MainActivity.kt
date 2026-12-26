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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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

private const val TARGET_REPO = "yf9571341941-cmd/Personal-GKD-only-YF"
private const val TARGET_PATH = "incoming/gkd.json5"
private const val PUBLISHED_DIST = "https://raw.githubusercontent.com/yf9571341941-cmd/Personal-GKD-only-YF/main/dist/gkd.json5"
private const val API_FILE = "https://api.github.com/repos/$TARGET_REPO/contents/$TARGET_PATH"

private fun isUsefulSnapshotNode(node: SnapshotNode, snapshot: SnapshotResult): Boolean {
    if (!node.visible) return false
    if (!node.text.isNullOrBlank() || !node.desc.isNullOrBlank()) return true
    val simpleClass = node.className.substringAfterLast('.')
    val isContainer = simpleClass in setOf(
        "View", "ViewGroup", "FrameLayout", "LinearLayout", "RelativeLayout",
        "ConstraintLayout", "CoordinatorLayout", "DrawerLayout", "ScrollView",
        "HorizontalScrollView", "NestedScrollView", "RecyclerView"
    ) || simpleClass.endsWith("Layout")
    val screenArea = snapshot.screenshot?.let { it.width.toLong() * it.height.toLong() }
    val isScreenFilling = screenArea != null && node.bounds?.area?.let { it >= screenArea * 85 / 100 } == true
    // Full-screen roots and non-interactive layout wrappers are structural context,
    // not useful default choices. Keep smaller actionable containers available.
    if (isContainer && isScreenFilling) return false
    if (isContainer && !node.clickable && !node.longClickable) return false
    return node.enabled && (node.clickable || node.longClickable)
}
private val http = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
    .writeTimeout(30, TimeUnit.SECONDS).build()

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { SnapshotManagerScreen() }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun SnapshotManagerScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<SnapshotResult?>(null) }
    var selectedNodeIds by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var focusedNodeId by remember { mutableStateOf<Int?>(null) }
    var expandedNodeIds by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var expandedHierarchyNodeIds by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var showUnselectedNodes by remember { mutableStateOf(false) }
    var showUselessNodes by remember { mutableStateOf(false) }
    var coordinateMode by remember { mutableStateOf(false) }
    var coordinatePoint by remember { mutableStateOf<CoordinatePoint?>(null) }
    var token by remember { mutableStateOf(TokenVault.load(context).orEmpty()) }
    var rememberToken by remember { mutableStateOf(TokenVault.hasSaved(context)) }
    var arkApiKey by remember { mutableStateOf(ArkApiKeyVault.load(context).orEmpty()) }
    var arkBusy by remember { mutableStateOf(false) }
    var arkStatus by remember { mutableStateOf(if (ArkApiKeyVault.hasSaved(context)) "API Key 已在本机加密保存。" else "尚未配置火山方舟 API Key。") }
    var arkAnalysis by remember { mutableStateOf<String?>(null) }
    var aiRuleIntent by remember { mutableStateOf("") }
    var arkRecommendations by remember { mutableStateOf<Map<Int, Pair<Int, String>>>(emptyMap()) }
    var selectedArkRecommendations by remember { mutableStateOf<Map<Int, Int>>(emptyMap()) }
    var showArkAnalysisDialog by remember { mutableStateOf(false) }
    var showMergeCautionDialog by remember { mutableStateOf(false) }
    var mergeCautionReason by remember { mutableStateOf("") }
    var showNodeRiskDialog by remember { mutableStateOf(false) }
    var nodeRiskReason by remember { mutableStateOf("") }
    var pendingNodeRiskOverrides by remember { mutableStateOf<Map<Int, Int>>(emptyMap()) }
    var arkEnabled by remember {
        mutableStateOf(context.getSharedPreferences("ark_settings", Context.MODE_PRIVATE).getBoolean("enabled", true))
    }
    var mode by remember { mutableStateOf("merge") }
    var newTitle by remember { mutableStateOf("") }
    var existingTitle by remember { mutableStateOf("") }
    var groupNames by remember { mutableStateOf<List<String>>(emptyList()) }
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
    var error by remember { mutableStateOf<String?>(null) }
    var stagedRules by remember { mutableStateOf(StagingStore.load(context)) }
    var selectedStagedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showClearSnapshotConfirm by remember { mutableStateOf(false) }
    var showClearStagingConfirm by remember { mutableStateOf(false) }
    var stagedCandidate by remember { mutableStateOf<List<StagedRule>?>(null) }
    var certificationReport by remember { mutableStateOf<GkdCertificationReport?>(null) }
    var certificationBusy by remember { mutableStateOf(false) }
    var showLocalRuleExport by remember { mutableStateOf(false) }
    var localRuleGroupName by remember { mutableStateOf("开屏广告") }
    var localRuleNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var localRuleText by remember { mutableStateOf("") }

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
                    expandedHierarchyNodeIds = emptySet()
                    showUnselectedNodes = false
                    showUselessNodes = false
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

    fun runAiRuleProposal() {
        val snap = snapshot ?: run { arkStatus = "请先导入 GKD 快照。"; return }
        val key = arkApiKey.trim().ifBlank { ArkApiKeyVault.load(context).orEmpty() }
        val intent = aiRuleIntent.trim()
        if (!arkEnabled) { arkStatus = "AI 总开关已关闭。"; return }
        if (key.isBlank()) { arkStatus = "请先填写并加密保存火山方舟 API Key。"; return }
        if (intent.isBlank()) { arkStatus = "请描述希望自动处理的弹窗、广告或控件。"; return }
        arkBusy = true
        arkAnalysis = null
        arkRecommendations = emptyMap()
        selectedArkRecommendations = emptyMap()
        scope.launch {
            try {
                val (proposalText, validation, repairAttempts) = withContext(Dispatchers.IO) {
                    var proposal = ArkResponsesClient.proposeRuleFromSnapshot(
                        apiKey = key,
                        userIntent = intent,
                        packageName = snap.packageName,
                        activityId = snap.activityId,
                        nodes = snap.allNodes,
                        screenshot = snap.screenshot
                    )
                    var checked = AiRuleProposalValidator.validate(
                        proposal.text, snap.packageName, snap.activityId, snap.allNodes
                    )
                    var attempts = 0
                    val maxAttempts = 2
                    while (
                        checked.status == AiProposalValidationStatus.REJECTED &&
                        checked.repairableByAi &&
                        attempts < maxAttempts &&
                        !proposal.quotaExhausted
                    ) {
                        attempts++
                        val repaired = ArkResponsesClient.repairRuleProposal(
                            apiKey = key,
                            userIntent = intent,
                            packageName = snap.packageName,
                            activityId = snap.activityId,
                            nodes = snap.allNodes,
                            previousProposal = proposal.text,
                            validationErrors = checked.reasons,
                            attempt = attempts
                        )
                        if (repaired.quotaExhausted || repaired.text.isBlank()) break
                        proposal = repaired
                        checked = AiRuleProposalValidator.validate(
                            proposal.text, snap.packageName, snap.activityId, snap.allNodes
                        )
                    }
                    Triple(proposal.text, checked, attempts)
                }
                val targetId = validation.targetNodeId
                val clickId = validation.clickTargetNodeId
                if (validation.status == AiProposalValidationStatus.SNAPSHOT_MATCHED &&
                    targetId != null && clickId != null &&
                    snap.nodes.any { it.id == targetId }
                ) {
                    val root = JsonParser.parseString(proposalText).asJsonObject
                    val explanation = root.get("explanation")?.takeIf { it.isJsonPrimitive }?.asString
                        ?: "AI 已生成候选规则。"
                    selectedNodeIds = setOf(targetId)
                    focusedNodeId = targetId
                    arkAnalysis = buildString {
                        appendLine(explanation)
                        appendLine("官方 GKD 引擎：语法解析通过。")
                        appendLine("官方 GKD 引擎：类型检查通过。")
                        appendLine("官方 GKD 引擎：语义目标起点 ID：${validation.matchedStartNodeIds.joinToString()}；动作节点 ID：${validation.matchedNodeIds.joinToString()}。")
                        appendLine("实机运行验证：${if (validation.runtimeVerified) "已验证" else "尚未验证"}。")
                        appendLine("选择器来源：${if (validation.selectorSource == "AI") "AI 候选" else "本地兜底"}。")
                        appendLine("AI 有限自动修复：${repairAttempts}/2 次。")
                        appendLine("候选选择器：${validation.selector}")
                        validation.reasons.forEach { appendLine("• $it") }
                        root.getAsJsonArray("evidence")?.forEach { appendLine("证据：${it.asString}") }
                        root.getAsJsonArray("uncertainties")?.forEach { appendLine("待确认：${it.asString}") }
                    }.trim()
                    arkRecommendations = mapOf(
                        targetId to (clickId to "自然语言规则提案已通过快照节点身份、应用、Activity、点击祖先关系及官方 GKD 引擎语法、类型和匹配检查；实机运行未验证。")
                    )
                    selectedArkRecommendations = emptyMap()
                    showArkAnalysisDialog = true
                    ArkApiKeyVault.save(context, key)
                    arkStatus = "AI 候选已通过官方 GKD 选择器解析、类型检查及快照唯一匹配（自动修复 ${repairAttempts} 次）；实机运行尚未验证。请检查并确认，之后仍需规则认证。"
                } else {
                    arkAnalysis = buildString {
                        appendLine(validation.reasons.joinToString("\n").ifBlank { "AI 未能提供可安全验证的规则候选。" })
                        appendLine("AI 有限自动修复：${repairAttempts}/2 次。")
                    }.trim()
                    arkRecommendations = emptyMap()
                    selectedArkRecommendations = emptyMap()
                    arkStatus = when (validation.status) {
                        AiProposalValidationStatus.NEEDS_USER_INPUT -> "AI 需要更多信息：${arkAnalysis}"
                        AiProposalValidationStatus.REJECTED -> "候选规则被本地验证器拒绝：${arkAnalysis}"
                        AiProposalValidationStatus.SNAPSHOT_MATCHED -> "候选节点不在当前可选节点列表，已拒绝。"
                    }
                }
            } catch (t: Throwable) {
                arkStatus = t.message ?: "AI 规则提案失败；原有手动规则流程仍可使用。"
                arkAnalysis = arkStatus
                arkRecommendations = emptyMap()
            } finally { arkBusy = false }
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
                groupNames = if (publishedText != null) {
                    RuleTitleMergeSafety.collectCandidates(
                        snapshot?.packageName.orEmpty(), snapshot?.activityId.orEmpty(), publishedText, loaded.first
                    ).map { it.name }
                } else {
                    emptyList()
                }
                groupSourceNote = if (publishedText != null) {
                    "标题目录来自已发布 dist 完整订阅，并补充 custom 自定义标题。"
                } else {
                    "未能读取 dist 完整订阅；当前仅显示 custom 自定义标题，请检查网络后重新读取。"
                }
                existingTitle = groupNames.firstOrNull().orEmpty()
                val tokenSaveNote = if (rememberToken) {
                    runCatching { TokenVault.save(context, secret) }
                        .fold({ "；Token 已在本机加密保存。" }, { "；本次读取成功，但本机加密保存失败，请检查设备安全存储。" })
                } else {
                    TokenVault.clear(context)
                    ""
                }
                status = "已读取专属订阅个人规则文件；${groupSourceNote} 仅发布个人规则，规则实际变更后版本号由构建流程自动递增。$tokenSaveNote"
            } catch (t: Throwable) {
                error = t.message ?: "读取主订阅失败"
            } finally { busy = false }
        }
    }

    fun buildPreview(
        aiAncestorOverrides: Map<Int, Int> = emptyMap(),
        aiAttempted: Boolean = false,
        titleAuditApproved: Boolean = false,
        nodeRiskApproved: Boolean = false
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
                return candidate?.takeIf { it.clickable && (it.id == node.id || isAncestor(it, node)) }
            }
            var parent = node.parentId?.let { nodeById[it] }
            while (parent != null) {
                if (parent.clickable) return parent
                parent = parent.parentId?.let { nodeById[it] }
            }
            return null
        }
        // An explicit AI choice must take precedence over the node's own clickable flag.
        // Invalid explicit choices fail closed instead of silently falling back to another target.
        fun clickTargetOf(node: SnapshotNode): SnapshotNode? {
            if (aiAncestorOverrides.containsKey(node.id)) return clickableParentOf(node)
            return if (node.clickable) node else clickableParentOf(node)
        }
        if (!coordinateMode && selectedNodes.isEmpty()) { error = "请至少选择一个可点击控件"; return }
        if (coordinateMode && coordinatePoint == null) { error = "请先在截图上点选坐标位置"; return }
        if (coordinateMode && selectedNodeIds.isEmpty()) { error = "坐标点已设置，但还没有唯一触发锚点。请从下方节点列表选择一个可唯一匹配的节点，再生成坐标规则。"; return }
        if (coordinateMode && snap.allNodes.isEmpty()) { error = "该快照没有任何可匹配的无障碍节点。GKD 坐标动作仍需要一个规则匹配节点作为触发条件，当前无法生成可靠的自动触发规则。"; return }
        val source = subscriptionText ?: run { error = "请先读取主订阅"; return }
        val title = if (mode == "new") newTitle.trim() else existingTitle.trim()
        if (title.isBlank()) { error = "规则标题不能为空"; return }
        if (mode == "new" && title in groupNames) { error = "该标题已存在，请选择添加到已有标题组或修改标题"; return }
        if (mode == "merge" && title !in groupNames) {
            error = "请选择当前应用下已有的标题组。"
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
            val clickTargets = selectedNodes.associateWith(::clickTargetOf)
            val selectorChecks = selectedNodes.associateWith { node ->
                val target = clickTargets[node]
                if (target == null || target.id == node.id) snap.selectorChecks[node.id] ?: node.bestSelector(snap.allNodes)
                else node.bestSelectorWithClickableAncestor(target, snap.allNodes)
            }
            if (!coordinateMode) {
                val invalid = selectedNodes.filter { node ->
                    val target = clickTargets[node]
                    target == null || selectorChecks[node]?.second != 1
                }
                if (invalid.isNotEmpty()) {
                    error = "有 ${invalid.size} 个所选节点无法在当前快照中唯一定位。为避免生成可能误点的规则，已阻止生成；请重新选择节点，或主动使用 AI 分析后再人工确认。"
                    return
                }
            }
            if (!coordinateMode) {
                val validationResults = selectedNodes.map { node ->
                    val target = clickTargets[node]
                    val check = selectorChecks[node] ?: (node.toSelector() to 0)
                    NodeValidator.validate(
                        node = node,
                        allNodes = snap.allNodes,
                        selector = check.first,
                        matchCount = check.second,
                        clickTarget = target,
                        screenshotWidth = snap.screenshot?.width ?: 0,
                        screenshotHeight = snap.screenshot?.height ?: 0
                    )
                }
                val unavailable = validationResults.filter { it.status == NodeValidationStatus.UNAVAILABLE }
                if (unavailable.isNotEmpty()) {
                    val details = unavailable.flatMap { it.reasons }.distinct().joinToString("；")
                    error = "节点无法安全定位，已阻止生成：$details。请重新选择节点。"
                    return
                }
                val needsConfirmation = validationResults.filter { it.status == NodeValidationStatus.NEEDS_CONFIRMATION }
                if (needsConfirmation.isNotEmpty() && !nodeRiskApproved) {
                    pendingNodeRiskOverrides = aiAncestorOverrides
                    nodeRiskReason = needsConfirmation.flatMap { result ->
                        val nodeLabel = selectedNodes.firstOrNull { it.id == result.clickTargetId }?.displayName
                        result.reasons.map { reason -> "${nodeLabel ?: "所选节点"}：$reason" }
                    }.distinct().joinToString("\n")
                    showNodeRiskDialog = true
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
                val anchorValidation = NodeValidator.validate(
                    node = anchor,
                    allNodes = snap.allNodes,
                    selector = anchorCheck.first,
                    matchCount = anchorCheck.second,
                    clickTarget = if (anchor.clickable) anchor else clickableParentOf(anchor),
                    screenshotWidth = snap.screenshot?.width ?: 0,
                    screenshotHeight = snap.screenshot?.height ?: 0
                )
                if (anchorValidation.status != NodeValidationStatus.STRUCTURE_VERIFIED) {
                    error = "坐标规则触发锚点存在风险，已阻止生成：${anchorValidation.reasons.joinToString("；")}。请重新选择唯一且范围明确的锚点。"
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
                val target = clickTargets[node]
                val parent = target?.takeIf { it.id != node.id }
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
            val mergeReviewNotice = if (mode == "merge") {
                val candidate = RuleTitleMergeSafety.collectCandidates(
                    snap.packageName, snap.activityId, publishedSubscriptionText, source
                ).firstOrNull { it.name == title }
                val assessment = candidate?.let {
                    RuleTitleMergeSafety.assess(it.group, it.allGroups, snap.activityId, newRules)
                }
                buildString {
                    appendLine("人工检查提示：本次直接加入已有标题组，不再自动拦截功能分类或执行范围审核。")
                    appendLine("请你自行确认新规则与目标组用途相符，并留意 Activity、组级配置及重复规则。")
                    assessment?.reasons?.takeIf { it.isNotEmpty() }?.forEach {
                        appendLine("• $it")
                    }
                    if (candidate == null) appendLine("• 未能完整读取目标组审核信息；请重点检查目标标题组结构。")
                }.trim()
            } else null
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
                mergeReviewNotice?.let {
                    appendLine()
                    appendLine(it)
                }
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
                appendLine("本订阅只发布个人规则；规则实际变更后，版本号由构建流程自动递增。")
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

    fun buildLocalRuleText(): String {
        val candidate = stagedCandidate ?: throw IllegalStateException("当前没有可导出的规则")
        val snap = snapshot ?: throw IllegalStateException("当前快照已失效，请重新导入")
        val groupName = localRuleGroupName.trim()
        require(groupName.isNotBlank()) { "标题组名称不能为空" }
        require(candidate.isNotEmpty()) { "没有可导出的规则" }
        require(localRuleNames.size == candidate.size) { "规则名称数量不匹配" }
        require(localRuleNames.all { it.trim().isNotBlank() }) { "每条规则都必须填写规则名" }

        val app = JsonObject().apply {
            addProperty("id", snap.packageName)
            addProperty("name", snap.appName)
            add("groups", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("key", 0)
                    addProperty("name", groupName)
                    addProperty("desc", "由规则添加 APP 生成的本地规则")
                    addProperty("enable", true)
                    if (candidate.first().activityId.isNotBlank()) {
                        add("activityIds", JsonArray().apply { add(candidate.first().activityId) })
                    }
                    add("rules", JsonArray().apply {
                        candidate.forEachIndexed { index, item ->
                            val rule = item.rule.deepCopy()
                            rule.addProperty("key", index)
                            rule.addProperty("name", localRuleNames[index].trim())
                            add(rule)
                        }
                    })
                })
            })
        }
        return GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(app) + "\n"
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
                // Snapshot the public version immediately before writing the custom rules.
                // A newer published version after upload confirms the subscription update.
                val previousPublishedVersion = SubscriptionBuildMonitor.readPublishedVersion()
                val uploadedStagedIds = stagedRules.map { it.id }.toSet()
                val commitSha = withContext(Dispatchers.IO) { GitHubFiles.write(secret, mergedContent, sha) }
                subscriptionText = mergedContent
                contentSha = null
                stagedCandidate = null
                preview = "提交成功。规则已写入 $TARGET_PATH。\n\n正在等待主订阅公开版本号递增；确认更新后才清理暂存记录。"
                status = "GitHub 源文件提交成功，暂存规则暂时保留，正在等待公开版本号发生变化。"
                buildProgress = SubscriptionBuildProgress("等待主订阅版本更新", "已记录上传前版本：$previousPublishedVersion；正在等待公开版本号发生变化…")
                launch {
                    val expectedRules = stagedRules.map { item ->
                        PublishedRuleExpectation(item.appId, item.rule.get("matches")?.toString().orEmpty())
                    }
                    SubscriptionBuildMonitor.watch(previousPublishedVersion, commitSha, expectedRules) { progress ->
                        buildProgress = progress
                        if (progress.finished && progress.success == true) {
                            stagedRules = stagedRules.filterNot { it.id in uploadedStagedIds }
                            StagingStore.save(context, stagedRules)
                            selectedStagedIds = selectedStagedIds - uploadedStagedIds
                            status = "检测到主订阅公开版本号发生变化；本次暂存规则已清理，可以在 GKD 更新订阅。"
                        } else if (progress.finished && progress.success == false) {
                            status = "尚未确认主订阅版本更新；暂存规则已保留，可稍后重试。"
                        }
                    }
                }
            } catch (t: Throwable) {
                error = t.message ?: "提交失败"
            } finally { busy = false }
        }
    }


    MaterialTheme(colorScheme = lightColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF087E8B))) {
        Scaffold(topBar = { TopAppBar(title = { Text("规则添加", fontWeight = FontWeight.Bold) }) }) { padding ->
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
                                if (subscriptionText == null) Text("请先导入快照并读取专属订阅，随后即可统一上传暂存规则。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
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
                                        // Keep any manually selected unique trigger anchor. The
                                        // coordinate action can target a point that has no node bounds.
                                        status = if (selectedNodeIds.isNotEmpty()) {
                                            "坐标点未命中节点；保留已选触发锚点 N${selectedNodeIds.first()}，可继续生成坐标规则。"
                                        } else {
                                            "坐标点未命中节点；可从下方节点列表手动选择一个唯一触发锚点，再生成坐标规则。"
                                        }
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
                                            val parsed = runCatching { JsonParser.parseString(result.text).asJsonObject }.getOrNull()
                                            val analysisText = parsed?.get("analysis")?.takeIf { it.isJsonPrimitive }?.asString
                                                ?: "AI 已完成节点关系分析。请逐项查看可用方案并自行选择；AI 不会自动应用。"
                                            val recommendationMap = linkedMapOf<Int, Pair<Int, String>>()
                                            parsed?.getAsJsonArray("recommendations")?.forEach { element ->
                                                runCatching {
                                                    val item = element.asJsonObject
                                                    val targetId = item.get("targetNodeId").asInt
                                                    val clickTargetId = item.get("clickTargetId")?.takeIf { it.isJsonPrimitive }?.asInt
                                                        ?: item.get("clickableAncestorId")?.asInt
                                                        ?: return@runCatching
                                                    val reason = item.get("reason")?.asString.orEmpty()
                                                    val target = snap.allNodes.firstOrNull { it.id == targetId }
                                                    val clickTarget = snap.allNodes.firstOrNull { it.id == clickTargetId }
                                                    var parent = target?.parentId?.let { id -> snap.allNodes.firstOrNull { it.id == id } }
                                                    var validAncestor = false
                                                    val visited = mutableSetOf<Int>()
                                                    while (parent != null && visited.add(parent.id)) {
                                                        if (parent.id == clickTargetId) { validAncestor = true; break }
                                                        parent = parent.parentId?.let { id -> snap.allNodes.firstOrNull { it.id == id } }
                                                    }
                                                    val validSelf = targetId == clickTargetId && target?.clickable == true
                                                    if (targetId in selectedNodeIds && clickTarget?.clickable == true && (validSelf || validAncestor)) {
                                                        recommendationMap[targetId] = clickTargetId to reason
                                                    }
                                                }
                                            }
                                            // Deterministic local fallback: a clickable selected target is a valid
                                            // click target even when it has no clickable ancestor. If not, use the
                                            // nearest clickable ancestor; never substitute a sibling/container.
                                            selectedNodeIds.forEach { targetId ->
                                                if (targetId !in recommendationMap) {
                                                    val target = snap.allNodes.firstOrNull { it.id == targetId } ?: return@forEach
                                                    if (target.clickable && target.enabled && target.visible) {
                                                        recommendationMap[targetId] = targetId to "目标节点自身可点击、可见且已启用；无需寻找可点击祖先。"
                                                    } else {
                                                        var parent = target.parentId?.let { id -> snap.allNodes.firstOrNull { it.id == id } }
                                                        val visited = mutableSetOf<Int>()
                                                        while (parent != null && visited.add(parent.id)) {
                                                            if (parent.clickable && parent.enabled && parent.visible) {
                                                                recommendationMap[targetId] = parent.id to "AI 未提供可验证方案；本地结构检查找到最近的可点击祖先，可先生成预览并检查点击范围。"
                                                                break
                                                            }
                                                            parent = parent.parentId?.let { id -> snap.allNodes.firstOrNull { it.id == id } }
                                                        }
                                                    }
                                                }
                                            }
                                            arkAnalysis = analysisText
                                            arkRecommendations = recommendationMap
                                            selectedArkRecommendations = emptyMap()
                                            showArkAnalysisDialog = true
                                            ArkApiKeyVault.save(context, key)
                                            arkStatus = if (recommendationMap.isEmpty()) "没有可直接点击的目标或祖先。可切换坐标强制点击：先选唯一触发锚点，再在截图上点目标位置；AI 不会伪造坐标。" else "AI/本地分析已找到 ${recommendationMap.size} 项候选方案；请选择后再应用。"
                                        } catch (t: Throwable) {
                                            arkStatus = t.message ?: "AI 分析失败；请继续使用本地解析。"
                                            arkAnalysis = arkStatus
                                            arkRecommendations = emptyMap()
                                            selectedArkRecommendations = emptyMap()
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
                                TextButton(onClick = { selectedNodeIds = snap.nodes.filter { isUsefulSnapshotNode(it, snap) }.map { it.id }.toSet() }) { Text("全选可用") }
                                TextButton(onClick = { selectedNodeIds = emptySet() }) { Text("清空") }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(selected = !coordinateMode, onClick = { coordinateMode = false; coordinatePoint = null }, label = { Text("无障碍节点模式") })
                            Spacer(Modifier.width(8.dp))
                            FilterChip(selected = coordinateMode, onClick = { coordinateMode = true; selectedNodeIds = emptySet() }, label = { Text("坐标强制点击") })
                        }
                        Text(if (coordinateMode) "在截图点选目标位置，将自动命中并高亮对应节点。坐标按屏幕宽高比例保存。" else "已选择 " + selectedNodeIds.size + " 个节点（含文字节点）；文字节点会关联最近的可点击父节点。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        if (!coordinateMode) {
                            val usefulCount = snap.nodes.count { isUsefulSnapshotNode(it, snap) }
                            val uselessCount = snap.allNodes.count { !isUsefulSnapshotNode(it, snap) }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { showUnselectedNodes = !showUnselectedNodes }) {
                                    Text(if (showUnselectedNodes) "仅显示已选择可用控件" else "展开其余 " + (usefulCount - selectedNodeIds.count { id -> snap.nodes.any { it.id == id && isUsefulSnapshotNode(it, snap) } }).coerceAtLeast(0) + " 个可用节点")
                                }
                                val allUsefulDetailsExpanded = snap.nodes.filter { isUsefulSnapshotNode(it, snap) }.all { it.id in expandedNodeIds }
                                TextButton(onClick = {
                                    expandedNodeIds = if (allUsefulDetailsExpanded) emptySet()
                                    else snap.nodes.filter { isUsefulSnapshotNode(it, snap) }.map { it.id }.toSet()
                                }) { Text(if (allUsefulDetailsExpanded) "折叠详情" else "展开详情") }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { showUselessNodes = !showUselessNodes }) {
                                    Text(if (showUselessNodes) "收起无用节点" else "单独展开无用节点（" + uselessCount + "）")
                                }
                            }
                        }
                    }
                    val childrenByParent = snap.allNodes.filter { it.parentId != null }.groupBy { it.parentId!! }
                    if (!coordinateMode) {
                        val usefulNodes = snap.nodes.filter { isUsefulSnapshotNode(it, snap) }
                        val usefulIds = usefulNodes.map { it.id }.toSet()
                        val uselessNodes = snap.allNodes.filter { !isUsefulSnapshotNode(it, snap) }
                        val visibleNodes = run {
                            val output = mutableListOf<Pair<SnapshotNode, Int>>()
                            val visited = mutableSetOf<Int>()
                            fun visit(node: SnapshotNode, depth: Int) {
                                if (!visited.add(node.id)) return
                                val show = node.id in usefulIds && (showUnselectedNodes || node.id in selectedNodeIds)
                                if (show) output += node to depth
                                val nextDepth = if (show) depth + 1 else depth
                                // Traverse hidden structural ancestors so useful descendants remain discoverable.
                                if (node.id in expandedHierarchyNodeIds || !show) {
                                    childrenByParent[node.id].orEmpty().forEach { child -> visit(child, nextDepth) }
                                }
                            }
                            snap.allNodes.filter { it.parentId == null }.forEach { visit(it, 0) }
                            snap.allNodes.filter { it.id !in visited }.forEach { visit(it, 0) }
                            output
                        }
                        if (visibleNodes.isEmpty()) {
                            item {
                                Text(
                                    if (showUnselectedNodes) "当前快照没有识别到可用节点。" else "当前没有已选可用控件。点击“展开其余可用节点”浏览。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp)
                                )
                            }
                        }
                        items(visibleNodes, key = { "useful-" + it.first.id }) { (node, depth) ->
                            val bringIntoViewRequester = remember { BringIntoViewRequester() }
                            val checked = node.id in selectedNodeIds
                            LaunchedEffect(focusedNodeId == node.id) {
                                if (focusedNodeId == node.id) bringIntoViewRequester.bringIntoView()
                            }
                            Card(
                                colors = CardDefaults.cardColors(containerColor = if (checked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant),
                                modifier = Modifier.fillMaxWidth().bringIntoViewRequester(bringIntoViewRequester).selectable(
                                    selected = checked,
                                    onClick = {
                                        focusedNodeId = node.id
                                        selectedNodeIds = if (checked) selectedNodeIds - node.id else selectedNodeIds + node.id
                                    }
                                )
                            ) {
                                Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(Modifier.padding(start = (depth * 12).dp), verticalAlignment = Alignment.CenterVertically) {
                                        val hasChildren = childrenByParent[node.id].orEmpty().isNotEmpty()
                                        if (hasChildren) {
                                            TextButton(onClick = {
                                                expandedHierarchyNodeIds = if (node.id in expandedHierarchyNodeIds) expandedHierarchyNodeIds - node.id else expandedHierarchyNodeIds + node.id
                                            }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                                                Text(if (node.id in expandedHierarchyNodeIds) "⌄" else "›")
                                            }
                                        } else Spacer(Modifier.width(36.dp))
                                        Checkbox(checked = checked, onCheckedChange = null)
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                            Text(node.displayName, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                            Text(node.className + " · node " + node.id, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                                        }
                                        TextButton(
                                            onClick = {
                                                expandedNodeIds = if (node.id in expandedNodeIds) expandedNodeIds - node.id else expandedNodeIds + node.id
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                        ) { Text(if (node.id in expandedNodeIds) "收起" else "展开") }
                                    }
                                    Text("ID：" + (node.viewId ?: "无") + " · 文本：" + (node.text?.takeIf { it.isNotBlank() } ?: node.desc?.takeIf { it.isNotBlank() } ?: "无"), style = MaterialTheme.typography.bodySmall, maxLines = 2)
                                    if (node.id in expandedNodeIds) {
                                        if (!node.desc.isNullOrBlank()) Text("描述：" + node.desc, style = MaterialTheme.typography.bodySmall)
                                        if (!node.text.isNullOrBlank()) Text("文本：" + node.text, style = MaterialTheme.typography.bodySmall)
                                        Text("坐标：" + (node.bounds?.toString() ?: "快照未提供"), style = MaterialTheme.typography.bodySmall)
                                        Text("父节点：" + (node.parentId?.toString() ?: "未知") + " · 子节点：" + node.childCount + " · 长按：" + node.longClickable + " · 可用：" + node.enabled, style = MaterialTheme.typography.bodySmall)
                                        val selectorCheck = snap.selectorChecks[node.id] ?: (node.toSelector() to 0)
                                        Text("实际规则选择器：" + selectorCheck.first, style = MaterialTheme.typography.labelSmall)
                                        Text("完整选择器路径匹配：" + selectorCheck.second + " 个" + if (selectorCheck.second == 1) "（唯一）" else "（有歧义）", style = MaterialTheme.typography.labelSmall,
                                            color = if (selectorCheck.second == 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                        if (showUselessNodes) {
                            item {
                                Text("无用节点（单独展开）· 以下内容默认隐藏，仅供排查层级，不会混入可用节点列表。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
                            }
                            items(uselessNodes, key = { "useless-" + it.id }) { node ->
                                val checked = node.id in selectedNodeIds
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
                                            Column(Modifier.weight(1f)) {
                                                Text(node.displayName.ifBlank { "无属性节点" }, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                                Text(node.className + " · node " + node.id, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                                            }
                                            TextButton(onClick = {
                                                expandedNodeIds = if (node.id in expandedNodeIds) expandedNodeIds - node.id else expandedNodeIds + node.id
                                            }) { Text(if (node.id in expandedNodeIds) "收起" else "展开") }
                                        }
                                        Text("ID：" + (node.viewId ?: "无") + " · 文本：" + (node.text?.takeIf { it.isNotBlank() } ?: node.desc?.takeIf { it.isNotBlank() } ?: "无"), style = MaterialTheme.typography.bodySmall, maxLines = 2)
                                        if (node.id in expandedNodeIds) {
                                            Text("坐标：" + (node.bounds?.toString() ?: "快照未提供"), style = MaterialTheme.typography.bodySmall)
                                            Text("父节点：" + (node.parentId?.toString() ?: "未知") + " · 子节点：" + node.childCount + " · 可点击：" + node.clickable + " · 长按：" + node.longClickable + " · 可用：" + node.enabled, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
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
                            Text("可用自然语言描述目标，AI 将结合快照节点树和截图提出候选规则；候选必须通过本地检查并由你确认。快照内匹配不等于完整 GKD 引擎或实机运行验证。", style = MaterialTheme.typography.bodySmall)
                            OutlinedTextField(
                                value = aiRuleIntent,
                                onValueChange = { aiRuleIntent = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("描述希望自动处理的内容") },
                                placeholder = { Text("例如：关闭天翼云盘首页出现的活动弹窗，只点击弹窗右上角关闭按钮") },
                                minLines = 2,
                                maxLines = 4
                            )
                            Button(
                                onClick = { runAiRuleProposal() },
                                enabled = arkEnabled && !arkBusy && snapshot != null && aiRuleIntent.isNotBlank(),
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(if (arkBusy) "AI 正在分析快照…" else "AI 理解需求并生成候选规则") }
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
                                            arkStatus = "AI 已开启；仅在你主动点击“AI 分析”时调用方舟。"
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
                            Text("需要 GitHub Fine-grained Token：将 yf9571341941-cmd/Personal-GKD-only-YF 加入授权仓库，Contents 设为 Read and write，Metadata 保持只读即可。Actions 权限不需要；构建状态通过公开接口读取。勾选后会使用 Android Keystore 在本机加密保存。")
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
                                        onClick = { if (groupNames.isNotEmpty()) mode = "merge" },
                                        enabled = groupNames.isNotEmpty()
                                    )
                                    Text("加入已有标题组")
                                }
                                Text(
                                    "列出当前应用已有标题组。选择后直接生成预览，不再自动拦截；请在预览中自行检查提示并判断是否合适。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.secondary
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
                                            label = { Text("选择已有标题组") },
                                            modifier = Modifier.menuAnchor().fillMaxWidth()
                                        )
                                        ExposedDropdownMenu(
                                            expanded = menuExpanded, onDismissRequest = { menuExpanded = false }
                                        ) {
                                            groupNames.forEach { name ->
                                                DropdownMenuItem(text = { Text(name) }, onClick = {
                                                    existingTitle = name
                                                    menuExpanded = false
                                                })
                                            }
                                        }
                                    }
                                    if (groupNames.isEmpty()) Text(
                                        "当前应用没有可用的已有标题组，请先读取主订阅，或切换为新建独立标题。",
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                                Button(
                                    onClick = { buildPreview(aiAncestorOverrides = selectedArkRecommendations) },
                                    enabled = !busy && !arkBusy && snapshot != null && (if (coordinateMode) coordinatePoint != null && selectedNodeIds.isNotEmpty() else selectedNodeIds.isNotEmpty()) &&
                                        (mode == "new" || (groupNames.isNotEmpty() && existingTitle in groupNames)),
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
                                        onClick = {
                                            val candidate = stagedCandidate.orEmpty()
                                            localRuleGroupName = "开屏广告"
                                            localRuleNames = candidate.indices.map { "规则${it + 1}" }
                                            localRuleText = ""
                                            showLocalRuleExport = true
                                        },
                                        enabled = !busy && stagedCandidate?.isNotEmpty() == true,
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("生成可复制的本地规则") }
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
                                    Text("主订阅正文与版本文件均已发布，版本已确认变化。现在可以到 GKD 更新订阅；规则实际执行效果仍需单独验证。", color = MaterialTheme.colorScheme.primary)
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
                title = { Text("AI 分析建议 · 由你选择") },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.62f).dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(arkAnalysis.orEmpty(), style = MaterialTheme.typography.bodyMedium)
                        if (arkRecommendations.isEmpty()) {
                            Text("没有找到可直接执行的无障碍点击节点。可以返回节点列表检查选择，或切换“坐标强制点击”：选择一个唯一触发锚点，再在截图上点选真实点击位置。AI 不会伪造坐标。", color = MaterialTheme.colorScheme.error)
                        } else {
                            Text("勾选你认可的方案，再点击“应用所选方案”。这只会影响本地规则选择，不会直接生成或上传规则。", style = MaterialTheme.typography.bodySmall)
                            arkRecommendations.forEach { (targetId, recommendation) ->
                                val (ancestorId, reason) = recommendation
                                val checked = selectedArkRecommendations[targetId] == ancestorId
                                Card(colors = CardDefaults.cardColors(containerColor = if (checked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
                                    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(checked = checked, onCheckedChange = { enabled ->
                                            selectedArkRecommendations = if (enabled) selectedArkRecommendations + (targetId to ancestorId) else selectedArkRecommendations - targetId
                                        })
                                        Column(Modifier.weight(1f)) {
                                            Text(if (targetId == ancestorId) "目标节点 N$targetId → 点击自身" else "目标节点 N$targetId → 点击祖先容器 N$ancestorId", fontWeight = FontWeight.SemiBold)
                                            Text(reason.ifBlank { if (targetId == ancestorId) "目标节点自身可点击。" else "该祖先节点可能是更合适的点击目标。" }, style = MaterialTheme.typography.bodySmall)
                                            Text("AI 推荐 · 仍需本地唯一性与范围校验", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(enabled = selectedArkRecommendations.isNotEmpty(), onClick = {
                        if (snapshot == null || selectedArkRecommendations.keys.any { it !in selectedNodeIds }) {
                            arkStatus = "当前选择已变化，请重新运行 AI 分析。"
                        } else {
                            focusedNodeId = selectedArkRecommendations.values.firstOrNull()
                            status = "已应用 ${selectedArkRecommendations.size} 项 AI 点击祖先建议；生成前仍会执行本地结构验证。"
                            showArkAnalysisDialog = false
                        }
                    }) { Text("应用所选方案") }
                },
                dismissButton = { TextButton(onClick = { showArkAnalysisDialog = false }) { Text("返回修改节点") } }
            )
        }
        if (showNodeRiskDialog) {
            AlertDialog(
                onDismissRequest = { showNodeRiskDialog = false },
                title = { Text("点击范围存在风险") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("本地检查发现所选点击目标范围偏大：")
                        Text(nodeRiskReason, color = MaterialTheme.colorScheme.error)
                        Text("继续可能导致误触目标以外的区域。只有在确认该父容器确实覆盖目标控件、且不会误点其他功能时才继续。选择继续仅允许生成预览，不会自动上传。")
                        Text("静态快照无法证明 GKD 运行时一定生效。", style = MaterialTheme.typography.bodySmall)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        showNodeRiskDialog = false
                        buildPreview(aiAncestorOverrides = pendingNodeRiskOverrides, nodeRiskApproved = true)
                    }) { Text("我已确认风险，继续预览") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        showNodeRiskDialog = false
                        pendingNodeRiskOverrides = emptyMap()
                    }) { Text("返回重新选择") }
                }
            )
        }
        if (showLocalRuleExport) {
            AlertDialog(
                onDismissRequest = { showLocalRuleExport = false },
                title = { Text("生成本地规则") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("自定义标题组名称和每条规则名称。生成内容只在本机预览和复制，不会上传或修改主订阅。")
                        OutlinedTextField(
                            value = localRuleGroupName,
                            onValueChange = { localRuleGroupName = it; localRuleText = "" },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("标题组名称") }
                        )
                        localRuleNames.forEachIndexed { index, name ->
                            OutlinedTextField(
                                value = name,
                                onValueChange = { value ->
                                    localRuleNames = localRuleNames.toMutableList().also { it[index] = value }; localRuleText = ""
                                },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                label = { Text("规则名 ${index + 1}") }
                            )
                        }
                        if (localRuleText.isNotBlank()) {
                            Text("已生成 JSON5 内容，可直接复制到 GKD 本地规则。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = MaterialTheme.shapes.small
                            ) {
                                Text(localRuleText, modifier = Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall, maxLines = 8)
                            }
                        }
                    }
                },
                confirmButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick = {
                            runCatching { localRuleText = buildLocalRuleText() }
                                .onFailure { error = it.message ?: "本地规则生成失败" }
                        }) { Text("生成预览") }
                        Button(
                            enabled = localRuleText.isNotBlank(),
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("GKD 本地规则", localRuleText))
                                status = "本地规则已复制到剪贴板；未上传主订阅。"
                                showLocalRuleExport = false
                            }
                        ) { Text("复制") }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showLocalRuleExport = false }) { Text("关闭") }
                }
            )
        }
        if (showMergeCautionDialog) {
            AlertDialog(
                onDismissRequest = { showMergeCautionDialog = false },
                title = { Text("合并风险确认") },
                text = { Text(mergeCautionReason, style = MaterialTheme.typography.bodyMedium) },
                confirmButton = {
                    TextButton(onClick = {
                        showMergeCautionDialog = false
                        buildPreview(titleAuditApproved = true)
                    }) { Text("确认仍然合并") }
                },
                dismissButton = {
                    TextButton(onClick = { showMergeCautionDialog = false }) { Text("取消，改为新建标题") }
                }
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

private object GitHubFiles {
    fun read(token: String): Pair<String, String> {
        val request = Request.Builder().url(API_FILE)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("Authorization", "Bearer $token").get().build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(
                if (response.code == 404 || response.code == 403) "无法读取专属订阅仓库：请确认 Fine-grained Token 已授权 yf9571341941-cmd/Personal-GKD-only-YF，并授予 Contents: Read and write。GitHub 返回 HTTP ${response.code}：${apiMessage(body)}" else "GitHub 读取失败 HTTP ${response.code}：${apiMessage(body)}"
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
