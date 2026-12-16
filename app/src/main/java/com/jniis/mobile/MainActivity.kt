package com.jniis.mobile

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

private val BG = Color.parseColor("#F3F6F3")
private val PRIMARY = Color.parseColor("#0F5E55")
private val INK = Color.parseColor("#17302B")
private val MUTED = Color.parseColor("#4A605A")
private val LINE = Color.parseColor("#D5E0DB")
private val OK_BG = Color.parseColor("#DDF3E4")
private val OK_FG = Color.parseColor("#14603A")
private val PEND_BG = Color.parseColor("#FCEBD0")
private val PEND_FG = Color.parseColor("#7A4100")
private val CHIP_BG = Color.parseColor("#E6EEEA")
private val CHIP_FG = Color.parseColor("#2B433D")
private val FOREIGN_BG = Color.parseColor("#E3ECFA")
private val FOREIGN_FG = Color.parseColor("#1C3F7A")
private val TRACK = Color.parseColor("#E1EAE6")
private val ERR = Color.parseColor("#9B1C1C")

class MainActivity : AppCompatActivity() {
    private lateinit var bridge: Bridge
    private lateinit var content: FrameLayout
    private lateinit var busyView: ProgressBar
    private lateinit var stageView: TextView
    private var patients: List<Patient> = emptyList()
    private var doctors: List<Pair<String, String>> = emptyList()
    private var doctorSel = ""
    private var current: Patient? = null
    private var screen = "login"
    private var treatmentPage: PatientPage? = null
    private var dietPage: PatientPage? = null
    private var dietAll = false
    private lateinit var liveBar: LinearLayout
    private var treatUrl = ""
    private val vpWidths = intArrayOf(980, 700, 520, 0)

    // ---------- small view helpers ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(fill: Int, r: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(r).toFloat(); if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun tv(text: String, size: Float = 14f, bold: Boolean = false, color: Int = INK): TextView =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun chip(text: String, bg: Int = CHIP_BG, fg: Int = CHIP_FG) = tv(text, 12f, true, fg).apply {
        setPadding(dp(8), dp(4), dp(8), dp(4)); background = rounded(bg, 8)
    }

    private fun badge(text: String, bg: Int, fg: Int) = tv(text, 11f, true, fg).apply {
        setPadding(dp(8), dp(4), dp(8), dp(4)); background = rounded(bg, 8)
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = rounded(Color.WHITE, 16, LINE)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
    }

    private fun hbox(vararg v: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        v.forEachIndexed { i, x ->
            addView(x, LinearLayout.LayoutParams(-2, -2).apply { if (i > 0) leftMargin = dp(6) })
        }
    }

    private fun primaryButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; setTextColor(Color.WHITE); textSize = 15f
        setTypeface(typeface, Typeface.BOLD)
        background = rounded(PRIMARY, 14); minHeight = dp(52); minimumHeight = dp(52)
        setOnClickListener { onClick() }
    }

    private fun field(label: String, value: String, onClick: (() -> Unit)? = null): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(14), 0); minimumHeight = dp(52)
            background = rounded(Color.WHITE, 12, LINE)
            addView(tv(label.uppercase(), 11f, true, MUTED).apply { setPadding(0, 0, dp(10), 0) })
            addView(tv(value, 15f, true), LinearLayout.LayoutParams(0, -2, 1f))
            if (onClick != null) { addView(tv("›", 20f, true, MUTED)); setOnClickListener { onClick() } }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
        }

    private fun barButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; setTextColor(Color.WHITE); isAllCaps = false
        setBackgroundColor(Color.TRANSPARENT); minHeight = dp(44); minimumHeight = dp(44)
        setOnClickListener { onClick() }
    }

    private fun bar(title: String, back: (() -> Unit)?, vararg actions: Pair<String, () -> Unit>): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(PRIMARY); setPadding(dp(8), dp(10), dp(8), dp(10))
            if (back != null) addView(barButton("‹ Back", back))
            addView(tv(title, 18f, true, Color.WHITE).apply {
                setPadding(dp(if (back != null) 4 else 12), 0, 0, 0); setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f))
            actions.forEach { addView(barButton(it.first, it.second)) }
        }

    private fun fmtDay(s: String): String {
        val p = s.split("/")
        if (p.size < 2) return s
        val m = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        val mi = p[1].toIntOrNull() ?: return s
        return p[0].trimStart('0').ifEmpty { "0" } + " " + m.getOrElse(mi - 1) { p[1] }
    }

    private fun busy(on: Boolean) {
        busyView.visibility = if (on) View.VISIBLE else View.GONE
        if (!on) stageView.text = ""
    }

    private fun show(v: View, name: String) {
        if (screen == "live") leaveLive()
        screen = name
        content.removeAllViews()
        content.addView(v, FrameLayout.LayoutParams(-1, -1))
    }

    private fun showError(title: String, detail: String) {
        val t = TextView(this).apply {
            text = detail.trim(); setTextIsSelectable(true); textSize = 12f; setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        AlertDialog.Builder(this).setTitle(title).setView(ScrollView(this).apply { addView(t) })
            .setPositiveButton("Close", null).show()
    }

    // ---------- lifecycle ----------
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        // The hospital page loads in this view, which is always covered by the native screens.
        val web = WebView(this)
        root.addView(web, FrameLayout.LayoutParams(-1, -1))
        content = FrameLayout(this).apply { setBackgroundColor(BG) }
        root.addView(content, FrameLayout.LayoutParams(-1, -1))
        busyView = ProgressBar(this).apply { visibility = View.GONE }
        root.addView(busyView, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
        stageView = TextView(this).apply {
            setTextColor(INK); textSize = 13f; gravity = Gravity.CENTER; setPadding(dp(24), dp(80), dp(24), 0)
        }
        root.addView(stageView, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        buildLiveBar()
        root.addView(liveBar, FrameLayout.LayoutParams(-1, dp(56), Gravity.BOTTOM))
        setContentView(root)
        bridge = Bridge(web, cacheDir)
        bridge.onStage = { stageView.text = it }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when (screen) {
                    "live" -> backToList()
                    "patient" -> backToList()
                    "add" -> showPatient("treatment")
                    "adddiet" -> showPatient("diet")
                    else -> finish()
                }
            }
        })

        val prefs = getSharedPreferences("jniis", MODE_PRIVATE)
        bridge.base = prefs.getString("server", "") ?: ""
        if (bridge.base.isNotEmpty()) {
            busy(true)
            lifecycleScope.launch {
                val ok = bridge.hasSession()
                busy(false)
                if (ok) loadList(false) else showLogin()
            }
        } else showLogin()
    }

    // ---------- Login ----------
    private fun showLogin(error: String = "") {
        val prefs = getSharedPreferences("jniis", MODE_PRIVATE)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(72), dp(24), dp(24))
        }
        col.addView(tv("JNIIS", 30f, true, PRIMARY))
        col.addView(tv("Sign in with your hospital login", 14f, false, MUTED).apply { setPadding(0, dp(4), 0, dp(24)) })
        fun input(hint: String, type: Int) = EditText(this).apply {
            this.hint = hint; setSingleLine(); inputType = type
            setPadding(dp(14), 0, dp(14), 0); minHeight = dp(52)
            background = rounded(Color.WHITE, 12, LINE)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
        }
        val server = input("Server address, e.g. http://host:port", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
            .apply { setText(prefs.getString("server", "")) }
        val user = input("User name", InputType.TYPE_CLASS_TEXT).apply { setText(prefs.getString("user", "")) }
        val pass = input("Password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        col.addView(server); col.addView(user); col.addView(pass)
        val err = tv(error, 13f, false, ERR).apply { setPadding(0, dp(4), 0, dp(8)) }
        col.addView(err)
        col.addView(primaryButton("Sign in") {
            val s = server.text.toString().trim().trimEnd('/')
            if (s.isEmpty() || user.text.isNullOrBlank() || pass.text.isNullOrEmpty()) {
                err.text = "Fill in all three fields."; return@primaryButton
            }
            prefs.edit().putString("server", s).putString("user", user.text.toString().trim()).apply()
            bridge.base = s
            busy(true)
            lifecycleScope.launch {
                val ok = bridge.login(user.text.toString().trim(), pass.text.toString())
                busy(false)
                if (ok) loadList(false) else err.text = "Sign in failed. Check the details and try again."
            }
        }, LinearLayout.LayoutParams(-1, -2))
        show(ScrollView(this).apply { addView(col) }, "login")
    }

    // ---------- Home: patient list ----------
    private fun loadList(changeDoctor: Boolean) {
        busy(true)
        lifecycleScope.launch {
            if (!changeDoctor) {
                if (!bridge.openList()) { busy(false); showLogin("Could not open the patient list."); return@launch }
                val d = bridge.doctors(); doctors = d.first; doctorSel = d.second
            } else {
                bridge.chooseDoctor(doctorSel)
            }
            patients = bridge.patients()
            busy(false)
            showList()
        }
    }

    private fun backToList() {
        if (screen == "live") leaveLive()
        busy(true)
        lifecycleScope.launch {
            bridge.openList()
            val d = bridge.doctors(); doctors = d.first
            if (doctorSel.isNotEmpty() && d.second != doctorSel) bridge.chooseDoctor(doctorSel)
            busy(false)
            showList()
        }
    }

    private fun showList(filter: String = "") {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(bar("Patients", null,
            Pair("Refresh") { loadList(false) },
            Pair("Logout") {
                busy(true)
                lifecycleScope.launch { bridge.logout(); busy(false); showLogin() }
            }))
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(16)) }

        if (doctors.isNotEmpty()) {
            val sp = Spinner(this)
            sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, doctors.map { it.second })
            sp.setSelection(doctors.indexOfFirst { it.first == doctorSel }.coerceAtLeast(0))
            var first = true
            sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    if (first) { first = false; return }
                    doctorSel = doctors[pos].first; loadList(true)
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), 0, dp(6), 0); minimumHeight = dp(52)
                background = rounded(Color.WHITE, 12, LINE)
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
                addView(tv("DOCTOR", 11f, true, MUTED).apply { setPadding(0, 0, dp(8), 0) })
                addView(sp, LinearLayout.LayoutParams(0, -2, 1f))
            }
            body.addView(box)
        }

        val ordered = patients.count { !it.status.contains("PEND", true) }
        val pending = patients.size - ordered
        val sum = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
        }
        fun tile(n: Int, label: String, color: Int, last: Boolean) {
            val t = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(10))
                background = rounded(Color.WHITE, 12, LINE)
                addView(tv("$n", 22f, true, color)); addView(tv(label, 12f, true, MUTED))
            }
            sum.addView(t, LinearLayout.LayoutParams(0, -2, 1f).apply { if (!last) rightMargin = dp(8) })
        }
        tile(patients.size, "Patients", INK, false); tile(ordered, "Ordered", OK_FG, false); tile(pending, "Pending", PEND_FG, true)
        body.addView(sum)

        val search = EditText(this).apply {
            hint = "Search name, bed or code"; setSingleLine(); setText(filter)
            setPadding(dp(14), 0, dp(14), 0); minHeight = dp(52); background = rounded(Color.WHITE, 12, LINE)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
        }
        body.addView(search)

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun fill(q: String) {
            list.removeAllViews()
            val items = patients.filter {
                q.isBlank() || it.name.contains(q, true) || it.room.contains(q, true) || it.code.contains(q, true)
            }
            if (items.isEmpty()) list.addView(tv("No patients found.", 14f, false, MUTED).apply { setPadding(0, dp(12), 0, 0) })
            items.forEach { p ->
                val c = card()
                val pend = p.status.contains("PEND", true)
                val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                top.addView(tv(p.name, 16f, true), LinearLayout.LayoutParams(0, -2, 1f))
                top.addView(badge(p.status.ifBlank { "-" }, if (pend) PEND_BG else OK_BG, if (pend) PEND_FG else OK_FG))
                c.addView(top)
                c.addView(tv("${p.code} · Bed ${p.room}", 12.5f, false, MUTED).apply { setPadding(0, dp(2), 0, dp(8)) })
                val foreign = p.type.contains("foreign", true)
                c.addView(hbox(
                    chip("${p.days} days"),
                    chip("${fmtDay(p.from)} – ${fmtDay(p.to)}"),
                    chip(p.type.ifBlank { "-" }, if (foreign) FOREIGN_BG else CHIP_BG, if (foreign) FOREIGN_FG else CHIP_FG)
                ))
                val foot = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                val pendTxt = "Pending ${p.trt} ${p.flags}".trim()
                foot.addView(tv(if (p.trt.isNotBlank() || p.flags.isNotBlank()) pendTxt else "", 12.5f, false, MUTED),
                    LinearLayout.LayoutParams(0, dp(44), 1f).apply { topMargin = dp(2) })
                foot.addView(tv("Open ›", 14f, true, PRIMARY))
                c.addView(foot)
                c.setOnClickListener { openPatient(p) }
                list.addView(c)
            }
        }
        fill(filter)
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { fill(s?.toString() ?: "") }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        body.addView(list)
        col.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        show(col, "list")
    }

    // ---------- Patient: treatment entry and diet ----------
    private fun openPatient(p: Patient) {
        current = p; treatmentPage = null; dietPage = null; dietAll = false
        busy(true)
        lifecycleScope.launch {
            val pg = bridge.openPatient(p.code, p.name)
            busy(false)
            if (pg == null) { showError("Could not open this patient", bridge.diag); return@launch }
            treatmentPage = pg
            showPatient("treatment")
        }
    }

    // ---------- The real JINIS page, made phone-friendly ----------
    private fun buildLiveBar() {
        liveBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setBackgroundColor(PRIMARY); visibility = View.GONE
        }
        fun btn(label: String, f: () -> Unit) = liveBar.addView(TextView(this).apply {
            text = label; setTextColor(Color.WHITE); textSize = 14f; setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER; setOnClickListener { f() }
        }, LinearLayout.LayoutParams(0, -1, 1f))
        btn("\u25C0 List") { backToList() }
        btn("Treatment") { if (treatUrl.isNotEmpty()) bridge.view().loadUrl(treatUrl) }
        btn("Diet") { if (treatUrl.isNotEmpty()) bridge.view().loadUrl(dietUrl()) }
        btn("Fit") {
            val prefs = getSharedPreferences("jniis", MODE_PRIVATE)
            val i = (prefs.getInt("vp", 0) + 1) % vpWidths.size
            prefs.edit().putInt("vp", i).apply()
            Toast.makeText(this, if (vpWidths[i] == 0) "Fit: phone width" else "Fit: " + vpWidths[i] + " px page", Toast.LENGTH_SHORT).show()
            bridge.view().reload()
        }
        btn("\u27F3") { bridge.view().reload() }
    }

    private fun dietUrl(): String =
        Uri.parse(treatUrl).buildUpon().path("/Doctors/DietOrderingDetails").build().toString()

    private fun showLive() {
        val v = bridge.view()
        screen = "live"
        busy(false)
        content.visibility = View.GONE
        liveBar.visibility = View.VISIBLE
        (v.layoutParams as? FrameLayout.LayoutParams)?.bottomMargin = dp(56)
        v.requestLayout()
        treatUrl = v.url ?: ""
        v.settings.setSupportZoom(true)
        v.settings.setBuiltInZoomControls(true)
        v.settings.setDisplayZoomControls(false)
        v.settings.setUseWideViewPort(true)
        v.settings.setLoadWithOverviewMode(true)
        v.settings.setBlockNetworkImage(false)
        v.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) { injectLive() }
        }
        v.webChromeClient = liveChrome()
        injectLive()
    }

    private fun leaveLive() {
        screen = "list"
        liveBar.visibility = View.GONE
        content.visibility = View.VISIBLE
        val v = bridge.view()
        (v.layoutParams as? FrameLayout.LayoutParams)?.bottomMargin = 0
        v.settings.setUseWideViewPort(false)
        v.settings.setLoadWithOverviewMode(false)
        v.requestLayout()
        bridge.restore()
    }

    private fun injectLive() {
        val w = vpWidths[getSharedPreferences("jniis", MODE_PRIVATE).getInt("vp", 0).coerceIn(0, vpWidths.size - 1)]
        val f = if (w == 0) 1.0 else w / 412.0
        fun px(n: Int) = (n * f).toInt().toString() + "px"
        val css = "input[type=radio],input[type=checkbox]{transform:scale(" + (1.3 * f) + ");margin:" + px(5) + "}" +
            ".select2-selection{min-height:" + px(40) + "!important}" +
            ".select2-selection__rendered{line-height:" + px(40) + "!important;font-size:" + px(15) + "!important}" +
            ".select2-results__option{padding:" + px(10) + "!important;font-size:" + px(15) + "!important}" +
            "select,input[type=text],input[type=search],input[type=number],textarea{min-height:" + px(38) + ";font-size:" + px(15) + "!important}" +
            "button,.btn{min-height:" + px(38) + ";font-size:" + px(14) + "!important}" +
            ".modal-dialog{max-width:96%!important;width:96%!important;margin:4px auto!important}" +
            ".dataTables_wrapper{overflow-x:auto}"
        val vp = if (w == 0) "width=device-width, initial-scale=1" else "width=$w"
        val js = "(function(){var m=document.querySelector('meta[name=viewport]');if(!m){m=document.createElement('meta');m.name='viewport';document.head.appendChild(m);}" +
            "m.content='" + vp + "';var o=document.getElementById('jnlive');if(o)o.remove();var s=document.createElement('style');s.id='jnlive';" +
            "s.textContent=" + JSONObject.quote(css) + ";document.head.appendChild(s);})()"
        bridge.view().evaluateJavascript(js, null)
    }

    private fun liveChrome() = object : WebChromeClient() {
        override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
            AlertDialog.Builder(this@MainActivity).setMessage(message)
                .setPositiveButton("OK") { _, _ -> result.confirm() }
                .setOnCancelListener { result.cancel() }.show()
            return true
        }
        override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
            AlertDialog.Builder(this@MainActivity).setMessage(message)
                .setPositiveButton("OK") { _, _ -> result.confirm() }
                .setNegativeButton("Cancel") { _, _ -> result.cancel() }
                .setOnCancelListener { result.cancel() }.show()
            return true
        }
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            val t = WebView(this@MainActivity)
            t.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    bridge.view().loadUrl(r.url.toString()); return true
                }
            }
            (resultMsg.obj as WebView.WebViewTransport).webView = t
            resultMsg.sendToTarget()
            return true
        }
    }

    private fun showPatient(tab: String) {
        val p = current ?: return
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(bar(p.name, { backToList() }))
        val track = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setPadding(dp(4), dp(4), dp(4), dp(4))
            background = rounded(TRACK, 14)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(12), dp(16), 0) }
        }
        fun seg(label: String, key: String) {
            val on = tab == key
            track.addView(tv(label, 14f, true, if (on) PRIMARY else Color.parseColor("#3A524C")).apply {
                gravity = Gravity.CENTER; minHeight = dp(44)
                if (on) background = rounded(Color.WHITE, 10)
                setOnClickListener { if (!on) switchTab(key) }
            }, LinearLayout.LayoutParams(0, dp(44), 1f))
        }
        seg("Treatment entry", "treatment"); seg("Diet", "diet")
        col.addView(track)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(24)) }
        if (tab == "treatment") renderTreatment(body, p) else renderDiet(body)
        col.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(LinearLayout(this).apply {
            setPadding(dp(16), dp(8), dp(16), dp(16)); setBackgroundColor(BG)
            orientation = LinearLayout.VERTICAL
            if (tab == "treatment") {
                addView(primaryButton("Add treatment") { startAddTreatment() }, LinearLayout.LayoutParams(-1, -2))
                addView(Button(this@MainActivity).apply {
                    text = "Slot treatment (preview)"; isAllCaps = false; setTextColor(PRIMARY); textSize = 14f
                    background = rounded(Color.WHITE, 14, PRIMARY); minHeight = dp(48); minimumHeight = dp(48)
                    setOnClickListener { startSlotPreview() }
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            } else addView(primaryButton("Add diet") { startAddDiet() }, LinearLayout.LayoutParams(-1, -2))
            addView(TextView(this@MainActivity).apply {
                text = "Open the real JINIS page"; textSize = 13f; setTextColor(PRIMARY); gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, dp(4)); setOnClickListener { showLive() }
            }, LinearLayout.LayoutParams(-1, -2))
        })
        show(col, "patient")
    }

    private fun switchTab(key: String) {
        if (key == "treatment" && treatmentPage != null) { showPatient("treatment"); return }
        if (key == "diet" && dietPage != null) { showPatient("diet"); return }
        busy(true)
        lifecycleScope.launch {
            if (key == "diet") dietPage = bridge.openDiet() else treatmentPage = bridge.backToTreatment()
            busy(false)
            val ok = if (key == "diet") dietPage != null else treatmentPage != null
            if (!ok) Toast.makeText(this@MainActivity, "Could not load this page.", Toast.LENGTH_LONG).show()
            else showPatient(key)
        }
    }

    private fun section(body: LinearLayout, title: String): LinearLayout {
        body.addView(tv(title, 13f, true, MUTED).apply { setPadding(dp(2), dp(8), 0, dp(6)) })
        return card().also { body.addView(it) }
    }

    private fun kv(label: String, value: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, dp(4))
        addView(tv(label, 13f, true, MUTED), LinearLayout.LayoutParams(dp(96), -2))
        addView(tv(value, 13.5f, true), LinearLayout.LayoutParams(0, -2, 1f))
    }

    private fun renderTreatment(body: LinearLayout, p: Patient) {
        val pg = treatmentPage ?: return
        val f = pg.fields
        val hero = card()
        hero.addView(tv(p.name, 19f, true))
        hero.addView(tv("${p.code} · Bed ${p.room}" + (f["Gender"]?.let { " · $it" } ?: ""), 12.5f, false, MUTED).apply { setPadding(0, dp(2), 0, dp(10)) })
        val grid = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun cell(label: String, value: String, last: Boolean) {
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(8))
                background = rounded(Color.parseColor("#F1F6F3"), 10)
                addView(tv(label, 11f, true, MUTED)); addView(tv(value.ifBlank { "-" }, 13.5f, true))
            }
            grid.addView(c, LinearLayout.LayoutParams(0, -2, 1f).apply { if (!last) rightMargin = dp(8) })
        }
        cell("From", fmtDay(f["From Date"] ?: p.from), false)
        cell("To", fmtDay(f["To Date"] ?: p.to), false)
        cell("Duration", (f["Duration"] ?: p.days) + " days", true)
        hero.addView(grid)
        f["Doctor's Name"]?.let { hero.addView(kv("Doctor", it).apply { setPadding(0, dp(10), 0, 0) }) }
        body.addView(hero)

        pg.tables.firstOrNull { t -> t.heads.any { it.startsWith("Complaint") } }?.let { t ->
            val s = section(body, "PRESENT COMPLAINTS")
            t.rows.filter { it.isNotEmpty() && it[0].isNotBlank() }.forEach { r ->
                s.addView(hbox(
                    tv(r.getOrElse(0) { "" }, 14f, true).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) },
                    tv(r.drop(1).joinToString(" "), 12.5f, false, MUTED)
                ).apply { setPadding(0, dp(6), 0, dp(6)) })
            }
        }
        listOf("Medication" to "MEDICATION", "IllenessName" to "PAST ILLNESS", "Provisional Diagnosis" to "PROVISIONAL DIAGNOSIS").forEach { (h, title) ->
            pg.tables.firstOrNull { t -> t.heads.size == 1 && t.heads[0].startsWith(h) }?.let { t ->
                val rows = t.rows.filter { r -> r.any { it.isNotBlank() } }
                if (rows.isNotEmpty()) {
                    val s = section(body, title)
                    rows.forEach { r -> s.addView(tv(r.joinToString(" "), 14f, false, INK).apply { setPadding(0, dp(4), 0, dp(4)) }) }
                }
            }
        }

        // The page also holds a header-only copy of the treatment table; use the real one.
        (pg.tables.firstOrNull { it.id == "patient_trt_list_table" }
            ?: pg.tables.filter { t -> t.heads.any { it.startsWith("TreatmentName") } }.maxByOrNull { it.rows.size })?.let { t ->
            fun i(n: String) = t.heads.indexOfFirst { it.startsWith(n) }
            val s = section(body, "TREATMENTS")
            val rows = t.rows.filter { it.size > 4 }
            if (rows.isEmpty()) s.addView(tv("No treatments ordered.", 14f, false, MUTED))
            var lastDate = ""
            rows.forEach { r ->
                fun g(n: String) = r.getOrElse(i(n)) { "" }
                val date = g("Date")
                if (date != lastDate) {
                    lastDate = date
                    s.addView(tv(fmtDay(date), 13f, true, PRIMARY).apply { setPadding(0, dp(8), 0, dp(2)) })
                }
                val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(7), 0, dp(7)) }
                val from = g("FromTime")
                val timed = from.isNotBlank() && !from.startsWith("12:00 AM")
                line.addView(tv(if (timed) from else "Slot", 12.5f, true, PRIMARY), LinearLayout.LayoutParams(dp(68), -2))
                val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                mid.addView(tv(g("TreatmentName"), 14f, true))
                val slots = listOf("Morning", "Noon", "Night").filter { g(it).equals("YES", true) }
                val sub = (if (timed) "${g("FromTime")} – ${g("ToTime")}" else "") + (if (slots.isNotEmpty()) (if (timed) " · " else "") + slots.joinToString(" · ") else "")
                if (sub.isNotBlank()) mid.addView(tv(sub, 12f, false, MUTED))
                if (g("Remarks").isNotBlank()) mid.addView(tv(g("Remarks"), 12f, false, MUTED))
                line.addView(mid, LinearLayout.LayoutParams(0, -2, 1f))
                val st = g("Status")
                val pend = st.contains("PEND", true)
                line.addView(badge(st.ifBlank { "-" }, if (pend) PEND_BG else OK_BG, if (pend) PEND_FG else OK_FG))
                s.addView(line)
            }
        }
        pg.tables.firstOrNull { it.id == "AllPatientsProgressChart" }?.let { t ->
            val rows = t.rows.filter { it.size > 3 }
            if (rows.isNotEmpty()) addDayCards(body, t, rows, "PROGRESS CHART", "treatment")
        }
    }

    // ---------- Diet ----------
    private fun addDayCards(body: LinearLayout, t: Tbl, rows: List<List<String>>, title: String, tab: String) {
        body.addView(tv(title, 13f, true, MUTED).apply { setPadding(dp(2), dp(8), 0, dp(6)) })
        val latestFirst = rows.reversed()
        val shown = if (dietAll || latestFirst.size <= 7) latestFirst else latestFirst.take(7)
        shown.forEach { r ->
            val c = card()
            c.addView(hbox(
                tv(fmtDay(r.getOrElse(1) { "" }), 15f, true).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) },
                tv("Day ${r.getOrElse(0) { "" }}", 12f, true, MUTED)
            ))
            var any = false
            for (k in 2 until r.size) {
                val v = r[k]
                if (v.isNotBlank() && !v.equals("N/A", true)) {
                    any = true
                    c.addView(kv(t.heads.getOrElse(k) { "" }, v))
                }
            }
            if (!any) c.addView(tv("Nothing recorded.", 13f, false, MUTED))
            body.addView(c)
        }
        if (!dietAll && latestFirst.size > 7) {
            body.addView(Button(this).apply {
                text = "Show earlier days (${latestFirst.size - 7})"; isAllCaps = false; setTextColor(PRIMARY)
                background = rounded(Color.WHITE, 12, LINE); minHeight = dp(48)
                setOnClickListener { dietAll = true; showPatient(tab) }
            })
        }
    }

    private fun renderDiet(body: LinearLayout) {
        val pg = dietPage ?: return
        pg.tables.firstOrNull { it.id == "AllPatientsProgressChart" }?.let { t ->
            val rows = t.rows.filter { it.size > 3 }
            if (rows.isEmpty()) {
                val s = section(body, "PROGRESS CHART"); s.addView(tv("No diet recorded yet.", 14f, false, MUTED))
            } else addDayCards(body, t, rows, "PROGRESS CHART", "diet")
        }
        pg.tables.firstOrNull { t -> t.heads.any { it.startsWith("DietName") } }?.let { t ->
            fun i(n: String) = t.heads.indexOfFirst { it.startsWith(n) }
            val s = section(body, "GIVEN DIET")
            val rows = t.rows.filter { it.size > 3 }
            if (rows.isEmpty()) s.addView(tv("Nothing given yet.", 14f, false, MUTED))
            rows.forEach { r ->
                fun g(n: String) = r.getOrElse(i(n)) { "" }
                s.addView(hbox(
                    tv(g("DietName"), 14f, true).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) },
                    chip("${g("Serve Qty")} ${g("Serve UoM")}".trim())
                ).apply { setPadding(0, dp(7), 0, dp(1)) })
                s.addView(tv("${fmtDay(g("Date"))} ${g("Time")}".trim(), 12f, false, MUTED).apply { setPadding(0, 0, 0, dp(6)) })
            }
        }
    }

    // ---------- Slot treatment preview (reads only; nothing is booked) ----------
    private fun startSlotPreview() {
        busy(true)
        lifecycleScope.launch {
            if (!bridge.onTreatmentForm()) { val pg = bridge.backToTreatment(); if (pg != null) treatmentPage = pg }
            val opts = bridge.slotTreatments()
            busy(false)
            if (opts.isEmpty()) { showError("No slot treatments", "The slot treatment list could not be read.\n\n" + bridge.diag()); return@launch }
            val today = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Calendar.getInstance().time)
            choose("Slot treatment", opts.map { it.text }) { i ->
                busy(true)
                lifecycleScope.launch {
                    bridge.backToTreatment()
                    val pr = bridge.probeSlots(today, opts[i].value)
                    busy(false)
                    val t = TextView(this@MainActivity).apply {
                        text = if (pr == null) "The page did not answer." else
                            "Treatment: ${opts[i].text}\nDate: $today\n\nSlots shown by the site:\n${pr.text.ifBlank { "(none yet)" }}\n\nBox: ${pr.modal.ifBlank { "(none)" }}\n\nTechnical details:\n${pr.html}"
                        setTextIsSelectable(true); textSize = 12f; setPadding(dp(20), dp(8), dp(20), dp(8))
                    }
                    AlertDialog.Builder(this@MainActivity).setTitle("Slot preview (nothing is booked)")
                        .setView(ScrollView(this@MainActivity).apply { addView(t) })
                        .setPositiveButton("Close") { _, _ -> lifecycleScope.launch { bridge.backToTreatment() } }.show()
                }
            }
        }
    }

    // ---------- Add diet with review before saving ----------
    private var dTimes: List<Bridge.Opt> = emptyList()
    private var dCats: List<Bridge.Opt> = emptyList()
    private var dItems: List<Bridge.Opt> = emptyList()
    private var dDate = ""
    private var dTime: Bridge.Opt? = null
    private var dCat: Bridge.Opt? = null
    private var dPick: Bridge.Opt? = null

    private fun startAddDiet() {
        busy(true)
        lifecycleScope.launch {
            val pg = bridge.openDiet()
            if (pg != null) dietPage = pg
            dTimes = if (pg != null) bridge.dietTimes() else emptyList()
            dCats = if (pg != null) bridge.dietCategories() else emptyList()
            busy(false)
            if (dTimes.isEmpty() || dCats.isEmpty()) {
                showError("Cannot add a diet", "The diet form could not be read from the hospital page. Use the hospital site for now, and send this to your developer:\n\n" + bridge.diag())
                return@launch
            }
            dDate = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Calendar.getInstance().time)
            dTime = dTimes.first(); dCat = dCats.first(); dPick = null; dItems = emptyList()
            loadDietItems()
        }
    }

    private fun loadDietItems() {
        val cat = dCat ?: return
        busy(true)
        lifecycleScope.launch {
            dItems = bridge.dietItems(cat.value)
            busy(false)
            showDietForm()
        }
    }

    private fun choose(title: String, opts: List<String>, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setItems(opts.toTypedArray()) { _, i -> onPick(i) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun showDietForm() {
        val p = current ?: return
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(bar("Add diet", { showPatient("diet") }))
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(24)) }
        body.addView(tv(p.name, 16f, true))
        body.addView(tv("${p.code} · Bed ${p.room}", 12.5f, false, MUTED).apply { setPadding(0, 0, 0, dp(14)) })
        body.addView(field("Order date", dDate) {
            val parts = dDate.split("/")
            val cal = Calendar.getInstance()
            val y = parts.getOrNull(2)?.toIntOrNull() ?: cal.get(Calendar.YEAR)
            val m = (parts.getOrNull(1)?.toIntOrNull() ?: (cal.get(Calendar.MONTH) + 1)) - 1
            val d = parts.getOrNull(0)?.toIntOrNull() ?: cal.get(Calendar.DAY_OF_MONTH)
            DatePickerDialog(this, { _, yy, mm, dd -> dDate = String.format(Locale.US, "%02d/%02d/%04d", dd, mm + 1, yy); showDietForm() }, y, m, d).show()
        })
        body.addView(field("Diet time", dTime?.text ?: "Choose") {
            choose("Diet time", dTimes.map { it.text }) { dTime = dTimes[it]; showDietForm() }
        })
        body.addView(field("Category", dCat?.text ?: "Choose") {
            choose("Category", dCats.map { it.text }) { dCat = dCats[it]; dPick = null; loadDietItems() }
        })
        body.addView(field("Diet item", dPick?.let { it.text } ?: "Choose diet item") { pickDietItem() })
        body.addView(tv("Nothing is saved yet. You will see what the hospital system has staged and confirm it first.", 12f, false, MUTED)
            .apply { setPadding(0, dp(6), 0, dp(10)) })
        body.addView(primaryButton("Review") { reviewDiet() }, LinearLayout.LayoutParams(-1, -2))
        col.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        show(col, "adddiet")
    }

    private fun pickDietItem() {
        if (dItems.isEmpty()) {
            busy(true)
            lifecycleScope.launch {
                dItems = bridge.readDietItems()
                val dg = if (dItems.isEmpty()) bridge.diag() else ""
                busy(false)
                if (dItems.isEmpty()) showError("No diet items found", "The hospital page gave no items for this category. Send this to your developer:\n\n$dg")
                else pickDietItem()
            }
            return
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val q = EditText(this).apply { hint = "Search diet item"; setSingleLine() }
        val lv = ListView(this)
        var shown = dItems
        fun refill(s: String) {
            shown = dItems.filter { s.isBlank() || it.text.contains(s, true) }
            lv.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, shown.map { it.text })
        }
        refill("")
        q.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { refill(s?.toString() ?: "") }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        box.addView(q); box.addView(lv, LinearLayout.LayoutParams(-1, dp(360)))
        val dlg = AlertDialog.Builder(this).setTitle("Diet item").setView(box).setNegativeButton("Cancel", null).create()
        lv.setOnItemClickListener { _, _, pos, _ -> dPick = shown[pos]; dlg.dismiss(); showDietForm() }
        dlg.show()
    }

    private fun reviewDiet() {
        val pick = dPick; val time = dTime; val cat = dCat
        if (pick == null || time == null || cat == null) { Toast.makeText(this, "Choose a diet item first.", Toast.LENGTH_SHORT).show(); return }
        if (!Regex("\\d{2}/\\d{2}/\\d{4}").matches(dDate)) { Toast.makeText(this, "Check the order date.", Toast.LENGTH_SHORT).show(); return }
        val p = current ?: return
        busy(true)
        lifecycleScope.launch {
            bridge.openDiet() // clean copy of the page so nothing else is staged
            val st = bridge.stageDiet(dDate, time.value, cat.value, pick.value)
            busy(false)
            if (!st.ok) {
                showError("Not added", st.message)
                bridge.openDiet()
                return@launch
            }
            val msg = "Patient: ${p.name} (${p.code})\nOrder date: $dDate\nTime: ${time.text}\n\n" + st.lines.joinToString("\n") +
                "\n\nThis is how the hospital system has staged it. Save it only if it is correct."
            AlertDialog.Builder(this@MainActivity).setTitle("Check before saving").setMessage(msg).setCancelable(false)
                .setPositiveButton("Save order") { _, _ -> saveDietOrder(pick) }
                .setNegativeButton("Cancel") { _, _ ->
                    busy(true)
                    lifecycleScope.launch { bridge.openDiet(); busy(false); showDietForm() }
                }.show()
        }
    }

    private fun givenOnDate(pg: PatientPage?, date: String): Int {
        val t = pg?.tables?.firstOrNull { tb -> tb.heads.any { it.startsWith("DietName") } } ?: return 0
        val i = t.heads.indexOfFirst { it.startsWith("Date") }
        return t.rows.count { it.size > 3 && it.getOrElse(i) { "" } == date }
    }

    private fun saveDietOrder(pick: Bridge.Opt) {
        val before = givenOnDate(dietPage, dDate)
        busy(true)
        lifecycleScope.launch {
            val pressed = bridge.saveDiet()
            val pg = bridge.openDiet()
            busy(false)
            if (pg != null) dietPage = pg
            val ok = pressed && givenOnDate(pg, dDate) > before
            showPatient("diet")
            AlertDialog.Builder(this@MainActivity)
                .setTitle(if (ok) "Saved" else "Please check on the hospital site")
                .setMessage(
                    if (ok) "${pick.text} is now in this patient's diet for $dDate."
                    else "I could not confirm that the diet was saved. Open the hospital site and check this patient before ordering again, so it is not ordered twice."
                )
                .setPositiveButton("OK", null).show()
        }
    }

    // ---------- Add treatment (non-slot) with review before saving ----------
    private var addOpts: List<Bridge.Opt> = emptyList()
    private var addDate = ""
    private var addPick: Bridge.Opt? = null
    private var addM = false
    private var addN = false
    private var addG = false
    private var addNote = ""

    private fun startAddTreatment() {
        busy(true)
        lifecycleScope.launch {
            if (!bridge.onTreatmentForm()) {
                val pg = bridge.backToTreatment()
                if (pg != null) treatmentPage = pg
            }
            addOpts = bridge.nonSlotTreatments()
            if (addOpts.isEmpty()) {
                val dg = bridge.diag()
                busy(false)
                showError("Cannot add a treatment", "The treatment list could not be read from the hospital page. Use the hospital site for now, and send this to your developer:\n\n$dg")
                return@launch
            }
            busy(false)
            addDate = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Calendar.getInstance().time)
            addPick = null; addM = false; addN = false; addG = false; addNote = ""
            showAddForm()
        }
    }

    private fun showAddForm() {
        val p = current ?: return
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(bar("Add treatment", { showPatient("treatment") }))
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(24)) }
        body.addView(tv(p.name, 16f, true))
        body.addView(tv("${p.code} · Bed ${p.room}", 12.5f, false, MUTED).apply { setPadding(0, 0, 0, dp(14)) })

        body.addView(field("Order date", addDate) {
            val parts = addDate.split("/")
            val cal = Calendar.getInstance()
            val y = parts.getOrNull(2)?.toIntOrNull() ?: cal.get(Calendar.YEAR)
            val m = (parts.getOrNull(1)?.toIntOrNull() ?: (cal.get(Calendar.MONTH) + 1)) - 1
            val d = parts.getOrNull(0)?.toIntOrNull() ?: cal.get(Calendar.DAY_OF_MONTH)
            DatePickerDialog(this, { _, yy, mm, dd -> addDate = String.format(Locale.US, "%02d/%02d/%04d", dd, mm + 1, yy); showAddForm() }, y, m, d).show()
        })
        body.addView(field("Treatment", addPick?.text ?: "Choose treatment") { pickTreatment() })

        body.addView(tv("TIME OF DAY", 12f, true, MUTED).apply { setPadding(dp(2), dp(4), 0, dp(6)) })
        val boxes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun cb(label: String, on: Boolean, set: (Boolean) -> Unit) {
            boxes.addView(CheckBox(this).apply {
                text = label; isChecked = on; setTextColor(INK); minHeight = dp(48)
                setOnCheckedChangeListener { _, v -> set(v) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        cb("Morning", addM) { addM = it }; cb("Noon", addN) { addN = it }; cb("Night", addG) { addG = it }
        body.addView(boxes)

        body.addView(tv("SPECIAL INSTRUCTIONS", 12f, true, MUTED).apply { setPadding(dp(2), dp(10), 0, dp(6)) })
        val note = EditText(this).apply {
            setText(addNote); hint = "Optional"; setPadding(dp(14), dp(10), dp(14), dp(10)); minHeight = dp(52)
            background = rounded(Color.WHITE, 12, LINE)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { addNote = s?.toString() ?: "" }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        body.addView(note, LinearLayout.LayoutParams(-1, -2))
        body.addView(tv("Nothing is saved yet. You will see exactly what the hospital system has staged and confirm it first.", 12f, false, MUTED)
            .apply { setPadding(0, dp(14), 0, dp(10)) })
        body.addView(primaryButton("Review") { reviewTreatment() }, LinearLayout.LayoutParams(-1, -2))
        col.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        show(col, "add")
    }

    private fun pickTreatment() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val q = EditText(this).apply { hint = "Search treatment"; setSingleLine() }
        val lv = ListView(this)
        var shown = addOpts
        fun refill(s: String) {
            shown = addOpts.filter { s.isBlank() || it.text.contains(s, true) }
            lv.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, shown.map { it.text })
        }
        refill("")
        q.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { refill(s?.toString() ?: "") }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        box.addView(q); box.addView(lv, LinearLayout.LayoutParams(-1, dp(360)))
        val dlg = AlertDialog.Builder(this).setTitle("Treatment").setView(box).setNegativeButton("Cancel", null).create()
        lv.setOnItemClickListener { _, _, pos, _ -> addPick = shown[pos]; dlg.dismiss(); showAddForm() }
        dlg.show()
    }

    private fun reviewTreatment() {
        val pick = addPick
        if (pick == null) { Toast.makeText(this, "Choose a treatment first.", Toast.LENGTH_SHORT).show(); return }
        if (!Regex("\\d{2}/\\d{2}/\\d{4}").matches(addDate)) { Toast.makeText(this, "Check the order date.", Toast.LENGTH_SHORT).show(); return }
        val p = current ?: return
        busy(true)
        lifecycleScope.launch {
            // Start from a clean copy of the page so nothing else is staged.
            bridge.backToTreatment()
            val st = bridge.stageTreatment(addDate, pick.value, pick.text, addM, addN, addG, addNote)
            busy(false)
            if (!st.ok) {
                showError("Not added", st.message)
                bridge.backToTreatment()
                return@launch
            }
            val msg = "Patient: ${p.name} (${p.code})\nOrder date: $addDate\n\n" + st.lines.joinToString("\n") +
                "\n\nThis is how the hospital system has staged it. Save it only if it is correct."
            AlertDialog.Builder(this@MainActivity).setTitle("Check before saving").setMessage(msg).setCancelable(false)
                .setPositiveButton("Save order") { _, _ -> saveTreatment(pick) }
                .setNegativeButton("Cancel") { _, _ ->
                    busy(true)
                    lifecycleScope.launch { bridge.backToTreatment(); busy(false); showAddForm() }
                }.show()
        }
    }

    private fun countOnDate(pg: PatientPage?, date: String): Int {
        val t = pg?.tables?.firstOrNull { it.id == "patient_trt_list_table" } ?: return 0
        val i = t.heads.indexOfFirst { it.startsWith("Date") }
        return t.rows.count { it.size > 4 && it.getOrElse(i) { "" } == date }
    }

    private fun saveTreatment(pick: Bridge.Opt) {
        val before = countOnDate(treatmentPage, addDate)
        busy(true)
        lifecycleScope.launch {
            val pressed = bridge.saveStaged()
            val pg = bridge.backToTreatment()
            busy(false)
            if (pg != null) treatmentPage = pg
            val after = countOnDate(pg, addDate)
            val ok = pressed && after > before
            showPatient("treatment")
            AlertDialog.Builder(this@MainActivity)
                .setTitle(if (ok) "Saved" else "Please check on the hospital site")
                .setMessage(
                    if (ok) "${pick.text} is now in this patient's list for $addDate."
                    else "I could not confirm that the treatment was saved. Open the hospital site and check this patient before ordering again, so it is not ordered twice."
                )
                .setPositiveButton("OK", null).show()
        }
    }
}
