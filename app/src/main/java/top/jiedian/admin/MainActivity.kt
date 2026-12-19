package top.jiedian.admin

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.concurrent.thread

/**
 * 节点管理: manage the CFNext node expiry (dynamic, KV-backed) via the
 * wrapper admin API under https://shuting-2ov.pages.dev/shuting/expiry-api/ .
 * Unlock = expiryMs 0 (never expires). Expire/set write KV through the API.
 */
class MainActivity : Activity() {

    companion object {
        const val PANEL_URL = "https://shuting-2ov.pages.dev/shuting"
        const val API_BASE = "https://shuting-2ov.pages.dev/shuting/expiry-api"
        const val DOMAIN = "shuting-2ov.pages.dev"
    }

    private val prefs by lazy { getSharedPreferences("jiedian_admin", Context.MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var countdownView: TextView
    private lateinit var keyInput: EditText
    private lateinit var subInput: EditText
    private lateinit var logView: TextView

    // Last status from server; expiryMs null = unknown yet.
    private var expiryMs: Long? = null
    private var serverVersion: String = "v3.2.1"
    private var busy = false

    private val tick = object : Runnable {
        override fun run() {
            renderCountdown()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        keyInput.setText(prefs.getString("admin_key", "") ?: "")
        subInput.setText(prefs.getString("sub_link", "") ?: "")
        if (adminKey().isEmpty()) {
            statusTitle.text = "先填管理密钥"
            statusDetail.text = "在下方「设置」里粘贴管理密钥并保存，然后点刷新状态。"
            log("未填管理密钥。密钥由 Muse 提供，填一次保存在本机。")
        } else {
            refreshStatus()
        }
        handler.post(tick)
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        super.onDestroy()
    }

    // ---------- UI ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun card(): LinearLayout {
        val l = LinearLayout(this)
        l.orientation = LinearLayout.VERTICAL
        l.setPadding(dp(16), dp(14), dp(16), dp(14))
        val bg = GradientDrawable()
        bg.cornerRadius = dp(14).toFloat()
        bg.setColor(Color.parseColor("#0D1B33"))
        bg.setStroke(dp(1), Color.parseColor("#1E3A5F"))
        l.background = bg
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = dp(12)
        l.layoutParams = lp
        return l
    }

    private fun text(s: String, size: Float, color: String, bold: Boolean = false): TextView {
        val t = TextView(this)
        t.text = s
        t.textSize = size
        t.setTextColor(Color.parseColor(color))
        if (bold) t.typeface = Typeface.DEFAULT_BOLD
        return t
    }

    private fun button(label: String, bgColor: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.textSize = 15f
        b.setTextColor(Color.WHITE)
        b.isAllCaps = false
        val bg = GradientDrawable()
        bg.cornerRadius = dp(10).toFloat()
        bg.setColor(Color.parseColor(bgColor))
        b.background = bg
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        )
        lp.bottomMargin = dp(8)
        b.layoutParams = lp
        b.setOnClickListener { if (!busy) onClick() }
        return b
    }

    private fun rowButton(label: String, bgColor: String, onClick: () -> Unit): Button {
        val b = button(label, bgColor, onClick)
        val lp = LinearLayout.LayoutParams(0, dp(48), 1f)
        lp.rightMargin = dp(6)
        lp.bottomMargin = dp(8)
        b.layoutParams = lp
        return b
    }

    private fun input(hint: String, password: Boolean = false): EditText {
        val e = EditText(this)
        e.hint = hint
        e.textSize = 14f
        e.setTextColor(Color.WHITE)
        e.setHintTextColor(Color.parseColor("#7A8CA3"))
        if (password) e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        val bg = GradientDrawable()
        bg.cornerRadius = dp(10).toFloat()
        bg.setColor(Color.parseColor("#081426"))
        bg.setStroke(dp(1), Color.parseColor("#1E3A5F"))
        e.background = bg
        e.setPadding(dp(12), dp(10), dp(12), dp(10))
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = dp(8)
        e.layoutParams = lp
        return e
    }

    private fun buildUi(): View {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(20), dp(16), dp(24))
        root.setBackgroundColor(Color.parseColor("#050B18"))

        val title = text("节点管理", 26f, "#FFFFFF", true)
        root.addView(title)
        val sub = text("CFNext 节点时效管理 · $DOMAIN", 13f, "#7A8CA3")
        sub.setPadding(0, dp(2), 0, dp(16))
        root.addView(sub)

        // Status card
        val statusCard = card()
        statusCard.addView(text("当前状态", 13f, "#7A8CA3"))
        statusTitle = text("读取中…", 24f, "#38E1FF", true)
        statusTitle.setPadding(0, dp(4), 0, dp(4))
        statusCard.addView(statusTitle)
        countdownView = text("", 17f, "#FFFFFF", true)
        statusCard.addView(countdownView)
        statusDetail = text("", 13f, "#B9C7DB")
        statusDetail.setPadding(0, dp(4), 0, 0)
        statusCard.addView(statusDetail)
        val refreshBtn = button("刷新状态", "#1E3A5F") { refreshStatus() }
        refreshBtn.setPadding(0, dp(8), 0, 0)
        statusCard.addView(refreshBtn)
        root.addView(statusCard)

        // Tier card: unlock duration tiers, counted from now.
        val tierCard = card()
        tierCard.addView(text("时效档位", 16f, "#FFFFFF", true))
        val tierHint = text(
            "点档位即从现在起算到期时间（覆盖当前到期时间）。" +
                "5分钟/1小时/1天按精确时长，1个月/1个季度/1年/5年按日历加。" +
                "永久 = 解开时效、不限时。点后会先确认到期时刻，防误触。",
            12f, "#7A8CA3"
        )
        tierHint.setPadding(0, dp(4), 0, dp(10))
        tierCard.addView(tierHint)
        tierCard.addView(tierRow(
            "5分钟体验卡" to "#D97706", "1小时" to "#2E7CF6"
        ) { label ->
            when (label) {
                "5分钟体验卡" -> applyTier(label) { it.add(Calendar.MINUTE, 5) }
                else -> applyTier(label) { it.add(Calendar.HOUR_OF_DAY, 1) }
            }
        })
        tierCard.addView(tierRow(
            "1天" to "#2E7CF6", "1个月" to "#2E7CF6"
        ) { label ->
            when (label) {
                "1天" -> applyTier(label) { it.add(Calendar.DAY_OF_MONTH, 1) }
                else -> applyTier(label) { it.add(Calendar.MONTH, 1) }
            }
        })
        tierCard.addView(tierRow(
            "1个季度" to "#5B4BC4", "1年" to "#5B4BC4"
        ) { label ->
            when (label) {
                "1个季度" -> applyTier(label) { it.add(Calendar.MONTH, 3) }
                else -> applyTier(label) { it.add(Calendar.YEAR, 1) }
            }
        })
        tierCard.addView(tierRow(
            "5年" to "#5B4BC4", "永久" to "#0E7A4F"
        ) { label ->
            when (label) {
                "5年" -> applyTier(label) { it.add(Calendar.YEAR, 5) }
                else -> applyPermanent()
            }
        })
        root.addView(tierCard)

        // Other actions card
        val actCard = card()
        actCard.addView(text("其他操作", 16f, "#FFFFFF", true))
        val hint = text("立即失效后订阅和节点马上停用，面板还能进；自定义可任选到期日期时间。", 12f, "#7A8CA3")
        hint.setPadding(0, dp(4), 0, dp(10))
        actCard.addView(hint)
        actCard.addView(button("立即失效", "#A61E1E") {
            confirm("立即失效", "确定立即失效？订阅拉取和节点连接会马上停用（面板仍可登录）。") { postAction("expire-now", null) }
        })
        actCard.addView(button("自定义到期时间…", "#5B4BC4") { pickCustomExpiry() })
        root.addView(actCard)

        // Settings card
        val setCard = card()
        setCard.addView(text("设置", 16f, "#FFFFFF", true))
        val keyHint = text("管理密钥（只保存在本机）", 12f, "#7A8CA3")
        keyHint.setPadding(0, dp(8), 0, dp(6))
        setCard.addView(keyHint)
        keyInput = input("粘贴管理密钥", password = true)
        setCard.addView(keyInput)
        setCard.addView(button("保存密钥", "#1E3A5F") {
            prefs.edit().putString("admin_key", keyInput.text.toString().trim()).apply()
            toast("密钥已保存")
            refreshStatus()
        })
        val panelInfo = text("面板地址：$PANEL_URL", 12f, "#7A8CA3")
        panelInfo.setPadding(0, dp(4), 0, dp(8))
        setCard.addView(panelInfo)
        setCard.addView(button("打开控制台", "#1E3A5F") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PANEL_URL)))
        })
        val subHint = text("订阅链接（粘贴保存一次，之后一键复制）", 12f, "#7A8CA3")
        subHint.setPadding(0, dp(4), 0, dp(6))
        setCard.addView(subHint)
        subInput = input("粘贴订阅链接")
        setCard.addView(subInput)
        val subRow = LinearLayout(this)
        subRow.orientation = LinearLayout.HORIZONTAL
        subRow.addView(rowButton("保存订阅链接", "#1E3A5F") {
            prefs.edit().putString("sub_link", subInput.text.toString().trim()).apply()
            toast("订阅链接已保存")
        })
        val copyBtn = rowButton("复制订阅链接", "#2E7CF6") {
            val link = subInput.text.toString().trim()
            if (link.isEmpty()) {
                toast("先粘贴并保存订阅链接")
            } else {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("subscription", link))
                toast("订阅链接已复制")
            }
        }
        (copyBtn.layoutParams as LinearLayout.LayoutParams).rightMargin = 0
        subRow.addView(copyBtn)
        setCard.addView(subRow)
        root.addView(setCard)

        // Log
        val logCard = card()
        logCard.addView(text("操作记录", 16f, "#FFFFFF", true))
        logView = text("", 12f, "#B9C7DB")
        logView.setPadding(0, dp(8), 0, 0)
        logCard.addView(logView)
        root.addView(logCard)

        val footer = text("到期后约 20 秒内全网生效（KV 缓存）。面板入口不受时效影响。", 11f, "#54677F")
        footer.gravity = Gravity.CENTER
        root.addView(footer)

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Color.parseColor("#050B18"))
        scroll.addView(root)
        return scroll
    }

    // ---------- State / rendering ----------

    private fun adminKey(): String = prefs.getString("admin_key", "")?.trim() ?: ""

    private fun fmtTime(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(java.util.Date(ms))

    private fun renderStatus() {
        val exp = expiryMs
        when {
            exp == null -> {
                statusTitle.text = "状态未知"
                statusTitle.setTextColor(Color.parseColor("#FFB020"))
                statusDetail.text = "点「刷新状态」读取。域名 $DOMAIN · 版本 $serverVersion"
            }
            exp == 0L -> {
                statusTitle.text = "已解开 · 不限时"
                statusTitle.setTextColor(Color.parseColor("#2EE59D"))
                statusDetail.text = "节点永久可用。域名 $DOMAIN · 版本 $serverVersion"
            }
            System.currentTimeMillis() >= exp -> {
                statusTitle.text = "已到期 · 节点失效"
                statusTitle.setTextColor(Color.parseColor("#FF5A5A"))
                statusDetail.text = "到期时间 ${fmtTime(exp)}（北京时间）。域名 $DOMAIN · 版本 $serverVersion"
            }
            else -> {
                statusTitle.text = "运行中"
                statusTitle.setTextColor(Color.parseColor("#38E1FF"))
                statusDetail.text = "到期时间 ${fmtTime(exp)}（北京时间）。域名 $DOMAIN · 版本 $serverVersion"
            }
        }
        renderCountdown()
    }

    private fun renderCountdown() {
        if (!::countdownView.isInitialized) return
        val exp = expiryMs
        countdownView.text = when {
            exp == null -> ""
            exp == 0L -> "永久有效"
            else -> {
                val diff = exp - System.currentTimeMillis()
                if (diff <= 0) "已失效"
                else {
                    val s = diff / 1000
                    val d = s / 86400
                    val h = (s % 86400) / 3600
                    val m = (s % 3600) / 60
                    val sec = s % 60
                    if (d > 0) "剩余 $d 天 $h 小时 $m 分 $sec 秒"
                    else "剩余 $h 小时 $m 分 $sec 秒"
                }
            }
        }
        // Flip to expired display the second it passes, without a refresh.
        if (exp != null && exp > 0 && System.currentTimeMillis() >= exp &&
            statusTitle.text.toString() == "运行中"
        ) renderStatus()
    }

    private fun log(msg: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(java.util.Date())
        val old = if (::logView.isInitialized) logView.text.toString() else ""
        logView.text = "[$time] $msg" + if (old.isEmpty()) "" else "\n$old"
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun confirm(title: String, msg: String, onOk: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(msg)
            .setPositiveButton("确定") { _, _ -> onOk() }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------- Actions ----------

    /** Two tier buttons side by side; onPick receives the tapped label. */
    private fun tierRow(
        left: Pair<String, String>,
        right: Pair<String, String>,
        onPick: (String) -> Unit
    ): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.addView(rowButton(left.first, left.second) { onPick(left.first) })
        val rb = rowButton(right.first, right.second) { onPick(right.first) }
        (rb.layoutParams as LinearLayout.LayoutParams).rightMargin = 0
        row.addView(rb)
        return row
    }

    /**
     * Apply a duration tier counted from now. The target expiry is computed
     * at tap time and shown in the confirm dialog, so what the user confirms
     * is exactly what gets set (guards the 5-minute trial against mis-taps).
     */
    private fun applyTier(label: String, add: (Calendar) -> Unit) {
        val cal = Calendar.getInstance()
        add(cal)
        val target = cal.timeInMillis
        confirm(
            label,
            "从现在起算，到期时间将设为 ${fmtTime(target)}（北京时间）。" +
                "到时订阅和节点自动失效。确定？"
        ) { postAction("set", target) }
    }

    private fun applyPermanent() {
        confirm(
            "永久",
            "解开时效，节点永久不限时可用，不再到期失效。确定？"
        ) { postAction("unlock", null) }
    }

    private fun pickCustomExpiry() {
        val cal = Calendar.getInstance()
        expiryMs?.takeIf { it > System.currentTimeMillis() }?.let { cal.timeInMillis = it }
        DatePickerDialog(this, { _, y, mo, d ->
            TimePickerDialog(this, { _, h, mi ->
                val c = Calendar.getInstance()
                c.set(y, mo, d, h, mi, 0)
                c.set(Calendar.MILLISECOND, 0)
                val target = c.timeInMillis
                confirm(
                    "自定义到期",
                    "到期时间设为 ${fmtTime(target)}（北京时间）。确定？"
                ) { postAction("set", target) }
            }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun refreshStatus() {
        if (adminKey().isEmpty()) {
            toast("先填管理密钥")
            return
        }
        apiCall("GET", "status", null) { ok, json, err ->
            if (ok && json != null) {
                applyStatus(json)
                log("状态已刷新")
            } else {
                statusTitle.text = "读取失败"
                statusTitle.setTextColor(Color.parseColor("#FF5A5A"))
                statusDetail.text = err ?: "未知错误"
                log("刷新失败：$err")
            }
        }
    }

    private fun postAction(action: String, expiry: Long?) {
        if (adminKey().isEmpty()) {
            toast("先填管理密钥")
            return
        }
        val body = if (action == "set" && expiry != null)
            JSONObject().put("expiryMs", expiry).toString() else "{}"
        apiCall("POST", action, body) { ok, json, err ->
            if (ok && json != null) {
                applyStatus(json)
                val exp = expiryMs
                log(
                    when {
                        exp == 0L -> "已解开时效，永久不限时"
                        exp != null && System.currentTimeMillis() >= exp -> "已失效（到期 ${fmtTime(exp)}）"
                        exp != null -> "到期时间已设为 ${fmtTime(exp)}"
                        else -> "操作成功"
                    }
                )
                toast("操作成功")
            } else {
                log("操作失败：$err")
                toast("操作失败：$err")
            }
        }
    }

    private fun applyStatus(json: JSONObject) {
        if (json.has("expiryMs")) expiryMs = json.optLong("expiryMs")
        json.optString("version").takeIf { it.isNotEmpty() }?.let { serverVersion = "v$it" }
        renderStatus()
    }

    // ---------- Network ----------

    private fun apiCall(
        method: String,
        action: String,
        body: String?,
        done: (Boolean, JSONObject?, String?) -> Unit
    ) {
        if (busy) return
        busy = true
        val key = adminKey()
        thread {
            var result: Triple<Boolean, JSONObject?, String?> =
                Triple(false, null, "未知错误")
            try {
                val conn = URL("$API_BASE/$action").openConnection() as HttpURLConnection
                conn.requestMethod = method
                conn.connectTimeout = 15000
                conn.readTimeout = 15000
                conn.setRequestProperty("X-Admin-Key", key)
                conn.setRequestProperty("Accept", "application/json")
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.let {
                    BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
                } ?: ""
                conn.disconnect()
                val json = try { JSONObject(text) } catch (e: Exception) { null }
                result = when {
                    code == 401 -> Triple(false, null, "管理密钥不对（401），检查密钥是否填对")
                    code in 200..299 && json != null && json.optBoolean("ok") ->
                        Triple(true, json, null)
                    json != null && json.has("error") ->
                        Triple(false, null, "服务器返回 $code：${json.optString("error")}")
                    else -> Triple(false, null, "服务器返回 $code：${text.take(200)}")
                }
            } catch (e: Exception) {
                result = Triple(false, null, "网络错误：${e.message ?: e.javaClass.simpleName}")
            }
            runOnUiThread {
                busy = false
                done(result.first, result.second, result.third)
            }
        }
    }
}
