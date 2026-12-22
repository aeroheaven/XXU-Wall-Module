package me.yourschool.wall.ui

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.graphics.BitmapFactory
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import me.yourschool.wall.R
import me.yourschool.wall.config.WallConfig
import me.yourschool.wall.inbox.Inbox
import me.yourschool.wall.inbox.InboxClient
import me.yourschool.wall.inbox.Submission
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * KernelSU / Material-3 style shell: black background, big title, a status-tile row
 * (active tile + numeric tiles), an info card, an action list, and a bottom navigation
 * bar switching between 主页 / 收件箱 / 设置 / 关于. All screens are built
 * programmatically (no fragile XML) and reuse the crash-safe TextInputLayout pattern.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var container: FrameLayout
    private lateinit var bottomNav: BottomNavigationView

    // Inbox filter: null = 全部
    private var inboxFilter: Submission.State? = null

    private val ugcLabels = arrayOf("所有人可见 (1)", "好友可见 (4)", "部分可见 (16)", "仅自己 (64)", "部分不可见 (128)")
    private val ugcValues = intArrayOf(1, 4, 16, 64, 128)

    // Settings widgets (rebuilt whenever the settings screen is shown)
    private var swIntake: MaterialSwitch? = null
    private var swStranger: MaterialSwitch? = null
    private var swAuto: MaterialSwitch? = null
    private var swDebug: MaterialSwitch? = null
    private var spUgc: Spinner? = null
    private var tilCategory: TextInputLayout? = null
    private var tilKeyword: TextInputLayout? = null
    private var tilMin: TextInputLayout? = null
    private var tilMax: TextInputLayout? = null
    private var tilDaily: TextInputLayout? = null
    private var tilCooldown: TextInputLayout? = null
    private var tilWatermark: TextInputLayout? = null
    private var tilWords: TextInputLayout? = null
    private var tilRetention: TextInputLayout? = null
    private var tilPort: TextInputLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            WallConfig.init(this)
            Inbox.init(this)
            setContentView(buildRoot())
            showScreen(R.id.nav_home)
        } catch (e: Throwable) {
            me.yourschool.wall.util.CrashReporter.showFallback(this, e)
        }
    }

    private fun buildRoot(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(R.color.wall_bg))
        }
        container = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        bottomNav = BottomNavigationView(this).apply {
            menuInflater.inflate(R.menu.bottom_nav, menu)
        }
        bottomNav.setOnItemSelectedListener { item -> showScreen(item.itemId); true }
        root.addView(container)
        root.addView(bottomNav, LinearLayout.LayoutParams(-1, -2))
        return root
    }

    private fun showScreen(id: Int) {
        container.removeAllViews()
        val v = when (id) {
            R.id.nav_inbox -> buildInbox()
            R.id.nav_settings -> buildSettings()
            R.id.nav_about -> buildAbout()
            else -> buildHome()
        }
        container.addView(v, FrameLayout.LayoutParams(-1, -1))
    }

    // ─────────────────────────── HOME ───────────────────────────
    // Live status refs (updated by an async GET to the QQ-process debug server).
    private var cardActive: MaterialCardView? = null
    private var tvActiveTitle: TextView? = null
    private var tvActiveSub: TextView? = null
    private var ivActive: ImageView? = null
    private var tvEnqueued: TextView? = null
    private var tvXposed: TextView? = null
    private var tvCookie: TextView? = null
    private var tvUin: TextView? = null

    private fun buildHome(): View {
        val pending = InboxClient.countPending(this)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(24))
        }
        col.addView(TextView(this).apply {
            text = "万能墙"; textSize = 34f; setTextColor(color(R.color.wall_text_primary))
            setTypeface(typeface, Typeface.BOLD); setPadding(dp(4), 0, 0, dp(16))
        })

        // status tiles: [active card] [stats column]
        val tiles = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = lp(0)
        }
        tiles.addView(activeTile(), lpW(0, 1.2f, dp(6)))
        val stats = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = lpW(0, 1f, 0)
        }
        stats.addView(statTile("待处理投稿", pending.toString()))
        val hEnq = statTileValue("累计入队 / 收私聊", "… / …", top = true)
        tvEnqueued = hEnq.value
        stats.addView(hEnq.card)
        tiles.addView(stats)
        col.addView(tiles)

        // info card
        col.addView(sectionTitle("运行环境"))
        col.addView(card().apply {
            addView(column(this@MainActivity).apply {
                addView(infoRow("模块版本", versionName()))
                addView(infoRow("QQ 版本", qqVersion()))
                addView(infoRowLive("Xposed 框架", "检测中…") { tvXposed = it })
                addView(infoRowLive("空间 Cookie", "检测中…") { tvCookie = it })
                addView(infoRowLive("当前 UIN", "—") { tvUin = it })
                addView(infoRow("设备型号", "${Build.MANUFACTURER} ${Build.MODEL}", last = true))
            })
        })

        // action list
        col.addView(sectionTitle("操作"))
        col.addView(card().apply {
            addView(column(this@MainActivity).apply {
                addView(actionRow("收件箱", "审核投稿 / 手动发布") { bottomNav.selectedItemId = R.id.nav_inbox })
                addView(actionRow("投稿设置", "接收 / 节奏 / 成图 / 水印") { bottomNav.selectedItemId = R.id.nav_settings })
                addView(actionRow("调试端口", "HTTP：本机 & 局域网 :${WallConfig.debugPort}") { openDebug() })
                addView(actionRow("关于", "项目说明与开源信息", chevron = false) { bottomNav.selectedItemId = R.id.nav_about })
            })
        })

        loadDebugStatus()
        return scroll(col)
    }

    private fun activeTile(): MaterialCardView {
        val c = card(fill = color(R.color.wall_surface_variant))
        cardActive = c
        val fg = color(R.color.wall_text_secondary)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(TextView(this).apply {
            text = "检测中…"; textSize = 22f; setTextColor(fg); setTypeface(typeface, Typeface.BOLD)
            tvActiveTitle = this
        })
        box.addView(TextView(this).apply {
            text = "正在读取注入状态…"; textSize = 13f; setTextColor(fg); setPadding(0, dp(6), 0, 0)
            tvActiveSub = this
        })
        box.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_about)
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56)).apply { topMargin = dp(14); gravity = Gravity.END }
            ivActive = this
        })
        c.addView(box)
        return c
    }

    /** Async GET the QQ-process debug /status and paint the tiles with the truth. */
    private fun loadDebugStatus() {
        val port = WallConfig.debugPort
        Thread {
            val body = httpGet("http://127.0.0.1:$port/status")
            runOnUiThread { applyDebugStatus(body) }
        }.also { it.isDaemon = true }.start()
    }

    private fun applyDebugStatus(json: String?) {
        val o = runCatching { if (json.isNullOrBlank()) null else JSONObject(json) }.getOrNull()
        if (o == null) {
            tvActiveTitle?.text = "未激活"
            tvActiveSub?.text = "读不到 QQ 进程调试端口\n请确认已装 v0.7.9 并重启 QQ、调试端口已开"
            tvXposed?.text = "未检测到注入"
            return
        }
        val injected = o.optBoolean("intakeRegistered") || o.optBoolean("isReady")
        val cookieOk = o.optBoolean("cookieInit") && o.optInt("pSkeyLen") > 0
        val selfUin = o.optString("cookieUin").ifBlank { o.optString("selfUin") }

        val c = cardActive
        if (injected) {
            c?.setCardBackgroundColor(color(R.color.wall_ok_bg))
            tvActiveTitle?.setTextColor(color(R.color.wall_ok_fg))
            tvActiveSub?.setTextColor(color(R.color.wall_ok_fg))
            tvActiveTitle?.text = "已激活"
            tvActiveSub?.text = "投稿监听运行中\nUIN: ${selfUin.ifBlank { "—" }}"
            ivActive?.setImageResource(R.drawable.ic_check)
        } else {
            c?.setCardBackgroundColor(color(R.color.wall_warn_bg))
            tvActiveTitle?.setTextColor(color(R.color.wall_warn_fg))
            tvActiveSub?.setTextColor(color(R.color.wall_warn_fg))
            tvActiveTitle?.text = "未激活"
            tvActiveSub?.text = "QQ 未就绪或未注入\n请检查模块开关 / 作用域"
            ivActive?.setImageResource(R.drawable.ic_about)
        }
        tvEnqueued?.text = "${o.optInt("enqueued")} / ${o.optInt("recvCallbacks")}"
        tvXposed?.text = if (injected) "已注入 (LSPosed/LSPatch)" else "未检测到注入"
        tvCookie?.text = when {
            cookieOk -> "就绪 (p_skey ✓)"
            o.optBoolean("cookieInit") -> "已初始化，p_skey 待获取"
            else -> "未就绪"
        }
        tvUin?.text = selfUin.ifBlank { "—" }
    }

    private fun httpGet(url: String): String? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 2500; conn.readTimeout = 2500
        conn.requestMethod = "GET"
        conn.inputStream.bufferedReader().use { it.readText() }
    }.getOrNull()

    private fun statTile(label: String, value: String, top: Boolean = false): MaterialCardView {
        return statTileCard(label, value, top)
    }

    private class StatHolder(val card: MaterialCardView, val value: TextView)

    private fun statTileValue(label: String, value: String, top: Boolean = false): StatHolder {
        val c = statTileCard(label, value, top)
        val tv = (c.getChildAt(0) as LinearLayout).getChildAt(1) as TextView
        return StatHolder(c, tv)
    }

    private fun statTileCard(label: String, value: String, top: Boolean): MaterialCardView {
        val c = card()
        c.layoutParams = lpW(-1, 0f, if (top) dp(12) else 0)
        c.addView(column(this).apply {
            addView(TextView(this@MainActivity).apply {
                text = label; textSize = 13f; setTextColor(color(R.color.wall_text_secondary))
            })
            addView(TextView(this@MainActivity).apply {
                text = value; textSize = 28f; setTextColor(color(R.color.wall_text_primary))
                setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(4), 0, 0)
            })
        })
        return c
    }

    /** infoRow that hands back the VALUE TextView so it can be updated live. */
    private fun infoRowLive(title: String, value: String, assign: (TextView) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        row.addView(TextView(this).apply {
            text = title; textSize = 13f; setTextColor(color(R.color.wall_text_secondary))
        })
        val tv = TextView(this).apply {
            text = value; textSize = 16f; setTextColor(color(R.color.wall_text_primary)); setPadding(0, dp(2), 0, 0)
        }
        row.addView(tv)
        assign(tv)
        return row
    }

    private fun openDebug() {
        val url = "http://127.0.0.1:${WallConfig.debugPort}/status"
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure { snackbar("请用浏览器打开 $url") }
    }

    // ─────────────────────────── INBOX ───────────────────────────
    private fun buildInbox(): View {
        val all = Inbox.all().sortedByDescending { it.submittedAtMs }
        val counts = all.groupingBy { it.state }.eachCount()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(24))
        }

        // header: title + refresh
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addView(TextView(this@MainActivity).apply {
                text = "投稿管理"; textSize = 30f; setTextColor(color(R.color.wall_text_primary))
                setTypeface(typeface, Typeface.BOLD)
            })
            addView(TextView(this@MainActivity).apply {
                text = "共 ${all.size} 条 · 待处理 ${counts[Submission.State.PENDING] ?: 0}"
                textSize = 13f; setTextColor(color(R.color.wall_text_secondary)); setPadding(0, dp(2), 0, 0)
            })
        })
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_refresh)
            contentDescription = "刷新"
            val tv = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
            setBackgroundResource(tv.resourceId)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener { showScreen(R.id.nav_inbox) }
        })
        col.addView(header)

        // filter chips
        val chips = ChipGroup(this).apply {
            isSingleSelection = true; selectionRequired = true
            layoutParams = lp(14)
        }
        val defs = listOf<Pair<String, Submission.State?>>(
            "全部" to null,
            "待处理" to Submission.State.PENDING,
            "已发布" to Submission.State.PUBLISHED,
            "已拒绝" to Submission.State.REJECTED,
            "失败" to Submission.State.FAILED
        )
        defs.forEachIndexed { idx, (label, st) ->
            val chip = Chip(this).apply {
                text = label; isCheckable = true
                id = View.generateViewId()
                val n = if (st == null) all.size else (counts[st] ?: 0)
                if (st != null) text = "$label $n"
            }
            chips.addView(chip)
            if (inboxFilter == st) chips.check(chip.id)
            if (idx == 0 && inboxFilter == null) chips.check(chip.id)
        }
        chips.setOnCheckedStateChangeListener { _, checked ->
            val id = checked.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val label = chips.findViewById<Chip>(id).text.toString()
            inboxFilter = when {
                label.startsWith("待处理") -> Submission.State.PENDING
                label.startsWith("已发布") -> Submission.State.PUBLISHED
                label.startsWith("已拒绝") -> Submission.State.REJECTED
                label.startsWith("失败") -> Submission.State.FAILED
                else -> null
            }
            showScreen(R.id.nav_inbox)
        }
        col.addView(chips)

        val shown = all.filter { inboxFilter == null || it.state == inboxFilter }
        if (shown.isEmpty()) {
            col.addView(card().apply {
                addView(TextView(this@MainActivity).apply {
                    text = if (all.isEmpty())
                        "暂无投稿。\n让投稿人给本 QQ 号发私聊即可进入收件箱。\n（若设了关键词，需以关键词开头）"
                    else "该筛选下暂无条目。"
                    textSize = 14f; setTextColor(color(R.color.wall_text_secondary)); setLineSpacing(0f, 1.3f)
                })
            })
        }
        for (s in shown) col.addView(subCard(s))
        return scroll(col)
    }

    private fun subCard(s: Submission): MaterialCardView {
        val c = card()
        c.layoutParams = lp(12)
        c.addView(column(this).apply {
            // top: category badge + serial + state
            val top = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            }
            top.addView(badge(s.category))
            top.addView(TextView(this@MainActivity).apply {
                text = if (s.serial.isNotBlank()) "  ${s.serial}" else ""
                textSize = 12f; setTextColor(color(R.color.wall_text_secondary))
            })
            top.addView(View(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
            })
            top.addView(TextView(this@MainActivity).apply {
                text = stateLabel(s.state); textSize = 12f
                setTextColor(stateColor(s.state)); setTypeface(typeface, Typeface.BOLD)
            })
            addView(top)

            // sender + time
            addView(TextView(this@MainActivity).apply {
                text = "${s.senderName.ifBlank { s.senderUin }}  ·  ${fmtTime(s.submittedAtMs)}"
                textSize = 12f; setTextColor(color(R.color.wall_text_secondary)); setPadding(0, dp(8), 0, 0)
            })

            // content
            addView(TextView(this@MainActivity).apply {
                text = s.content.ifBlank { "[图片投稿]" }
                textSize = 15f; setTextColor(color(R.color.wall_text_primary))
                setLineSpacing(0f, 1.25f); setPadding(0, dp(8), 0, dp(8))
            })

            // image thumbnails
            if (s.imagePaths.isNotEmpty()) addView(thumbs(s.imagePaths))

            // actions
            val actions = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END
                setPadding(0, dp(6), 0, 0)
            }
            val canPublish = s.state == Submission.State.PENDING || s.state == Submission.State.FAILED
            if (canPublish) actions.addView(filledBtnSmall("发布") {
                InboxClient.publishNow(this@MainActivity, s.id)
                Inbox.setState(s.id, Submission.State.PUBLISHED) // optimistic; QQ process confirms
                snackbar("已请求发布（QQ 进程执行）"); showScreen(R.id.nav_inbox)
            })
            if (s.state == Submission.State.PENDING) actions.addView(outlineBtnSmall("拒绝") {
                Inbox.setState(s.id, Submission.State.REJECTED)
                snackbar("已拒绝"); showScreen(R.id.nav_inbox)
            })
            actions.addView(textBtnSmall("删除") {
                Inbox.remove(s.id); showScreen(R.id.nav_inbox)
            })
            addView(actions)
        })
        return c
    }

    private fun badge(text: String) = TextView(this).apply {
        this.text = text; textSize = 12f
        setTextColor(color(R.color.wall_primary))
        setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(10), dp(3), dp(10), dp(3))
        setBackgroundResource(R.drawable.bg_badge)
    }

    private fun thumbs(paths: List<String>): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
        }
        paths.take(4).forEach { p ->
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(72), dp(72)).apply { marginEnd = dp(8) }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(color(R.color.wall_surface_variant))
            }
            if (p.startsWith("URL:")) {
                iv.setImageResource(R.drawable.ic_about)
            } else runCatching {
                val f = File(p)
                if (f.exists()) {
                    val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                    val bmp = BitmapFactory.decodeFile(p, opts)
                    if (bmp != null) iv.setImageBitmap(bmp) else iv.setImageURI(Uri.fromFile(f))
                }
            }
            row.addView(iv)
        }
        if (paths.size > 4) row.addView(TextView(this).apply {
            text = "+${paths.size - 4}"; textSize = 13f; setTextColor(color(R.color.wall_text_secondary))
            setPadding(dp(4), dp(24), 0, 0)
        })
        return row
    }

    private fun stateLabel(st: Submission.State) = when (st) {
        Submission.State.PENDING -> "待处理"
        Submission.State.PUBLISHED -> "已发布"
        Submission.State.REJECTED -> "已拒绝"
        Submission.State.FAILED -> "发布失败"
    }
    private fun stateColor(st: Submission.State) = when (st) {
        Submission.State.PENDING -> color(R.color.wall_primary)
        Submission.State.PUBLISHED -> color(R.color.wall_ok_icon)
        Submission.State.REJECTED -> color(R.color.wall_text_secondary)
        Submission.State.FAILED -> 0xFFE0533C.toInt()
    }
    private fun fmtTime(ms: Long) = runCatching {
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
    }.getOrDefault("")

    private fun filledBtnSmall(t: String, onClick: () -> Unit) = MaterialButton(this).apply {
        text = t; layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) }
        setOnClickListener { onClick() }
    }
    private fun outlineBtnSmall(t: String, onClick: () -> Unit) = MaterialButton(this, null,
        com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        text = t; layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) }
        setOnClickListener { onClick() }
    }
    private fun textBtnSmall(t: String, onClick: () -> Unit) = MaterialButton(this, null,
        com.google.android.material.R.attr.materialButtonTextStyle).apply {
        text = t; setTextColor(color(R.color.wall_text_secondary))
        layoutParams = LinearLayout.LayoutParams(-2, -2)
        setOnClickListener { onClick() }
    }


    // ─────────────────────────── SETTINGS ───────────────────────────
    private fun buildSettings(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(24))
        }
        col.addView(TextView(this).apply {
            text = "设置"; textSize = 30f; setTextColor(color(R.color.wall_text_primary))
            setTypeface(typeface, Typeface.BOLD); setPadding(dp(4), 0, 0, dp(12))
        })

        col.addView(sectionTitle("投稿接收（QQ 私聊）"))
        col.addView(card().apply {
            addView(column(this@MainActivity).apply {
                addView(switchRow("启用私聊投稿接收", WallConfig.intakeEnabled).also { swIntake = it })
                addView(switchRow("允许非好友投稿", WallConfig.intakeAllowStranger).also { swStranger = it })
                addView(switchRow("自动发布（关=仅入收件箱）", WallConfig.autoPublish).also { swAuto = it })
            })
        })
        col.addView(card().apply {
            layoutParams = lp(12)
            addView(column(this@MainActivity).apply {
                addView(field("默认分类（单号前缀）", WallConfig.intakeDefaultCategory, false).also { tilCategory = it })
                addView(field("投稿触发词（可空，如“投稿”）", WallConfig.intakeKeyword, false).also { tilKeyword = it })
            })
        })

        col.addView(sectionTitle("发布节奏"))
        col.addView(card().apply {
            addView(column(this@MainActivity).apply {
                addView(field("随机间隔-最小(秒)", WallConfig.publishIntervalMinSec.toString(), true).also { tilMin = it })
                addView(field("随机间隔-最大(秒)", WallConfig.publishIntervalMaxSec.toString(), true).also { tilMax = it })
                addView(field("每日上限", WallConfig.dailyLimit.toString(), true).also { tilDaily = it })
                addView(field("同投稿人冷却(秒)", WallConfig.cooldownSec.toString(), true).also { tilCooldown = it })
            })
        })

        col.addView(sectionTitle("说说与成图"))
        col.addView(card().apply {
            addView(column(this@MainActivity).apply {
                val sp = Spinner(this@MainActivity).apply {
                    adapter = ArrayAdapter(this@MainActivity,
                        com.google.android.material.R.layout.support_simple_spinner_dropdown_item, ugcLabels)
                    setSelection(ugcValues.indexOf(WallConfig.ugcRight).coerceAtLeast(0))
                }
                spUgc = sp
                addView(label("说说可见范围"))
                addView(sp, lp(4))
                addView(field("墙标识 / 水印文字", WallConfig.watermarkText, false).also { tilWatermark = it })
                addView(field("敏感词文件路径（每行一词）", WallConfig.sensitiveWordsPath, false).also { tilWords = it })
                addView(field("台账保留天数（≥180）", WallConfig.archiveRetentionDays.toString(), true).also { tilRetention = it })
            })
        })

        col.addView(sectionTitle("调试"))
        col.addView(card().apply {
            addView(column(this@MainActivity).apply {
                addView(switchRow("本机 HTTP 调试端口", WallConfig.debugEnabled).also { swDebug = it })
                addView(field("调试端口号", WallConfig.debugPort.toString(), true).also { tilPort = it })
            })
        })

        col.addView(filledBtn("保存配置") { save() })
        col.addView(outlineBtnFull("恢复默认") { resetDefaults() })
        col.addView(caption("注入作用域已静态声明为 com.tencent.mobileqq；改完配置需 QQ 重读（重启 QQ 或等下次轮询）。"))
        return scroll(col)
    }

    private fun save() {
        val min = int(tilMin, 40); val max = int(tilMax, 120)
        if (min > max) { snackbar("最小间隔不能大于最大间隔"); return }
        WallConfig.save(WallConfig.KEY_INTAKE_ENABLED, swIntake?.isChecked ?: true)
        WallConfig.save(WallConfig.KEY_INTAKE_ALLOW_STRANGER, swStranger?.isChecked ?: false)
        WallConfig.save(WallConfig.KEY_AUTO_PUBLISH, swAuto?.isChecked ?: false)
        WallConfig.save(WallConfig.KEY_INTAKE_CATEGORY, text(tilCategory, "树洞"))
        WallConfig.save(WallConfig.KEY_INTAKE_KEYWORD, text(tilKeyword, ""))
        WallConfig.save(WallConfig.KEY_PUBLISH_INTERVAL_MIN, min)
        WallConfig.save(WallConfig.KEY_PUBLISH_INTERVAL_MAX, max)
        WallConfig.save(WallConfig.KEY_DAILY_LIMIT, int(tilDaily, 50))
        WallConfig.save(WallConfig.KEY_COOLDOWN_SEC, int(tilCooldown, 60))
        spUgc?.let { WallConfig.save(WallConfig.KEY_UGC_RIGHT, ugcValues[it.selectedItemPosition.coerceIn(0, ugcValues.lastIndex)]) }
        WallConfig.save(WallConfig.KEY_WATERMARK_TEXT, text(tilWatermark, "XX大学万能墙"))
        WallConfig.save(WallConfig.KEY_SENSITIVE_WORDS_PATH, text(tilWords, ""))
        WallConfig.save(WallConfig.KEY_ARCHIVE_RETENTION_DAYS, int(tilRetention, 180))
        swDebug?.let { WallConfig.save(WallConfig.KEY_DEBUG_ENABLED, it.isChecked) }
        tilPort?.let { WallConfig.save(WallConfig.KEY_DEBUG_PORT, int(it, 47823)) }
        snackbar("已保存")
    }

    private fun resetDefaults() {
        swIntake?.isChecked = true; swStranger?.isChecked = false; swAuto?.isChecked = false
        tilCategory?.editText?.setText("树洞"); tilKeyword?.editText?.setText("")
        tilMin?.editText?.setText("40"); tilMax?.editText?.setText("120")
        tilDaily?.editText?.setText("50"); tilCooldown?.editText?.setText("60")
        spUgc?.setSelection(0)
        tilWatermark?.editText?.setText("XX大学万能墙"); tilWords?.editText?.setText("")
        tilRetention?.editText?.setText("180")
        swDebug?.isChecked = true; tilPort?.editText?.setText("47823")
        snackbar("已填回默认，记得保存")
    }

    // ─────────────────────────── ABOUT ───────────────────────────
    private fun buildAbout(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(24))
        }
        col.addView(TextView(this).apply {
            text = "关于"; textSize = 30f; setTextColor(color(R.color.wall_text_primary))
            setTypeface(typeface, Typeface.BOLD); setPadding(dp(4), 0, 0, dp(12))
        })
        col.addView(card().apply {
            addView(column(this@MainActivity).apply {
                addView(infoRow("应用名称", "XX大学万能墙模块"))
                addView(infoRow("应用版本", versionName()))
                addView(infoRow("注入目标", "com.tencent.mobileqq (NTQQ)"))
                addView(infoRow("功能", "私聊投稿 → 成图 → QQ空间带图说说", last = true))
            })
        })
        col.addView(sectionTitle("说明"))
        col.addView(card().apply {
            addView(TextView(this@MainActivity).apply {
                text = "本模块仅注入 QQ 完成『投稿接收与空间发布』，内置合规闸门（敏感词 / 频控冷却 / 图像本地审核 / 台账 / 撤回）。" +
                    "不含任何外部 HTTP 投稿接口；投稿通过 QQ 私聊进入收件箱。"
                textSize = 14f; setTextColor(color(R.color.wall_text_secondary)); setLineSpacing(0f, 1.3f)
            })
        })
        col.addView(sectionTitle("开源"))
        col.addView(card().apply {
            addView(column(this@MainActivity).apply {
                addView(actionRow("GitHub 仓库", "aeroheaven/XXU-Wall-Module") {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/aeroheaven/XXU-Wall-Module"))) }
                })
                addView(actionRow("许可证", "GPL-3.0", chevron = false, last = true) { })
            })
        })
        return scroll(col)
    }

    // ─────────────────────────── builders ───────────────────────────
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun color(id: Int) = ContextCompat.getColor(this, id)

    private fun lp(topDp: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(topDp) }
    private fun lpW(w: Int, weight: Float, topDp: Int) = LinearLayout.LayoutParams(w, -2, weight).apply { topMargin = dp(topDp) }

    private fun column(ctx: android.content.Context) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL; layoutParams = ViewGroup.LayoutParams(-1, -2)
    }

    private fun scroll(v: View) = ScrollView(this).apply { addView(v); isFillViewport = true }

    private fun card(fill: Int = color(R.color.wall_surface)): MaterialCardView = MaterialCardView(this).apply {
        layoutParams = lp(12)
        radius = dp(24).toFloat(); cardElevation = 0f
        setCardBackgroundColor(fill)
        val p = dp(20); setContentPadding(p, p, p, p)
    }

    private fun sectionTitle(t: String) = TextView(this).apply {
        text = t; textSize = 14f; setTextColor(color(R.color.wall_primary))
        setTypeface(typeface, Typeface.BOLD); setPadding(dp(6), dp(22), dp(6), dp(6))
    }
    private fun label(t: String) = TextView(this).apply {
        text = t; textSize = 13f; setTextColor(color(R.color.wall_text_secondary)); setPadding(0, dp(8), 0, 0)
    }
    private fun caption(t: String) = TextView(this).apply {
        text = t; textSize = 12f; setTextColor(color(R.color.wall_text_secondary)); setPadding(dp(6), dp(14), dp(6), dp(6))
    }

    private fun infoRow(title: String, value: String, last: Boolean = false): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, if (last) 0 else dp(10))
        }
        row.addView(TextView(this).apply {
            text = title; textSize = 13f; setTextColor(color(R.color.wall_text_secondary))
        })
        row.addView(TextView(this).apply {
            text = value; textSize = 16f; setTextColor(color(R.color.wall_text_primary)); setPadding(0, dp(2), 0, 0)
        })
        return row
    }

    private fun actionRow(title: String, subtitle: String, chevron: Boolean = true, last: Boolean = false, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true
            val tv = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            setBackgroundResource(tv.resourceId)
            setPadding(dp(4), dp(14), dp(4), if (last) dp(4) else dp(14))
            setOnClickListener { onClick() }
        }
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addView(TextView(this@MainActivity).apply {
                text = title; textSize = 16f; setTextColor(color(R.color.wall_text_primary))
            })
            addView(TextView(this@MainActivity).apply {
                text = subtitle; textSize = 12f; setTextColor(color(R.color.wall_text_secondary)); setPadding(0, dp(2), 0, 0)
            })
        })
        if (chevron) row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron)
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
        })
        return row
    }

    private fun switchRow(t: String, c: Boolean) = MaterialSwitch(this).apply {
        text = t; isChecked = c; setTextColor(color(R.color.wall_text_primary))
        setPadding(0, dp(14), 0, dp(14))
    }

    private fun filledBtn(t: String, onClick: () -> Unit) = MaterialButton(this).apply {
        text = t; layoutParams = lp(18); setOnClickListener { onClick() }
    }
    private fun outlineBtn(t: String, onClick: () -> Unit): MaterialButton {
        return MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = t; layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10) }
            setOnClickListener { onClick() }
        }
    }
    private fun outlineBtnFull(t: String, onClick: () -> Unit) = MaterialButton(this, null,
        com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        text = t; layoutParams = lp(8); setOnClickListener { onClick() }
    }

    private fun field(label: String, value: String, numeric: Boolean): TextInputLayout {
        val layout = TextInputLayout(this)
        layout.hint = label
        layout.layoutParams = lp(8)
        val et = TextInputEditText(layout.context)
        et.setText(value)
        if (numeric) et.inputType = InputType.TYPE_CLASS_NUMBER
        layout.addView(et)
        return layout
    }

    private fun text(l: TextInputLayout?, def: String) = l?.editText?.text?.toString()?.trim() ?: def
    private fun int(l: TextInputLayout?, def: Int) = l?.editText?.text?.toString()?.toIntOrNull() ?: def
    private fun snackbar(s: String) = Snackbar.make(findViewById(android.R.id.content), s, Snackbar.LENGTH_SHORT).show()

    private fun versionName(): String = runCatching {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    }.getOrDefault("?")

    private fun qqVersion(): String = runCatching {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo("com.tencent.mobileqq", 0).versionName ?: "已安装"
    }.getOrDefault("未检测到")
}
