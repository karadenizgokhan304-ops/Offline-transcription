package com.selim.offlinecircle

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.vision.text.Text
import kotlin.math.abs
import kotlin.math.min

class ScreenTranslateAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ScreenTranslateAccessibilityService? = null
            private set

        @Volatile
        var isFloatingVisible: Boolean = false
            private set
    }

    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var floatingView: View? = null
    private var floatingParams: WindowManager.LayoutParams? = null

    private var overlayContainer: FrameLayout? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var selectionView: SelectionOverlayView? = null
    private var resultCard: LinearLayout? = null
    private var translatedTextView: TextView? = null
    private var originalTextView: TextView? = null
    private var statusBadgeView: TextView? = null
    private var currentOcrText: Text? = null
    private var currentTranslatedResult: String = ""
    private var isForwardingGesture = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No background event tracking needed
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        hideOverlay()
        hideFloatingButton()
        instance = null
    }

    private fun overlayWindowType(): Int {
        return if (Settings.canDrawOverlays(this)) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
    }

    fun showFloatingButton() {
        if (floatingView != null) return

        val size = dp(50)
        val bubble = TextView(this).apply {
            text = "Ç"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E60F172A"))
                setStroke(dp(2), Color.parseColor("#38BDF8"))
            }
            elevation = dp(8).toFloat()
        }

        val params = WindowManager.LayoutParams(
            size,
            size,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - size - dp(12)
            y = resources.displayMetrics.heightPixels / 2
        }

        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        bubble.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) {
                        moved = true
                        params.x = initX + dx
                        params.y = initY + dy
                        try {
                            windowManager.updateViewLayout(bubble, params)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        triggerScreenCapture()
                    } else {
                        val screenW = resources.displayMetrics.widthPixels
                        params.x = if (params.x + size / 2 < screenW / 2) {
                            dp(8)
                        } else {
                            screenW - size - dp(8)
                        }
                        try {
                            windowManager.updateViewLayout(bubble, params)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }

                else -> false
            }
        }

        try {
            windowManager.addView(bubble, params)
            floatingView = bubble
            floatingParams = params
            isFloatingVisible = true
        } catch (e: Exception) {
            Toast.makeText(this, "Yüzen buton açılamadı: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
        }
    }

    fun hideFloatingButton() {
        floatingView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        floatingView = null
        floatingParams = null
        isFloatingVisible = false
    }

    private fun triggerScreenCapture() {
        if (overlayContainer != null) return

        floatingView?.visibility = View.INVISIBLE

        mainHandler.postDelayed({
            captureBitmap(
                onSuccess = { bitmap -> openSelectionOverlay(bitmap) },
                onFailure = { msg ->
                    floatingView?.visibility = View.VISIBLE
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            )
        }, 70L)
    }

    private fun captureBitmap(onSuccess: (Bitmap) -> Unit, onFailure: (String) -> Unit) {
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val hwBuffer = screenshot.hardwareBuffer
                    val bitmap = try {
                        val wrapped = Bitmap.wrapHardwareBuffer(hwBuffer, screenshot.colorSpace)
                        wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                    } finally {
                        hwBuffer.close()
                    }

                    if (bitmap != null) {
                        onSuccess(bitmap)
                    } else {
                        onFailure("Ekran yakalanamadı.")
                    }
                }

                override fun onFailure(errorCode: Int) {
                    onFailure("Ekran yakalama başarısız (Kod: $errorCode)")
                }
            }
        )
    }

    private fun openSelectionOverlay(bitmap: Bitmap) {
        currentOcrText = null
        currentTranslatedResult = ""

        val root = object : FrameLayout(this) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    hideOverlay()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            isFocusable = true
            isFocusableInTouchMode = true
        }

        // 1. Custom Word-style selection & 2-finger gesture view
        val selView = SelectionOverlayView(
            context = this,
            screenshot = bitmap,
            onTextSelected = { selectedText ->
                showTranslationCard(selectedText)
            },
            onSelectionCleared = {
                resultCard?.visibility = View.GONE
            },
            onTwoFingerGesture = { s0, e0, s1, e1 ->
                forwardTwoFingerGestureToBackground(s0, e0, s1, e1)
            }
        )
        selectionView = selView
        root.addView(
            selView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // 2. Top subtle status pill
        val statusBadge = TextView(this).apply {
            text = "Metinler okunuyor..."
            setTextColor(Color.parseColor("#E0F2FE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#CC0F172A"))
                setStroke(dp(1), Color.parseColor("#6638BDF8"))
            }
        }
        statusBadgeView = statusBadge
        root.addView(
            statusBadge,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = dp(40)
            }
        )

        // 3. Bottom action bar ("Tüm Ekranı Çevir" + "Kapat")
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                setColor(Color.parseColor("#F00F172A"))
                setStroke(dp(1), Color.parseColor("#6638BDF8"))
            }
            elevation = dp(10).toFloat()
        }

        val fullScreenBtn = TextView(this).apply {
            text = "Tüm Ekranı Çevir"
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#38BDF8"))
            }
            setOnClickListener { translateFullScreen() }
        }

        val closeBtn = TextView(this).apply {
            text = "Kapat"
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { hideOverlay() }
        }

        bottomBar.addView(fullScreenBtn)
        bottomBar.addView(
            closeBtn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
        )

        root.addView(
            bottomBar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(42)
            }
        )

        // 4. Draggable & Height-Bounded Result Card
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(16), dp(12), dp(16), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#F70F172A"))
                setStroke(dp(1), Color.parseColor("#38BDF8"))
            }
            elevation = dp(14).toFloat()
        }

        // Small drag pill at top center of card
        val dragPill = View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(3).toFloat()
                setColor(Color.parseColor("#475569"))
            }
        }
        val pillParams = LinearLayout.LayoutParams(dp(42), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(8)
        }

        val cardHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(4))
        }

        val cardTitle = TextView(this).apply {
            text = "⋮⋮ Çeviri (EN → TR)"
            setTextColor(Color.parseColor("#38BDF8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }

        val copyBtn = TextView(this).apply {
            text = "Kopyala"
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#38BDF8"))
            }
            setOnClickListener {
                if (currentTranslatedResult.isNotBlank()) {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Çeviri", currentTranslatedResult))
                    Toast.makeText(this@ScreenTranslateAccessibilityService, "Kopyalandı", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val dismissCardBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(12), dp(4), dp(4), dp(4))
            setOnClickListener {
                resultCard?.visibility = View.GONE
            }
        }

        cardHeader.addView(
            cardTitle,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        cardHeader.addView(copyBtn)
        cardHeader.addView(dismissCardBtn)

        // Make the card draggable by its header/top area
        var dragStartX = 0f
        var dragStartY = 0f
        var initTransX = 0f
        var initTransY = 0f

        val dragListener = View.OnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartX = event.rawX
                    dragStartY = event.rawY
                    initTransX = card.translationX
                    initTransY = card.translationY
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val newTx = initTransX + (event.rawX - dragStartX)
                    val newTy = initTransY + (event.rawY - dragStartY)
                    val maxX = ((root.width - card.width) * 0.5f).coerceAtLeast(dp(40).toFloat())
                    val minY = -(root.height - card.height - dp(120)).coerceAtLeast(dp(100)).toFloat()
                    val maxY = dp(80).toFloat()
                    card.translationX = newTx.coerceIn(-maxX, maxX)
                    card.translationY = newTy.coerceIn(minY, maxY)
                    true
                }

                else -> false
            }
        }
        cardHeader.setOnTouchListener(dragListener)
        dragPill.setOnTouchListener(dragListener)

        // Bounded ScrollView so long text NEVER covers the full screen
        val maxScrollHeight = min(dp(210), (resources.displayMetrics.heightPixels * 0.30f).toInt())
        val scroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val boundedSpec = MeasureSpec.makeMeasureSpec(maxScrollHeight, MeasureSpec.AT_MOST)
                super.onMeasure(widthMeasureSpec, boundedSpec)
            }
        }.apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }

        val textContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val trView = TextView(this).apply {
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            setLineSpacing(dp(3).toFloat(), 1f)
        }
        translatedTextView = trView

        val origView = TextView(this).apply {
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(8), 0, 0)
        }
        originalTextView = origView

        textContainer.addView(trView)
        textContainer.addView(origView)
        scroll.addView(textContainer)

        card.addView(dragPill, pillParams)
        card.addView(cardHeader)
        card.addView(scroll)
        resultCard = card

        val cardWidth = min(
            resources.displayMetrics.widthPixels - dp(32),
            dp(480)
        )
        root.addView(
            card,
            FrameLayout.LayoutParams(
                cardWidth,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = dp(104)
            }
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        try {
            windowManager.addView(root, params)
            overlayContainer = root
            overlayParams = params
            root.requestFocus()
        } catch (e: Exception) {
            floatingView?.visibility = View.VISIBLE
            Toast.makeText(this, "Katman açılamadı: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
            return
        }

        runOcrOnBitmap(bitmap)
    }

    private fun runOcrOnBitmap(bitmap: Bitmap) {
        statusBadgeView?.text = "Metinler okunuyor..."
        TranslationManager.recognizeText(
            bitmap = bitmap,
            onResult = { visionText ->
                currentOcrText = visionText
                selectionView?.ocrResult = visionText
                statusBadgeView?.text = "Sürükle seç • 2 parmakla kaydır"
            },
            onError = { err ->
                statusBadgeView?.text = "OCR hatası: $err"
            }
        )
    }

    /**
     * Temporarily makes overlay pass-through, dispatches the exact 2-finger pan/zoom gesture
     * to the background app, then re-captures the screen and updates OCR.
     */
    private fun forwardTwoFingerGestureToBackground(
        s0: PointF,
        e0: PointF,
        s1: PointF,
        e1: PointF
    ) {
        val root = overlayContainer ?: return
        val params = overlayParams ?: return
        if (isForwardingGesture) return
        isForwardingGesture = true

        resultCard?.visibility = View.GONE

        // Hide overlay & let touches pass directly to the background app
        root.visibility = View.INVISIBLE
        params.flags = params.flags or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        try {
            windowManager.updateViewLayout(root, params)
        } catch (_: Exception) {
        }

        val maxW = (resources.displayMetrics.widthPixels - 2).coerceAtLeast(2).toFloat()
        val maxH = (resources.displayMetrics.heightPixels - 2).coerceAtLeast(2).toFloat()

        fun clamp(p: PointF): PointF = PointF(
            p.x.coerceIn(1f, maxW),
            p.y.coerceIn(1f, maxH)
        )

        val cs0 = clamp(s0)
        val ce0 = clamp(e0)
        val cs1 = clamp(s1)
        val ce1 = clamp(e1)

        val path0 = Path().apply {
            moveTo(cs0.x, cs0.y)
            lineTo(ce0.x, ce0.y)
        }
        val path1 = Path().apply {
            moveTo(cs1.x, cs1.y)
            lineTo(ce1.x, ce1.y)
        }

        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path0, 0L, 260L))
            .addStroke(GestureDescription.StrokeDescription(path1, 0L, 260L))
            .build()

        mainHandler.postDelayed({
            val dispatched = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        recaptureAfterBackgroundMove()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        recaptureAfterBackgroundMove()
                    }
                },
                null
            )
            if (!dispatched) {
                recaptureAfterBackgroundMove()
            }
        }, 60L)
    }

    private fun recaptureAfterBackgroundMove() {
        // Wait briefly for the background scroll/zoom to settle
        mainHandler.postDelayed({
            val root = overlayContainer
            val params = overlayParams
            if (root == null || params == null) {
                isForwardingGesture = false
                return@postDelayed
            }

            captureBitmap(
                onSuccess = { newBitmap ->
                    selectionView?.updateScreenshot(newBitmap)
                    restoreOverlayInteraction(root, params)
                    runOcrOnBitmap(newBitmap)
                    isForwardingGesture = false
                },
                onFailure = {
                    restoreOverlayInteraction(root, params)
                    isForwardingGesture = false
                }
            )
        }, 260L)
    }

    private fun restoreOverlayInteraction(root: FrameLayout, params: WindowManager.LayoutParams) {
        params.flags = params.flags and
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv() and
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        root.visibility = View.VISIBLE
        try {
            windowManager.updateViewLayout(root, params)
            root.requestFocus()
        } catch (_: Exception) {
        }
    }

    private fun showTranslationCard(selectedText: String) {
        originalTextView?.text = selectedText
        translatedTextView?.text = "Çevriliyor..."
        resultCard?.visibility = View.VISIBLE

        TranslationManager.translateText(
            text = selectedText,
            onResult = { translated ->
                currentTranslatedResult = translated
                translatedTextView?.text = translated
            },
            onError = { err ->
                currentTranslatedResult = ""
                translatedTextView?.text = err
            }
        )
    }

    private fun translateFullScreen() {
        val ocr = currentOcrText
        if (ocr == null) {
            Toast.makeText(this, "Metinler henüz okunuyor, bir saniye...", Toast.LENGTH_SHORT).show()
            return
        }
        resultCard?.visibility = View.GONE
        statusBadgeView?.text = "Tüm ekran çevriliyor..."

        TranslationManager.translateBlocks(ocr.textBlocks) { translatedBlocks ->
            selectionView?.showFullScreenTranslations(translatedBlocks)
            statusBadgeView?.text = "Tüm ekran çevrildi (Yeni seçim yapabilirsin)"
        }
    }

    private fun hideOverlay() {
        overlayContainer?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        overlayContainer = null
        overlayParams = null
        selectionView = null
        resultCard = null
        translatedTextView = null
        originalTextView = null
        statusBadgeView = null
        currentOcrText = null
        isForwardingGesture = false
        floatingView?.visibility = View.VISIBLE
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
