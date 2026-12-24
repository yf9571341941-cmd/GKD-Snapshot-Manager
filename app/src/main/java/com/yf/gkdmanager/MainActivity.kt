package com.yf.gkdmanager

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


private data class CoordinateAnchor(
    val node: SnapshotNode,
    val selector: String,
    val matchCount: Int,
    val containsPoint: Boolean,
    val distancePx: Float
)

/**
 * Pick a stable GKD trigger node from the imported snapshot based on the chosen screenshot point.
 * Only unique selectors are accepted. Nodes containing the point outrank nearby nodes; among
 * them, clickable/enabled nodes with smaller bounds and semantic selectors are preferred.
 */
private fun findCoordinateAnchor(snapshot: SnapshotResult, point: CoordinatePoint): CoordinateAnchor? {
    val bitmap = snapshot.screenshot ?: return null
    val targetX = point.x * bitmap.width
    val targetY = point.y * bitmap.height
    val diagonal = kotlin.math.hypot(bitmap.width.toDouble(), bitmap.height.toDouble()).toFloat()
    val candidates = snapshot.allNodes.mapNotNull { node ->
        val bounds = node.bounds ?: return@mapNotNull null
        if (!node.visible || !node.enabled || bounds.area <= 0L) return@mapNotNull null
        val (selector, count) = node.bestSelector(snapshot.allNodes)
        if (count != 1) return@mapNotNull null
        val cx = (bounds.left + bounds.right) / 2f
        val cy = (bounds.top + bounds.bottom) / 2f
        val distance = kotlin.math.hypot((cx - targetX).toDouble(), (cy - targetY).toDouble()).toFloat()
        val contains = bounds.contains(targetX, targetY)
        CoordinateAnchor(node, selector, count, contains, distance)
    }
    val containing = candidates.filter { it.containsPoint }
    val pool = if (containing.isNotEmpty()) containing else candidates.filter { it.distancePx <= diagonal * 0.12f }
    return pool.sortedWith(
        compareByDescending<CoordinateAnchor> { it.containsPoint }
            .thenByDescending { it.node.clickable }
            .thenByDescending { it.selector.contains("[id=") || it.selector.contains("[text=") || it.selector.contains("[desc=") }
            .thenBy { it.node.bounds?.area ?: Long.MAX_VALUE }
            .thenBy { it.distancePx }
    ).firstOrNull()
}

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
    var selectedTextNodeIds by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var textOptionsExpanded by remember { mutableStateOf(false) }
    var showTextOptionSearch by remember { mutableStateOf(false) }
    var textOptionQuery by remember { mutableStateOf("") }
    var textAssociationMode by remember { mutableStateOf(false) }
    var focusedNodeId by remember { mutableStateOf<Int?>(null) }
    var coordinateMode by remember { mutableStateOf(false) }
    var screenshotOcrMode by remember { mutableStateOf(false) }
    var coordinatePoint by remember { mutableStateOf<CoordinatePoint?>(null) }
    val coordinateAnchor = remember(snapshot, coordinatePoint, coordinateMode) {
        if (coordinateMode && snapshot != null && coordinatePoint != null) findCoordinateAnchor(snapshot!!, coordinatePoint!!) else null
    }
    var token by remember { mutableStateOf(TokenVault.load(context).orEmpty()) }
    var rememberToken by remember { mutableStateOf(TokenVault.hasSaved(context)) }
    var mode by remember { mutableStateOf("new") }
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
    var showManager by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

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
                if (existingTitle !in groupNames) existingTitle = groupNames.firstOrNull().orEmpty()
                val tokenSaveNote = if (rememberToken) {
                    runCatching { TokenVault.save(context, secret) }
                        .fold({ "；Token 已在本机加密保存。" }, { "；本次读取成功，但本机加密保存失败，请检查设备安全存储。" })
                } else {
                    TokenVault.clear(context)
                    ""
                }
                status = "已读取主订阅 custom/gkd.json5；${groupSourceNote} 订阅 ID、version、checkUpdateUrl 不会被修改。$tokenSaveNote"
            } catch (t: Throwable) {
                error = t.message ?: "读取主订阅失败"
            } finally { busy = false }
        }
    }

    fun buildPreview() {
        val snap = snapshot ?: run { error = "请先导入快照"; return }
        val selectedNodes = snap.nodes.filter { it.id in selectedNodeIds }
        val selectedTextNodes = snap.allNodes.filter { it.id in selectedTextNodeIds }
        if (!coordinateMode && !textAssociationMode && selectedNodes.isEmpty()) { error = "请至少选择一个可点击控件"; return }
        if (textAssociationMode && selectedTextNodes.isEmpty()) { error = "请先选择文字节点"; return }
        if (coordinateMode && coordinatePoint == null) { error = "请先在截图上点选坐标位置"; return }
        if (coordinateMode && coordinateAnchor == null) { error = "目标坐标附近没有找到可唯一匹配的无障碍节点。请调整截图点位，或切换到无障碍节点模式；为避免误触，不会自动选用远距离节点。"; return }
        val source = subscriptionText ?: run { error = "请先读取主订阅"; return }
        val title = if (mode == "new") newTitle.trim() else existingTitle.trim()
        if (title.isBlank()) { error = "规则标题不能为空"; return }
        if (mode == "new" && title in groupNames) { error = "该标题已存在，请选择合并模式或修改标题"; return }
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
            val selectorChecks = selectedNodes.associateWith { snap.selectorChecks[it.id] ?: (it.toSelector() to 0) }
            val textLinkedRules = if (textAssociationMode) selectedTextNodes.map { node ->
                TextLinkedRuleBuilder.build(snap, node) ?: run { error = "文字节点「${node.displayName}」找不到唯一可点击父节点，禁止生成该规则。"; return }
            } else emptyList()
            if (!coordinateMode && !textAssociationMode) {
                val ambiguous = selectorChecks.filterValues { it.second != 1 }
                if (ambiguous.isNotEmpty()) {
                    error = "有 ${ambiguous.size} 个所选控件无法生成唯一选择器。请展开节点详情，改选具有唯一 ID/文本/描述的节点，或尝试坐标模式；为避免误点击，当前禁止提交。"
                    return
                }
            }
            val newRules = if (coordinateMode) {
                val point = requireNotNull(coordinatePoint)
                val anchor = coordinateAnchor
                    ?: throw IllegalArgumentException("目标坐标附近没有可唯一匹配的触发锚点节点")
                val anchorCheck = anchor.selector to anchor.matchCount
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
            } else if (textAssociationMode) textLinkedRules.map { linked ->
                JsonObject().apply { addProperty("matches", linked.selector); addProperty("action", "click"); if (snapshotUrl != null) addProperty("snapshotUrls", snapshotUrl) }
            } else selectedNodes.map { node ->
                val matches = selectorChecks[node]?.first ?: snap.selectorChecks[node.id]?.first ?: node.toSelector()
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
                JsonObject().apply { addProperty("matches", matches); addProperty("action", "click"); if (snapshotUrl != null) addProperty("snapshotUrls", snapshotUrl) }
            }
            val targetGroup = group ?: JsonObject().apply {
                addProperty("name", title)
                addProperty("enable", true)
                addProperty(
                    "desc",
                    if (mode == "merge") {
                        "向已发布整合订阅中的同应用同名规则组追加快照规则；原有上游规则由订阅整合流程保留。"
                    } else {
                        "由 GKD 快照管理器依据用户导入的真实快照生成；提交前由用户确认。"
                    }
                )
                if (snap.activityId.isNotBlank()) addProperty("activityIds", snap.activityId)
                add("rules", JsonArray())
            }
            val currentRules = targetGroup.getAsJsonArray("rules") ?: JsonArray().also { targetGroup.add("rules", it) }
            var nextKey = (currentRules.mapNotNull { runCatching { it.asJsonObject.get("key")?.asInt }.getOrNull() }.maxOrNull() ?: -1) + 1
            newRules.forEach { rule -> rule.addProperty("key", nextKey++); currentRules.add(rule) }
            if (group == null) groups.add(targetGroup)
            if (group != null && snap.activityId.isNotBlank()) {
                val old = group.get("activityIds"); val activities = linkedSetOf<String>()
                if (old != null && old.isJsonArray) old.asJsonArray.forEach { activities += it.asString }
                else if (old != null && !old.isJsonNull) activities += old.asString
                activities += snap.activityId
                if (activities.size == 1) group.addProperty("activityIds", activities.first())
                else group.add("activityIds", JsonArray().apply { activities.forEach { add(it) } })
            }
            val formatted = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root) + "\n"
            pendingText = formatted
            preview = buildString {
                appendLine("批量提交预览（尚未写入 GitHub）")
                appendLine("目标：$TARGET_REPO/$TARGET_PATH")
                appendLine("应用：${snap.appName} (${snap.packageName})")
                appendLine("规则组：$title（${if (mode == "new") "新建" else if (group == null) "向已发布同名组追加" else "合并到自定义组"}）")
                if (mode == "merge" && group == null) {
                    appendLine("合并说明：该标题存在于 dist 完整订阅，但尚未写入 custom；本次仅新增同应用、同标题的自定义补充组，主订阅整合时按应用包名和组名归并。")
                }
                appendLine(when {
                    coordinateMode -> "模式：坐标强制点击；本次新增规则：1 条"
                    textAssociationMode -> "模式：文字关联规则；已选文字节点：${selectedTextNodes.size} 个；新增规则：${newRules.size} 条"
                    else -> "已选择：${selectedNodes.size} 个控件；本次新增规则：${newRules.size} 条"
                })
                if (coordinateMode) {
                    val point = requireNotNull(coordinatePoint)
                    val anchor = coordinateAnchor
                        ?: throw IllegalArgumentException("目标坐标附近没有可唯一匹配的触发锚点节点")
                    appendLine("屏幕坐标比例：X=${(point.x * 10000f).toInt() / 10000f}，Y=${(point.y * 10000f).toInt() / 10000f}")
                    appendLine("自动触发锚点：${anchor.node.displayName} · ${anchor.node.className} · node ${anchor.node.id}")
                    appendLine("锚点位置：${anchor.node.bounds}；目标点是否位于节点内：${if (anchor.containsPoint) "是" else "否（附近最近节点）"}；中心距离：${anchor.distancePx.toInt()} px")
                    appendLine("选择器：${anchor.selector}（快照唯一匹配）")
                    appendLine("动作：clickCenter + position；matchRoot=true")
                    appendLine("注意：锚点由目标坐标附近的唯一节点自动选择；请在 GKD 实机验证屏幕缩放及系统栏偏移。")
                } else if (textAssociationMode) textLinkedRules.forEachIndexed { index, linked ->
                    appendLine("${index + 1}. 文字：${linked.textNode.text ?: linked.textNode.desc} · node ${linked.textNode.id}")
                    appendLine("   点击父节点：${linked.clickParent.displayName} · node ${linked.clickParent.id}")
                    appendLine("   父节点边界：${linked.clickParent.bounds ?: "无"}")
                    appendLine("   生成选择器：${linked.selector}")
                    appendLine("   快照内父子关联：唯一匹配；动作：click")
                } else selectedNodes.forEachIndexed { index, node ->
                    val check = selectorChecks[node] ?: (node.toSelector() to 0)
                    appendLine("${index + 1}. ${node.displayName} · node ${node.id}")
                    appendLine("   选择器：${check.first}")
                    appendLine("   快照内匹配数：${check.second}${if (check.second == 1) "（唯一）" else "（有歧义，建议人工检查）"}")
                    appendLine("   坐标：${node.bounds ?: "无"}；父节点：${node.parentId ?: "未知"}；子节点：${node.childCount}")
                }
                appendLine("Activity：${snap.activityId.ifBlank { "未指定" }}")
                if (!coordinateMode) appendLine("动作：click")
                appendLine("快照：${snapshotUrl ?: "无"}")
                if (duplicateSelections.isNotEmpty()) { appendLine(); appendLine("重复提示（仍允许提交，请确认）："); duplicateSelections.forEach { appendLine("• $it") } }
                if (selectorChecks.values.any { it.second != 1 }) appendLine("注意：至少一个选择器在本快照中无法唯一匹配。请回到截图检查，避免误点。")
                appendLine(); appendLine("安全检查：只修改 custom/gkd.json5；不改 dist 文件、订阅 ID、version 或 checkUpdateUrl。")
                appendLine("快照内匹配测试不等于 GKD 实机运行测试；构建完成后仍需在 GKD 更新订阅并验证实际触发。")
                appendLine("确认后一次性提交全部规则，并只触发一次主订阅构建。")
            }
            status = if (duplicateSelections.isEmpty()) "已生成 ${newRules.size} 条规则的批量预览，请检查后统一提交。"
                else "已生成 ${newRules.size} 条规则的批量预览；部分选择器存在重复提示，请检查后决定是否提交。"
        } catch (t: Throwable) { error = t.message ?: "生成预览失败" }
    }
    fun commitChanges() {
        val secret = token.trim()
        val content = pendingText ?: run { error = "当前没有可提交的变更"; return }
        val sha = contentSha ?: run { error = "缺少文件 SHA，请重新读取主订阅"; return }
        busy = true
        error = null
        scope.launch {
            try {
                SubscriptionRuleValidator.validate(content)
                val commitSha = withContext(Dispatchers.IO) { GitHubFiles.write(secret, content, sha) }
                subscriptionText = content
                contentSha = null
                pendingText = null
                preview = "提交成功。变更已写入 $TARGET_PATH。\\n\\n正在跟踪主订阅构建进度。"
                status = "GitHub 提交成功，正在等待主订阅构建。"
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
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(
                                selected = screenshotOcrMode,
                                onClick = {
                                    screenshotOcrMode = !screenshotOcrMode
                                    if (screenshotOcrMode) {
                                        coordinateMode = false
                                        coordinatePoint = null
                                        textAssociationMode = true
                                        selectedNodeIds = emptySet()
                                        selectedTextNodeIds = emptySet()
                                    }
                                },
                                label = { Text(if (screenshotOcrMode) "截图文字点选已开启" else "截图文字点选（OCR）") }
                            )
                            Text("点击截图中的文字自动识别并关联节点", style = MaterialTheme.typography.bodySmall)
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
                                val anchor = findCoordinateAnchor(snap, point)
                                selectedNodeIds = anchor?.let { setOf(it.node.id) } ?: emptySet()
                                focusedNodeId = anchor?.node?.id
                                status = if (anchor != null) "坐标已命中并自动勾选节点 N${anchor.node.id}（${anchor.node.displayName}），选择器在快照中唯一。" else "该坐标附近没有找到唯一可用节点，请调整点位。"
                                error = if (anchor == null) "未找到唯一可用节点：请点在目标控件内部，或改用文字关联模式。" else null
                            },
                            coordinateAnchorNodeId = coordinateAnchor?.node?.id,
                            selectorChecks = snap.selectorChecks,
                            screenshotOcrMode = screenshotOcrMode,
                            onOcrTextRecognized = { recognized, centerX, centerY ->
                                if (recognized.isNotBlank()) {
                                    fun normalize(value: String) = value.trim().replace(Regex("\\s+"), "")
                                    val exact = snap.allNodes.filter { node ->
                                        listOfNotNull(node.text, node.desc).any { normalize(it) == normalize(recognized) }
                                    }
                                    val usable = exact.mapNotNull { node ->
                                        TextLinkedRuleBuilder.build(snap, node)?.let { node to it }
                                    }
                                    val targetX = centerX * (snap.screenshot?.width ?: 1)
                                    val targetY = centerY * (snap.screenshot?.height ?: 1)
                                    val ranked = usable.map { pair ->
                                        val bounds = pair.first.bounds
                                        val contains = bounds?.contains(targetX, targetY) == true
                                        val distance = if (bounds == null) Float.MAX_VALUE else kotlin.math.hypot(
                                            ((bounds.left + bounds.right) / 2f - targetX).toDouble(),
                                            ((bounds.top + bounds.bottom) / 2f - targetY).toDouble()
                                        ).toFloat()
                                        Triple(pair, contains, distance)
                                    }.sortedWith(compareByDescending<Triple<Pair<SnapshotNode, TextLinkedRule>, Boolean, Float>> { it.second }.thenBy { it.third })
                                    val best = ranked.firstOrNull()
                                    val unambiguous = best != null && (ranked.size == 1 ||
                                        best.second && ranked.drop(1).none { it.second } ||
                                        (!best.second && ranked.getOrNull(1)?.third?.let { it - best.third > 2f } == true))
                                    if (unambiguous && best != null) {
                                        selectedTextNodeIds = setOf(best.first.first.id)
                                        textAssociationMode = true
                                        status = "OCR 已识别「$recognized」，自动勾选最近的可用文字节点 N${best.first.first.id}，关联父节点 N${best.first.second.clickParent.id}。"
                                        error = null
                                    } else {
                                        selectedTextNodeIds = emptySet()
                                        status = if (exact.isEmpty()) {
                                            "OCR 识别到「$recognized」，但快照无完全匹配的文字/描述节点；不能仅凭图片文字生成规则。"
                                        } else if (usable.isEmpty()) {
                                            "OCR 识别到「$recognized」，但对应节点没有唯一可点击父节点。"
                                        } else {
                                            "OCR 识别到「$recognized」，但有多个距离相近的可用节点；请在文字选项列表中手动选择。"
                                        }
                                        error = status
                                    }
                                } else {
                                    status = "没有识别到可用文字，请点击文字区域中央重试。"
                                }
                            }
                        )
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
                        Text(if (coordinateMode) "点选目标位置后，自动识别附近唯一节点作为触发锚点；无需手动勾选节点。" else "已选择 ${selectedNodeIds.size} 个控件，可同时添加多条规则。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    items(snap.nodes, key = { it.id }) { node ->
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
                                    if (focused) Text("详情", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
                                }
                                Text("ID：${node.viewId ?: "无"} · 文本：${node.text?.takeIf { it.isNotBlank() } ?: node.desc?.takeIf { it.isNotBlank() } ?: "无"}", style = MaterialTheme.typography.bodySmall, maxLines = 2)
                                if (focused) {
                                    if (!node.desc.isNullOrBlank()) Text("描述：${node.desc}", style = MaterialTheme.typography.bodySmall)
                                    if (!node.text.isNullOrBlank()) Text("文本：${node.text}", style = MaterialTheme.typography.bodySmall)
                                    Text("坐标：${node.bounds ?: "快照未提供"}", style = MaterialTheme.typography.bodySmall)
                                    Text("父节点：${node.parentId ?: "未知"} · 子节点：${node.childCount} · 长按：${node.longClickable} · 可用：${node.enabled}", style = MaterialTheme.typography.bodySmall)
                                    val selectorCheck = snap.selectorChecks[node.id] ?: (node.toSelector() to 0)
                                    Text("推荐选择器：${selectorCheck.first}", style = MaterialTheme.typography.labelSmall)
                                    Text("快照内匹配：${selectorCheck.second} 个${if (selectorCheck.second == 1) "（唯一）" else "（有歧义）"}", style = MaterialTheme.typography.labelSmall,
                                        color = if (selectorCheck.second == 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                    item {
                        Card {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("文字关联规则", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text("选择快照中的文字节点，自动向上寻找可点击父节点。生成预览会展示文字、父节点、边界、选择器和唯一性结果。规则管理页面排版不变。", style = MaterialTheme.typography.bodySmall)
                                FilterChip(selected = textAssociationMode, onClick = { textAssociationMode = !textAssociationMode; selectedTextNodeIds = emptySet(); if (textAssociationMode) { coordinateMode = false; coordinatePoint = null; selectedNodeIds = emptySet() } }, label = { Text(if (textAssociationMode) "文字关联模式已开启" else "启用文字关联模式") })
                                if (textAssociationMode) {
                                    Text("已选择文字节点：${selectedTextNodeIds.size} 个", color = MaterialTheme.colorScheme.primary)
                                    val allTextOptions = remember(snap) {
                                        snap.allNodes.filter { !it.text.isNullOrBlank() || !it.desc.isNullOrBlank() }
                                    }
                                    val filteredTextOptions = allTextOptions.filter { node ->
                                        val query = textOptionQuery.trim()
                                        query.isBlank() || listOfNotNull(
                                            node.text, node.desc, node.className,
                                            TextLinkedRuleBuilder.build(snap, node)?.clickParent?.displayName
                                        ).any { it.contains(query, ignoreCase = true) } || node.id.toString().contains(query)
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        OutlinedButton(onClick = {
                                            textOptionsExpanded = !textOptionsExpanded
                                        }, modifier = Modifier.weight(1f)) {
                                            Text(if (textOptionsExpanded) "收起选项" else "展开全部（${allTextOptions.size}）")
                                        }
                                        OutlinedButton(onClick = {
                                            showTextOptionSearch = !showTextOptionSearch
                                            if (!showTextOptionSearch) textOptionQuery = ""
                                        }, modifier = Modifier.weight(1f)) {
                                            Text(if (showTextOptionSearch) "关闭搜索" else "搜索选项")
                                        }
                                    }
                                    if (showTextOptionSearch) {
                                        OutlinedTextField(
                                            value = textOptionQuery,
                                            onValueChange = { textOptionQuery = it },
                                            modifier = Modifier.fillMaxWidth(),
                                            singleLine = true,
                                            label = { Text("搜索文字、描述、父节点或节点 ID") },
                                            trailingIcon = {
                                                if (textOptionQuery.isNotEmpty()) {
                                                    TextButton(onClick = { textOptionQuery = "" }) { Text("清空") }
                                                }
                                            }
                                        )
                                    }
                                    val visibleTextOptions = if (textOptionsExpanded || textOptionQuery.isNotBlank()) {
                                        filteredTextOptions
                                    } else {
                                        filteredTextOptions.take(12)
                                    }
                                    Text(
                                        if (textOptionQuery.isNotBlank()) "搜索结果：${filteredTextOptions.size} 项"
                                        else if (textOptionsExpanded) "显示全部 ${filteredTextOptions.size} 项"
                                        else "默认显示前 ${visibleTextOptions.size} 项，共 ${allTextOptions.size} 项",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    visibleTextOptions.forEach { node ->
                                        val linked = TextLinkedRuleBuilder.build(snap, node)
                                        val checked = node.id in selectedTextNodeIds
                                        Row(Modifier.fillMaxWidth().selectable(selected = checked, onClick = { if (linked != null) selectedTextNodeIds = if (checked) selectedTextNodeIds - node.id else selectedTextNodeIds + node.id }), verticalAlignment = Alignment.CenterVertically) {
                                            Checkbox(checked = checked, onCheckedChange = null, enabled = linked != null)
                                            Column(Modifier.weight(1f)) {
                                                Text(node.text?.takeIf { it.isNotBlank() } ?: node.desc.orEmpty(), maxLines = 2)
                                                Text(if (linked == null) "没有唯一可点击父节点，禁止生成" else "关联父节点：${linked.clickParent.displayName} · 唯一", style = MaterialTheme.typography.labelSmall, color = if (linked == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                                                if (checked && linked != null) Text("预览：${linked.selector}", style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                        HorizontalDivider()
                                    }
                                    if (visibleTextOptions.isEmpty()) {
                                        Text("没有匹配的文字节点。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (!textOptionsExpanded && textOptionQuery.isBlank() && allTextOptions.size > visibleTextOptions.size) {
                                        TextButton(
                                            onClick = { textOptionsExpanded = true },
                                            modifier = Modifier.fillMaxWidth()
                                        ) { Text("展开剩余 ${allTextOptions.size - visibleTextOptions.size} 项") }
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
                                    RadioButton(mode == "merge", { mode = "merge" }); Text("强制选择已有标题并合并")
                                }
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
                                            groupNames.forEach { name ->
                                                DropdownMenuItem(text = { Text(name) }, onClick = {
                                                    existingTitle = name
                                                    menuExpanded = false
                                                })
                                            }
                                        }
                                    }
                                    if (groupNames.isEmpty()) Text(
                                        "完整订阅中也没有读取到该应用的规则组。可以重新读取订阅，或新建标题。",
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                                Button(
                                    onClick = { buildPreview() },
                                    enabled = !busy && snapshot != null && (if (coordinateMode) coordinatePoint != null && coordinateAnchor != null else if (textAssociationMode) selectedTextNodeIds.isNotEmpty() else selectedNodeIds.isNotEmpty()) &&
                                        (mode == "new" || groupNames.isNotEmpty()),
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text(if (coordinateMode) "生成坐标点击规则预览" else if (textAssociationMode) "生成文字关联规则预览" else if (selectedNodeIds.size > 1) "生成批量预览（${selectedNodeIds.size} 条）" else "生成修改预览") }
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
                                if (pendingText != null) {
                                    Button(
                                        onClick = { commitChanges() }, enabled = !busy,
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text(if (busy) "正在提交…" else "确认并提交到 GitHub") }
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
