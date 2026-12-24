package com.yf.gkdmanager

import android.graphics.Paint
import android.graphics.Rect
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions

internal data class CoordinatePoint(val x: Float, val y: Float)

@Composable
internal fun SnapshotVisualPicker(
    snapshot: SnapshotResult,
    selectedNodeIds: Set<Int>,
    onSelectionChange: (Set<Int>) -> Unit,
    focusedNodeId: Int? = null,
    onFocusedNodeChange: (Int?) -> Unit = {},
    coordinateMode: Boolean = false,
    coordinatePoint: CoordinatePoint? = null,
    onCoordinateChange: (CoordinatePoint) -> Unit = {},
    coordinateAnchorNodeId: Int? = null,
    selectorChecks: Map<Int, Pair<String, Int>> = snapshot.selectorChecks,
    screenshotOcrMode: Boolean = false,
    onOcrTextRecognized: (String, Float, Float) -> Unit = { _, _, _ -> }
) {
    val bitmap = snapshot.screenshot
    val drawableNodes = remember(snapshot) { snapshot.nodes.filter { it.bounds != null } }
    val currentSelectedNodeIds by rememberUpdatedState(selectedNodeIds)
    val currentOnSelectionChange by rememberUpdatedState(onSelectionChange)
    val currentOnFocusedNodeChange by rememberUpdatedState(onFocusedNodeChange)
    val currentOnCoordinateChange by rememberUpdatedState(onCoordinateChange)
    val currentOnOcrTextRecognized by rememberUpdatedState(onOcrTextRecognized)
    val ocrRecognizer = remember { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }
    var ocrBounds by remember(snapshot) { mutableStateOf<Rect?>(null) }
    var ocrStatus by remember(snapshot) { mutableStateOf<String>("") }
    val labelPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 12f
            isFakeBoldText = true
            setShadowLayer(3f, 1f, 1f, android.graphics.Color.BLACK)
        }
    }
    val denseSnapshot = snapshot.nodes.size > 160
    val veryDenseSnapshot = snapshot.nodes.size > 320
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (coordinateMode) "坐标点选" else if (screenshotOcrMode) "截图文字识别" else "可视化控件选择", style = MaterialTheme.typography.titleLarge)
        Text(
            if (coordinateMode) "点击截图中目标控件的实际位置。红色准星表示将要点击的位置；坐标会按屏幕宽高比例生成。" else if (screenshotOcrMode) "直接点击图片中的文字，设备端中文 OCR 会识别该文字，再尝试关联快照里的真实文字节点。" else "直接点击截图中要操作的控件。重叠节点优先命中面积更小的控件；再次点击可取消选择。",
            style = MaterialTheme.typography.bodySmall
        )
        if (bitmap == null) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Text("此快照没有可用截图，无法进行坐标点选。请导入包含截图的 GKD 快照。", Modifier.padding(12.dp))
            }
        } else {
            val ratio = bitmap.width.toFloat() / bitmap.height.toFloat()
            Box(Modifier.fillMaxWidth().aspectRatio(ratio).clip(RoundedCornerShape(14.dp)).background(Color.Black)) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "GKD 快照截图",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.FillBounds
                )
                Canvas(
                    Modifier.fillMaxSize().pointerInput(snapshot, coordinateMode, screenshotOcrMode) {
                        detectTapGestures { tap ->
                            val px = tap.x / size.width * bitmap.width
                            val py = tap.y / size.height * bitmap.height
                            if (screenshotOcrMode) {
                                ocrStatus = "正在识别点击位置的文字…"
                                ocrBounds = null
                                ocrRecognizer.process(InputImage.fromBitmap(bitmap, 0))
                                    .addOnSuccessListener { result ->
                                        val hit = result.textBlocks.flatMap { it.lines }.firstOrNull { line ->
                                            line.boundingBox?.contains(px.toInt(), py.toInt()) == true
                                        }
                                        if (hit != null) {
                                            ocrBounds = hit.boundingBox?.let { Rect(it) }
                                            ocrStatus = "识别到：${hit.text}"
                                            val box = hit.boundingBox
                                            val centerX = box?.centerX()?.toFloat()?.div(bitmap.width)?.coerceIn(0f, 1f) ?: (px / bitmap.width).coerceIn(0f, 1f)
                                            val centerY = box?.centerY()?.toFloat()?.div(bitmap.height)?.coerceIn(0f, 1f) ?: (py / bitmap.height).coerceIn(0f, 1f)
                                            currentOnOcrTextRecognized(hit.text, centerX, centerY)
                                        } else {
                                            ocrStatus = "点击位置未识别到文字，请点文字区域中央。"
                                            currentOnOcrTextRecognized("", (px / bitmap.width).coerceIn(0f, 1f), (py / bitmap.height).coerceIn(0f, 1f))
                                        }
                                    }
                                    .addOnFailureListener { failure ->
                                        ocrStatus = "OCR 识别失败：${failure.localizedMessage ?: "未知错误"}"
                                        currentOnOcrTextRecognized("", (px / bitmap.width).coerceIn(0f, 1f), (py / bitmap.height).coerceIn(0f, 1f))
                                    }
                            } else if (coordinateMode) {
                                currentOnCoordinateChange(CoordinatePoint(
                                    (px / bitmap.width).coerceIn(0f, 1f),
                                    (py / bitmap.height).coerceIn(0f, 1f)
                                ))
                            } else {
                                val hit = drawableNodes.filter { node ->
                                    val b = node.bounds
                                    b != null && b.contains(px, py)
                                }.minByOrNull { it.bounds?.area ?: Long.MAX_VALUE }
                                if (hit != null) {
                                    currentOnFocusedNodeChange(hit.id)
                                    currentOnSelectionChange(if (hit.id in currentSelectedNodeIds) currentSelectedNodeIds - hit.id else currentSelectedNodeIds + hit.id)
                                }
                            }
                        }
                    }
                ) {
                    ocrBounds?.let { b ->
                        val left = b.left.toFloat() / bitmap.width * size.width
                        val top = b.top.toFloat() / bitmap.height * size.height
                        val right = b.right.toFloat() / bitmap.width * size.width
                        val bottom = b.bottom.toFloat() / bitmap.height * size.height
                        drawRect(Color(0x55FF9800), Offset(left, top), Size((right-left).coerceAtLeast(1f), (bottom-top).coerceAtLeast(1f)))
                        drawRect(Color(0xFFFF9800), Offset(left, top), Size((right-left).coerceAtLeast(1f), (bottom-top).coerceAtLeast(1f)), style = Stroke(4f))
                    }
                    if (!coordinateMode && !screenshotOcrMode) {
                        drawableNodes.forEach { node ->
                            val selected = node.id in selectedNodeIds
                            val focused = node.id == focusedNodeId
                            if (veryDenseSnapshot && !selected && !focused) return@forEach
                            val b = node.bounds ?: return@forEach
                            val left = b.left.toFloat() / bitmap.width * size.width
                            val top = b.top.toFloat() / bitmap.height * size.height
                            val right = b.right.toFloat() / bitmap.width * size.width
                            val bottom = b.bottom.toFloat() / bitmap.height * size.height
                            val rectSize = Size((right - left).coerceAtLeast(1f), (bottom - top).coerceAtLeast(1f))
                            if (selected) drawRect(Color(0x5530BFAF), Offset(left, top), rectSize)
                            else drawRect(Color(0x66FFFFFF), Offset(left, top), rectSize, style = Stroke(1.5f))
                            if (focused) {
                                drawRect(Color(0x66FF9800), Offset(left, top), rectSize)
                                drawRect(Color(0xFFFF9800), Offset(left, top), rectSize, style = Stroke(6f))
                            } else if (selected) drawRect(Color(0xFF00A99D), Offset(left, top), rectSize, style = Stroke(4f))
                            if (!denseSnapshot || selected || focused) {
                                labelPaint.color = if (selected) android.graphics.Color.rgb(0, 120, 110) else android.graphics.Color.WHITE
                                drawContext.canvas.nativeCanvas.drawText("N${node.id}", left + 3f, (top + 15f).coerceAtMost(size.height - 2f), labelPaint)
                            }
                        }
                    } else {
                        coordinateAnchorNodeId?.let { anchorId ->
                            snapshot.allNodes.firstOrNull { it.id == anchorId }?.bounds?.let { b ->
                                val left = b.left.toFloat() / bitmap.width * size.width
                                val top = b.top.toFloat() / bitmap.height * size.height
                                val right = b.right.toFloat() / bitmap.width * size.width
                                val bottom = b.bottom.toFloat() / bitmap.height * size.height
                                drawRect(Color(0x44FF9800), Offset(left, top), Size((right-left).coerceAtLeast(1f), (bottom-top).coerceAtLeast(1f)))
                                drawRect(Color(0xFFFF9800), Offset(left, top), Size((right-left).coerceAtLeast(1f), (bottom-top).coerceAtLeast(1f)), style = Stroke(4f))
                            }
                        }
                        coordinatePoint?.let { point ->
                            val x = point.x * size.width
                            val y = point.y * size.height
                            drawCircle(Color.Red, radius = 18f, center = Offset(x, y), style = Stroke(width = 4f))
                            drawLine(Color.Red, Offset(x - 28f, y), Offset(x + 28f, y), strokeWidth = 3f)
                            drawLine(Color.Red, Offset(x, y - 28f), Offset(x, y + 28f), strokeWidth = 3f)
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("截图 ${bitmap.width} × ${bitmap.height}", style = MaterialTheme.typography.labelSmall)
                Text("·", color = MaterialTheme.colorScheme.outline)
                Text(if (coordinateMode) if (coordinateAnchorNodeId != null) "自动锚点：N$coordinateAnchorNodeId" else "点击截图设置坐标" else if (screenshotOcrMode) "点击图片中的文字进行识别" else if (focusedNodeId != null) "已定位：N$focusedNodeId" else "可点击节点 ${snapshot.nodes.size} 个", style = MaterialTheme.typography.labelSmall)
            }
            if (screenshotOcrMode && ocrStatus.isNotBlank()) {
                Text(ocrStatus, color = if (ocrStatus.startsWith("识别到")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (coordinateMode && coordinatePoint != null) {
                Text(
                    "选中位置：X ${(coordinatePoint.x * 10000f).toInt() / 100f}% · Y ${(coordinatePoint.y * 10000f).toInt() / 100f}%",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }

        if (!coordinateMode && !screenshotOcrMode) {
            val selected = snapshot.nodes.filter { it.id in selectedNodeIds }
            if (selected.isNotEmpty()) {
                Card {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("已选中 ${selected.size} 个控件", style = MaterialTheme.typography.titleMedium)
                        selected.forEach { node ->
                            val best = selectorChecks[node.id] ?: (node.toSelector() to 0)
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("${node.displayName} · node ${node.id}", style = MaterialTheme.typography.bodyMedium)
                                Text("类型：${node.className}", style = MaterialTheme.typography.bodySmall)
                                Text("坐标：${node.bounds ?: "快照未提供"} · 父节点：${node.parentId ?: "未知"} · 子节点：${node.childCount}", style = MaterialTheme.typography.bodySmall)
                                Text("文本：${node.text?.takeIf { it.isNotBlank() } ?: "无"}；描述：${node.desc?.takeIf { it.isNotBlank() } ?: "无"}", style = MaterialTheme.typography.bodySmall)
                                Text("可点击：${node.clickable} · 长按：${node.longClickable} · 可用：${node.enabled}", style = MaterialTheme.typography.bodySmall)
                                Text("推荐选择器：${best.first}", style = MaterialTheme.typography.labelSmall)
                                Text(
                                    if (best.second == 1) "快照内匹配：1 个（唯一）" else "快照内匹配：${best.second} 个（存在歧义，建议继续细化）",
                                    color = if (best.second == 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.labelSmall
                                )
                                node.selectorCandidates().forEach { candidate ->
                                    Text("候选：$candidate", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (node != selected.lastOrNull()) HorizontalDivider()
                        }
                    }
                }
            }
        }
        snapshot.warnings.forEach { warning ->
            Text("提示：$warning", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
        }
    }
}
