package me.yourschool.wall.ui

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import me.yourschool.wall.config.WallConfig

/**
 * Module settings screen. Runs in the MODULE process (me.yourschool.wall), so it
 * writes directly to this app's MMKV. The injected QQ process reads the same
 * values back through [me.yourschool.wall.config.ConfigProvider].
 *
 * Pure android.widget (no AppCompat/Compose) to keep the build light and CI stable.
 */
class SettingsActivity : Activity() {

    private val ugcLabels = arrayOf(
        "所有人可见 (1)", "好友可见 (4)", "部分可见 (16)", "仅自己 (64)", "部分不可见 (128)"
    )
    private val ugcValues = intArrayOf(1, 4, 16, 64, 128)

    private val reviewModes = arrayOf("both", "remote", "local", "off")
    private val reviewModeLabels = arrayOf(
        "本地+远程 (both)", "仅远程接口 (remote)", "仅本地模型 (local)", "关闭图像审核 (off)"
    )

    private lateinit var etSource: EditText
    private lateinit var etMin: EditText
    private lateinit var etMax: EditText
    private lateinit var etDaily: EditText
    private lateinit var etWatermark: EditText
    private lateinit var etWords: EditText
    private lateinit var spUgc: Spinner
    private lateinit var cbAuto: CheckBox

    private lateinit var etReviewUrl: EditText
    private lateinit var spReviewMode: Spinner
    private lateinit var cbFailOpen: CheckBox
    private lateinit var etReviewTimeout: EditText
    private lateinit var etCooldown: EditText
    private lateinit var etPoll: EditText
    private lateinit var etRetention: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WallConfig.init(this)
        title = getString(me.yourschool.wall.R.string.app_name) + " · 设置"
        setContentView(buildUi())
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): android.view.View {
        val root = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }

        // ── 投稿来源 ──
        col.addView(section("① 投稿来源"))
        col.addView(header("投稿接口地址 (留空=不轮询)"))
        etSource = field(WallConfig.sourceApiUrl, "https://wall.example.com")
        col.addView(etSource)
        col.addView(header("轮询间隔（秒）"))
        etPoll = fieldInt(WallConfig.pollIntervalSec.toString())
        col.addView(etPoll)

        // ── 发布节奏 ──
        col.addView(section("② 发布节奏"))
        col.addView(header("随机发布间隔（秒） 最小 ~ 最大"))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        etMin = fieldInt(WallConfig.publishIntervalMinSec.toString())
        etMax = fieldInt(WallConfig.publishIntervalMaxSec.toString())
        row.addView(etMin, lpWeight(1f))
        row.addView(spaced("~"))
        row.addView(etMax, lpWeight(1f))
        col.addView(row)
        col.addView(header("每日发布上限"))
        etDaily = fieldInt(WallConfig.dailyLimit.toString())
        col.addView(etDaily)
        col.addView(header("同投稿人冷却（秒）"))
        etCooldown = fieldInt(WallConfig.cooldownSec.toString())
        col.addView(etCooldown)

        // ── 说说设置 ──
        col.addView(section("③ 说说可见范围"))
        spUgc = spinnerWith(ugcLabels, ugcValues.indexOf(WallConfig.ugcRight).coerceAtLeast(0))
        col.addView(spUgc)
        cbAuto = checkBox("自动发布（关闭=仅采集，人工触发）", WallConfig.autoPublish)
        col.addView(cbAuto)

        // ── 审核后端 ──
        col.addView(section("④ 图像审核后端"))
        col.addView(header("审核模式"))
        spReviewMode = spinnerWith(reviewModeLabels, reviewModes.indexOf(WallConfig.reviewMode).coerceAtLeast(0))
        col.addView(spReviewMode)
        col.addView(header("审核接口地址 (remote/both 必填)"))
        etReviewUrl = field(WallConfig.reviewApiUrl, "https://review.example.com/v1/image")
        col.addView(etReviewUrl)
        col.addView(header("审核超时（秒）"))
        etReviewTimeout = fieldInt(WallConfig.reviewTimeoutSec.toString())
        col.addView(etReviewTimeout)
        cbFailOpen = checkBox("后端不可达时放行 (fail-open)", WallConfig.reviewFailOpen)
        col.addView(cbFailOpen)
        col.addView(note("默认 fail-closed（后端不可达则拦截，更安全）。remote 约定：POST {\"image\":\"<base64>\"} → {\"ok\":true} 或 {\"ok\":false,\"reason\":\"...\"}。local 模式需开发者在代码中注册 ComplianceGate.localChecker。"))

        // ── 成图 / 水印 ──
        col.addView(section("⑤ 成图与水印"))
        col.addView(header("墙标识 / 水印文字"))
        etWatermark = field(WallConfig.watermarkText, "XX大学万能墙")
        col.addView(etWatermark)
        col.addView(header("敏感词文件路径（每行一词）"))
        etWords = field(WallConfig.sensitiveWordsPath, "/sdcard/wall/sensitive.txt")
        col.addView(etWords)
        col.addView(header("台账/存档保留天数（合规要求 ≥180）"))
        etRetention = fieldInt(WallConfig.archiveRetentionDays.toString())
        col.addView(etRetention)

        // ── 操作 ──
        col.addView(Button(this).apply { text = "保存配置"; setOnClickListener { save() } })
        col.addView(Button(this).apply { text = "恢复默认"; setOnClickListener { resetDefaults() } })
        col.addView(note("修改后需 QQ 进程重新读取（重启 QQ 或等待下次轮询）。注入作用域已在清单中静态声明为 com.tencent.mobileqq。"))

        root.addView(col)
        return root
    }

    private fun save() {
        val min = etMin.text.toString().toIntOrNull() ?: 40
        val max = etMax.text.toString().toIntOrNull() ?: 120
        if (min > max) { toast("最小间隔不能大于最大间隔"); return }

        WallConfig.save(WallConfig.KEY_SOURCE_API_URL, etSource.text.toString().trim())
        WallConfig.save(WallConfig.KEY_POLL_INTERVAL_SEC, etPoll.text.toString().toIntOrNull() ?: 120)
        WallConfig.save(WallConfig.KEY_PUBLISH_INTERVAL_MIN, min)
        WallConfig.save(WallConfig.KEY_PUBLISH_INTERVAL_MAX, max)
        WallConfig.save(WallConfig.KEY_DAILY_LIMIT, etDaily.text.toString().toIntOrNull() ?: 50)
        WallConfig.save(WallConfig.KEY_COOLDOWN_SEC, etCooldown.text.toString().toIntOrNull() ?: 60)
        WallConfig.save(WallConfig.KEY_UGC_RIGHT, ugcValues[spUgc.selectedItemPosition.coerceIn(0, ugcValues.lastIndex)])
        WallConfig.save(WallConfig.KEY_AUTO_PUBLISH, cbAuto.isChecked)
        WallConfig.save(WallConfig.KEY_REVIEW_MODE, reviewModes[spReviewMode.selectedItemPosition.coerceIn(0, reviewModes.lastIndex)])
        WallConfig.save(WallConfig.KEY_REVIEW_API_URL, etReviewUrl.text.toString().trim())
        WallConfig.save(WallConfig.KEY_REVIEW_TIMEOUT_SEC, etReviewTimeout.text.toString().toIntOrNull() ?: 15)
        WallConfig.save(WallConfig.KEY_REVIEW_FAIL_OPEN, cbFailOpen.isChecked)
        WallConfig.save(WallConfig.KEY_WATERMARK_TEXT, etWatermark.text.toString().trim())
        WallConfig.save(WallConfig.KEY_SENSITIVE_WORDS_PATH, etWords.text.toString().trim())
        WallConfig.save(WallConfig.KEY_ARCHIVE_RETENTION_DAYS, etRetention.text.toString().toIntOrNull() ?: 180)

        val mode = reviewModes[spReviewMode.selectedItemPosition]
        if ((mode == "remote" || mode == "both") && etReviewUrl.text.isBlank()) {
            toast("已保存，但当前审核模式需要填写审核接口地址")
        } else toast("已保存")
    }

    private fun resetDefaults() {
        etSource.setText(""); etPoll.setText("120")
        etMin.setText("40"); etMax.setText("120"); etDaily.setText("50"); etCooldown.setText("60")
        spUgc.setSelection(0); cbAuto.isChecked = true
        spReviewMode.setSelection(0); etReviewUrl.setText(""); etReviewTimeout.setText("15")
        cbFailOpen.isChecked = false
        etWatermark.setText("XX大学万能墙"); etWords.setText(""); etRetention.setText("180")
        toast("已填回默认值，记得点保存")
    }

    // ── small view builders ──
    private fun section(t: String) = TextView(this).apply {
        text = t; isClickable = false
        setTextColor(Color.parseColor("#7A3E12"))
        textSize = 18f
        setPadding(dp(4), dp(22), dp(4), dp(4))
    }

    private fun header(t: String) = TextView(this).apply {
        text = t; setTextColor(Color.parseColor("#B85D1F"))
        setPadding(dp(4), dp(12), dp(4), dp(2))
    }

    private fun note(t: String) = TextView(this).apply {
        text = t; setTextColor(Color.DKGRAY); textSize = 12f
        setPadding(dp(4), dp(6), dp(4), dp(6))
    }

    private fun spaced(t: String) = TextView(this).apply {
        text = " $t "; setPadding(dp(8), 0, dp(8), 0)
    }

    private fun field(value: String, hint: String) = EditText(this).apply {
        setText(value); setHint(hint); inputType = InputType.TYPE_CLASS_TEXT
    }

    private fun fieldInt(value: String) = EditText(this).apply {
        setText(value); inputType = InputType.TYPE_CLASS_NUMBER
    }

    private fun spinnerWith(items: Array<String>, sel: Int) = Spinner(this).apply {
        adapter = ArrayAdapter(this@SettingsActivity,
            android.R.layout.simple_spinner_dropdown_item, items)
        setSelection(sel)
    }

    private fun checkBox(text: String, checked: Boolean) = CheckBox(this).apply {
        this.text = text; isChecked = checked; setPadding(dp(4), dp(10), dp(4), dp(10))
    }

    private fun lpWeight(w: Float) = LinearLayout.LayoutParams(
        0, LinearLayout.LayoutParams.WRAP_CONTENT, w)

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
