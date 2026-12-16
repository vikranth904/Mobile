package com.jniis.mobile

import android.graphics.Bitmap
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.security.MessageDigest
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
 * It reads what the signed-in doctor can see, and saves a treatment only after the doctor confirms it on a review screen.
 */
class Bridge(private var web: WebView, private val cacheDir: File? = null) {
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

    /** The hidden browser view (it may have been replaced when JINIS opened a new tab). */
    fun view(): WebView = web

    /** Puts the hidden browser back into its read-only helper mode. */
    fun restore() = setup(web)

    /** JINIS opens the patient page in a new tab. The hidden view adopts that new tab so the app can keep reading it. */
    private fun setup(w: WebView) {
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.setBlockNetworkImage(true)
        w.settings.setJavaScriptCanOpenWindowsAutomatically(true)
        w.settings.setSupportMultipleWindows(true)
        CookieManager.getInstance().setAcceptCookie(true)
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                return try { if (request != null) intercept(request) else null } catch (e: Exception) { null }
            }
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) { navStarted = true }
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

    @Volatile private var navStarted = false

    private val blockExt = listOf(".png", ".jpg", ".jpeg", ".gif", ".svg", ".ico", ".webp", ".bmp",
        ".woff", ".woff2", ".ttf", ".eot", ".otf", ".css", ".mp4", ".mp3")

    /** The hidden page needs no pictures, fonts or styling; script files are kept on disk so they are not downloaded again. */
    private fun intercept(req: WebResourceRequest): WebResourceResponse? {
        if (!req.method.equals("GET", true)) return null
        val path = req.url.path?.lowercase() ?: return null
        if (blockExt.any { path.endsWith(it) }) {
            val mime = if (path.endsWith(".css")) "text/css" else "text/plain"
            return WebResourceResponse(mime, "utf-8", ByteArrayInputStream(ByteArray(0)))
        }
        if (path.endsWith(".js") && cacheDir != null) return cachedScript(req.url.toString())
        return null
    }

    private fun cachedScript(u: String): WebResourceResponse? {
        val dir = File(cacheDir, "js").apply { mkdirs() }
        val key = MessageDigest.getInstance("MD5").digest(u.toByteArray()).joinToString("") { "%02x".format(it) }
        val f = File(dir, "$key.js")
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < 12L * 3600 * 1000)
            return WebResourceResponse("application/javascript", "utf-8", f.inputStream())
        val c = URL(u).openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 10000; c.readTimeout = 20000
            CookieManager.getInstance().getCookie(u)?.let { c.setRequestProperty("Cookie", it) }
            val type = c.contentType?.lowercase() ?: ""
            if (c.responseCode != 200 || !(type.contains("javascript") || type.contains("ecmascript"))) return null
            val bytes = c.inputStream.use { it.readBytes() }
            val tmp = File(dir, "$key.tmp"); tmp.writeBytes(bytes); tmp.renameTo(f)
            return WebResourceResponse("application/javascript", "utf-8", ByteArrayInputStream(bytes))
        } finally { c.disconnect() }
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
                "JSON.stringify((function(){try{$code}catch(e){return 'ERR:'+(e&&e.message)}})())"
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

    /**
     * Loads the patient list and returns as soon as its rows are on screen, without waiting for the
     * rest of the page (fonts, trackers...) to finish. Returns "list", "login" or "fail".
     */
    private suspend fun fetchList(): String {
        navStarted = false
        web.loadUrl(base + "/Doctors/TreatmentOrdering?r=" + System.currentTimeMillis())
        val t0 = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < 25000) {
            if (navStarted) {
                val st = jsValue(
                    """
                    if(document.querySelector('input[type=password]')) return 'login';
                    var t=document.querySelector('#AllPatients'); if(!t) return '';
                    var e=t.querySelector('tbody td.dataTables_empty');
                    if(t.querySelector('tbody tr') && !e) return 'list';
                    if(e) return 'empty'; return '';
                    """.trimIndent()
                ) as? String
                if (st == "list" || (st == "empty" && System.currentTimeMillis() - t0 > 3500)) return "list"
                if (st == "login") return "login"
            }
            delay(120)
        }
        return "fail"
    }

    /** Returns true when a signed-in session already exists. */
    suspend fun hasSession(): Boolean {
        t00 = System.currentTimeMillis()
        val ok = fetchList() == "list"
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
        if (listReady) { listReady = false; return waitFor("document.querySelector('#AllPatients')", 20000) }
        stage("Loading patient list...")
        return fetchList() == "list"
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

    private data class Act(val kind: String, val n: Int, val href: String = "", val score: Int = 0)

    private fun score(href: String, oc: String, txt: String, name: String): Int {
        val s = (href + " " + oc).lowercase()
        if (s.contains("treatementordering") || s.contains("treatmentorderingpatient")) return 100
        if (Regex("admission|mrd|casesheet|visit|discharge|psy|dietordering|bulk|logoff").containsMatchIn(s)) return -1
        var sc = 10
        if (href.startsWith("http") && !href.endsWith("#")) sc += 5
        if (name.isNotBlank() && txt.equals(name, true)) sc += 20
        return sc
    }

    private suspend fun waitTreatmentPage(ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        var leftAt = 0L
        while (System.currentTimeMillis() < end) {
            val p = ((jsValue("return location.pathname") as? String) ?: "").lowercase()
            if (p.contains("treatementorderingpatientdetails")) return true
            val onList = p.trimEnd('/') == "/doctors/treatmentordering"
            if (!onList && p.isNotEmpty() && p != "blank") {
                if (leftAt == 0L) leftAt = System.currentTimeMillis()
                else if (System.currentTimeMillis() - leftAt > 2500) { diag += " landed on $p;"; return false }
            } else leftAt = 0L
            delay(150)
        }
        diag += " no navigation;"
        return false
    }

    suspend fun openPatient(code: String, name: String = ""): PatientPage? {
        diag = ""
        t00 = System.currentTimeMillis()
        if (jsValue("return location.pathname.toLowerCase().replace(/\\/+$/,'')==='/doctors/treatmentordering' && !!document.querySelector('#AllPatients tbody tr a')") != true) {
            diag += " (reloaded list)"
            if (!openList()) { diag += " list not loaded"; return null }
        }
        val q = JSONObject.quote(code)
        val findJs = """
            var code=$q;
            var rows=document.querySelectorAll('#AllPatients tbody tr');
            for(var r=0;r<rows.length;r++){
              var cells=rows[r].cells, hit=false;
              for(var c=0;c<cells.length;c++){ if(cells[c].textContent.replace(/\s+/g,' ').trim()===code){hit=true;break;} }
              if(!hit) continue;
              var els=rows[r].querySelectorAll('a,button,[onclick]'), out=[];
              for(var i=0;i<els.length;i++){
                var e=els[i];
                out.push({i:i,href:(e.tagName==='A'?e.href:''),txt:e.textContent.replace(/\s+/g,' ').trim().slice(0,40),oc:(e.getAttribute('onclick')||'').slice(0,120)});
              }
              return out;
            }
            return null;
        """.trimIndent()
        var found = jsValue(findJs) as? JSONArray
        if (found == null) { expandTables(); found = jsValue(findJs) as? JSONArray }
        if (found == null) { diag += " row not found"; return null }

        // Build the list of things to tap, most likely first.
        val nameIdx = (jsValue(
            """
            var code=$q, nm=${JSONObject.quote(name)}.replace(/\s+/g,' ').toLowerCase();
            var rows=document.querySelectorAll('#AllPatients tbody tr');
            for(var r=0;r<rows.length;r++){
              var hit=false;
              for(var c=0;c<rows[r].cells.length;c++){ if(rows[r].cells[c].textContent.replace(/\s+/g,' ').trim()===code){hit=true;break;} }
              if(!hit) continue;
              for(var c=0;c<rows[r].cells.length;c++){ if(nm && rows[r].cells[c].textContent.replace(/\s+/g,' ').toLowerCase().indexOf(nm)>-1) return c; }
            }
            return -1;
            """.trimIndent()
        ) as? Number)?.toInt() ?: -1
        val nCells = (jsValue("var rows=document.querySelectorAll('#AllPatients tbody tr'); return rows.length? rows[0].cells.length : 0") as? Number)?.toInt() ?: 0

        val acts = mutableListOf<Act>()
        // The site's own "Treatment Ordering" action button (found from its click handler).
        acts.add(Act("sel", 0, ".treatment_ordering_btn"))
        if (nameIdx >= 0) { acts.add(Act("cell", nameIdx)); acts.add(Act("inner", nameIdx)) }
        val anchors = mutableListOf<Act>()
        for (k in 0 until found.length()) {
            val o = found.getJSONObject(k)
            val sc = score(o.optString("href"), o.optString("oc"), o.optString("txt"), name)
            diag += " [" + o.optString("txt").take(14) + "->" + o.optString("href").substringAfter("8017").take(48) + "]"
            if (sc >= 0) anchors.add(Act("el", o.getInt("i"), o.optString("href"), sc))
        }
        anchors.sortByDescending { it.score }
        acts.addAll(anchors)
        acts.add(Act("row", 0))
        for (c in 0 until nCells) if (c != nameIdx) { acts.add(Act("cell", c)); acts.add(Act("inner", c)) }

        val hooks = """
            var J=window.__jn=window.__jn||{xhr:[],open:[]};
            if(!window.__jnHooked){
              window.__jnHooked=true;
              var xo=XMLHttpRequest.prototype.open;
              XMLHttpRequest.prototype.open=function(m,u){ try{J.xhr.push(m+' '+String(u).slice(0,90));}catch(e){} return xo.apply(this,arguments); };
              var go=function(u){ try{J.open.push(String(u).slice(0,120));}catch(e){} location.assign(u); };
              var stub={closed:false,focus:function(){},close:function(){},document:{write:function(){},writeln:function(){},open:function(){},close:function(){}}};
              Object.defineProperty(stub,'location',{
                get:function(){ return {assign:go,replace:go,reload:function(){},toString:function(){return '';},set href(u){go(u);}}; },
                set:function(u){go(u);}
              });
              window.open=function(u){ if(u&&String(u).length>1){go(u);} return stub; };
            }
            return 1;
        """.trimIndent()

        var tries = 0
        var dumped = false
        for (a in acts) {
            if (tries >= 7) break
            tries++
            // Only reload the list if the hidden page left it.
            if (jsValue("return location.pathname.toLowerCase().replace(/\\/+$/,'')==='/doctors/treatmentordering' && !!document.querySelector('#AllPatients tbody tr a')") != true) {
                diag += " reload;"
                if (!openList()) { diag += " list not loaded"; return null }
            }
            stage("Opening patient (" + since() + "s)...")
            val direct = a.kind == "el" && a.href.startsWith("http") && !a.href.endsWith("#") && !a.href.endsWith("#!")
            if (direct) {
                navStarted = false
                web.loadUrl(a.href)
            } else {
                jsValue(hooks)
                val js = """
                    var code=$q, rows=document.querySelectorAll('#AllPatients tbody tr'), row=null;
                    for(var r=0;r<rows.length&&!row;r++){
                      for(var c=0;c<rows[r].cells.length;c++){ if(rows[r].cells[c].textContent.replace(/\s+/g,' ').trim()===code){row=rows[r];break;} }
                    }
                    if(!row) return 'norow';
                    function fire(el){
                      ['pointerdown','mousedown','touchstart','mouseup','pointerup','touchend','click'].forEach(function(t){
                        try{ var ev=(t.indexOf('touch')===0)?new Event(t,{bubbles:true,cancelable:true}):new MouseEvent(t,{bubbles:true,cancelable:true,view:window}); el.dispatchEvent(ev);}catch(e){}
                      });
                    }
                    var kind='${a.kind}', n=${a.n};
                    var report='';
                    if(!${dumped}){
                      try{
                        var $=window.jQuery;
                        if(!$){report='nojq';} else {
                          var targets=[row.cells[${if (nameIdx >= 0) nameIdx else 0}], row, row.parentNode, row.parentNode.parentNode, document];
                          var els=row.querySelectorAll('a,button,[onclick]'); for(var i=0;i<els.length;i++) targets.push(els[i]);
                          targets.forEach(function(t,ti){
                            if(!t) return;
                            var ev=$._data(t,'events'); if(!ev||!ev.click) return;
                            ev.click.forEach(function(h){
                              if(h.selector && !(row.querySelector(h.selector)||row.matches(h.selector))) return;
                              report+='#'+ti+'('+(h.selector||'-')+'):'+String(h.handler).replace(/\s+/g,' ').slice(0,260)+' ';
                            });
                          });
                        }
                      }catch(e){report='err '+e;}
                    }
                    if(kind==='sel'){ var sb=row.querySelector('${a.href}'); if(sb) fire(sb); }
                    else if(kind==='row'){ fire(row); }
                    else if(kind==='cell'){ if(row.cells[n]) fire(row.cells[n]); }
                    else if(kind==='inner'){ var t=row.cells[n]&&(row.cells[n].querySelector('a,span,div,b,font,label')||row.cells[n]); if(t) fire(t); }
                    else { var els2=row.querySelectorAll('a,button,[onclick]'); if(els2[n]) fire(els2[n]); }
                    return report||'ok';
                """.trimIndent()
                val rep = jsValue(js) as? String
                if (rep == null || rep == "norow") { diag += " norow;"; continue }
                if (!dumped) { dumped = true; if (rep != "ok") diag += " H:" + rep.take(1500) }
            }
            diag += " ${a.kind}${a.n}"
            val okLand = waitTreatmentPage(if (direct) 20000 else if (a.kind == "sel") 15000 else 6000)
            val info = jsValue("return window.__jn ? {x:window.__jn.xhr.slice(-4),o:window.__jn.open.slice(-2)} : null") as? JSONObject
            if (info != null && (info.optJSONArray("x")?.length() ?: 0) + (info.optJSONArray("o")?.length() ?: 0) > 0) diag += " net:" + info.toString().take(400)
            if (!okLand) continue
            stage("Patient page loaded (" + since() + "s). Reading...")
            waitFor("document.querySelector('table')", 15000)
            waitFor("document.querySelector('#patient_trt_list_table tbody tr')", 6000)
            return PatientPage(readFields(), readTables())
        }
        return null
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

    // ---- Add treatment (non-slot) ----

    data class Opt(val value: String, val text: String)
    data class Staged(val ok: Boolean, val lines: List<String>, val message: String = "")

    /** Treatments the doctor can pick in the site's "Non Slot Treatments" list. */
    suspend fun nonSlotTreatments(): List<Opt> {
        waitFor("document.querySelector('#treatmentList')", 10000)
        val v = jsValue(
            """
            var s=document.getElementById('treatmentList'); if(!s) return null;
            return [].map.call(s.options,function(o){return [o.value,o.text.replace(/\s+/g,' ').trim()];})
              .filter(function(a){return a[0]!=='' && a[1].indexOf('--')!==0;});
            """.trimIndent()
        ) as? JSONArray ?: return emptyList()
        return (0 until v.length()).map { Opt(v.getJSONArray(it).getString(0), v.getJSONArray(it).getString(1)) }
    }

    /**
     * Fills the site's own booking form on a freshly loaded patient page and reads the staged row back.
     * Nothing is saved here.
     */
    suspend fun stageTreatment(date: String, value: String, text: String, morning: Boolean, noon: Boolean, night: Boolean, note: String): Staged {
        val d = JSONObject.quote(date); val v = JSONObject.quote(value); val n = JSONObject.quote(note)
        val set = jsValue(
            """
            var log=[];
            var d=document.getElementById('order_date'); if(!d) return 'ERR: order date box missing';
            try{
              var parts=$d.split('/'); var dt=new Date(+parts[2],+parts[1]-1,+parts[0]);
              if(window.jQuery && jQuery.fn.datepicker){ try{ jQuery(d).datepicker('setDate',dt); }catch(e1){ log.push('picker '+e1.message); } }
              if(!d.value){ d.value=$d; }
              if(window.jQuery){ jQuery(d).trigger('input').trigger('change'); }
            }catch(e){ log.push('date '+e.message); }
            var s=document.getElementById('treatmentList'); if(!s) return 'ERR: treatment list missing';
            try{
              s.value=$v;
              if(window.jQuery){ jQuery(s).trigger('change'); } else { s.dispatchEvent(new Event('change',{bubbles:true})); }
            }catch(e){ return 'ERR: treatment select '+e.message+' @ '+String(e.stack).replace(/\\s+/g,' ').slice(0,250); }
            return 'ok'+(log.length?' ('+log.join('; ')+')':'');
            """.trimIndent()
        ) as? String ?: "ERR: no answer from the page"
        if (!set.startsWith("ok")) {
            // The site's own handler threw. It may still have added the row; if not, use the dropdown like a person would.
            var rowsNow = waitFor("document.querySelectorAll('.tbody_treatmentLists tr').length>0", 2500)
            if (!rowsNow) {
                siteConfirmModal()?.let { return Staged(false, emptyList(), "JINIS says: $it\n\nNothing was added.") }
                val ui = uiPickTreatment(text)
                rowsNow = waitFor("document.querySelectorAll('.tbody_treatmentLists tr').length>0", 8000)
                if (!rowsNow) siteConfirmModal()?.let { return Staged(false, emptyList(), "JINIS says: $it\n\nNothing was added.") }
                if (!rowsNow) return Staged(false, emptyList(),
                    "The treatment form could not be filled ($set; dropdown: $ui).\n\n" + diag() + "\n\nHandler: " + handlerInfo())
            }
        }
        val added = waitFor("document.querySelectorAll('.tbody_treatmentLists tr').length>0", 8000)
        if (!added) {
            siteConfirmModal()?.let { return Staged(false, emptyList(), "JINIS says: $it\n\nNothing was added.") }
            val dup = jsValue("return /Already exists/i.test(document.body.innerText)") == true
            if (dup) jsValue("var b=document.querySelector('.ConfirmCheckNoTreatmentsAdd_btn'); if(b){b.click();} return 1;")
            return Staged(false, emptyList(),
                if (dup) "The site says this treatment already exists for that date. Nothing was added."
                else "The site did not add the treatment to its list. Nothing was saved.")
        }
        val m = morning.toString(); val nn = noon.toString(); val g = night.toString()
        val rows = jsValue(
            """
            var row=document.querySelector('.tbody_treatmentLists tr'); if(!row) return null;
            var heads=[].map.call(document.querySelectorAll('.treatmentslotList_table thead th'),function(h){return h.textContent.replace(/\s+/g,' ').trim();});
            function want(h){ if(h==='Morning')return $m; if(h==='Noon')return $nn; if(h==='Night')return $g; return null; }
            [].forEach.call(row.cells,function(c,i){
              var h=heads[i]||''; var w=want(h);
              var cb=c.querySelector('input[type=checkbox]');
              if(cb && w!==null && cb.checked!==w){ cb.click(); }
              if(h.indexOf('Spl')===0){
                var t=c.querySelector('input,textarea');
                if(t){ t.value=$n; if(window.jQuery){jQuery(t).trigger('input').trigger('change');} }
              }
            });
            return [].map.call(row.cells,function(c,i){
              var h=heads[i]||''; if(h==='SNo'||h==='Action') return null;
              var cb=c.querySelector('input[type=checkbox]');
              var f=c.querySelector('input:not([type=checkbox]),textarea,select');
              var val=cb?(cb.checked?'Yes':'No'):(f?f.value:c.textContent.replace(/\s+/g,' ').trim());
              return h+': '+val;
            }).filter(function(x){return x;});
            """.trimIndent()
        ) as? JSONArray ?: return Staged(false, emptyList(), "Could not read the staged treatment back.")
        val lines = (0 until rows.length()).map { rows.getString(it) }
        return Staged(true, lines)
    }

    // ---- Add diet ----

    suspend fun dietTimes(): List<Opt> {
        val v = jsValue(
            """
            return [].map.call(document.querySelectorAll('input[name=DietTime]'),function(i){
              var l=i.parentElement&&i.parentElement.querySelector('label');
              return [i.value,(l?l.textContent:i.value).trim()];
            });
            """.trimIndent()
        ) as? JSONArray ?: return emptyList()
        return (0 until v.length()).map { Opt(v.getJSONArray(it).getString(0), v.getJSONArray(it).getString(1)) }
    }

    suspend fun dietCategories(): List<Opt> {
        val v = jsValue(
            "var s=document.getElementById('DietCategoryList'); if(!s) return null; return [].map.call(s.options,function(o){return [o.value,o.text.trim()];}).filter(function(a){return a[1]!=='' && a[1].indexOf('--')!==0;});"
        ) as? JSONArray ?: return emptyList()
        return (0 until v.length()).map { Opt(v.getJSONArray(it).getString(0), v.getJSONArray(it).getString(1)) }
    }

    private suspend fun chooseDietCategory(cat: String) {
        val same = jsValue("var s=document.getElementById('DietCategoryList'); return !!s && s.value===" + JSONObject.quote(cat)) == true
        if (!same) {
            jsValue(
                "var s=document.getElementById('DietCategoryList'); if(!s) return 0; s.value=" + JSONObject.quote(cat) +
                    "; if(window.jQuery){jQuery(s).trigger('change');}else{s.dispatchEvent(new Event('change',{bubbles:true}));} return 1;"
            )
            delay(1500)
        }
        // Wait until the item rows are on the page and have stopped changing.
        var last = -1; var stable = 0
        val end = System.currentTimeMillis() + 30000
        while (System.currentTimeMillis() < end && stable < 2) {
            val n = (jsValue("return document.querySelectorAll('#AllPatients_two tbody tr').length") as? Number)?.toInt() ?: 0
            if (n > 0 && n == last) stable++ else stable = 0
            last = n
            delay(400)
        }
        expandTables()
    }

    /** Diet items (code to name) listed by the site for a category. */
    suspend fun dietItems(cat: String): List<Opt> {
        chooseDietCategory(cat)
        val v = jsValue(
            "return [].map.call(document.querySelectorAll('#AllPatients_two tbody tr'),function(r){return [r.cells[0]?r.cells[0].textContent.trim():'',r.cells[1]?r.cells[1].textContent.trim():''];}).filter(function(a){return a[0]!=='' && a[1]!=='';});"
        ) as? JSONArray ?: return emptyList()
        return (0 until v.length()).map { Opt(v.getJSONArray(it).getString(0), v.getJSONArray(it).getString(1)) }
    }

    /** Reads the diet items currently on the page, waiting for the slow site to fill the list. */
    suspend fun readDietItems(): List<Opt> {
        waitFor("document.querySelectorAll('#AllPatients_two tbody tr').length>0", 30000)
        delay(800)
        expandTables()
        val v = jsValue(
            "return [].map.call(document.querySelectorAll('#AllPatients_two tbody tr'),function(r){return [r.cells[0]?r.cells[0].textContent.trim():'',r.cells[1]?r.cells[1].textContent.trim():''];}).filter(function(a){return a[0]!=='' && a[1]!=='';});"
        ) as? JSONArray ?: return emptyList()
        return (0 until v.length()).map { Opt(v.getJSONArray(it).getString(0), v.getJSONArray(it).getString(1)) }
    }

    suspend fun onTreatmentForm(): Boolean =
        jsValue("return !!document.getElementById('order_date') && !!document.getElementById('treatmentList')") == true

    /** One line describing what the hidden page holds, shown in error boxes so a failure can be diagnosed. */
    suspend fun diag(): String = (jsValue(
        """
        function n(q){return document.querySelectorAll(q).length;}
        var tl=document.getElementById('treatmentList');
        var mods=[].filter.call(document.querySelectorAll('.modal'),function(m){return getComputedStyle(m).display!=='none'&&m.offsetHeight>0;}).length;
        return location.pathname+' | treatment options: '+(tl?tl.options.length:'none')+' | order_date: '+n('#order_date')+
          ' | diet category box: '+n('#DietCategoryList')+' | diet rows: '+n('#AllPatients_two tbody tr')+' | open boxes: '+mods+
          ' | page text: '+document.body.innerText.replace(/\s+/g,' ').slice(0,200);
        """.trimIndent()
    ) as? String) ?: "(page did not answer)"

    /** Fills the site's diet order form for one item and reads what the site staged. Nothing is saved here. */
    suspend fun stageDiet(date: String, time: String, cat: String, code: String): Staged {
        chooseDietCategory(cat)
        val d = JSONObject.quote(date); val t = JSONObject.quote(time); val c = JSONObject.quote(code)
        val set = jsValue(
            """
            var d=document.querySelector('.diet_orderDate'); if(!d) return 'noform';
            d.value=$d;
            if(window.jQuery){jQuery(d).trigger('input').trigger('change').trigger('blur');}
            var r=document.querySelector('input[name=DietTime][value='+$t+']'); if(!r) return 'notime';
            r.click();
            var rows=document.querySelectorAll('#AllPatients_two tbody tr');
            for(var i=0;i<rows.length;i++){
              if(rows[i].cells[0] && rows[i].cells[0].textContent.trim()===$c){
                var b=rows[i].querySelector('.diet_order_modal_table_add_btn'); if(!b) return 'noadd';
                b.click(); return 'ok';
              }
            }
            return 'noitem';
            """.trimIndent()
        )
        if (set != "ok") return Staged(false, emptyList(), "The diet form did not accept that item ($set). Nothing was saved.")
        delay(1500)
        val out = jsValue(
            """
            var ms=[].filter.call(document.querySelectorAll('.modal'),function(m){return getComputedStyle(m).display!=='none' && m.offsetHeight>0;});
            if(ms.length){ return {modal:ms[0].innerText.replace(/\s+/g,' ').trim().slice(0,600)}; }
            var save=document.querySelector('.added_deit_Save_btn'); if(!save) return {none:1};
            var known=['AllPatientsProgressChart','AllPatients','AllPatients_two'];
            var n=save.parentElement, tbl=null;
            while(n && !tbl){
              var ts=[].filter.call(n.querySelectorAll('table'),function(t){return known.indexOf(t.id)<0 && !/signature/.test(t.className);});
              if(ts.length){tbl=ts[0];} else {n=n.parentElement;}
            }
            if(!tbl) return {none:1};
            var heads=[].map.call(tbl.querySelectorAll('thead th'),function(h){return h.textContent.replace(/\s+/g,' ').trim();});
            var lines=[].map.call(tbl.querySelectorAll('tbody tr'),function(r){
              return [].map.call(r.cells,function(c,i){
                var h=heads[i]||''; if(h==='SNo'||h==='Action'||h==='Sl.No'||h==='SlNo') return null;
                var cb=c.querySelector('input[type=checkbox]');
                var f=c.querySelector('input:not([type=checkbox]),textarea,select');
                var val=cb?(cb.checked?'Yes':'No'):(f?f.value:c.textContent.replace(/\s+/g,' ').trim());
                return (h?h+': ':'')+val;
              }).filter(function(x){return x;}).join(' | ');
            });
            return {lines:lines};
            """.trimIndent()
        ) as? JSONObject ?: return Staged(false, emptyList(), "Could not read the staged diet back.")
        if (out.has("modal")) {
            return Staged(false, emptyList(),
                "The hospital site opened a details box that this app cannot fill yet:\n\n" + out.getString("modal") +
                    "\n\nPlease finish this diet order on the hospital site, and send this message to your developer.")
        }
        val arr = out.optJSONArray("lines") ?: return Staged(false, emptyList(), "The site did not show the staged diet. Nothing was saved.")
        val lines = (0 until arr.length()).map { arr.getString(it) }.filter { it.isNotBlank() }
        if (lines.isEmpty()) return Staged(false, emptyList(), "The site did not show the staged diet. Nothing was saved.")
        return Staged(true, lines)
    }

    suspend fun saveDiet(): Boolean {
        if (jsValue("var b=document.querySelector('.added_deit_Save_btn'); if(!b) return false; b.click(); return true") != true) return false
        delay(600)
        waitFor(
            "(function(){var ms=[].filter.call(document.querySelectorAll('.modal'),function(m){return /Are you sure/i.test(m.textContent)&&getComputedStyle(m).display!=='none'&&m.offsetHeight>0;});" +
                "if(!ms.length)return false;var b=ms[0].querySelector('a.c-btn.-primary,.c-btn.-primary,.btn-primary,.btn-success');if(!b)return false;b.click();return true;})()",
            6000
        )
        delay(1500)
        return true
    }

    private suspend fun uiPickTreatment(text: String): String {
        val t = JSONObject.quote(text)
        val open = jsValue(
            """
            var s=document.getElementById('treatmentList');
            var c=s&&s.nextElementSibling&&s.nextElementSibling.querySelector('.select2-selection');
            if(!c) return 'no dropdown';
            ['mousedown','mouseup','click'].forEach(function(n){c.dispatchEvent(new MouseEvent(n,{bubbles:true,cancelable:true,view:window}));});
            return 'opened';
            """.trimIndent()
        )
        delay(600)
        val pick = jsValue(
            """
            var want=$t.replace(/\s+/g,' ').trim().toLowerCase();
            var items=[].slice.call(document.querySelectorAll('.select2-results__option'));
            var it=items.filter(function(i){return i.textContent.replace(/\s+/g,' ').trim().toLowerCase()===want;})[0];
            if(!it) return 'item not found among '+items.length;
            ['mouseenter','mouseover','mousedown','mouseup','click'].forEach(function(n){it.dispatchEvent(new MouseEvent(n,{bubbles:true,cancelable:true,view:window}));});
            return 'picked';
            """.trimIndent()
        )
        return "$open/$pick"
    }

    /** If JINIS popped its "already ordered for that date" confirmation, returns its text and closes it with No. */
    private suspend fun siteConfirmModal(): String? = jsValue(
        """
        var m=document.getElementById('CheckAndConfirmTreatmentsAddModal'); if(!m) return null;
        var vis=m.classList.contains('show')||m.classList.contains('in')||(getComputedStyle(m).display!=='none'&&m.offsetHeight>0);
        if(!vis) return null;
        var txt=m.innerText.replace(/\s+/g,' ').trim().slice(0,300);
        var b=m.querySelector('.ConfirmCheckNoTreatmentsAdd_btn'); if(b){ b.click(); }
        return txt||'this treatment is already ordered for that date';
        """.trimIndent()
    ) as? String

    private suspend fun handlerInfo(): String = (jsValue(
        """
        var s=document.getElementById('treatmentList');
        var ev=(window.jQuery&&jQuery._data)?jQuery._data(s,'events'):null; var out=[];
        if(ev){ Object.keys(ev).forEach(function(k){ ev[k].forEach(function(h){ out.push(k+': '+String(h.handler).replace(/\s+/g,' ').slice(0,500)); }); }); }
        return out.join(' || ')||'none bound directly';
        """.trimIndent()
    ) as? String) ?: "unknown"

    // ---- Slot treatments: read-only preview of what the site shows ----

    suspend fun slotTreatments(): List<Opt> {
        waitFor("document.querySelector('#treatmentListtwo')", 10000)
        val v = jsValue(
            "var s=document.getElementById('treatmentListtwo'); if(!s) return null; return [].map.call(s.options,function(o){return [o.value,o.text.replace(/\\s+/g,' ').trim()];}).filter(function(a){return a[0]!=='' && a[1].indexOf('--')!==0;});"
        ) as? JSONArray ?: return emptyList()
        return (0 until v.length()).map { Opt(v.getJSONArray(it).getString(0), v.getJSONArray(it).getString(1)) }
    }

    data class SlotProbe(val text: String, val html: String, val modal: String)

    /** Picks a slot treatment and date on the site so it shows its slot list. Reads only, never books. */
    suspend fun probeSlots(date: String, value: String): SlotProbe? {
        val d = JSONObject.quote(date); val v = JSONObject.quote(value)
        val set = jsValue(
            """
            var d=document.getElementById('order_date'); if(!d) return 'ERR: order date box missing';
            try{ d.value=$d; if(window.jQuery){ jQuery(d).trigger('input').trigger('change'); } }catch(e){}
            var s=document.getElementById('treatmentListtwo'); if(!s) return 'ERR: slot list missing';
            s.value=$v;
            if(window.jQuery){ jQuery(s).trigger('change'); } else { s.dispatchEvent(new Event('change',{bubbles:true})); }
            return 'ok';
            """.trimIndent()
        ) as? String
        if (set != "ok") return SlotProbe("", "", "Could not select the slot treatment ($set)")
        waitFor("(document.querySelector('.treatmentslots_pv_section')||{innerHTML:''}).innerHTML.length>20", 15000)
        delay(800)
        val o = jsValue(
            """
            var sec=document.querySelector('.treatmentslots_pv_section');
            var ms=[].filter.call(document.querySelectorAll('.modal'),function(m){return getComputedStyle(m).display!=='none'&&m.offsetHeight>0;});
            return {text:sec?sec.innerText.replace(/\s+/g,' ').trim().slice(0,1500):'', html:sec?sec.innerHTML.replace(/\s+/g,' ').slice(0,3500):'',
                    modal:ms.length?ms[0].innerText.replace(/\s+/g,' ').trim().slice(0,800):''};
            """.trimIndent()
        ) as? JSONObject ?: return null
        return SlotProbe(o.optString("text"), o.optString("html"), o.optString("modal"))
    }

    /** Presses Save on the site and answers its own "Are you sure" box. Call only after the doctor confirmed. */
    suspend fun saveStaged(): Boolean {
        if (jsValue("var b=document.querySelector('.total_nonSlotsItem_Save_btn'); if(!b) return false; b.click(); return true") != true) return false
        delay(600)
        waitFor(
            "(function(){var ms=[].filter.call(document.querySelectorAll('.modal'),function(m){return /Are you sure want to Save/i.test(m.textContent)&&getComputedStyle(m).display!=='none';});" +
                "if(!ms.length)return false;var b=ms[0].querySelector('a.c-btn.-primary,.c-btn.-primary,.btn-primary');if(!b)return false;b.click();return true;})()",
            6000
        )
        delay(1500)
        return true
    }
}
