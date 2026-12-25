package com.yf.gkdmanager

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal data class SubscriptionBuildProgress(
    val phase: String,
    val detail: String,
    val fraction: Float? = null,
    val runUrl: String? = null,
    val finished: Boolean = false,
    val success: Boolean? = null
)
internal data class PublishedRuleExpectation(val appId: String, val matches: String)

internal object SubscriptionBuildMonitor {
    private const val REPO = "yf9571341941-cmd/My-GKD-Subscription"
    private const val DIST = "https://raw.githubusercontent.com/yf9571341941-cmd/My-GKD-Subscription/main/dist/gkd.json5"
    private const val VERSION_URL = "https://raw.githubusercontent.com/yf9571341941-cmd/My-GKD-Subscription/main/dist/gkd.version.json5"
    private const val SUB_ID = 957134L
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

    suspend fun readPublishedVersion(): Long = withContext(Dispatchers.IO) { fetchVersion() }

    suspend fun watch(
        commitSha: String,
        token: String,
        expectedRules: List<PublishedRuleExpectation> = emptyList(),
        previousVersion: Long? = null,
        onProgress: (SubscriptionBuildProgress) -> Unit
    ) {
        var detail = "正在等待主订阅工作流启动…"
        for (attempt in 0 until 120) {
            try {
                val run = withContext(Dispatchers.IO) { findRun(commitSha, token) }
                if (run == null) {
                    if (attempt >= 36) {
                        onProgress(SubscriptionBuildProgress("未检测到构建任务", "已等待约 3 分钟仍未找到本次提交对应的工作流。请检查 Actions 是否启用及 Token 的 Actions: Read-only 权限。暂存规则已保留。", null, null, true, false))
                        return
                    }
                    onProgress(SubscriptionBuildProgress("等待构建启动", "正在查找本次提交对应的主订阅工作流…"))
                } else {
                    val runId = run.optLong("id")
                    val runUrl = run.optString("html_url").takeIf { it.isNotBlank() }
                    val status = run.optString("status")
                    val conclusion = run.optString("conclusion")
                    var fraction: Float? = null
                    if (attempt % 2 == 0 || status == "completed") {
                        val jobs = withContext(Dispatchers.IO) { findJobs(runId, token) }
                        var total = 0; var completed = 0; var active: String? = null; var failed: String? = null
                        jobs.forEach { job ->
                            val steps = job.optJSONArray("steps") ?: return@forEach
                            for (i in 0 until steps.length()) {
                                val step = steps.optJSONObject(i) ?: continue
                                total++
                                when (step.optString("status")) {
                                    "completed" -> { completed++; if (step.optString("conclusion") == "failure") failed = step.optString("name") }
                                    "in_progress" -> active = step.optString("name")
                                }
                            }
                        }
                        detail = when { active != null -> "当前步骤：$active"; failed != null -> "失败步骤：$failed"; total > 0 -> "已完成 $completed / $total 个步骤"; else -> "GitHub Actions 正在准备构建环境…" }
                        fraction = if (total > 0) completed.toFloat() / total else null
                    }
                    if (status == "completed") {
                        if (conclusion != "success") {
                            onProgress(SubscriptionBuildProgress("主订阅工作流失败", "工作流结果：$conclusion。请打开 Actions 日志检查失败步骤。暂存规则已保留。", fraction, runUrl, true, false))
                            return
                        }
                        onProgress(SubscriptionBuildProgress("Actions 成功，核验发布文件", "正在核对规则内容、订阅 ID、版本文件及版本是否变化…", 0.98f, runUrl))
                        if (expectedRules.isEmpty()) {
                            onProgress(SubscriptionBuildProgress("主订阅重建成功", "GitHub Actions 已成功完成主订阅重建工作流。此操作未提供本次新增规则清单，因此不对 GKD 是否出现新版本作肯定判断。", 1f, runUrl, true, true))
                            return
                        }
                        val check = withContext(Dispatchers.IO) { verifyPublished(expectedRules, previousVersion) }
                        when (check.first) {
                            Check.OK -> {
                                onProgress(SubscriptionBuildProgress("主订阅发布并核验成功", "公开订阅已包含本次全部规则；版本文件订阅 ID 正确，且与订阅正文版本一致并高于上传前版本。现在可以在 GKD 更新订阅。", 1f, runUrl, true, true))
                                return
                            }
                            Check.UNCHANGED -> {
                                onProgress(SubscriptionBuildProgress("规则已发布，但版本未变化", "公开订阅内容已包含本次规则，但版本未高于上传前版本（上传前：$previousVersion；当前：${check.second}）。GKD 可能仍显示“暂无更新”。暂存规则已保留。", 0.98f, runUrl, true, false))
                                return
                            }
                            Check.MISSING -> detail = "公开订阅尚未包含本次全部规则；暂存区保留，继续等待…"
                            Check.MISMATCH -> detail = "订阅正文与版本文件版本不一致；暂存区保留，继续核验…"
                            Check.INVALID -> detail = "公开订阅或版本文件暂不可读取/格式不正确；暂存区保留，继续重试…"
                        }
                    }
                    val phase = when (status) { "queued", "requested", "waiting" -> "构建排队中"; "in_progress" -> "正在构建"; else -> "正在检查构建状态" }
                    onProgress(SubscriptionBuildProgress(phase, detail, fraction, runUrl))
                }
            } catch (t: Throwable) {
                val msg = t.message ?: "稍后自动重试…"
                val hint = if (msg.contains("403") || msg.contains("Resource not accessible")) "请确认 Token 具有 My-GKD-Subscription 仓库 Actions: Read-only 权限。" else "稍后自动重试。"
                onProgress(SubscriptionBuildProgress("检查构建状态时遇到网络问题", "$msg $hint 暂存规则已保留。"))
            }
            delay(5_000)
        }
        onProgress(SubscriptionBuildProgress("尚未确认最终发布", "已检查约 10 分钟仍未完成内容与版本双重核验。暂存规则已保留，不会误报可更新。", null, null, true, false))
    }

    private enum class Check { OK, MISSING, UNCHANGED, MISMATCH, INVALID }

    private fun verifyPublished(expected: List<PublishedRuleExpectation>, previousVersion: Long?): Pair<Check, Long?> = runCatching {
        if (expected.isEmpty()) return@runCatching Check.INVALID to null
        val request = Request.Builder().url("$DIST?verify=${System.currentTimeMillis()}").header("Cache-Control", "no-cache").get().build()
        val dist = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@runCatching Check.INVALID to null
            JSONObject(response.body?.string().orEmpty())
        }
        val version = fetchVersion()
        if (dist.optLong("id", -1L) != SUB_ID) return@runCatching Check.INVALID to version
        if (dist.optLong("version", -1L) != version) return@runCatching Check.MISMATCH to version
        val apps = dist.optJSONArray("apps") ?: return@runCatching Check.INVALID to version
        val allFound = expected.all { item ->
            var found = false
            for (i in 0 until apps.length()) {
                val app = apps.optJSONObject(i) ?: continue
                if (app.optString("id") != item.appId) continue
                val groups = app.optJSONArray("groups") ?: continue
                for (g in 0 until groups.length()) {
                    val rules = groups.optJSONObject(g)?.optJSONArray("rules") ?: continue
                    for (r in 0 until rules.length()) {
                        val rule = rules.optJSONObject(r) ?: continue
                        if (rule.opt("matches")?.toString() == item.matches) { found = true; break }
                    }
                    if (found) break
                }
                if (found) break
            }
            found
        }
        if (!allFound) return@runCatching Check.MISSING to version
        if (previousVersion != null && version <= previousVersion) return@runCatching Check.UNCHANGED to version
        Check.OK to version
    }.getOrDefault(Check.INVALID to null)

    private fun fetchVersion(): Long {
        val request = Request.Builder().url("$VERSION_URL?verify=${System.currentTimeMillis()}").header("Cache-Control", "no-cache").get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("读取公开版本文件失败 HTTP ${response.code}")
            val json = JSONObject(response.body?.string().orEmpty())
            if (json.optLong("id", -1L) != SUB_ID) throw IllegalStateException("公开版本文件订阅 ID 不匹配")
            val version = json.optLong("version", -1L)
            if (version <= 0L) throw IllegalStateException("公开版本文件缺少有效 version")
            return version
        }
    }

    private fun findRun(commitSha: String, token: String): JSONObject? {
        val root = getJson("https://api.github.com/repos/$REPO/actions/workflows/update.yml/runs?branch=main&per_page=20", token)
        val runs = root.optJSONArray("workflow_runs") ?: return null
        val candidates = (0 until runs.length()).mapNotNull { runs.optJSONObject(it) }
        candidates.firstOrNull { it.optString("head_sha") == commitSha }?.let { return it }
        for (run in candidates.take(5)) {
            val head = run.optString("head_sha")
            if (head.isBlank() || head == commitSha) continue
            val relation = runCatching { getJson("https://api.github.com/repos/$REPO/compare/$commitSha...$head", token).optString("status") }.getOrNull()
            if (relation == "ahead" || relation == "identical") return run
        }
        return null
    }

    private fun findJobs(runId: Long, token: String): List<JSONObject> {
        val array = getJson("https://api.github.com/repos/$REPO/actions/runs/$runId/jobs?per_page=20", token).optJSONArray("jobs") ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }

    private fun getJson(url: String, token: String): JSONObject {
        val request = Request.Builder().url(url).header("Accept", "application/vnd.github+json").header("X-GitHub-Api-Version", "2022-11-28").header("Authorization", "Bearer ${token.trim()}").get().build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("GitHub Actions 查询失败 HTTP ${response.code}: ${body.take(180)}")
            return JSONObject(body)
        }
    }
}