package com.jniis.mobile

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

private val BG = Color.parseColor("#F3F6F3")
private val PRIMARY = Color.parseColor("#0F5E55")
private val INK = Color.parseColor("#17302B")
private val MUTED = Color.parseColor("#4A605A")
private val LINE = Color.parseColor("#D5E0DB")
private val OK_BG = Color.parseColor("#DDF3E4")
private val OK_FG = Color.parseColor("#14603A")
private val PEND_BG = Color.parseColor("#FCEBD0")
private val PEND_FG = Color.parseColor("#7A4100")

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

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun tv(text: String, size: Float = 14f, bold: Boolean = false, color: Int = INK): TextView =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = GradientDrawable().apply {
            setColor(Color.WHITE); cornerRadius = dp(16).toFloat(); setStroke(dp(1), LINE)
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
    }

    private fun badge(text: String, bg: Int, fg: Int) = tv(text, 11f, true, fg).apply {
        setPadding(dp(8), dp(4), dp(8), dp(4))
        background = GradientDrawable().apply { setColor(bg); cornerRadius = dp(8).toFloat() }
    }

    private fun barButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; setTextColor(Color.WHITE); isAllCaps = false
        setBackgroundColor(Color.TRANSPARENT); minHeight = dp(44); minimumHeight = dp(44)
        setOnClickListener { onClick() }
    }

    private fun bar(title: String, back: (() -> Unit)?, vararg actions: Pair<String, () -> Unit>): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(PRIMARY); setPadding(dp(8), dp(8), dp(8), dp(8))
            if (back != null) addView(barButton("‹ Back", back))
            addView(tv(title, 18f, true, Color.WHITE).apply { setPadding(dp(8), 0, 0, 0) },
                LinearLayout.LayoutParams(0, -2, 1f))
            actions.forEach { addView(barButton(it.first, it.second)) }
        }

    private fun busy(on: Boolean) {
        busyView.visibility = if (on) View.VISIBLE else View.GONE
        if (!on) stageView.text = ""
    }

    private fun show(v: View, name: String) {
        screen = name
        content.removeAllViews()
        content.addView(v, FrameLayout.LayoutParams(-1, -1))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        // Hidden web view sits underneath the opaque native screens and is never shown.
        val web = WebView(this)
        root.addView(web, FrameLayout.LayoutParams(-1, -1))
        content = FrameLayout(this).apply { setBackgroundColor(BG) }
        root.addView(content, FrameLayout.LayoutParams(-1, -1))
        busyView = ProgressBar(this).apply { visibility = View.GONE }
        root.addView(busyView, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
        stageView = TextView(this).apply { setTextColor(Color.parseColor("#17302B")); textSize = 13f; gravity = Gravity.CENTER; setPadding(dp(24), dp(80), dp(24), 0) }
        root.addView(stageView, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        setContentView(root)
        bridge = Bridge(web, cacheDir)
        bridge.onStage = { stageView.text = it }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (screen == "patient") backToList() else finish()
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
            orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(64), dp(24), dp(24))
        }
        col.addView(tv("JNIIS", 28f, true, PRIMARY))
        col.addView(tv("Sign in with your hospital login", 14f, false, MUTED).apply { setPadding(0, dp(4), 0, dp(24)) })
        fun field(hint: String, pwd: Boolean = false) = EditText(this).apply {
            this.hint = hint; setSingleLine()
            inputType = if (pwd) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            minHeight = dp(48)
        }
        val server = field("Server address, e.g. http://host:port").apply {
            setText(prefs.getString("server", "")); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val user = field("User name").apply { setText(prefs.getString("user", "")); inputType = InputType.TYPE_CLASS_TEXT }
        val pass = field("Password", true)
        col.addView(server); col.addView(user); col.addView(pass)
        val err = tv(error, 13f, false, Color.parseColor("#9B1C1C")).apply { setPadding(0, dp(8), 0, 0) }
        col.addView(err)
        col.addView(Button(this).apply {
            text = "Sign in"; isAllCaps = false; setTextColor(Color.WHITE); setBackgroundColor(PRIMARY)
            minHeight = dp(52); minimumHeight = dp(52)
            setOnClickListener {
                val s = server.text.toString().trim().trimEnd('/')
                if (s.isEmpty() || user.text.isNullOrBlank() || pass.text.isNullOrEmpty()) {
                    err.text = "Fill in all three fields."; return@setOnClickListener
                }
                prefs.edit().putString("server", s).putString("user", user.text.toString().trim()).apply()
                bridge.base = s
                busy(true)
                lifecycleScope.launch {
                    val ok = bridge.login(user.text.toString().trim(), pass.text.toString())
                    busy(false)
                    if (ok) loadList(false) else err.text = "Sign in failed. Check the details and try again."
                }
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        show(ScrollView(this).apply { addView(col) }, "login")
    }

    // ---------- Patient list ----------
    private fun loadList(changeDoctor: Boolean) {
        busy(true)
        lifecycleScope.launch {
            val tStart = System.currentTimeMillis()
            if (!changeDoctor) {
                if (!bridge.openList()) { busy(false); showLogin("Could not open the patient list."); return@launch }
                val d = bridge.doctors(); doctors = d.first; doctorSel = d.second
            } else {
                bridge.chooseDoctor(doctorSel)
            }
            patients = bridge.patients()
            busy(false)
            showList()
            Toast.makeText(this@MainActivity, bridge.stats + " | list ready " + (System.currentTimeMillis() - tStart) + "ms", Toast.LENGTH_LONG).show()
        }
    }

    private fun backToList() {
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
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(8)) }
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
            body.addView(sp)
        }
        val search = EditText(this).apply {
            hint = "Search name, bed or code"; setSingleLine(); setText(filter); minHeight = dp(48)
        }
        body.addView(search)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun fill(q: String) {
            list.removeAllViews()
            val items = patients.filter {
                q.isBlank() || it.name.contains(q, true) || it.room.contains(q, true) || it.code.contains(q, true)
            }
            list.addView(tv("${items.size} patients", 12f, true, MUTED).apply { setPadding(0, dp(8), 0, dp(8)) })
            items.forEach { p ->
                val c = card()
                val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                top.addView(tv(p.name, 16f, true), LinearLayout.LayoutParams(0, -2, 1f))
                val pend = p.status.contains("PEND", true)
                top.addView(badge(p.status.ifBlank { "-" }, if (pend) PEND_BG else OK_BG, if (pend) PEND_FG else OK_FG))
                c.addView(top)
                c.addView(tv("${p.code} · Bed ${p.room}", 12.5f, false, MUTED))
                c.addView(tv("${p.days} days · ${p.from} – ${p.to} · ${p.type}", 12.5f, false, MUTED))
                if (p.trt.isNotBlank() || p.flags.isNotBlank())
                    c.addView(tv("Pending: ${p.trt}  ${p.flags}".trim(), 12.5f, false, MUTED))
                c.setOnClickListener { openPatient(p) }
                list.addView(c)
            }
        }
        fill(filter)
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) { fill(s?.toString() ?: "") }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        body.addView(list)
        col.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        show(col, "list")
    }

    // ---------- Patient ----------
    private var treatmentPage: PatientPage? = null
    private var dietPage: PatientPage? = null

    private fun openPatient(p: Patient) {
        current = p; treatmentPage = null; dietPage = null
        busy(true)
        lifecycleScope.launch {
            val pg = bridge.openPatient(p.code, p.name)
            busy(false)
            if (pg == null) { showError("Could not open this patient", bridge.diag); return@launch }
            treatmentPage = pg
            showPatient("treatment")
        }
    }

    private fun showPatient(tab: String) {
        val p = current ?: return
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(bar(p.name, { backToList() }))
        val seg = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(16), dp(12), dp(16), 0) }
        fun tab(label: String, key: String) = Button(this).apply {
            text = label; isAllCaps = false; minHeight = dp(48)
            val on = tab == key
            setTextColor(if (on) Color.WHITE else PRIMARY)
            setBackgroundColor(if (on) PRIMARY else Color.WHITE)
            setOnClickListener { if (!on) switchTab(key) }
        }
        seg.addView(tab("Treatment entry", "treatment"), LinearLayout.LayoutParams(0, -2, 1f))
        seg.addView(tab("Diet", "diet"), LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(seg)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(24)) }
        if (tab == "treatment") renderTreatment(body, p) else renderDiet(body)
        col.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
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

    private fun showError(title: String, detail: String) {
        val t = TextView(this).apply { text = detail.trim(); setTextIsSelectable(true); textSize = 12f; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        android.app.AlertDialog.Builder(this).setTitle(title).setView(ScrollView(this).apply { addView(t) })
            .setPositiveButton("Close", null).show()
    }

    private fun section(body: LinearLayout, title: String): LinearLayout {
        body.addView(tv(title, 13f, true, MUTED).apply { setPadding(0, dp(8), 0, dp(6)) })
        return card().also { body.addView(it) }
    }

    private fun row(left: String, right: String = ""): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, dp(6))
        addView(tv(left, 14f, true), LinearLayout.LayoutParams(0, -2, 1f))
        if (right.isNotBlank()) addView(tv(right, 12.5f, false, MUTED))
    }

    private fun renderTreatment(body: LinearLayout, p: Patient) {
        val pg = treatmentPage ?: return
        val f = pg.fields
        val info = card()
        info.addView(tv(p.name, 19f, true))
        info.addView(tv("${p.code} · Bed ${p.room}", 12.5f, false, MUTED))
        listOf("DoB", "Gender", "From Date", "To Date", "Duration", "Doctor's Name").forEach { k ->
            f[k]?.let { info.addView(row(k, it)) }
        }
        body.addView(info)
        pg.tables.firstOrNull { t -> t.heads.any { it.startsWith("Complaint") } }?.let { t ->
            val s = section(body, "PRESENT COMPLAINTS")
            t.rows.filter { it.isNotEmpty() }.forEach { r -> s.addView(row(r.getOrElse(0) { "" }, r.drop(1).joinToString(" "))) }
        }
        listOf("Medication" to "MEDICATION", "IllenessName" to "ILLNESS", "Provisional Diagnosis" to "PROVISIONAL DIAGNOSIS").forEach { (h, title) ->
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
            rows.forEach { r ->
                fun g(n: String) = r.getOrElse(i(n)) { "" }
                s.addView(row(g("TreatmentName"), g("Date")))
                val slots = listOf("Morning", "Noon", "Night").filter { g(it).isNotBlank() && g(it) != "N/A" }.joinToString(" ") { it + ": " + g(it) }
                s.addView(tv("${g("FromTime")} – ${g("ToTime")} · ${g("Status")}" + (if (slots.isNotBlank()) " · $slots" else ""), 12.5f, false, MUTED))
                if (g("Remarks").isNotBlank()) s.addView(tv(g("Remarks"), 12.5f, false, MUTED))
            }
        }
        pg.tables.firstOrNull { it.id == "AllPatientsProgressChart" }?.let { t ->
            val rows = t.rows.filter { it.size > 3 }
            if (rows.isNotEmpty()) {
                val s = section(body, "PROGRESS CHART")
                rows.forEach { r ->
                    s.addView(tv(r.getOrElse(1) { "" }, 15f, true).apply { setPadding(0, dp(8), 0, dp(2)) })
                    for (c in 2 until r.size) {
                        val v = r[c]
                        if (v.isNotBlank() && v != "N/A") s.addView(tv("${t.heads.getOrElse(c) { "" }}: $v", 13f, false, MUTED))
                    }
                }
            }
        }
        body.addView(tv("Adding or cancelling treatments is not in this version. Use the hospital site for that.", 12f, false, MUTED)
            .apply { setPadding(0, dp(8), 0, 0) })
    }

    private fun renderDiet(body: LinearLayout) {
        val pg = dietPage ?: return
        pg.tables.firstOrNull { it.id == "AllPatientsProgressChart" }?.let { t ->
            val s = section(body, "PROGRESS CHART")
            t.rows.filter { it.size > 3 }.forEach { r ->
                s.addView(tv("${r.getOrElse(1) { "" }}", 15f, true).apply { setPadding(0, dp(8), 0, dp(2)) })
                for (c in 2 until r.size) {
                    val v = r[c]
                    if (v.isNotBlank() && v != "N/A") s.addView(tv("${t.heads.getOrElse(c) { "" }}: $v", 13f, false, MUTED))
                }
            }
        }
        pg.tables.firstOrNull { t -> t.heads.any { it.startsWith("DietName") } }?.let { t ->
            fun i(n: String) = t.heads.indexOfFirst { it.startsWith(n) }
            val s = section(body, "GIVEN DIET")
            if (t.rows.isEmpty()) s.addView(tv("Nothing given yet.", 14f, false, MUTED))
            t.rows.filter { it.size > 3 }.forEach { r ->
                fun g(n: String) = r.getOrElse(i(n)) { "" }
                s.addView(row(g("DietName"), "${g("Serve Qty")} ${g("Serve UoM")}".trim()))
                s.addView(tv("${g("Date")} ${g("Time")}".trim(), 12.5f, false, MUTED))
            }
        }
        body.addView(tv("Ordering diet is not in this version. Use the hospital site for that.", 12f, false, MUTED)
            .apply { setPadding(0, dp(8), 0, 0) })
    }
}
