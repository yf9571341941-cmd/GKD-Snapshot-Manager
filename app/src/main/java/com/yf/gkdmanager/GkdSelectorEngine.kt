package com.yf.gkdmanager

import li.gkd.selector.MatchOptions
import li.gkd.selector.Selector
import li.gkd.selector.SelectorCompileResult
import li.gkd.selector.SelectorTypeResult
import li.gkd.selector.createDefaultSelectorTypeModel

internal data class GkdSelectorEngineResult(
    val compiled: Boolean,
    val typeValidated: Boolean,
    val matchCount: Int,
    val matchedNodeIds: List<Int>,
    val error: String? = null
)

/**
 * Executes the pinned official GKD selector parser, type checker, and matcher against a snapshot.
 * A successful snapshot match is not evidence of runtime execution inside the target app.
 */
internal object GkdSelectorEngine {
    fun validateAndMatch(
        selectorSource: String,
        nodes: List<SnapshotNode>,
        expectedActionNodeId: Int,
        startNodeId: Int = expectedActionNodeId
    ): GkdSelectorEngineResult {
        val compiled = Selector.compile(selectorSource)
        val selector = when (compiled) {
            is SelectorCompileResult.Success -> compiled.value
            is SelectorCompileResult.Failure -> return GkdSelectorEngineResult(
                compiled = false,
                typeValidated = false,
                matchCount = 0,
                matchedNodeIds = emptyList(),
                error = "GKD 选择器语法错误：${compiled.error.message}"
            )
        }

        val typeResult = selector.validateType(createDefaultSelectorTypeModel())
        when (typeResult) {
            is SelectorTypeResult.Failure -> return GkdSelectorEngineResult(
                compiled = true,
                typeValidated = false,
                matchCount = 0,
                matchedNodeIds = emptyList(),
                error = "GKD 选择器类型错误：${typeResult.error.message}"
            )
            is SelectorTypeResult.Success -> Unit
        }

        val startNode = nodes.firstOrNull { it.id == startNodeId }
            ?: return GkdSelectorEngineResult(
                compiled = true,
                typeValidated = true,
                matchCount = 0,
                matchedNodeIds = emptyList(),
                error = "语义目标节点不在当前快照中"
            )
        val adapter = SnapshotNodeAdapter(nodes)
        val matchedId = runCatching {
            selector.match(startNode, adapter, MatchOptions(fastQuery = false))?.id
        }.getOrElse { error ->
            return GkdSelectorEngineResult(
                compiled = true,
                typeValidated = true,
                matchCount = 0,
                matchedNodeIds = emptyList(),
                error = "GKD 快照匹配执行失败：${error.message ?: error::class.simpleName}"
            )
        }
        // Match only from the semantic target node. This prevents a broad selector that
        // happens to match the clickable ancestor from being accepted without matching
        // the target content that the user actually described.
        val matchedIds = listOfNotNull(matchedId)

        if (matchedIds.size != 1) {
            return GkdSelectorEngineResult(
                compiled = true,
                typeValidated = true,
                matchCount = matchedIds.size,
                matchedNodeIds = matchedIds,
                error = "官方 GKD 引擎在当前快照中匹配到 ${matchedIds.size} 个动作节点，要求唯一匹配"
            )
        }
        if (matchedIds.single() != expectedActionNodeId) {
            return GkdSelectorEngineResult(
                compiled = true,
                typeValidated = true,
                matchCount = matchedIds.size,
                matchedNodeIds = matchedIds,
                error = "官方 GKD 引擎匹配到的动作节点与提案指定节点不一致"
            )
        }
        return GkdSelectorEngineResult(
            compiled = true,
            typeValidated = true,
            matchCount = matchedIds.size,
            matchedNodeIds = matchedIds
        )
    }
}
