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
    val matchedStartNodeIds: List<Int> = emptyList(),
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

        if (nodes.none { it.id == startNodeId }) {
            return GkdSelectorEngineResult(
                compiled = true,
                typeValidated = true,
                matchCount = 0,
                matchedNodeIds = emptyList(),
                error = "语义目标节点不在当前快照中"
            )
        }
        val adapter = SnapshotNodeAdapter(nodes)
        val matchedPairs = runCatching {
            nodes.mapNotNull { candidate ->
                selector.match(candidate, adapter, MatchOptions(fastQuery = false))
                    ?.let { matched -> candidate.id to matched.id }
            }.distinct()
        }.getOrElse { error ->
            return GkdSelectorEngineResult(
                compiled = true,
                typeValidated = true,
                matchCount = 0,
                matchedNodeIds = emptyList(),
                error = "GKD 快照匹配执行失败：${error.message ?: error::class.simpleName}"
            )
        }
        // The selector must match exactly one semantic start node, and that start node must
        // be the AI/user-identified target. It must also resolve to the expected clickable node.
        val matchedStartIds = matchedPairs.map { it.first }.distinct()
        val matchedActionIds = matchedPairs.map { it.second }.distinct()
        if (matchedStartIds.size != 1) {
            return GkdSelectorEngineResult(
                compiled = true,
                typeValidated = true,
                matchCount = matchedStartIds.size,
                matchedStartNodeIds = matchedStartIds,
                matchedNodeIds = matchedActionIds,
                error = "官方 GKD 引擎在当前快照中匹配到 ${matchedStartIds.size} 个语义起点，要求唯一匹配"
            )
        }
        if (matchedStartIds.single() != startNodeId) {
            return GkdSelectorEngineResult(
                compiled = true,
                typeValidated = true,
                matchCount = matchedStartIds.size,
                matchedStartNodeIds = matchedStartIds,
                matchedNodeIds = matchedActionIds,
                error = "官方 GKD 引擎匹配到的语义起点与提案指定目标节点不一致"
            )
        }
        if (matchedActionIds.size != 1 || matchedActionIds.single() != expectedActionNodeId) {
            return GkdSelectorEngineResult(
                compiled = true,
                typeValidated = true,
                matchCount = matchedStartIds.size,
                matchedStartNodeIds = matchedStartIds,
                matchedNodeIds = matchedActionIds,
                error = "官方 GKD 引擎匹配到的动作节点与提案指定节点不一致"
            )
        }
        return GkdSelectorEngineResult(
            compiled = true,
            typeValidated = true,
            matchCount = matchedStartIds.size,
            matchedStartNodeIds = matchedStartIds,
            matchedNodeIds = matchedActionIds
        )
    }
}
