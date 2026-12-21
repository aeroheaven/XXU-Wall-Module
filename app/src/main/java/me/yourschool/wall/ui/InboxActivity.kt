package me.yourschool.wall.ui

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.snackbar.Snackbar
import me.yourschool.wall.config.WallConfig
import me.yourschool.wall.inbox.Inbox
import me.yourschool.wall.inbox.InboxClient
import me.yourschool.wall.inbox.Submission

/**
 * Material 3 inbox: lists submissions captured from QQ private chat; publish / reject /
 * delete. "发布" routes through the provider so the QQ process (holding the cookie)
 * performs the actual Qzone publish.
 */
class InboxActivity : AppCompatActivity() {

    private val items = mutableListOf<Submission>()
    private lateinit var rv: RecyclerView
    private lateinit var empty: TextView
    private lateinit var adapter: SubAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            WallConfig.init(this)
            Inbox.init(this)
            buildAndSetContent()
            setTitle("收件箱")
        } catch (e: Throwable) {
            me.yourschool.wall.util.CrashReporter.showFallback(this, e)
        }
    }

    private lateinit var adapter: SubAdapter
    private lateinit var diag: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            WallConfig.init(this)
            Inbox.init(this)
            buildAndSetContent()
            setTitle("收件箱")
        } catch (e: Throwable) {
            me.yourschool.wall.util.CrashReporter.showFallback(this, e)
        }
    }

    private fun buildAndSetContent() {
        adapter = SubAdapter()
        rv = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@InboxActivity)
            this.adapter = this@InboxActivity.adapter
        }
        empty = TextView(this).apply {
            text = "暂无投稿。\n让投稿人给本 QQ 号发私聊即可进入收件箱。"
            gravity = Gravity.CENTER; setTextColor(Color.GRAY); visibility = View.GONE
        }
        diag = TextView(this).apply {
            setTextColor(Color.parseColor("#B26A00"))
            textSize = 12f
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setBackgroundColor(Color.parseColor("#FFF4E5"))
            text = "投稿诊断：读取中…"
        }
        val listArea = FrameLayout(this).apply {
            addView(rv, ViewGroup.LayoutParams(-1, -1))
            addView(empty, ViewGroup.LayoutParams(-1, -1))
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(diag)
            addView(listArea)
        }
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        if (::adapter.isInitialized && ::empty.isInitialized) reload()
    }

    private fun reload() {
        items.clear(); items.addAll(Inbox.all().sortedByDescending { it.submittedAtMs })
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        runCatching {
            val d = InboxClient.readDiag(this)
            diag.text = if (d.isBlank())
                "投稿诊断：QQ 进程尚未上报（模块没注入成功？或还没收到任何私聊）"
            else "投稿诊断\n$d"
        }
        adapter.notifyDataSetChanged()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private inner class VH(val card: MaterialCardView, val body: TextView, val actions: LinearLayout) :
        RecyclerView.ViewHolder(card)

    private inner class SubAdapter : RecyclerView.Adapter<VH>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val card = MaterialCardView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    setMargins(dp(12), dp(8), dp(12), dp(8))
                }
                radius = dp(14).toFloat(); cardElevation = dp(1).toFloat()
            }
            val col = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(8))
            }
            val title = TextView(parent.context).apply { setTextColor(getColor(me.yourschool.wall.R.color.wall_primary)) }
            val body = TextView(parent.context).apply { textSize = 14f; setPadding(0, dp(6), 0, dp(6)) }
            val actions = LinearLayout(parent.context).apply { orientation = LinearLayout.HORIZONTAL }
            col.addView(title); col.addView(body); col.addView(actions)
            card.addView(col)
            return VH(card, body, actions).also { it.itemView.tag = title }
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val s = items[position]
            (holder.itemView.tag as TextView).text =
                "「${s.serial.ifBlank { s.category }}」 ${s.senderName.ifBlank { s.senderUin }} · ${s.state}"
            holder.body.text = s.content.ifBlank { "(仅图片)" } +
                if (s.imagePaths.isNotEmpty()) "\n[图片 ${s.imagePaths.size} 张]" else ""

            holder.actions.removeAllViews()
            if (s.state == Submission.State.PENDING) {
                holder.actions.addView(actionBtn("发布") {
                    InboxClient.publishNow(this@InboxActivity, s.id)
                    Inbox.setState(s.id, Submission.State.PENDING)
                    toast("已请求发布（QQ 进程将执行）")
                })
                holder.actions.addView(actionBtn("驳回") {
                    Inbox.setState(s.id, Submission.State.REJECTED)
                    reload()
                })
            }
            holder.actions.addView(actionBtn("删除") { Inbox.remove(s.id); reload() })
        }

        private fun actionBtn(t: String, onClick: () -> Unit) =
            MaterialButton(this@InboxActivity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = t
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener { onClick() }
            }
    }

    private fun toast(s: String) = Snackbar.make(findViewById(android.R.id.content), s, Snackbar.LENGTH_SHORT).show()
}
