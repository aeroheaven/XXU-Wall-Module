package me.yourschool.wall.ui

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import me.yourschool.wall.R
import me.yourschool.wall.config.WallConfig

/**
 * Module settings (Material 3). Writes MMKV in the module process; the injected QQ
 * process reads back via ConfigProvider. No external HTTP — submissions arrive from
 * QQ private chat (MsgIntake) into the inbox.
 */
class SettingsActivity : AppCompatActivity() {

    private val ugcLabels = arrayOf("所有人可见 (1)", "好友可见 (4)", "部分可见 (16)", "仅自己 (64)", "部分不可见 (128)")
    private val ugcValues = intArrayOf(1, 4, 16, 64, 128)

    private lateinit var swIntake: MaterialSwitch
    private lateinit var swStranger: MaterialSwitch
    private lateinit var swAuto: MaterialSwitch
    private lateinit var spUgc: Spinner
    private lateinit var etCategory: TextInputEditText
    private lateinit var etKeyword: TextInputEditText
    private lateinit var etMin: TextInputEditText
    private lateinit var etMax: TextInputEditText
    private lateinit var etDaily: TextInputEditText
    private lateinit var etCooldown: TextInputEditText
    private lateinit var etWatermark: TextInputEditText
    private lateinit var etWords: TextInputEditText
    private lateinit var etRetention: TextInputEditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            WallConfig.init(this)
            setContentView(buildUi())
            setTitle(R.string.app_name)
        } catch (e: Throwable) {
            me.yourschool.wall.util.CrashReporter.showFallback(this, e)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi(): android.view.View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }

        col.addView(button("打开收件箱（投稿列表 / 手动发布）", filled = true) {
            startActivity(Intent(this, InboxActivity::class.java))
        })
        col.addView(divider())

        col.addView(sectionTitle("投稿接收（QQ 私聊）"))
        swIntake = switch("启用私聊投稿接收", WallConfig.intakeEnabled); col.addView(swIntake)
        swStranger = switch("允许非好友投稿（默认仅好友）", WallConfig.intakeAllowStranger); col.addView(swStranger)
        swAuto = switch("自动发布（关闭=仅入收件箱，人工点发布）", WallConfig.autoPublish); col.addView(swAuto)
        etCategory = text("默认分类（单号前缀）", WallConfig.intakeDefaultCategory, false); col.addView(etCategory.parent as android.view.View)
        etKeyword = text("投稿触发词（可空，如“投稿”）", WallConfig.intakeKeyword, false); col.addView(etKeyword.parent as android.view.View)
        col.addView(divider())

        col.addView(sectionTitle("发布节奏"))
        etMin = text("随机间隔-最小(秒)", WallConfig.publishIntervalMinSec.toString(), true); col.addView(etMin.parent as android.view.View)
        etMax = text("随机间隔-最大(秒)", WallConfig.publishIntervalMaxSec.toString(), true); col.addView(etMax.parent as android.view.View)
        etDaily = text("每日上限", WallConfig.dailyLimit.toString(), true); col.addView(etDaily.parent as android.view.View)
        etCooldown = text("同投稿人冷却(秒)", WallConfig.cooldownSec.toString(), true); col.addView(etCooldown.parent as android.view.View)
        col.addView(divider())

        col.addView(sectionTitle("说说与成图"))
        spUgc = Spinner(this).apply {
            adapter = ArrayAdapter(this@SettingsActivity,
                com.google.android.material.R.layout.support_simple_spinner_dropdown_item, ugcLabels)
            setSelection(ugcValues.indexOf(WallConfig.ugcRight).coerceAtLeast(0))
        }
        col.addView(spUgc, lp())
        etWatermark = text("墙标识 / 水印文字", WallConfig.watermarkText, false); col.addView(etWatermark.parent as android.view.View)
        etWords = text("敏感词文件路径（每行一词）", WallConfig.sensitiveWordsPath, false); col.addView(etWords.parent as android.view.View)
        etRetention = text("台账保留天数（≥180）", WallConfig.archiveRetentionDays.toString(), true); col.addView(etRetention.parent as android.view.View)

        col.addView(button("保存配置", filled = true) { save() })
        col.addView(button("恢复默认") { resetDefaults() })
        col.addView(caption("注入作用域已静态声明为 com.tencent.mobileqq；改完配置需 QQ 重读（重启 QQ 或等下次轮询）。"))
        return ScrollView(this).apply { addView(col) }
    }

    private fun save() {
        val min = num(etMin, 40); val max = num(etMax, 120)
        if (min > max) { snackbar("最小间隔不能大于最大间隔"); return }
        WallConfig.save(WallConfig.KEY_INTAKE_ENABLED, swIntake.isChecked)
        WallConfig.save(WallConfig.KEY_INTAKE_ALLOW_STRANGER, swStranger.isChecked)
        WallConfig.save(WallConfig.KEY_AUTO_PUBLISH, swAuto.isChecked)
        WallConfig.save(WallConfig.KEY_INTAKE_CATEGORY, str(etCategory, "树洞"))
        WallConfig.save(WallConfig.KEY_INTAKE_KEYWORD, str(etKeyword, ""))
        WallConfig.save(WallConfig.KEY_PUBLISH_INTERVAL_MIN, min)
        WallConfig.save(WallConfig.KEY_PUBLISH_INTERVAL_MAX, max)
        WallConfig.save(WallConfig.KEY_DAILY_LIMIT, num(etDaily, 50))
        WallConfig.save(WallConfig.KEY_COOLDOWN_SEC, num(etCooldown, 60))
        WallConfig.save(WallConfig.KEY_UGC_RIGHT, ugcValues[spUgc.selectedItemPosition.coerceIn(0, ugcValues.lastIndex)])
        WallConfig.save(WallConfig.KEY_WATERMARK_TEXT, str(etWatermark, "XX大学万能墙"))
        WallConfig.save(WallConfig.KEY_SENSITIVE_WORDS_PATH, str(etWords, ""))
        WallConfig.save(WallConfig.KEY_ARCHIVE_RETENTION_DAYS, num(etRetention, 180))
        snackbar("已保存")
    }

    private fun resetDefaults() {
        swIntake.isChecked = true; swStranger.isChecked = false; swAuto.isChecked = false
        etCategory.setText("树洞"); etKeyword.setText("")
        etMin.setText("40"); etMax.setText("120"); etDaily.setText("50"); etCooldown.setText("60")
        spUgc.setSelection(0); etWatermark.setText("XX大学万能墙"); etWords.setText(""); etRetention.setText("180")
        snackbar("已填回默认，记得保存")
    }

    // ── builders ──
    private fun lp() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) }
    private fun sectionTitle(t: String) = TextView(this).apply {
        text = t; setTextColor(getColor(R.color.wall_primary)); setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(4), dp(18), dp(4), dp(6))
    }
    private fun caption(t: String) = TextView(this).apply {
        text = t; setTextColor(getColor(android.R.color.darker_gray)); textSize = 12f; setPadding(dp(4), dp(10), dp(4), dp(10))
    }
    private fun divider() = MaterialDivider(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8); bottomMargin = dp(4) }
    }
    private fun switch(t: String, c: Boolean) = MaterialSwitch(this).apply {
        text = t; isChecked = c; setPadding(dp(4), dp(14), dp(4), dp(14))
    }
    private fun button(t: String, filled: Boolean = false, onClick: () -> Unit) = MaterialButton(this).apply {
        if (!filled) {
            // outlined variant without relying on a non-existent isFilled property
            setTextColor(context.getColor(me.yourschool.wall.R.color.wall_primary))
        }
        text = t
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        setOnClickListener { onClick() }
    }
    /** Returns the inner TextInputEditText; its .parent is the TextInputLayout to add. */
    private fun text(label: String, value: String, numeric: Boolean): TextInputEditText {
        val layout = TextInputLayout(this).apply { this.hint = label }
        val et = TextInputEditText(layout.context).apply {
            setText(value)
            if (numeric) inputType = InputType.TYPE_CLASS_NUMBER
        }
        layout.addView(et)
        return et
    }
    private fun str(et: TextInputEditText, def: String) = et.text?.toString()?.trim() ?: def
    private fun num(et: TextInputEditText, def: Int) = et.text?.toString()?.toIntOrNull() ?: def
    private fun snackbar(s: String) = Snackbar.make(findViewById(android.R.id.content), s, Snackbar.LENGTH_SHORT).show()
}
