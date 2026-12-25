package com.yf.gkdmanager

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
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
    private const val PUBLISHED_DIST = "https://raw.githubusercontent.com/yf9571341941-cmd/My-GKD-Subscription/main/dist/gkd.json5"
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    // Use the user's existing repository token to avoid anonymous GitHub API rate limits.
    suspend fun watch(commitSha: String, token: String, expectedRules: List<PublishedRuleExpectation> = emptyList(), onProgress: (SubscriptionBuildProgress) -> Unit) {
        var lastDetail = "正在等待主订阅工作流启动…"
        var dispatchAttempted = false
        var dispatchError: String? = null
        for (attempt in 0 until 120) {
            try {
                val run = withContext(Dispatchers.IO) { findRun(commitSha, token) }
                if (run == null) {
                    if (attempt >= 5 && !dispatchAttempted) {
                        dispatchAttempted = true
                        onProgress(SubscriptionBuildProgress("自动补触发构建", "提交已成功，但没有发现对应 push 工作流；正在调用主订阅仓库已有的 workflow_dispatch 作为兜底…"))
                        try {
                            withContext(Dispatchers.IO) { dispatchWorkflow(token) }
                        } catch (dispatchFailure: Throwable) {
                            dispatchError = dispatchFailure.message ?: "手动触发失败"
                        }
                    }
                    if (dispatchError != null) {
                        onProgress(SubscriptionBuildProgress("构建触发失败", "源文件已提交，但自动触发和手动补触发均未成功：$dispatchError。请确认 Token 对 My-GKD-Subscription 具有 Actions: write 权限。", null, null, true, false))
                        return
                    }
                    if (dispatchAttempted && attempt >= 17) {
                        onProgress(SubscriptionBuildProgress("未检测到构建任务", "已尝试自动补触发，但仍未在 GitHub Actions 中发现本次提交对应的构建。请检查仓库 Actions 权限及工作流运行记录。", null, null, true, false))
                        return
                    }
                    onProgress(SubscriptionBuildProgress(if (dispatchAttempted) "已补触发，等待构建登记" else "等待构建启动", if (dispatchAttempted) "已发送 workflow_dispatch，正在等待 GitHub Actions 登记运行…" else "源文件已提交，正在等待 GitHub Actions 启动…"))
                } else {
                    val runId = run.optLong("id")
                    val runUrl = run.optString("html_url").takeIf { it.isNotBlank() }
                    val status = run.optString("status")
                    val conclusion = run.optString("conclusion")
                    var fraction: Float? = null
                    if (attempt % 2 == 0 || status == "completed") {
                        val jobs = withContext(Dispatchers.IO) { findJobs(runId, token) }
                        var total = 0
                        var completed = 0
                        var activeStep: String? = null
                        var failedStep: String? = null
                        jobs.forEach { job ->
                            val steps = job.optJSONArray("steps") ?: return@forEach
                            for (i in 0 until steps.length()) {
                                val step = steps.optJSONObject(i) ?: continue
                                total++
                                when (step.optString("status")) {
                                    "completed" -> {
                                        completed++
                                        if (step.optString("conclusion") == "failure") failedStep = step.optString("name")
                                    }
                                    "in_progress" -> activeStep = step.optString("name")
                                }
                            }
                        }
                        lastDetail = when {
                            activeStep != null -> "当前步骤：$activeStep"
                            failedStep != null -> "失败步骤：$failedStep"
                            total > 0 -> "已完成 $completed / $total 个步骤"
                            else -> "GitHub Actions 正在准备构建环境…"
                        }
                        fraction = if (total > 0) completed.toFloat() / total.toFloat() else null
                    }
                    if (status == "completed") {
                        if (conclusion != "success") {
                            onProgress(SubscriptionBuildProgress("构建失败", "工作流结果：$conclusion。请打开日志检查失败步骤。", fraction, runUrl, true, false))
                            return
                        }
                        onProgress(SubscriptionBuildProgress("构建成功，核验发布中", "GitHub Actions 已成功结束；正在检查公开 dist/gkd.json5 是否包含本次提交的全部规则…", 0.98f, runUrl))
                        val published = withContext(Dispatchers.IO) { verifyPublished(expectedRules) }
                        if (published) {
                            onProgress(SubscriptionBuildProgress("主订阅发布并核验成功", "公开订阅文件已包含本次提交的全部规则，现在可以在 GKD 中更新订阅。", 1f, runUrl, true, true))
                            return
                        }
                        onProgress(SubscriptionBuildProgress("等待主订阅发布", "工作流已成功，但公开 dist 文件尚未确认包含本次提交的全部规则；不会提前提示可更新。", 0.98f, runUrl))
                    }
                    val phase = when (status) {
                        "queued", "requested", "waiting" -> "构建排队中"
                        "in_progress" -> "正在构建"
                        else -> "正在检查构建状态"
                    }
                    onProgress(SubscriptionBuildProgress(phase, lastDetail, fraction, runUrl))
                }
            } catch (t: Throwable) {
                val message = t.message ?: "稍后自动重试…"
                val detail = if (message.contains("403") || message.contains("Resource not accessible")) {
                    "$message。请确认 Token 已授予 My-GKD-Subscription 仓库的 Actions: Read-only 权限。"
                } else message
                onProgress(SubscriptionBuildProgress("检查构建状态时遇到网络问题", detail))
            }
            delay(5_000)
        }
        onProgress(SubscriptionBuildProgress("仍在等待构建", "已检查约 10 分钟但未确认结束。可稍后打开 GitHub Actions 查看状态。"))
    }

    private fun verifyPublished(expected: List<PublishedRuleExpectation>): Boolean {
        return runCatching {
            val request = Request.Builder().url("$PUBLISHED_DIST?verify=${System.currentTimeMillis()}").get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use false
                val root = org.json.JSONObject(response.body?.string().orEmpty())
                val apps = root.optJSONArray("apps") ?: return@use false
                if (expected.isEmpty()) return@use apps.length() >= 0
                expected.all { item ->
                    var found = false
                    for (i in 0 until apps.length()) {
                        val app = apps.optJSONObject(i) ?: continue
                        if (app.optString("id") != item.appId) continue
                        val groups = app.optJSONArray("groups") ?: continue
                        for (g in 0 until groups.length()) {
                            val group = groups.optJSONObject(g) ?: continue
                            val rules = group.optJSONArray("rules") ?: continue
                            for (r in 0 until rules.length()) {
                                val rule = rules.optJSONObject(r) ?: continue
                                val matches = rule.opt("matches")?.toString() ?: continue
                                if (matches == item.matches) { found = true; break }
                            }
                            if (found) break
                        }
                        if (found) break
                    }
                    found
                }
            }
        }.getOrDefault(false)
    }

    private fun dispatchWorkflow(token: String) {
        val request = Request.Builder()
            .url("https://api.github.com/repos/$REPO/actions/workflows/update.yml/dispatches")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("Authorization", "Bearer ${token.trim()}")
            .post("""{"ref":"main"}""".toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val hint = if (response.code == 403 || response.code == 404) {
                    "HTTP ${response.code}：Token 可能缺少 Actions: write 权限，或当前连接无法访问该仓库。"
                } else "HTTP ${response.code}：${body.take(240)}"
                throw IllegalStateException(hint)
            }
        }
    }

    private fun findRun(commitSha: String, token: String): JSONObject? {
        val root = getJson("https://api.github.com/repos/$REPO/actions/workflows/update.yml/runs?head_sha=$commitSha&per_page=10", token)
        val runs = root.optJSONArray("workflow_runs") ?: return null
        for (i in 0 until runs.length()) {
            val run = runs.optJSONObject(i) ?: continue
            if (run.optString("head_sha") == commitSha) return run
        }
        return null
    }

    private fun findJobs(runId: Long, token: String): List<JSONObject> {
        val root = getJson("https://api.github.com/repos/$REPO/actions/runs/$runId/jobs?per_page=20", token)
        val array = root.optJSONArray("jobs") ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }

    private fun getJson(url: String, token: String): JSONObject {
        val request = Request.Builder().url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("Authorization", "Bearer ${token.trim()}")
            .get().build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("GitHub Actions 查询失败 HTTP ${response.code}: ${body.take(180)}")
            return JSONObject(body)
        }
    }
}
