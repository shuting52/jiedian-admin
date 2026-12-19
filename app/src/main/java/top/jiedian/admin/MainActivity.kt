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
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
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
        // In-app update manifest, always the newest release's version.json.
        const val UPDATE_URL =
            "https://github.com/shuting52/jiedian-admin/releases/latest/download/version.json"
    }

    private val prefs by lazy { getSharedPreferences("jiedian_admin", Context.MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var countdownView: TextView
    private lateinit var keyInput: EditText
    private lateinit var subInput: EditText
    private lateinit var logView: TextView
    private lateinit var customInput: EditText
    private lateinit var customPreview: TextView
    private lateinit var announceTitleInput: EditText
    private lateinit var announceBodyInput: EditText
    // True once the user types in the announcement fields, so a status
    // refresh does not overwrite what they are editing.
    private var announceDirty = false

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
        // Auto-check for a newer release on launch (silent unless found).
        checkUpdate(manual = false)
    }

    override fun onResume() {
        super.onResume()
        // Back from the "install unknown apps" settings screen: continue
        // installing the already-downloaded update if permission granted.
        val pending = pendingInstall
        if (pending != null && pending.exists() &&
            packageManager.canRequestPackageInstalls()
        ) {
            pendingInstall = null
            launchInstaller(pending)
        }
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
        val customHint = text(
            "也可以直接输入时长（从现在起算）：0.1 = 1分钟，0.5 = 5分钟，" +
                "纯数字按分钟（如 30 = 30分钟）；也支持 5分钟、2小时、7天、" +
                "1个月、半年、一年、1季度等写法。输入后先看预览再确认。",
            12f, "#7A8CA3"
        )
        customHint.setPadding(0, dp(6), 0, dp(8))
        actCard.addView(customHint)
        customInput = input("输入时长，如 0.5 / 30 / 2小时 / 一年")
        actCard.addView(customInput)
        customPreview = text("输入时长后这里显示预览", 13f, "#B9C7DB")
        customPreview.setPadding(0, 0, 0, dp(8))
        actCard.addView(customPreview)
        customInput.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = updateCustomPreview()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        actCard.addView(button("按输入设置到期", "#D97706") { applyCustomInput() })
        root.addView(actCard)

        // Announcement card: custom title/body shown in the VPN app's node
        // list after expiry (announcement subscription). Empty = defaults.
        val annCard = card()
        annCard.addView(text("公告设置", 16f, "#FFFFFF", true))
        val annHint = text(
            "自定义到期公告（广告）：到期后用户在 VPN 软件里更新订阅，" +
                "节点列表会显示下面两行。留空则用默认文案「⚠️ 服务已到期，请续费」。" +
                "标题最多 60 字，内容最多 120 字。",
            12f, "#7A8CA3"
        )
        annHint.setPadding(0, dp(4), 0, dp(10))
        annCard.addView(annHint)
        announceTitleInput = input("公告标题，如：⚠️ 服务已到期，请联系续费")
        annCard.addView(announceTitleInput)
        announceBodyInput = input("公告内容，如：续费微信 xxx，续费后更新订阅")
        announceBodyInput.minLines = 2
        announceBodyInput.gravity = Gravity.TOP
        annCard.addView(announceBodyInput)
        val dirtyWatcher = object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { announceDirty = true }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        }
        announceTitleInput.addTextChangedListener(dirtyWatcher)
        announceBodyInput.addTextChangedListener(dirtyWatcher)
        annCard.addView(button("保存公告", "#0E7A4F") { saveAnnounce() })
        root.addView(annCard)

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
        val verInfo = text("当前版本 v${currentVersionName()}（启动时自动检查更新）", 12f, "#7A8CA3")
        verInfo.setPadding(0, dp(4), 0, dp(8))
        setCard.addView(verInfo)
        setCard.addView(button("检查更新", "#0E7A4F") { checkUpdate(manual = true) })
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

    // ---------- Custom duration text input ----------
    // Rules: with unit (5分钟/2小时/7天/1个月/半年/一年/1季度, Chinese
    // numerals ok); bare decimal = value x 10 minutes (0.1=1分钟, 0.5=5分钟);
    // bare integer = minutes (30=30分钟). Unparseable -> null, never guess.

    private data class ParsedDuration(val targetMs: Long, val desc: String)

    private fun chineseNumber(s: String): Double? {
        if (s == "半") return 0.5
        val digits = mapOf(
            '零' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
            '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
        )
        var result = 0
        var section = 0
        var lastUnit = 1
        var seen = false
        for (ch in s) {
            when {
                digits.containsKey(ch) -> { section = digits[ch]!!; seen = true }
                ch == '十' -> {
                    result += (if (section == 0) 1 else section) * 10
                    section = 0; lastUnit = 10; seen = true
                }
                ch == '百' -> {
                    result += (if (section == 0) 1 else section) * 100
                    section = 0; lastUnit = 100; seen = true
                }
                else -> return null
            }
        }
        if (!seen) return null
        return (result + section).toDouble()
    }

    private fun parseNumberPart(s: String): Double? {
        if (s.isEmpty()) return null
        // "一个半" / "1个半" style: X个半 = X + 0.5
        if (s.endsWith("个半")) {
            val head = parseNumberPart(s.dropLast(2)) ?: return null
            return head + 0.5
        }
        if (s.endsWith("半") && s.length > 1) {
            val head = parseNumberPart(s.dropLast(1)) ?: return null
            return head + 0.5
        }
        s.toDoubleOrNull()?.let { return it }
        return chineseNumber(s)
    }

    private fun humanizeMs(diffMs: Long): String {
        val totalMin = Math.round(diffMs / 60000.0)
        if (totalMin < 60) return "$totalMin 分钟"
        val totalHours = totalMin / 60.0
        if (totalHours < 48) {
            val h = totalMin / 60
            val m = totalMin % 60
            return if (m == 0L) "$h 小时" else "$h 小时 $m 分钟"
        }
        val days = totalMin / 1440.0
        return if (days < 60) "${trimNum(days)} 天"
        else if (days < 730) "约 ${trimNum(days / 30.44)} 个月"
        else "约 ${trimNum(days / 365.25)} 年"
    }

    private fun trimNum(v: Double): String =
        if (v == Math.floor(v)) v.toLong().toString()
        else String.format(Locale.CHINA, "%.1f", v)

    private fun parseDurationInput(raw: String): ParsedDuration? {
        var s = raw.trim()
            .replace(Regex("[\\s　]+"), "")
            .map { ch ->
                when (ch) {
                    in '０'..'９' -> ('0' + (ch - '０'))
                    '．' -> '.'
                    else -> ch
                }
            }.joinToString("")
        if (s.isEmpty()) return null
        // Strip a leading 个 in forms like 个月 handled by unit match below;
        // normalize "1个季度/1个月" by removing 个 before unit matching.
        val unitRegex = Regex(
            "^(.+?)(分钟|分|min|mins|minute|minutes|小时|时|h|hour|hours|" +
                "天|日|d|day|days|个月|月|month|months|季度|季|年|year|years)$",
            RegexOption.IGNORE_CASE
        )
        val now = System.currentTimeMillis()
        val cal = Calendar.getInstance()
        val m = unitRegex.matchEntire(s)
        if (m != null) {
            var numPart = m.groupValues[1]
            if (numPart.endsWith("个")) numPart = numPart.dropLast(1)
            val value = parseNumberPart(numPart) ?: return null
            if (value <= 0) return null
            val unit = m.groupValues[2].lowercase()
            when (unit) {
                "分钟", "分", "min", "mins", "minute", "minutes" ->
                    cal.add(Calendar.SECOND, Math.round(value * 60).toInt())
                "小时", "时", "h", "hour", "hours" ->
                    cal.add(Calendar.SECOND, Math.round(value * 3600).toInt())
                "天", "日", "d", "day", "days" ->
                    cal.add(Calendar.SECOND, Math.round(value * 86400).toInt())
                "个月", "月", "month", "months" ->
                    if (value == Math.floor(value)) cal.add(Calendar.MONTH, value.toInt())
                    else cal.add(Calendar.DAY_OF_MONTH, Math.round(value * 30).toInt())
                "季度", "季" -> cal.add(Calendar.MONTH, Math.round(value * 3).toInt())
                "年", "year", "years" ->
                    if (value == Math.floor(value)) cal.add(Calendar.YEAR, value.toInt())
                    else cal.add(Calendar.MONTH, Math.round(value * 12).toInt())
                else -> return null
            }
        } else {
            // No unit: bare decimal x10 minutes (0.1=1分钟, 0.5=5分钟),
            // bare integer / Chinese number = minutes.
            val value = parseNumberPart(s) ?: return null
            if (value <= 0) return null
            val minutes = if (s.contains(".")) value * 10 else value
            cal.add(Calendar.SECOND, Math.round(minutes * 60).toInt())
        }
        val target = cal.timeInMillis
        if (target <= now) return null
        return ParsedDuration(target, humanizeMs(target - now))
    }

    private fun updateCustomPreview() {
        if (!::customPreview.isInitialized) return
        val raw = customInput.text.toString()
        if (raw.isBlank()) {
            customPreview.text = "输入时长后这里显示预览"
            customPreview.setTextColor(Color.parseColor("#B9C7DB"))
            return
        }
        val parsed = parseDurationInput(raw)
        if (parsed == null) {
            customPreview.text = "看不懂这个格式。试试：0.5、30、5分钟、2小时、7天、1个月、一年"
            customPreview.setTextColor(Color.parseColor("#FF5A5A"))
        } else {
            customPreview.text =
                "将设为 ${parsed.desc} 后到期（${fmtTime(parsed.targetMs)} 北京时间）"
            customPreview.setTextColor(Color.parseColor("#2EE59D"))
        }
    }

    private fun applyCustomInput() {
        val raw = customInput.text.toString()
        val parsed = parseDurationInput(raw)
        if (parsed == null) {
            toast("格式不对。试试：0.5、30、5分钟、2小时、7天、1个月、一年")
            return
        }
        confirm(
            "自定义到期",
            "将设为 ${parsed.desc} 后到期（${fmtTime(parsed.targetMs)} 北京时间）。" +
                "到时订阅和节点自动失效。确定？"
        ) { postAction("set", parsed.targetMs) }
    }

    // ---------- Custom announcement ----------

    private fun saveAnnounce() {
        if (adminKey().isEmpty()) {
            toast("先填管理密钥")
            return
        }
        val title = announceTitleInput.text.toString().trim()
        val body = announceBodyInput.text.toString().trim()
        if (title.length > 60) {
            toast("公告标题最多 60 字（现在 ${title.length} 字）")
            return
        }
        if (body.length > 120) {
            toast("公告内容最多 120 字（现在 ${body.length} 字）")
            return
        }
        val payload = JSONObject().put("title", title).put("body", body).toString()
        apiCall("POST", "announce", payload) { ok, json, err ->
            if (ok && json != null) {
                announceDirty = false
                applyStatus(json)
                log("公告已保存：到期后用户更新订阅即可看到")
                toast("公告已保存，到期后更新订阅可见")
            } else {
                log("公告保存失败：$err")
                toast("公告保存失败：$err")
            }
        }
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
        // Echo saved announcement unless the user is mid-edit.
        val ann = json.optJSONObject("announce")
        if (ann != null && !announceDirty &&
            ::announceTitleInput.isInitialized && ::announceBodyInput.isInitialized
        ) {
            announceTitleInput.setText(ann.optString("title"))
            announceBodyInput.setText(ann.optString("body"))
            announceDirty = false
        }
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

    // ---------- In-app update ----------

    private var checkingUpdate = false
    private var downloading = false
    @Volatile private var downloadCancelled = false
    private var pendingInstall: File? = null

    private fun currentVersionCode(): Long =
        packageManager.getPackageInfo(packageName, 0).longVersionCode

    private fun currentVersionName(): String =
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"

    /**
     * Fetch version.json from the latest GitHub release. If its versionCode
     * is newer than ours, offer the update. Auto-check stays silent on
     * errors / no-update; manual check reports both.
     */
    private fun checkUpdate(manual: Boolean) {
        if (checkingUpdate || downloading) return
        checkingUpdate = true
        if (manual) toast("正在检查更新…")
        thread {
            var json: JSONObject? = null
            var err: String? = null
            try {
                val conn = URL(UPDATE_URL).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 15000
                conn.readTimeout = 15000
                conn.setRequestProperty("Accept", "application/json")
                val code = conn.responseCode
                val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.let { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }
                    ?: ""
                conn.disconnect()
                if (code in 200..299) json = JSONObject(text)
                else err = "更新服务器返回 $code"
            } catch (e: Exception) {
                err = "检查更新失败：${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread {
                checkingUpdate = false
                val j = json
                when {
                    j == null -> {
                        log(err ?: "检查更新失败")
                        if (manual) toast(err ?: "检查更新失败")
                    }
                    j.optLong("versionCode") > currentVersionCode() -> showUpdateDialog(j)
                    else -> {
                        log("已是最新版本 v${currentVersionName()}")
                        if (manual) toast("已是最新版本 v${currentVersionName()}")
                    }
                }
            }
        }
    }

    private fun showUpdateDialog(j: JSONObject) {
        val name = j.optString("versionName", "?")
        val changelog = j.optString("changelog", "").trim()
        val sizeMb = j.optLong("size") / 1024.0 / 1024.0
        val msg = buildString {
            append("当前 v${currentVersionName()} → 新版 v$name")
            if (sizeMb > 0) append("（约 ${"%.1f".format(sizeMb)} MB）")
            if (changelog.isNotEmpty()) append("\n\n更新内容：\n$changelog")
            append("\n\n点「立即更新」在应用内下载，进度条满后直接安装替换，不跳浏览器。")
        }
        AlertDialog.Builder(this)
            .setTitle("发现新版本 v$name")
            .setMessage(msg)
            .setPositiveButton("立即更新") { _, _ -> downloadUpdate(j) }
            .setNegativeButton("稍后", null)
            .show()
    }

    /** Download the update APK in-app with a progress bar, verify, install. */
    private fun downloadUpdate(j: JSONObject) {
        val apkUrl = j.optString("apkUrl")
        val expectSize = j.optLong("size")
        val expectSha = j.optString("sha256").lowercase()
        val name = j.optString("versionName", "new")
        if (apkUrl.isEmpty()) {
            toast("更新清单缺少下载地址")
            return
        }
        downloading = true
        downloadCancelled = false

        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 100
        bar.progress = 0
        val pct = text("准备下载…", 14f, "#FFFFFF")
        pct.setPadding(0, dp(10), 0, 0)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(16), dp(20), dp(8))
        box.addView(bar)
        box.addView(pct)
        val dialog = AlertDialog.Builder(this)
            .setTitle("正在下载 v$name")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("取消") { _, _ -> downloadCancelled = true }
            .create()
        dialog.show()

        thread {
            var file: File? = null
            var err: String? = null
            try {
                val dir = File(cacheDir, "updates").apply { mkdirs() }
                val out = File(dir, "jiedian-admin-$name.apk")
                val conn = URL(apkUrl).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 20000
                conn.readTimeout = 60000
                val code = conn.responseCode
                if (code !in 200..299) throw Exception("下载服务器返回 $code")
                val total = if (expectSize > 0) expectSize else conn.contentLengthLong
                var doneBytes = 0L
                conn.inputStream.use { input ->
                    FileOutputStream(out).use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (downloadCancelled) throw Exception("已取消下载")
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            doneBytes += n
                            val d = doneBytes
                            runOnUiThread {
                                if (total > 0) {
                                    val p = (d * 100 / total).toInt()
                                    bar.progress = p
                                    pct.text = "$p% · ${"%.1f".format(d / 1048576.0)} / " +
                                        "${"%.1f".format(total / 1048576.0)} MB"
                                } else {
                                    pct.text = "已下载 ${"%.1f".format(d / 1048576.0)} MB"
                                }
                            }
                        }
                    }
                }
                conn.disconnect()
                if (expectSize > 0 && out.length() != expectSize)
                    throw Exception("文件大小不对（${out.length()} ≠ $expectSize），已放弃安装")
                if (expectSha.isNotEmpty()) {
                    val digest = MessageDigest.getInstance("SHA-256")
                    out.inputStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            digest.update(buf, 0, n)
                        }
                    }
                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                    if (actual != expectSha)
                        throw Exception("文件校验不通过（SHA-256 不一致），已放弃安装")
                }
                runOnUiThread {
                    bar.progress = 100
                    pct.text = "下载完成，正在安装…"
                }
                file = out
            } catch (e: Exception) {
                err = e.message ?: e.javaClass.simpleName
            }
            runOnUiThread {
                downloading = false
                dialog.dismiss()
                val f = file
                if (f != null) {
                    log("新版 v$name 下载并校验通过，开始安装")
                    installApk(f)
                } else {
                    log("更新下载失败：$err")
                    if (!downloadCancelled) toast("更新失败：$err")
                }
            }
        }
    }

    private fun installApk(file: File) {
        if (!packageManager.canRequestPackageInstalls()) {
            pendingInstall = file
            AlertDialog.Builder(this)
                .setTitle("需要允许安装")
                .setMessage(
                    "新版已下载好。点「去开启」后，在系统设置里允许「节点管理」" +
                        "安装未知应用，返回本应用会自动继续安装。"
                )
                .setPositiveButton("去开启") { _, _ ->
                    startActivity(
                        Intent(
                            android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
                .setNegativeButton("取消") { _, _ -> pendingInstall = null }
                .show()
            return
        }
        launchInstaller(file)
    }

    private fun launchInstaller(file: File) {
        try {
            val uri = FileProvider.getUriForFile(
                this, "top.jiedian.admin.fileprovider", file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            log("调起安装器失败：${e.message}")
            toast("调起安装器失败：${e.message}")
        }
    }
}
