package dev.droidpilot.browser

import android.content.Intent
import dev.droidpilot.DroidPilotApp
import dev.droidpilot.agent.ToolException
import dev.droidpilot.agent.ToolHandler
import dev.droidpilot.agent.ToolResult
import dev.droidpilot.agent.bool
import dev.droidpilot.agent.int
import dev.droidpilot.agent.long
import dev.droidpilot.agent.reqStr
import dev.droidpilot.agent.str
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

class BrowserTools(private val app: DroidPilotApp) {
    private val engine get() = app.browser
    private fun q(s: String): String = JSONObject.quote(s)

    val handlers: Map<String, ToolHandler> = buildMap<String, ToolHandler> {
        put("browser_open", ::open)
        put("browser_navigate", ::navigate)
        put("browser_go_back", { _: JSONObject -> ToolResult.ok(mapOf("went_back" to engine.goBack())) })
        put("browser_reload", { _: JSONObject -> ToolResult.ok(mapOf("loaded" to engine.reload(30_000))) })
        put("browser_get_info", { _: JSONObject -> info() })
        put("browser_get_dom", ::dom)
        put("browser_get_html", ::html)
        put("browser_query_selector", ::querySelector)
        put("browser_click", ::click)
        put("browser_type", ::type)
        put("browser_eval", ::eval)
        put("browser_console", ::console)
        put("browser_network_requests", ::network)
        put("browser_screenshot", ::screenshot)
        put("browser_clear_data", ::clearData)
        put("eruda_status", { _: JSONObject -> erudaStatus() })
        put("eruda_open_console", { _: JSONObject -> erudaShow("console") })
        put("eruda_inspect_dom", ::erudaInspectDom)
        put("eruda_inspect_styles", ::erudaStyles)
        put("eruda_inspect_network", ::erudaNetwork)
        put("eruda_execute_javascript", ::erudaExecute)
    }

    // ---------------- navigation ----------------

    private suspend fun open(a: JSONObject): ToolResult {
        val url = a.str("url")
        engine.markRemote()
        val tab = if (a.bool("new_tab") == true || engine.activeTab() == null) engine.newTab(null) else engine.activeTab()!!
        runCatching {
            app.startActivity(Intent(app, BrowserActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }.onFailure { app.log.warn("Could not bring browser to front", it.message ?: "") }
        // Give the activity a moment to attach so the page renders at real size.
        repeat(20) { if (engine.hasHost) return@repeat; delay(100) }
        val nav = if (!url.isNullOrBlank()) engine.navigate(url, 30_000) else mapOf("url" to tab.url, "title" to tab.title)
        return ToolResult.json(nav + mapOf("tab_id" to tab.id, "visible" to engine.hasHost))
    }

    private suspend fun navigate(a: JSONObject): ToolResult =
        ToolResult.json(engine.navigate(a.reqStr("url"), a.long("timeout_ms") ?: 30_000L))

    private suspend fun info(): ToolResult {
        val s = app.settings.current
        val tab = engine.activeTab()
        val page = if (tab != null && s.browserJavascript) runCatching {
            engine.evalString("JSON.stringify({readyState:document.readyState,title:document.title,url:location.href,referrer:document.referrer,lang:document.documentElement.lang,viewport:[innerWidth,innerHeight],scroll:[scrollX,scrollY],docHeight:document.documentElement.scrollHeight,eruda:!!window.__dpErudaInit,hook:!!window.__droidpilot})")
        }.getOrNull() else null
        return ToolResult.json(mapOf(
            "active_tab" to tab?.id, "url" to tab?.url, "title" to tab?.title, "loading" to tab?.loading, "progress" to tab?.progress,
            "tabs" to engine.tabsInfo.value.map { mapOf("id" to it.id, "url" to it.url, "title" to it.title) },
            "javascript_enabled" to s.browserJavascript, "desktop_user_agent" to s.desktopUserAgent,
            "eruda_auto_inject" to s.erudaAutoInject, "visible_on_screen" to engine.hasHost,
            "page" to page?.let { JSONObject(it) },
        ))
    }

    // ---------------- DOM ----------------

    private suspend fun dom(a: JSONObject): ToolResult {
        val sel = a.str("selector")
        val maxDepth = a.int("max_depth") ?: 12
        val maxNodes = a.int("max_nodes") ?: 800
        val js = """
(function(){
  var root = ${if (sel != null) "document.querySelector(${q(sel)})" else "document.documentElement"};
  if (!root) return JSON.stringify({error:'no element matches selector'});
  var out = [], count = 0, MAXD = $maxDepth, MAXN = $maxNodes;
  var keep = ['href','src','type','name','role','aria-label','placeholder','value','alt','title','for','action','method'];
  function walk(el, d){
    if (count >= MAXN) return;
    if (el.nodeType !== 1) return;
    var tag = el.tagName.toLowerCase();
    if (tag === 'script' || tag === 'style' || tag === 'noscript' || (el.id && el.id.indexOf('eruda') === 0)) return;
    count++;
    var line = new Array(d+1).join('  ') + tag + (el.id ? '#'+el.id : '') +
      (el.classList && el.classList.length ? '.' + Array.prototype.slice.call(el.classList, 0, 4).join('.') : '');
    keep.forEach(function(k){ var v = el.getAttribute && el.getAttribute(k); if (v) line += ' ['+k+'="'+String(v).slice(0,80)+'"]'; });
    var own = Array.prototype.filter.call(el.childNodes, function(n){ return n.nodeType === 3 && n.textContent.trim(); })
      .map(function(n){ return n.textContent.trim(); }).join(' ');
    if (own) line += ' "' + own.slice(0, 100) + '"';
    out.push(line);
    if (d < MAXD) for (var i = 0; i < el.children.length; i++) walk(el.children[i], d+1);
  }
  walk(root, 0);
  return JSON.stringify({nodes: count, truncated: count >= MAXN, outline: out.join('\n')});
})()"""
        val r = JSONObject(engine.evalString(js) ?: throw ToolException("js_failed", "DOM script returned nothing"))
        if (r.has("error")) throw ToolException("element_not_found", r.getString("error"))
        return ToolResult.text("nodes=${r.optInt("nodes")} truncated=${r.optBoolean("truncated")}\n" + r.optString("outline"))
    }

    private suspend fun html(a: JSONObject): ToolResult {
        val sel = a.str("selector")
        val max = a.int("max_chars") ?: 100_000
        val js = "(function(){var e=${if (sel != null) "document.querySelector(${q(sel)})" else "document.documentElement"};if(!e)return null;var h=e.outerHTML;return JSON.stringify({length:h.length,html:h.slice(0,$max)})})()"
        val r = engine.evalString(js) ?: throw ToolException("element_not_found", "No element matches ${sel ?: "document"}")
        val o = JSONObject(r)
        val len = o.optInt("length")
        return ToolResult.text((if (len > max) "<!-- truncated: $max of $len chars -->\n" else "") + o.optString("html"))
    }

    private suspend fun querySelector(a: JSONObject): ToolResult {
        val sel = a.reqStr("selector")
        val limit = a.int("limit") ?: 25
        val js = """
(function(){
  var list = Array.prototype.slice.call(document.querySelectorAll(${q(sel)}), 0, $limit);
  var total = document.querySelectorAll(${q(sel)}).length;
  return JSON.stringify({total: total, elements: list.map(function(e, i){
    var r = e.getBoundingClientRect(), cs = getComputedStyle(e);
    return {index:i, tag:e.tagName.toLowerCase(), id:e.id||undefined, classes:e.className && typeof e.className==='string' ? e.className : undefined,
      text:(e.innerText||e.textContent||'').trim().slice(0,200), value: ('value' in e) ? String(e.value).slice(0,200) : undefined,
      href:e.getAttribute('href')||undefined, visible: r.width>0 && r.height>0 && cs.visibility!=='hidden' && cs.display!=='none',
      rect:[Math.round(r.x),Math.round(r.y),Math.round(r.width),Math.round(r.height)]};
  })});
})()"""
        return ToolResult.text(JSONObject(engine.evalString(js) ?: "{}").toString(2))
    }

    private suspend fun click(a: JSONObject): ToolResult {
        val sel = a.reqStr("selector")
        val idx = a.int("index") ?: 0
        engine.markRemote()
        val js = """
(function(){
  var e = document.querySelectorAll(${q(sel)})[$idx];
  if (!e) return JSON.stringify({ok:false});
  e.scrollIntoView({block:'center', inline:'center'});
  var r = e.getBoundingClientRect();
  ['pointerdown','mousedown','pointerup','mouseup'].forEach(function(t){
    try { e.dispatchEvent(new MouseEvent(t, {bubbles:true, cancelable:true, view:window, clientX:r.x+r.width/2, clientY:r.y+r.height/2})); } catch(_) {}
  });
  e.click();
  return JSON.stringify({ok:true, tag:e.tagName.toLowerCase(), text:(e.innerText||'').trim().slice(0,100)});
})()"""
        val r = JSONObject(engine.evalString(js) ?: "{}")
        if (!r.optBoolean("ok")) throw ToolException("element_not_found", "No element #$idx for selector $sel")
        return ToolResult.json(r)
    }

    private suspend fun type(a: JSONObject): ToolResult {
        val sel = a.reqStr("selector")
        val text = a.str("text") ?: ""
        val clear = a.bool("clear") != false
        val submit = a.bool("submit") == true
        engine.markRemote()
        val js = """
(function(){
  var e = document.querySelector(${q(sel)});
  if (!e) return JSON.stringify({ok:false, error:'not found'});
  e.focus();
  var t = ${q(text)};
  if (e.isContentEditable) { e.textContent = ${if (clear) "t" else "e.textContent + t"}; }
  else {
    var proto = e instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
    var setter = Object.getOwnPropertyDescriptor(proto, 'value');
    var v = ${if (clear) "t" else "(e.value||'') + t"};
    if (setter && setter.set) setter.set.call(e, v); else e.value = v;
  }
  e.dispatchEvent(new Event('input', {bubbles:true}));
  e.dispatchEvent(new Event('change', {bubbles:true}));
  var submitted = false;
  if ($submit) {
    e.dispatchEvent(new KeyboardEvent('keydown', {key:'Enter', code:'Enter', keyCode:13, bubbles:true}));
    if (e.form) { if (e.form.requestSubmit) e.form.requestSubmit(); else e.form.submit(); submitted = true; }
  }
  return JSON.stringify({ok:true, submitted:submitted, type: e.type || (e.isContentEditable ? 'contenteditable' : e.tagName.toLowerCase())});
})()"""
        val r = JSONObject(engine.evalString(js) ?: "{}")
        if (!r.optBoolean("ok")) throw ToolException("element_not_found", "No element for selector $sel")
        return ToolResult.json(r)
    }

    private suspend fun eval(a: JSONObject): ToolResult {
        val r = engine.evaluate(a.reqStr("script"), a.bool("as_function") == true, a.long("timeout_ms") ?: 10_000L)
        return ToolResult.json(r)
    }

    // ---------------- console & network ----------------

    private suspend fun console(a: JSONObject): ToolResult {
        val level = a.str("level") ?: "all"
        val since = a.long("since_ms") ?: 0L
        val limit = a.int("limit") ?: 200
        val entries = engine.console().filter { e ->
            e.ts >= since && when (level) { "all" -> true; "warning" -> e.level == "warning"; "log" -> e.level == "log" || e.level == "tip"; else -> e.level == level }
        }.takeLast(limit)
        if (a.bool("clear") == true) engine.clearConsole()
        return ToolResult.json(mapOf(
            "count" to entries.size,
            "errors" to engine.console().count { it.level == "error" },
            "messages" to entries.map { mapOf("ts" to it.ts, "level" to it.level, "message" to it.message.take(4000), "source" to it.source, "line" to it.line) },
        ))
    }

    private suspend fun network(a: JSONObject): ToolResult {
        val filter = a.str("filter")
        val failedOnly = a.bool("failed_only") == true
        val limit = a.int("limit") ?: 200
        val native = engine.network()
        // Page-side data: fetch/XHR hook + Resource Timing (status via responseStatus where Chromium supports it).
        val pageJson = if (app.settings.current.browserJavascript) runCatching { engine.evalString("""
JSON.stringify({
  hook: (window.__droidpilot && window.__droidpilot.net) || [],
  perf: performance.getEntriesByType('resource').concat(performance.getEntriesByType('navigation')).map(function(p){
    return {url:p.name, type:p.initiatorType||p.entryType, ms:Math.round(p.duration), size:p.transferSize, status:p.responseStatus, protocol:p.nextHopProtocol};
  })
})""") }.getOrNull() else null
        val page = pageJson?.let { JSONObject(it) }
        val hook = page?.optJSONArray("hook") ?: JSONArray()
        val perf = page?.optJSONArray("perf") ?: JSONArray()
        val perfByUrl = HashMap<String, JSONObject>()
        for (i in 0 until perf.length()) perf.optJSONObject(i)?.let { perfByUrl.putIfAbsent(it.optString("url"), it) }
        val hookByUrl = HashMap<String, JSONObject>()
        for (i in 0 until hook.length()) hook.optJSONObject(i)?.let { hookByUrl[it.optString("url")] = it }

        val merged = ArrayList<Map<String, Any?>>()
        val seen = HashSet<String>()
        for (n in native) {
            val p = perfByUrl[n.url]; val h = hookByUrl[n.url]
            seen += n.url
            val status = n.status ?: h?.optInt("status")?.takeIf { it > 0 } ?: p?.optInt("status")?.takeIf { it > 0 }
            merged += mapOf(
                "url" to n.url, "method" to n.method, "status" to status, "error" to (n.error ?: h?.optString("error")?.ifBlank { null }),
                "type" to (p?.optString("type") ?: if (n.mainFrame) "document" else null), "ms" to (p?.optInt("ms") ?: h?.optInt("ms")),
                "size" to p?.optLong("size")?.takeIf { it > 0 }, "protocol" to p?.optString("protocol")?.ifBlank { null },
                "main_frame" to n.mainFrame.takeIf { it }, "sources" to listOfNotNull("native", h?.let { it.optString("src") }, p?.let { "perf" }),
                "request_headers" to n.requestHeaders.takeIf { it.isNotEmpty() },
            )
        }
        // Requests the native hook did not see (service worker, memory cache, data/blob URLs).
        for ((url, h) in hookByUrl) if (url !in seen) merged += mapOf("url" to url, "method" to h.optString("method"), "status" to h.optInt("status").takeIf { it > 0 },
            "error" to h.optString("error").ifBlank { null }, "ms" to h.optInt("ms"), "sources" to listOf(h.optString("src")))
        val out = merged.filter { m ->
            (filter == null || (m["url"] as String).contains(filter, true)) &&
                (!failedOnly || ((m["status"] as? Int ?: 0) >= 400) || m["error"] != null)
        }.takeLast(limit)
        if (a.bool("clear") == true) {
            engine.clearNetwork()
            runCatching { engine.evalString("(function(){if(window.__droidpilot)window.__droidpilot.net=[];try{performance.clearResourceTimings()}catch(e){};return 'ok'})()") }
        }
        return ToolResult.json(mapOf(
            "count" to out.size, "requests" to out,
            "note" to "status is null where no source could observe it (native interception cannot read status of successful subresources). No bodies, no WebSocket frames.",
        ))
    }

    private suspend fun screenshot(a: JSONObject): ToolResult =
        ToolResult(listOf(engine.screenshot(a.bool("full_page") == true, a.int("max_dimension") ?: 1280, a.str("format") ?: "jpeg")))

    private suspend fun clearData(a: JSONObject): ToolResult {
        val all = listOf("cookies", "cache", "storage", "history").none { a.has(it) }
        engine.clearData(a.bool("cookies") ?: all, a.bool("cache") ?: all, a.bool("storage") ?: all, a.bool("history") ?: all)
        return ToolResult.ok()
    }

    // ---------------- Eruda (upstream API: init, show(name), get(name), get('elements').select, get('network').requests) ----------------

    private suspend fun erudaStatus(): ToolResult {
        val s = engine.evalString("JSON.stringify({injected: !!window.eruda, initialised: !!window.__dpErudaInit, version: window.eruda ? eruda.version : null})")
        return ToolResult.json(JSONObject(s ?: "{}").put("auto_inject", app.settings.current.erudaAutoInject).put("bundled_version", "3.4.3"))
    }

    private suspend fun erudaShow(tool: String): ToolResult {
        engine.ensureEruda()
        engine.evalString("(function(){eruda.show(${q(tool)});return 'ok'})()")
        return ToolResult.ok(mapOf("panel" to tool, "visible_on_screen" to engine.hasHost))
    }

    private suspend fun erudaInspectDom(a: JSONObject): ToolResult {
        val sel = a.reqStr("selector")
        engine.ensureEruda()
        val r = engine.evalString("""
(function(){
  var el = document.querySelector(${q(sel)});
  if (!el) return JSON.stringify({ok:false});
  eruda.show('elements');
  eruda.get('elements').select(el);
  var attrs = {}; for (var i = 0; i < el.attributes.length; i++) attrs[el.attributes[i].name] = el.attributes[i].value.slice(0,200);
  return JSON.stringify({ok:true, tag:el.tagName.toLowerCase(), attributes:attrs, children:el.children.length,
    text:(el.innerText||'').trim().slice(0,300), outerHTML: el.outerHTML.slice(0, 3000)});
})()""") ?: "{}"
        val o = JSONObject(r)
        if (!o.optBoolean("ok")) throw ToolException("element_not_found", "No element matches $sel")
        return ToolResult.json(o)
    }

    private suspend fun erudaStyles(a: JSONObject): ToolResult {
        val sel = a.reqStr("selector")
        val props = a.optJSONArray("properties")
        val r = engine.evalString("""
(function(){
  var el = document.querySelector(${q(sel)});
  if (!el) return JSON.stringify({ok:false});
  var cs = getComputedStyle(el), want = ${props?.toString() ?: "null"}, out = {};
  if (want) want.forEach(function(p){ out[p] = cs.getPropertyValue(p); });
  else for (var i = 0; i < cs.length; i++) { var p = cs[i]; var v = cs.getPropertyValue(p); if (v && v !== 'none' && v !== 'normal' && v !== 'auto' && v !== '0px') out[p] = v; }
  try { if (window.__dpErudaInit) eruda.get('elements').select(el); } catch(e) {}
  var r = el.getBoundingClientRect();
  return JSON.stringify({ok:true, inline: el.getAttribute('style'), rect:[r.x,r.y,r.width,r.height], computed: out});
})()""") ?: "{}"
        val o = JSONObject(r)
        if (!o.optBoolean("ok")) throw ToolException("element_not_found", "No element matches $sel")
        return ToolResult.json(o)
    }

    private suspend fun erudaNetwork(a: JSONObject): ToolResult {
        engine.ensureEruda()
        val limit = a.int("limit") ?: 100
        val r = engine.evalString("""
(function(){
  var reqs = eruda.get('network').requests() || [];
  return JSON.stringify(reqs.slice(-$limit).map(function(q){
    return {url:q.url, method:q.method, status:q.status, type:q.type, subType:q.subType, size:q.size, time:q.time,
      startTime:q.startTime, hasErr:!!q.hasErr, resHeaders:q.resHeaders, reqHeaders:q.reqHeaders};
  }));
})()""") ?: "[]"
        val arr = JSONArray(r)
        return ToolResult.json(JSONObject().put("count", arr.length()).put("requests", arr)
            .put("note", "Eruda records XHR/fetch made after it was injected. Use browser_network_requests for page resources."))
    }

    private suspend fun erudaExecute(a: JSONObject): ToolResult {
        val script = a.reqStr("script")
        engine.ensureEruda()
        val result = try {
            engine.evaluate(script, false, 15_000)
        } catch (e: ToolException) {
            engine.evalString("(function(){eruda.get('console').error(${q("> " + script.take(500) + "\n" + (e.message ?: ""))});return 'ok'})()")
            throw e
        }
        val shown = result.opt("value")?.toString()?.take(2000) ?: "undefined"
        engine.evalString("(function(){var c=eruda.get('console');c.log(${q("> " + script.take(500))});c.log(${q(shown)});eruda.show('console');return 'ok'})()")
        return ToolResult.json(result)
    }
}
