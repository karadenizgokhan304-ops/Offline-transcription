package com.selim.offlinecircle

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var modelStatusText: TextView
    private lateinit var modelBtn: TextView
    private lateinit var overlayStatusText: TextView
    private lateinit var accessibilityStatusText: TextView
    private lateinit var toggleFloatingBtn: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        refreshStatuses()
    }

    private fun buildUi(): ScrollView {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B1120"))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(48), dp(20), dp(32))
        }

        val title = TextView(this).apply {
            text = "Offline Çevir"
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
        }

        val subtitle = TextView(this).apply {
            text = "Word tarzı seçim, 2 parmakla sayfa kaydırma ve %100 internetsiz İngilizce → Türkçe ekran çevirici."
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(6), 0, dp(24))
        }

        root.addView(title)
        root.addView(subtitle)

        // Card 1: Offline Model
        val (card1, status1, btn1) = createStepCard(
            stepTitle = "1. Çevrimdışı Dil Paketi (EN → TR)",
            desc = "Tek seferlik ~30 MB indirilir. Sonrasında tamamen internetsiz çalışır.",
            buttonLabel = "Dil Paketini İndir"
        ) {
            modelStatusText.text = "İndiriliyor... (İnternet gerekli)"
            modelBtn.isEnabled = false
            TranslationManager.downloadModel(
                onSuccess = {
                    runOnUiThread {
                        modelBtn.isEnabled = true
                        refreshStatuses()
                        Toast.makeText(this, "Dil paketi hazır!", Toast.LENGTH_SHORT).show()
                    }
                },
                onError = { err ->
                    runOnUiThread {
                        modelBtn.isEnabled = true
                        modelStatusText.text = "Hata: $err"
                    }
                }
            )
        }
        modelStatusText = status1
        modelBtn = btn1
        root.addView(card1)

        // Card 2: Overlay Permission
        val (card2, status2, _) = createStepCard(
            stepTitle = "2. Üstte Göster İzni",
            desc = "Yüzen butonu, ince çerçeveyi ve taşınabilir çeviri kartını göstermek için.",
            buttonLabel = "İzin Ayarını Aç"
        ) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }
        overlayStatusText = status2
        root.addView(card2)

        // Card 3: Accessibility Permission
        val (card3, status3, _) = createStepCard(
            stepTitle = "3. Erişilebilirlik Servisi",
            desc = "Ekranı anlık okumak ve 2 parmakla arka plandaki sayfayı kaydırmak için. Yüklü uygulamalar → Offline Çevir'i aç.",
            buttonLabel = "Erişilebilirliği Aç"
        ) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        accessibilityStatusText = status3
        root.addView(card3)

        // Main Toggle Button
        toggleFloatingBtn = TextView(this).apply {
            text = "Yüzen Butonu Başlat"
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(20), dp(16), dp(20), dp(16))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#38BDF8"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }

            setOnClickListener {
                val service = ScreenTranslateAccessibilityService.instance
                if (service == null) {
                    Toast.makeText(
                        this@MainActivity,
                        "Önce 3. adımdan Erişilebilirlik Servisini açmalısın.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@setOnClickListener
                }
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(
                        this@MainActivity,
                        "Önce 2. adımdan Üstte Göster iznini vermelisin.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@setOnClickListener
                }

                if (ScreenTranslateAccessibilityService.isFloatingVisible) {
                    service.hideFloatingButton()
                } else {
                    service.showFloatingButton()
                }
                refreshStatuses()
            }
        }
        root.addView(toggleFloatingBtn)

        scroll.addView(root)
        return scroll
    }

    private fun createStepCard(
        stepTitle: String,
        desc: String,
        buttonLabel: String,
        onClick: () -> Unit
    ): Triple<LinearLayout, TextView, TextView> {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor("#1E293B"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }

        val titleView = TextView(this).apply {
            text = stepTitle
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        }

        val descView = TextView(this).apply {
            text = desc
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(4), 0, dp(10))
        }

        val statusView = TextView(this).apply {
            text = "Kontrol ediliyor..."
            setTextColor(Color.parseColor("#38BDF8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, 0, 0, dp(10))
        }

        val btn = TextView(this).apply {
            text = buttonLabel
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#E0F2FE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#334155"))
            }
            setOnClickListener { onClick() }
        }

        card.addView(titleView)
        card.addView(descView)
        card.addView(statusView)
        card.addView(btn)

        return Triple(card, statusView, btn)
    }

    private fun refreshStatuses() {
        val overlayOk = Settings.canDrawOverlays(this)
        overlayStatusText.text = if (overlayOk) "Durum: İzin verildi ✓" else "Durum: İzin bekleniyor"
        overlayStatusText.setTextColor(
            Color.parseColor(if (overlayOk) "#4ADE80" else "#FBBF24")
        )

        val accOk = ScreenTranslateAccessibilityService.instance != null
        accessibilityStatusText.text = if (accOk) "Durum: Aktif ✓" else "Durum: Kapalı"
        accessibilityStatusText.setTextColor(
            Color.parseColor(if (accOk) "#4ADE80" else "#FBBF24")
        )

        TranslationManager.isModelDownloaded { ready ->
            runOnUiThread {
                modelStatusText.text = if (ready) "Durum: Hazır (%100 Offline) ✓" else "Durum: İndirilmedi"
                modelStatusText.setTextColor(
                    Color.parseColor(if (ready) "#4ADE80" else "#FBBF24")
                )
            }
        }

        if (ScreenTranslateAccessibilityService.isFloatingVisible) {
            toggleFloatingBtn.text = "Yüzen Butonu Kapat"
            (toggleFloatingBtn.background as? GradientDrawable)?.setColor(Color.parseColor("#F87171"))
        } else {
            toggleFloatingBtn.text = "Yüzen Butonu Başlat"
            (toggleFloatingBtn.background as? GradientDrawable)?.setColor(Color.parseColor("#38BDF8"))
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
