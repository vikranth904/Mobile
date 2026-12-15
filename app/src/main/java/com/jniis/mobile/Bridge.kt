package com.jniis.mobile

import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.coroutines.resume

data class Patient(
    val code: String, val room: String, val name: String, val status: String,
    val trt: String, val flags: String, val days: String,
    val from: String, val to: String, val type: String
)

data class Tbl(val id: String, val heads: List<String>, val rows: List<List<String>>)

data class PatientPage(val fields: Map<String, String>, val tables: List<Tbl>)

/**
 * Drives the hospital web app inside a WebView that is covered by the native screens.
 * The app only reads what the signed-in doctor can already see in the browser.
 */
class Bridge(private var web: WebView) {
    var base: String = ""
        set(v) { field = if (v.isEmpty() || v.startsWith("http://") || v.startsWith("https://")) v else "http://" + v }
    private var loadWaiter: CompletableDeferred<Unit>? = null
    private var listReady = false
    private var directDisabled = false
    var stats = ""
    var onStage: (String) -> Unit = {}
    private var t00 = 0L
    private fun stage(s: String) { onStage(s) }
    private fun since() = ((System.currentTimeMillis() - t00) / 100) / 10.0
    var diag = ""
    private var directInfo = ""

    init { setup(web) }

    /** JINIS opens the patient page in a new tab. The hidden view adopts that new tab so the app can keep reading it. */
    private fun setup(w: WebView) {
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.setBlockNetworkImage(true)
        w.settings.setJavaScriptCanOpenWindowsAutomatically(true)
        w.settings.setSupportMultipleWindows(true)
        CookieManager.getInstance().setAcceptCookie(true)
        w.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                loadWaiter?.complete(Unit)
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onJsConfirm(view: WebView, url: String, message: String, result: android.webkit.JsResult): Boolean {
                diag += " confirm[" + message.take(70) + "]"
                result.confirm()
                return true
            }
            override fun onJsAlert(view: WebView, url: String, message: String, result: android.webkit.JsResult): Boolean {
                diag += " alert[" + message.take(70) + "]"
                result.confirm()
                return true
            }
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                val nw = WebView(view.context)
                setup(nw)
                val parent = view.parent as? ViewGroup
                parent?.addView(nw, 0, ViewGroup.LayoutParams(-1, -1))
                web = nw
                (resultMsg.obj as WebView.WebViewTransport).webView = nw
                resultMsg.sendToTarget()
                return true
            }
        }
    }

    suspend fun load(path: String) {
        val d = CompletableDeferred<Unit>()
        loadWaiter = d
        web.loadUrl(if (path.startsWith("http")) path else base + path)
        withTimeoutOrNull(25000) { d.await() }
    }

    private suspend fun rawJs(code: String): String = withTimeoutOrNull(6000) {
        suspendCancellableCoroutine<String> { c ->
            web.evaluateJavascript(
                "JSON.stringify((function(){try{$code}catch(e){return null}})())"
            ) { r -> if (c.isActive) c.resume(r ?: "null") }
        }
    } ?: "null"

    suspend fun jsValue(code: String): Any? {
        val outer = JSONTokener(rawJs(code)).nextValue()
        return if (outer is String) JSONTokener(outer).nextValue() else null
    }

    suspend fun waitFor(cond: String, ms: Long = 20000): Boolean {
        val end = System.currentTimeMillis() + ms
        var lastT = 0L
        while (System.currentTimeMillis() < end) {
            if (jsValue("return !!($cond)") == true) return true
            val now = System.currentTimeMillis()
            if (now - lastT > 1000) {
                lastT = now
                val path = jsValue("return location.pathname") as? String ?: "(no answer)"
                stage("Waiting " + since() + "s, page: " + path)
            }
            delay(150)
        }
        return false
    }

    /** Returns true when a signed-in session already exists. */
    suspend fun hasSession(): Boolean {
        load("/Doctors/TreatmentOrdering")
        delay(300)
        val ok = jsValue("return !document.querySelector('input[type=password]') && !!document.querySelector('#AllPatients')") == true
        listReady = ok
        stage("List page loaded (" + since() + "s total)")
        return ok
    }

    /** Fast sign-in: one direct form request instead of loading three pages. Returns true if the server accepted it. */
    private fun directLogin(user: String, pass: String): Boolean {
        return try {
            val jar = linkedMapOf<String, String>()
            fun grab(c: HttpURLConnection) {
                for ((k, list) in c.headerFields) {
                    if (k != null && k.equals("Set-Cookie", true)) {
                        for (h in list) {
                            val kv = h.substringBefore(';')
                            jar[kv.substringBefore('=').trim()] = kv.substringAfter('=')
                        }
                    }
                }
            }
            val t0 = System.currentTimeMillis()
            val home = URL("$base/")
            val g = home.openConnection() as HttpURLConnection
            g.instanceFollowRedirects = false
            g.connectTimeout = 10000
            g.readTimeout = 15000
            g.responseCode
            grab(g)
            g.disconnect()
            val t1 = System.currentTimeMillis()

            val p = home.openConnection() as HttpURLConnection
            p.instanceFollowRedirects = false
            p.connectTimeout = 10000
            p.readTimeout = 15000
            p.requestMethod = "POST"
            p.doOutput = true
            p.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            if (jar.isNotEmpty()) p.setRequestProperty("Cookie", jar.entries.joinToString("; ") { it.key + "=" + it.value })
            val body = "UserName=" + URLEncoder.encode(user, "UTF-8") + "&Password=" + URLEncoder.encode(pass, "UTF-8")
            p.outputStream.use { it.write(body.toByteArray()) }
            val code = p.responseCode
            grab(p)
            p.disconnect()
            directInfo = "GET " + (t1 - t0) + "ms, POST code " + code + " " + (System.currentTimeMillis() - t1) + "ms"
            if (code in 301..303) {
                val cm = CookieManager.getInstance()
                for ((k, v) in jar) cm.setCookie("$base/", "$k=$v; Path=/")
                cm.flush()
                true
            } else false
        } catch (e: Exception) {
            directInfo = "error " + e.javaClass.simpleName
            false
        }
    }

    suspend fun login(user: String, pass: String): Boolean {
        val tl = System.currentTimeMillis()
        t00 = tl
        stage("Signing in...")
        if (!directDisabled) {
            val got = withContext(Dispatchers.IO) { directLogin(user, pass) }
            val td = System.currentTimeMillis() - tl
            stage("Sign-in request done (" + since() + "s). Loading list page...")
            if (got && hasSession()) {
                stats = "FAST login: [" + directInfo + "] request " + td + "ms, list page " + (System.currentTimeMillis() - tl - td) + "ms"
                return true
            }
            stats = "direct failed [" + directInfo + "] -> slow login. "
            directDisabled = true
        }
        load("/")
        if (!waitFor("document.querySelector('input[type=password]')", 15000)) {
            return hasSession()
        }
        val u = JSONObject.quote(user)
        val p = JSONObject.quote(pass)
        jsValue(
            """
            var pw=document.querySelector('input[type=password]');
            var scope=pw.form||document;
            var us=Array.prototype.slice.call(scope.querySelectorAll('input')).filter(function(i){
              return i.type==='text'||i.type==='email'||i.type==='';
            })[0];
            function setv(el,v){
              var d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');
              d.set.call(el,v);
              el.dispatchEvent(new Event('input',{bubbles:true}));
              el.dispatchEvent(new Event('change',{bubbles:true}));
            }
            if(us){setv(us,$u);} setv(pw,$p);
            var b=scope.querySelector('button[type=submit],input[type=submit],button.btn,input[type=button]');
            if(b){b.click();}else if(pw.form){pw.form.submit();}
            return 'ok';
            """.trimIndent()
        )
        delay(300)
        val ok = waitFor("!document.querySelector('input[type=password]')", 20000)
        return ok
    }

    suspend fun logout() {
        load("/Login/LogOff")
        CookieManager.getInstance().removeAllCookies(null)
    }

    private suspend fun expandTables() {
        jsValue(
            "if(window.jQuery&&jQuery.fn.dataTable){jQuery('table.dataTable').each(function(){try{jQuery(this).DataTable().page.len(-1).draw();}catch(e){}});} return 1;"
        )
        delay(250)
    }

    private suspend fun readTables(): List<Tbl> {
        expandTables()
        val v = jsValue(
            """
            var out=[];
            document.querySelectorAll('table').forEach(function(t){
              var heads=[].map.call(t.querySelectorAll('thead tr:first-child th'),function(h){return h.textContent.replace(/\s+/g,' ').trim();});
              var rows=[].map.call(t.querySelectorAll('tbody tr'),function(r){
                return [].map.call(r.cells,function(c){return c.textContent.replace(/\s+/g,' ').trim();});
              });
              out.push({id:t.id||'',heads:heads,rows:rows});
            });
            return out;
            """.trimIndent()
        ) as? JSONArray ?: return emptyList()
        val list = mutableListOf<Tbl>()
        for (i in 0 until v.length()) {
            val o = v.getJSONObject(i)
            val heads = o.getJSONArray("heads").let { a -> (0 until a.length()).map { a.getString(it) } }
            val rows = o.getJSONArray("rows").let { a ->
                (0 until a.length()).map { r ->
                    val ra = a.getJSONArray(r)
                    (0 until ra.length()).map { ra.getString(it) }
                }
            }
            list.add(Tbl(o.getString("id"), heads, rows))
        }
        return list
    }

    private suspend fun readFields(): Map<String, String> {
        val v = jsValue(
            """
            var m={};
            document.querySelectorAll('label').forEach(function(l){
              var box=l.parentElement; if(!box) return;
              var i=box.querySelector('input[type=text],select');
              if(i && i.value){m[l.textContent.replace(/\s+/g,' ').trim()]=i.value;}
            });
            return m;
            """.trimIndent()
        ) as? JSONObject ?: return emptyMap()
        val out = mutableMapOf<String, String>()
        for (k in v.keys()) out[k] = v.getString(k)
        return out
    }

    // ---- Patient list ----

    suspend fun doctors(): Pair<List<Pair<String, String>>, String> {
        val v = jsValue(
            """
            var s=document.getElementById('doctorsList'); if(!s) return null;
            return {sel:s.value,opts:[].map.call(s.options,function(o){return [o.value,o.text.trim()];})};
            """.trimIndent()
        ) as? JSONObject ?: return Pair(emptyList(), "")
        val a = v.getJSONArray("opts")
        val opts = (0 until a.length()).map { Pair(a.getJSONArray(it).getString(0), a.getJSONArray(it).getString(1)) }
        return Pair(opts, v.optString("sel"))
    }

    suspend fun chooseDoctor(value: String) {
        jsValue(
            "var s=document.getElementById('doctorsList'); s.value=" + JSONObject.quote(value) +
                "; if(window.jQuery){jQuery(s).trigger('change');}else{s.dispatchEvent(new Event('change',{bubbles:true}));} return 1;"
        )
        delay(2500)
    }

    suspend fun openList(): Boolean {
        if (listReady) listReady = false else load("/Doctors/TreatmentOrdering")
        stage("Waiting for patient table (" + since() + "s)")
        return waitFor("document.querySelector('#AllPatients')", 20000)
    }

    suspend fun patients(): List<Patient> {
        stage("Reading patients (" + since() + "s)...")
        val t = readTables().firstOrNull { it.id == "AllPatients" } ?: return emptyList()
        fun idx(n: String) = t.heads.indexOfFirst { it.startsWith(n) }
        val iS = idx("Status"); val iC = idx("Patient Code"); val iR = idx("Room"); val iN = idx("Patient Name")
        val iT = idx("Trt Pending"); val iP = idx("Cons Pending"); val iD = idx("Days")
        val iF = idx("FDate"); val iTo = idx("TDate"); val iTy = idx("Type")
        fun g(r: List<String>, i: Int) = if (i in r.indices) r[i] else ""
        return t.rows.filter { it.size > 5 }.map {
            Patient(g(it, iC), g(it, iR), g(it, iN), g(it, iS), g(it, iT), g(it, iP), g(it, iD), g(it, iF), g(it, iTo), g(it, iTy))
        }
    }

    // ---- Patient pages ----

    suspend fun openPatient(code: String): PatientPage? {
        diag = ""
        t00 = System.currentTimeMillis()
        if (jsValue("return location.pathname.toLowerCase().replace(/\\/+$/,'')==='/doctors/treatmentordering' && !!document.querySelector('#AllPatients tbody tr a')") != true) {
            diag += " (reloaded list)"
            if (!openList()) { diag += " list not loaded"; return null }
        }
        expandTables()
        val q = JSONObject.quote(code)
        val clicked = jsValue(
            """
            window.open=function(u){location.assign(u);return window;};
            var rows=document.querySelectorAll('#AllPatients tbody tr');
            for(var i=0;i<rows.length;i++){
              var a=rows[i].querySelector('a');
              if(a && a.textContent.trim()===$q){a.click();return true;}
            }
            return false;
            """.trimIndent()
        )
        if (clicked != true) { diag += " link not found"; return null }
        stage("Opening patient (" + since() + "s)...")
        if (!waitFor("location.href.indexOf('PatientDetails')>-1 && document.querySelector('table')", 25000)) {
            diag += " stayed on " + jsValue("return location.pathname")
            return null
        }
        stage("Patient page loaded (" + since() + "s). Reading...")
        waitFor("document.querySelector('#patient_trt_list_table tbody tr')", 6000)
        return PatientPage(readFields(), readTables())
    }

    suspend fun openDiet(): PatientPage? {
        val ok = jsValue(
            """
            var u=new URL(location.href); u.pathname='/Doctors/DietOrderingDetails'; return u.href;
            """.trimIndent()
        ) as? String ?: return null
        load(ok)
        if (!waitFor("document.querySelector('#AllPatientsProgressChart')", 25000)) return null
        waitFor("document.querySelector('#AllPatientsProgressChart tbody tr')", 6000)
        return PatientPage(readFields(), readTables())
    }

    suspend fun backToTreatment(): PatientPage? {
        val ok = jsValue(
            "var u=new URL(location.href); u.pathname='/Doctors/TreatementOrderingPatientDetails'; return u.href;"
        ) as? String ?: return null
        load(ok)
        if (!waitFor("document.querySelector('#patient_trt_list_table')", 25000)) return null
        delay(1200)
        return PatientPage(readFields(), readTables())
    }
}
