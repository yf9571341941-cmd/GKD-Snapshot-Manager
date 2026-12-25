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
    private const val VERSION_URL = "https://raw.githubusercontent.com/yf9571341941-cmd/My-GKD-Subscription/main/dist/gkd.version.json5"
    private const val SUB_ID = 957134L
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
        watch(previousVersion, onProgress)
    }

    /**
     * The version is sampled before the custom source is uploaded.
     * A strictly newer public version is the publication signal; no per-rule
     * body comparison or Actions API permission is required.
     */
    suspend fun watch(
        previousVersion: Long,
        onProgress: (SubscriptionBuildProgress) -> Unit
    ) {
        onProgress(
            SubscriptionBuildProgress(
                "等待主订阅版本更新",
                "上传前公开版本：$previousVersion。正在轮询公开版本文件；版本号递增后即确认主订阅已更新。"
            )
        )
        for (attempt in 0 until 120) {
            try {
                val currentVersion = withContext(Dispatchers.IO) { fetchVersion() }
                if (currentVersion > previousVersion) {
                    onProgress(
                        SubscriptionBuildProgress(
                            "主订阅更新成功",
                            "上传前版本：$previousVersion；上传后版本：$currentVersion。检测到公开版本号已递增，可以在 GKD 中更新订阅。",
                            1f,
                            null,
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
                        (attempt + 1).toFloat() / 120f
                    )
                )
            } catch (t: Throwable) {
                onProgress(
                    SubscriptionBuildProgress(
                        "读取公开版本失败，正在重试",
                        (t.message ?: "网络暂时不可用") + " 暂存规则会保留。"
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
                null,
                true,
                false
            )
        )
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
