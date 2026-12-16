package com.selim.offlinecircle

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import com.google.mlkit.vision.text.Text
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class SelectionOverlayView(
    context: Context,
    screenshot: Bitmap,
    private val onTextSelected: (String) -> Unit,
    private val onSelectionCleared: () -> Unit,
    private val onTwoFingerGesture: (PointF, PointF, PointF, PointF) -> Unit
) : View(context) {

    private data class IndexedWord(
        val index: Int,
        val text: String,
        val viewRect: RectF,
        val lineId: Int,
        val blockId: Int
    )

    private var screenshotBitmap: Bitmap = screenshot
    private var orderedWords: List<IndexedWord> = emptyList()

    var ocrResult: Text? = null
        set(value) {
            field = value
            rebuildWordIndex()
            invalidate()
        }

    private var fullScreenTranslations: List<TranslatedBlock> = emptyList()
    private var isFullScreenMode = false

    // Word-style selection state
    private var isSelecting = false
    private var startWordIdx = -1
    private var endWordIdx = -1

    // Two-finger background scroll/zoom state
    private var isTwoFingerGesture = false
    private var gestureDispatched = false
    private var pointerId0 = -1
    private var pointerId1 = -1
    private var start0 = PointF()
    private var start1 = PointF()
    private var curr0 = PointF()
    private var curr1 = PointF()
    private var panPreviewX = 0f
    private var panPreviewY = 0f

    private val fullRect = Rect()

    private val dimPaint = Paint().apply {
        color = Color.argb(24, 0, 0, 0)
        style = Paint.Style.FILL
    }

    private val borderGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(95, 56, 189, 248)
        style = Paint.Style.STROKE
        strokeWidth = dp(10f)
    }

    private val borderInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 56, 189, 248)
        style = Paint.Style.STROKE
        strokeWidth = dp(2.5f)
    }

    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(105, 56, 189, 248)
        style = Paint.Style.FILL
    }

    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#38BDF8")
        style = Paint.Style.FILL
    }

    private val blockBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val blockTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        isSubpixelText = true
    }

    fun updateScreenshot(newBitmap: Bitmap) {
        screenshotBitmap = newBitmap
        ocrResult = null
        orderedWords = emptyList()
        isFullScreenMode = false
        fullScreenTranslations = emptyList()
        startWordIdx = -1
        endWordIdx = -1
        panPreviewX = 0f
        panPreviewY = 0f
        invalidate()
    }

    fun showFullScreenTranslations(blocks: List<TranslatedBlock>) {
        fullScreenTranslations = blocks
        isFullScreenMode = true
        startWordIdx = -1
        endWordIdx = -1
        invalidate()
    }

    fun clearSelection() {
        isFullScreenMode = false
        fullScreenTranslations = emptyList()
        startWordIdx = -1
        endWordIdx = -1
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (ocrResult != null) {
            rebuildWordIndex()
        }
    }

    private fun rebuildWordIndex() {
        val text = ocrResult
        if (text == null || width == 0 || height == 0) {
            orderedWords = emptyList()
            return
        }

        val scaleX = width.toFloat() / screenshotBitmap.width.toFloat()
        val scaleY = height.toFloat() / screenshotBitmap.height.toFloat()

        val blocksWithRects = text.textBlocks.mapNotNull { block ->
            val r = block.boundingBox ?: return@mapNotNull null
            Pair(
                block,
                RectF(r.left * scaleX, r.top * scaleY, r.right * scaleX, r.bottom * scaleY)
            )
        }

        val sortedBlocks = sortBlocksInReadingOrder(blocksWithRects)
        val result = mutableListOf<IndexedWord>()
        var lineCounter = 0

        sortedBlocks.forEachIndexed { blockIdx, (block, _) ->
            val sortedLines = block.lines
                .filter { it.boundingBox != null }
                .sortedBy { it.boundingBox!!.top }

            for (line in sortedLines) {
                val sortedElements = line.elements
                    .filter { it.boundingBox != null && it.text.isNotBlank() }
                    .sortedBy { it.boundingBox!!.left }

                for (el in sortedElements) {
                    val r = el.boundingBox!!
                    val vr = RectF(
                        r.left * scaleX,
                        r.top * scaleY,
                        r.right * scaleX,
                        r.bottom * scaleY
                    )
                    result.add(
                        IndexedWord(
                            index = result.size,
                            text = el.text,
                            viewRect = vr,
                            lineId = lineCounter,
                            blockId = blockIdx
                        )
                    )
                }
                lineCounter++
            }
        }

        orderedWords = result
    }

    /**
     * Handles both 1-column pages and 2-column academic papers cleanly without comparator violations.
     */
    private fun sortBlocksInReadingOrder(
        blocks: List<Pair<Text.TextBlock, RectF>>
    ): List<Pair<Text.TextBlock, RectF>> {
        if (blocks.size <= 1) return blocks

        // Detect side-by-side column pairs
        val gapMidpoints = mutableListOf<Float>()
        for (i in blocks.indices) {
            val a = blocks[i].second
            for (j in i + 1 until blocks.size) {
                val b = blocks[j].second
                val vOverlap = min(a.bottom, b.bottom) - max(a.top, b.top)
                val minH = min(a.height(), b.height()).coerceAtLeast(1f)
                if (vOverlap > minH * 0.25f) {
                    val hOverlap = min(a.right, b.right) - max(a.left, b.left)
                    val minW = min(a.width(), b.width()).coerceAtLeast(1f)
                    if (hOverlap < minW * 0.15f) {
                        val leftBlock = if (a.centerX() < b.centerX()) a else b
                        val rightBlock = if (a.centerX() < b.centerX()) b else a
                        gapMidpoints.add((leftBlock.right + rightBlock.left) * 0.5f)
                    }
                }
            }
        }

        if (gapMidpoints.isEmpty()) {
            return blocks.sortedWith(compareBy<Pair<Text.TextBlock, RectF>> { it.second.top }.thenBy { it.second.left })
        }

        val splitX = gapMidpoints.average().toFloat()
        val margin = dp(12f)

        val fullWidth = mutableListOf<Pair<Text.TextBlock, RectF>>()
        val leftCol = mutableListOf<Pair<Text.TextBlock, RectF>>()
        val rightCol = mutableListOf<Pair<Text.TextBlock, RectF>>()

        for (pair in blocks) {
            val r = pair.second
            when {
                r.left < splitX - margin && r.right > splitX + margin -> fullWidth.add(pair)
                r.centerX() < splitX -> leftCol.add(pair)
                else -> rightCol.add(pair)
            }
        }

        fullWidth.sortBy { it.second.top }
        leftCol.sortBy { it.second.top }
        rightCol.sortBy { it.second.top }

        val output = mutableListOf<Pair<Text.TextBlock, RectF>>()
        var prevBottom = Float.NEGATIVE_INFINITY

        for (fw in fullWidth) {
            val cutY = fw.second.top
            output.addAll(leftCol.filter { it.second.centerY() >= prevBottom && it.second.centerY() < cutY })
            output.addAll(rightCol.filter { it.second.centerY() >= prevBottom && it.second.centerY() < cutY })
            output.add(fw)
            prevBottom = cutY
        }

        output.addAll(leftCol.filter { it.second.centerY() >= prevBottom })
        output.addAll(rightCol.filter { it.second.centerY() >= prevBottom })

        return output
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        fullRect.set(0, 0, width, height)

        // 1. Frozen screenshot (with subtle pan preview during 2-finger drag)
        canvas.save()
        if (isTwoFingerGesture && (panPreviewX != 0f || panPreviewY != 0f)) {
            canvas.translate(panPreviewX, panPreviewY)
        }
        canvas.drawBitmap(screenshotBitmap, null, fullRect, null)
        canvas.restore()

        canvas.drawRect(fullRect, dimPaint)

        // 2. Full screen translations OR Word-style continuous selection highlights
        if (isFullScreenMode) {
            drawFullScreenTranslations(canvas)
        } else if (startWordIdx in orderedWords.indices && endWordIdx in orderedWords.indices) {
            val from = min(startWordIdx, endWordIdx)
            val to = max(startWordIdx, endWordIdx)

            // Merge highlights per line for a clean Word-like selection bar
            val lineBounds = LinkedHashMap<Int, RectF>()
            for (i in from..to) {
                val w = orderedWords[i]
                val existing = lineBounds[w.lineId]
                if (existing == null) {
                    lineBounds[w.lineId] = RectF(w.viewRect)
                } else {
                    existing.union(w.viewRect)
                }
            }

            val padH = dp(2.5f)
            val padV = dp(1.5f)
            for (r in lineBounds.values) {
                val expanded = RectF(r.left - padH, r.top - padV, r.right + padH, r.bottom + padV)
                canvas.drawRoundRect(expanded, dp(4f), dp(4f), highlightPaint)
            }

            // Start & End selection handles (Word-style)
            val firstRect = orderedWords[from].viewRect
            val lastRect = orderedWords[to].viewRect
            canvas.drawRect(
                firstRect.left - dp(2f),
                firstRect.top - padV,
                firstRect.left + dp(1f),
                firstRect.bottom + padV,
                handlePaint
            )
            canvas.drawCircle(firstRect.left - dp(0.5f), firstRect.top - dp(4f), dp(4f), handlePaint)

            canvas.drawRect(
                lastRect.right - dp(1f),
                lastRect.top - padV,
                lastRect.right + dp(2f),
                lastRect.bottom + padV,
                handlePaint
            )
            canvas.drawCircle(lastRect.right + dp(0.5f), lastRect.bottom + dp(4f), dp(4f), handlePaint)
        }

        // 3. Thin glowing border frame around screen edges
        val inset = dp(2f)
        val borderRect = RectF(inset, inset, width - inset, height - inset)
        canvas.drawRoundRect(borderRect, dp(18f), dp(18f), borderGlowPaint)
        canvas.drawRoundRect(borderRect, dp(18f), dp(18f), borderInnerPaint)
    }

    private fun drawFullScreenTranslations(canvas: Canvas) {
        val scaleX = width.toFloat() / screenshotBitmap.width.toFloat()
        val scaleY = height.toFloat() / screenshotBitmap.height.toFloat()
        val pad = dp(4f)

        for (block in fullScreenTranslations) {
            val viewRect = RectF(
                (block.rect.left * scaleX - pad).coerceAtLeast(0f),
                (block.rect.top * scaleY - pad).coerceAtLeast(0f),
                (block.rect.right * scaleX + pad).coerceAtMost(width.toFloat()),
                (block.rect.bottom * scaleY + pad).coerceAtMost(height.toFloat())
            )

            val bgColor = sampleBackgroundColor(block.rect)
            blockBgPaint.color = Color.argb(242, Color.red(bgColor), Color.green(bgColor), Color.blue(bgColor))
            canvas.drawRoundRect(viewRect, dp(6f), dp(6f), blockBgPaint)

            val luminance = (0.299 * Color.red(bgColor) + 0.587 * Color.green(bgColor) + 0.114 * Color.blue(bgColor))
            blockTextPaint.color = if (luminance > 140) Color.parseColor("#0F172A") else Color.parseColor("#F8FAFC")

            val boxW = max(20, (viewRect.width() - pad * 1.5f).toInt())
            val boxH = max(20f, viewRect.height() - pad)

            var textSize = dp(15f)
            var layout: StaticLayout
            do {
                blockTextPaint.textSize = textSize
                layout = StaticLayout.Builder
                    .obtain(block.translatedText, 0, block.translatedText.length, blockTextPaint, boxW)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setIncludePad(false)
                    .build()
                if (layout.height <= boxH || textSize <= dp(8.5f)) break
                textSize -= dp(1f)
            } while (textSize >= dp(8.5f))

            canvas.save()
            canvas.clipRect(viewRect)
            canvas.translate(viewRect.left + pad * 0.75f, viewRect.top + pad * 0.5f)
            layout.draw(canvas)
            canvas.restore()
        }
    }

    private fun sampleBackgroundColor(bmpRect: Rect): Int {
        val w = screenshotBitmap.width
        val h = screenshotBitmap.height
        val coords = listOf(
            Pair((bmpRect.left - 3).coerceIn(0, w - 1), (bmpRect.top - 3).coerceIn(0, h - 1)),
            Pair((bmpRect.right + 3).coerceIn(0, w - 1), (bmpRect.top - 3).coerceIn(0, h - 1)),
            Pair((bmpRect.left - 3).coerceIn(0, w - 1), (bmpRect.bottom + 3).coerceIn(0, h - 1)),
            Pair((bmpRect.right + 3).coerceIn(0, w - 1), (bmpRect.bottom + 3).coerceIn(0, h - 1))
        )
        var r = 0
        var g = 0
        var b = 0
        for ((x, y) in coords) {
            val c = screenshotBitmap.getPixel(x, y)
            r += Color.red(c)
            g += Color.green(c)
            b += Color.blue(c)
        }
        return Color.rgb(r / coords.size, g / coords.size, b / coords.size)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (isFullScreenMode) {
                    isFullScreenMode = false
                    fullScreenTranslations = emptyList()
                }
                isTwoFingerGesture = false
                gestureDispatched = false
                panPreviewX = 0f
                panPreviewY = 0f

                onSelectionCleared()
                val idx = findNearestWordIndex(event.x, event.y)
                if (idx != -1) {
                    isSelecting = true
                    startWordIdx = idx
                    endWordIdx = idx
                } else {
                    isSelecting = false
                    startWordIdx = -1
                    endWordIdx = -1
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount == 2) {
                    // Cancel 1-finger selection and switch to 2-finger background scroll/zoom
                    isSelecting = false
                    startWordIdx = -1
                    endWordIdx = -1
                    isTwoFingerGesture = true
                    gestureDispatched = false

                    pointerId0 = event.getPointerId(0)
                    pointerId1 = event.getPointerId(1)
                    start0.set(event.getX(0), event.getY(0))
                    start1.set(event.getX(1), event.getY(1))
                    curr0.set(start0)
                    curr1.set(start1)
                    panPreviewX = 0f
                    panPreviewY = 0f
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (isTwoFingerGesture) {
                    val i0 = event.findPointerIndex(pointerId0)
                    val i1 = event.findPointerIndex(pointerId1)
                    if (i0 != -1 && i1 != -1) {
                        curr0.set(event.getX(i0), event.getY(i0))
                        curr1.set(event.getX(i1), event.getY(i1))
                        val dx0 = curr0.x - start0.x
                        val dy0 = curr0.y - start0.y
                        val dx1 = curr1.x - start1.x
                        val dy1 = curr1.y - start1.y
                        panPreviewX = (dx0 + dx1) * 0.5f
                        panPreviewY = (dy0 + dy1) * 0.5f
                        invalidate()
                    }
                    return true
                }

                if (isSelecting) {
                    val idx = findNearestWordIndex(event.x, event.y)
                    if (idx != -1 && idx != endWordIdx) {
                        endWordIdx = idx
                        invalidate()
                    }
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (isTwoFingerGesture && !gestureDispatched) {
                    val move0 = hypot(curr0.x - start0.x, curr0.y - start0.y)
                    val move1 = hypot(curr1.x - start1.x, curr1.y - start1.y)
                    if (move0 > dp(10f) || move1 > dp(10f)) {
                        gestureDispatched = true
                        panPreviewX = 0f
                        panPreviewY = 0f
                        invalidate()
                        onTwoFingerGesture(
                            PointF(start0.x, start0.y),
                            PointF(curr0.x, curr0.y),
                            PointF(start1.x, start1.y),
                            PointF(curr1.x, curr1.y)
                        )
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isTwoFingerGesture) {
                    isTwoFingerGesture = false
                    panPreviewX = 0f
                    panPreviewY = 0f
                    invalidate()
                    return true
                }

                if (isSelecting && startWordIdx in orderedWords.indices && endWordIdx in orderedWords.indices) {
                    isSelecting = false
                    val selectedText = buildSelectedText(startWordIdx, endWordIdx)
                    if (selectedText.isNotEmpty()) {
                        onTextSelected(selectedText)
                    }
                } else {
                    isSelecting = false
                }
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun findNearestWordIndex(x: Float, y: Float): Int {
        if (orderedWords.isEmpty()) return -1

        val vTol = dp(6f)
        val hTol = dp(4f)

        // 1. Direct hit
        for (w in orderedWords) {
            val r = w.viewRect
            if (x >= r.left - hTol && x <= r.right + hTol &&
                y >= r.top - vTol && y <= r.bottom + vTol
            ) {
                return w.index
            }
        }

        // 2. Same horizontal line band (like Word when cursor is in margin or between words)
        var bestSameLineIdx = -1
        var bestSameLineDx = Float.MAX_VALUE
        for (w in orderedWords) {
            val r = w.viewRect
            if (y >= r.top - dp(10f) && y <= r.bottom + dp(10f)) {
                val dx = when {
                    x < r.left -> r.left - x
                    x > r.right -> x - r.right
                    else -> 0f
                }
                if (dx < bestSameLineDx) {
                    bestSameLineDx = dx
                    bestSameLineIdx = w.index
                }
            }
        }
        if (bestSameLineIdx != -1 && bestSameLineDx < dp(140f)) {
            return bestSameLineIdx
        }

        // 3. Weighted nearest word fallback
        var bestIdx = -1
        var bestScore = Float.MAX_VALUE
        for (w in orderedWords) {
            val r = w.viewRect
            val dx = when {
                x < r.left -> r.left - x
                x > r.right -> x - r.right
                else -> 0f
            }
            val dy = when {
                y < r.top -> r.top - y
                y > r.bottom -> y - r.bottom
                else -> 0f
            }
            val score = hypot(dx, dy * 2.5f)
            if (score < bestScore) {
                bestScore = score
                bestIdx = w.index
            }
        }

        return if (bestScore < dp(220f)) bestIdx else -1
    }

    private fun buildSelectedText(a: Int, b: Int): String {
        val from = min(a, b)
        val to = max(a, b)
        val sb = StringBuilder()

        var prevWord: IndexedWord? = null
        for (i in from..to) {
            val w = orderedWords[i]
            if (prevWord == null) {
                sb.append(w.text)
            } else if (w.blockId != prevWord.blockId) {
                sb.append("\n\n").append(w.text)
            } else if (w.lineId != prevWord.lineId) {
                // Merge hyphenated line breaks like "sub-" + "sequent" -> "subsequent"
                if (sb.endsWith("-") && sb.length >= 2 && sb[sb.length - 2].isLetter()) {
                    sb.deleteCharAt(sb.length - 1)
                    sb.append(w.text)
                } else {
                    sb.append(" ").append(w.text)
                }
            } else {
                sb.append(" ").append(w.text)
            }
            prevWord = w
        }
        return sb.toString().trim()
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
