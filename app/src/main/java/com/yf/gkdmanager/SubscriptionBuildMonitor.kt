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
    private const val VERSION_URL = "https://raw.githubusercontent.com/yf9571341941-cmd/Personal-GKD-only-YF/main/dist/gkd.version.json5"
    private const val SUB_ID = 957135L
    private const val ACTIONS_URL = "https://github.com/yf9571341941-cmd/Personal-GKD-only-YF/actions/workflows/update.yml"
    private const val RUNS_API = "https://api.github.com/repos/yf9571341941-cmd/Personal-GKD-only-YF/actions/runs"
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun readPublishedVersion(): Long = withContext(Dispatchers.IO) { fetchVersion() }

    // Compatibility overload for the rule-management flows that also pass commit metadata.
    // Publication confirmation is intentionally based only on the before/after public version.
    suspend fun watch(
        commitSha: String,
        token: String,
        expectedRules: List<PublishedRuleExpectation> = emptyList(),
        previousVersion: Long? = null,
        onProgress: (SubscriptionBuildProgress) -> Unit
    ) {
        if (previousVersion == null) {
            onProgress(
                SubscriptionBuildProgress(
                    "缺少上传前版本",
                    "无法比较上传前后的公开版本号；暂存规则已保留。",
                    null,
                    null,
                    true,
                    false
                )
            )
            return
        }
        watch(previousVersion, commitSha, expectedRules, onProgress)
    }

    /**
     * The version is sampled before the custom source is uploaded.
     * A changed public version is the publication signal; no per-rule
     * body comparison or Actions API permission is required.
     */
    suspend fun watch(
        previousVersion: Long,
        commitSha: String,
        expectedRules: List<PublishedRuleExpectation>,
        onProgress: (SubscriptionBuildProgress) -> Unit
    ) {
        var runUrl: String? = ACTIONS_URL
        var runLookupAttempts = 0
        var lastRunLookupAt = 0L
        onProgress(
            SubscriptionBuildProgress(
                "等待主订阅版本更新",
                "上传前公开版本：$previousVersion。构建启动后将自动定位本次 GitHub Actions 运行；可先点击查看构建页面。",
                runUrl = runUrl
            )
        )
        for (attempt in 0 until 120) {
            // Resolve the exact Actions run for this upload commit. Until GitHub exposes
            // the run record, keep the workflow page link available as a safe fallback.
            val now = System.currentTimeMillis()
            // The version check runs every 5 seconds, but the Actions API lookup is
            // throttled to once per 10 seconds and at most 12 attempts. This avoids
            // exhausting the unauthenticated GitHub API quota while still resolving
            // the exact run shortly after the push-triggered workflow appears.
            if (runUrl == ACTIONS_URL &&
                runLookupAttempts < 12 &&
                now - lastRunLookupAt >= 10_000L
            ) {
                lastRunLookupAt = now
                runLookupAttempts++
                runCatching { withContext(Dispatchers.IO) { findRunUrl(commitSha) } }
                    .getOrNull()?.let { runUrl = it }
            }
            try {
                val currentVersion = withContext(Dispatchers.IO) { fetchVersion() }
                if (currentVersion != previousVersion) {
                    val rulesPublished = withContext(Dispatchers.IO) { verifyPublishedRules(expectedRules) }
                    if (!rulesPublished) {
                        onProgress(
                            SubscriptionBuildProgress(
                                "版本已变化，正在核验规则内容",
                                "公开版本已从 $previousVersion 变为 $currentVersion，但尚未在正式订阅中找到本次上传的全部规则；暂存内容会保留，继续核验…",
                                (attempt + 1).toFloat() / 120f,
                                runUrl
                            )
                        )
                        delay(5_000)
                        continue
                    }
                    onProgress(
                        SubscriptionBuildProgress(
                            "主订阅更新成功",
                            "上传前版本：$previousVersion；上传后版本：$currentVersion。本次上传的全部规则均已在正式订阅中核实，可以在 GKD 中更新订阅。",
                            1f,
                            runUrl,
                            true,
                            true
                        )
                    )
                    return
                }
                onProgress(
                    SubscriptionBuildProgress(
                        "等待主订阅版本更新",
                        "上传前版本：$previousVersion；当前公开版本：$currentVersion。版本尚未变化，继续等待…",
                        (attempt + 1).toFloat() / 120f,
                        runUrl
                    )
                )
            } catch (t: Throwable) {
                onProgress(
                    SubscriptionBuildProgress(
                        "读取公开版本失败，正在重试",
                        (t.message ?: "网络暂时不可用") + " 暂存规则会保留。",
                        runUrl = runUrl
                    )
                )
            }
            delay(5_000)
        }
        val finalVersion = runCatching { withContext(Dispatchers.IO) { fetchVersion() } }.getOrNull()
        onProgress(
            SubscriptionBuildProgress(
                "尚未确认主订阅更新",
                "已等待约 10 分钟。上传前版本：$previousVersion；最后读取版本：${finalVersion ?: "读取失败"}。暂存规则已保留，请稍后重试或检查主订阅构建。",
                null,
                runUrl,
                true,
                false
            )
        )
    }


    private fun verifyPublishedRules(expectedRules: List<PublishedRuleExpectation>): Boolean {
        if (expectedRules.isEmpty()) return false
        val request = Request.Builder()
            .url("https://raw.githubusercontent.com/yf9571341941-cmd/Personal-GKD-only-YF/main/dist/gkd.json5?verify=${System.currentTimeMillis()}")
            .header("Cache-Control", "no-cache")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return false
            val root = JSONObject(response.body?.string().orEmpty())
            if (root.optLong("id", -1L) != SUB_ID) return false
            val apps = root.optJSONArray("apps") ?: return false
            return expectedRules.all { expected ->
                var found = false
                for (i in 0 until apps.length()) {
                    val app = apps.optJSONObject(i) ?: continue
                    if (app.optString("id") != expected.appId) continue
                    val groups = app.optJSONArray("groups") ?: continue
                    for (g in 0 until groups.length()) {
                        val rules = groups.optJSONObject(g)?.optJSONArray("rules") ?: continue
                        for (r in 0 until rules.length()) {
                            val rule = rules.optJSONObject(r) ?: continue
                            val expectedMatch = runCatching {
                                org.json.JSONTokener(expected.matches).nextValue() as? String
                            }.getOrNull() ?: expected.matches
                            if (rule.opt("matches")?.toString() == expectedMatch) {
                                found = true
                                break
                            }
                        }
                        if (found) break
                    }
                    if (found) break
                }
                found
            }
        }
    }

    private fun findRunUrl(commitSha: String): String? {
        val request = Request.Builder()
            .url("$RUNS_API?head_sha=$commitSha&per_page=20")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val runs = JSONObject(response.body?.string().orEmpty()).optJSONArray("workflow_runs") ?: return null
            for (index in 0 until runs.length()) {
                val run = runs.optJSONObject(index) ?: continue
                if (run.optString("head_sha") == commitSha && run.optString("event") == "push") {
                    return run.optString("html_url").takeIf { it.startsWith("https://github.com/") }
                }
            }
        }
        return null
    }

    private fun fetchVersion(): Long {
        val request = Request.Builder()
            .url("$VERSION_URL?verify=${System.currentTimeMillis()}")
            .header("Cache-Control", "no-cache")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("读取公开版本文件失败 HTTP ${response.code}")
            }
            val json = JSONObject(response.body?.string().orEmpty())
            if (json.optLong("id", -1L) != SUB_ID) {
                throw IllegalStateException("公开版本文件订阅 ID 不匹配")
            }
            val version = json.optLong("version", -1L)
            if (version <= 0L) {
                throw IllegalStateException("公开版本文件缺少有效 version")
            }
            return version
        }
    }
}
