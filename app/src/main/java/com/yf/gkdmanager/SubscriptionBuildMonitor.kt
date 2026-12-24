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

internal object SubscriptionBuildMonitor {
    private const val REPO = "yf9571341941-cmd/My-GKD-Subscription"
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    // Use the user's existing repository token to avoid anonymous GitHub API rate limits.
    suspend fun watch(commitSha: String, token: String, onProgress: (SubscriptionBuildProgress) -> Unit) {
        var lastDetail = "正在等待主订阅工作流启动…"
        for (attempt in 0 until 120) {
            try {
                val run = withContext(Dispatchers.IO) { findRun(commitSha, token) }
                if (run == null) {
                    onProgress(SubscriptionBuildProgress("等待构建启动", "源文件已提交，正在等待 GitHub Actions 启动…"))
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
                        val ok = conclusion == "success"
                        onProgress(
                            SubscriptionBuildProgress(
                                if (ok) "构建成功" else "构建失败",
                                if (ok) "主订阅已构建完成，现在可以打开 GKD 更新订阅。"
                                else "构建结果：$conclusion。请打开工作流日志查看失败步骤。",
                                fraction ?: 1f, runUrl, true, ok
                            )
                        )
                        return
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
