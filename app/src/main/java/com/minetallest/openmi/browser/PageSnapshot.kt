package com.minetallest.openmi.browser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Injected ES5-compatible JavaScript helpers for DOM snapshotting, element inspection,
 * clicking, typing, key dispatch, and scrolling inside Android WebView (API 24+).
 *
 * Design rules:
 * - Never reads `document.cookie`, `localStorage`, `sessionStorage`, or password values.
 * - Assigns `data-openmi-id` and `data-openmi-gen` to visible interactive elements & headings.
 * - Masks `type="password"` inputs as `•••` and flags `sensitive: true` on password/payment fields.
 * - Keeps snapshots compact (<= ~7,500 chars) so token usage stays low.
 */
object PageSnapshot {

    const val MAX_SNAPSHOT_CHARS = 7_500
    const val MAX_ELEMENTS = 120
    const val MAX_TEXT_SUMMARY_CHARS = 2_400

    private val json = Json { ignoreUnknownKeys = true }

    data class ElementInspection(
        val found: Boolean,
        val stale: Boolean = false,
        val tag: String = "",
        val type: String = "",
        val label: String = "",
        val isPassword: Boolean = false,
        val isSubmit: Boolean = false,
        val isSensitive: Boolean = false,
    )

    /**
     * Returns ES5 JS that snapshots the current document, stamps interactive elements with
     * `data-openmi-id` and `data-openmi-gen = generation`, and returns a JSON string.
     */
    fun buildSnapshotJs(generation: Long): String = """
        (function() {
          try {
            var gen = $generation;
            window.__openmiSnapGen = gen;
            var prev = document.querySelectorAll('[data-openmi-id]');
            for (var p = 0; p < prev.length; p++) {
              prev[p].removeAttribute('data-openmi-id');
              prev[p].removeAttribute('data-openmi-gen');
            }
            function isVisible(el) {
              if (!el || el.nodeType !== 1) return false;
              var style = window.getComputedStyle(el);
              if (!style || style.display === 'none' || style.visibility === 'hidden' || parseFloat(style.opacity) === 0) return false;
              var r = el.getBoundingClientRect();
              if (r.width < 2 && r.height < 2) return false;
              return true;
            }
            function cleanText(s, maxLen) {
              if (!s) return '';
              var t = String(s).replace(/\s+/g, ' ').trim();
              if (t.length > maxLen) return t.slice(0, maxLen - 1) + '…';
              return t;
            }
            function isPasswordEl(el) {
              var tag = (el.tagName || '').toLowerCase();
              if (tag !== 'input') return false;
              var t = (el.getAttribute('type') || '').toLowerCase();
              var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
              var nm = ((el.getAttribute('name') || '') + ' ' + (el.id || '')).toLowerCase();
              return t === 'password' || ac.indexOf('password') !== -1 || nm.indexOf('passwd') !== -1 || nm.indexOf('password') !== -1;
            }
            function isPaymentEl(el) {
              var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
              var nm = ((el.getAttribute('name') || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '')).toLowerCase();
              return ac.indexOf('cc-') === 0 || nm.indexOf('card') !== -1 && (nm.indexOf('number') !== -1 || nm.indexOf('cvv') !== -1 || nm.indexOf('cvc') !== -1);
            }
            function labelFor(el) {
              var aria = el.getAttribute('aria-label');
              if (aria) return cleanText(aria, 80);
              var ph = el.getAttribute('placeholder');
              if (ph) return cleanText(ph, 80);
              var alt = el.getAttribute('alt');
              if (alt) return cleanText(alt, 80);
              var title = el.getAttribute('title');
              if (title) return cleanText(title, 80);
              if (el.id) {
                var lbl = document.querySelector('label[for="' + el.id.replace(/"/g, '\\"') + '"]');
                if (lbl) return cleanText(lbl.innerText || lbl.textContent, 80);
              }
              var txt = cleanText(el.innerText || el.textContent, 80);
              if (txt) return txt;
              var nm = el.getAttribute('name');
              return nm ? cleanText(nm, 60) : '';
            }
            var selector = 'h1,h2,h3,a[href],button,input,textarea,select,[role="button"],[role="link"],[role="tab"],[role="menuitem"],[role="checkbox"],[role="switch"],[contenteditable="true"],[onclick]';
            var nodes = document.querySelectorAll(selector);
            var items = [];
            var nextId = 1;
            for (var i = 0; i < nodes.length && items.length < $MAX_ELEMENTS; i++) {
              var el = nodes[i];
              if (!isVisible(el)) continue;
              var tag = (el.tagName || '').toLowerCase();
              if (tag === 'input' && (el.getAttribute('type') || '').toLowerCase() === 'hidden') continue;
              var role = (el.getAttribute('role') || '').toLowerCase();
              var lbl = labelFor(el);
              var isHeading = (tag === 'h1' || tag === 'h2' || tag === 'h3');
              if (isHeading && !lbl) continue;
              var id = nextId++;
              el.setAttribute('data-openmi-id', String(id));
              el.setAttribute('data-openmi-gen', String(gen));
              var isPass = isPasswordEl(el);
              var isPay = isPaymentEl(el);
              var val = '';
              if (tag === 'input' || tag === 'textarea' || tag === 'select') {
                if (isPass) {
                  val = el.value ? '•••' : '';
                } else if (tag === 'select') {
                  val = el.options && el.selectedIndex >= 0 ? cleanText(el.options[el.selectedIndex].text, 50) : '';
                } else {
                  val = cleanText(el.value, 60);
                }
              }
              var entry = {
                id: id,
                tag: role ? (tag + ':' + role) : tag,
                label: lbl
              };
              if (tag === 'input') entry.type = (el.getAttribute('type') || 'text').toLowerCase();
              if (val) entry.value = val;
              if (el.disabled) entry.disabled = true;
              if (el.checked) entry.checked = true;
              if (isPass || isPay) entry.sensitive = true;
              if (tag === 'a' && el.getAttribute('href')) {
                entry.href = cleanText(el.getAttribute('href'), 80);
              }
              items.push(entry);
            }
            var iframes = document.querySelectorAll('iframe');
            var bodyText = cleanText((document.body && (document.body.innerText || document.body.textContent)) || '', $MAX_TEXT_SUMMARY_CHARS);
            return JSON.stringify({
              ok: true,
              gen: gen,
              url: String(window.location.href || ''),
              title: cleanText(document.title || '', 120),
              scrollY: Math.round(window.scrollY || document.documentElement.scrollTop || 0),
              scrollHeight: Math.round(Math.max(document.body ? document.body.scrollHeight : 0, document.documentElement ? document.documentElement.scrollHeight : 0)),
              viewportHeight: Math.round(window.innerHeight || 0),
              iframeCount: iframes ? iframes.length : 0,
              elements: items,
              text: bodyText
            });
          } catch (e) {
            return JSON.stringify({ ok: false, error: String(e && e.message ? e.message : e) });
          }
        })();
    """.trimIndent()

    /**
     * Inspects an element by [id] and [expectedGen] before executing a click or type,
     * so `BrowserController` can enforce sensitive-action approvals (password, payment, submit).
     */
    fun buildInspectElementJs(id: Int, expectedGen: Long): String = """
        (function() {
          try {
            if (window.__openmiSnapGen !== $expectedGen) {
              return JSON.stringify({ found: false, stale: true });
            }
            var el = document.querySelector('[data-openmi-id="$id"][data-openmi-gen="$expectedGen"]');
            if (!el) return JSON.stringify({ found: false, stale: false });
            var tag = (el.tagName || '').toLowerCase();
            var type = (el.getAttribute('type') || '').toLowerCase();
            var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
            var nm = ((el.getAttribute('name') || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '')).toLowerCase();
            var txt = String(el.innerText || el.textContent || el.getAttribute('value') || el.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().slice(0, 80);
            var isPassword = (tag === 'input' && (type === 'password' || ac.indexOf('password') !== -1 || nm.indexOf('password') !== -1));
            var isPayment = (ac.indexOf('cc-') === 0 || (nm.indexOf('card') !== -1 && (nm.indexOf('number') !== -1 || nm.indexOf('cvv') !== -1 || nm.indexOf('cvc') !== -1)));
            var lowTxt = txt.toLowerCase();
            var isSubmit = (type === 'submit') ||
              (tag === 'button' && (!type || type === 'submit') && !!el.closest && !!el.closest('form')) ||
              (lowTxt.indexOf('sign in') !== -1 || lowTxt.indexOf('log in') !== -1 || lowTxt.indexOf('login') !== -1 || lowTxt.indexOf('submit') !== -1 || lowTxt.indexOf('pay now') !== -1 || lowTxt.indexOf('place order') !== -1 || lowTxt.indexOf('checkout') !== -1);
            return JSON.stringify({
              found: true,
              stale: false,
              tag: tag,
              type: type,
              label: txt,
              isPassword: isPassword,
              isSubmit: isSubmit,
              isSensitive: isPassword || isPayment
            });
          } catch (e) {
            return JSON.stringify({ found: false, stale: false });
          }
        })();
    """.trimIndent()

    fun buildClickJs(id: Int, expectedGen: Long): String = """
        (function() {
          try {
            if (window.__openmiSnapGen !== $expectedGen) {
              return JSON.stringify({ ok: false, stale: true, error: 'Snapshot is out of date. Call browser(action="snapshot") first.' });
            }
            var el = document.querySelector('[data-openmi-id="$id"][data-openmi-gen="$expectedGen"]');
            if (!el) return JSON.stringify({ ok: false, error: 'Element [$id] not found. Call snapshot to refresh.' });
            if (el.scrollIntoView) el.scrollIntoView({ block: 'center', inline: 'center' });
            if (el.focus) el.focus();
            var opts = { bubbles: true, cancelable: true, view: window };
            try { el.dispatchEvent(new MouseEvent('mousedown', opts)); } catch (_) {}
            try { el.dispatchEvent(new MouseEvent('mouseup', opts)); } catch (_) {}
            if (typeof el.click === 'function') {
              el.click();
            } else {
              el.dispatchEvent(new MouseEvent('click', opts));
            }
            return JSON.stringify({ ok: true, clicked: $id, tag: (el.tagName || '').toLowerCase() });
          } catch (e) {
            return JSON.stringify({ ok: false, error: String(e && e.message ? e.message : e) });
          }
        })();
    """.trimIndent()

    fun buildTypeJs(id: Int, expectedGen: Long, text: String, submit: Boolean): String {
        val escaped = escapeJsString(text)
        return """
            (function() {
              try {
                if (window.__openmiSnapGen !== $expectedGen) {
                  return JSON.stringify({ ok: false, stale: true, error: 'Snapshot is out of date. Call browser(action="snapshot") first.' });
                }
                var el = document.querySelector('[data-openmi-id="$id"][data-openmi-gen="$expectedGen"]');
                if (!el) return JSON.stringify({ ok: false, error: 'Element [$id] not found. Call snapshot to refresh.' });
                if (el.scrollIntoView) el.scrollIntoView({ block: 'center', inline: 'center' });
                if (el.focus) el.focus();
                var val = $escaped;
                var tag = (el.tagName || '').toLowerCase();
                if (tag === 'input' || tag === 'textarea') {
                  var proto = tag === 'textarea' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                  var desc = Object.getOwnPropertyDescriptor(proto, 'value');
                  if (desc && desc.set) {
                    desc.set.call(el, val);
                  } else {
                    el.value = val;
                  }
                  el.dispatchEvent(new Event('input', { bubbles: true }));
                  el.dispatchEvent(new Event('change', { bubbles: true }));
                } else if (tag === 'select') {
                  el.value = val;
                  el.dispatchEvent(new Event('change', { bubbles: true }));
                } else if (el.isContentEditable) {
                  el.textContent = val;
                  el.dispatchEvent(new Event('input', { bubbles: true }));
                } else {
                  return JSON.stringify({ ok: false, error: 'Element [$id] (' + tag + ') is not editable.' });
                }
                if ($submit) {
                  var form = el.form || (el.closest ? el.closest('form') : null);
                  if (form && typeof form.requestSubmit === 'function') {
                    form.requestSubmit();
                  } else if (form && typeof form.submit === 'function') {
                    form.submit();
                  } else {
                    el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, bubbles: true }));
                    el.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, bubbles: true }));
                  }
                }
                return JSON.stringify({ ok: true, typed: $id, submitted: $submit });
              } catch (e) {
                return JSON.stringify({ ok: false, error: String(e && e.message ? e.message : e) });
              }
            })();
        """.trimIndent()
    }

    fun buildPressKeyJs(key: String): String {
        val escaped = escapeJsString(key)
        val keyCode = when (key.lowercase()) {
            "enter" -> 13
            "escape", "esc" -> 27
            "tab" -> 9
            "backspace" -> 8
            "arrowdown", "down" -> 40
            "arrowup", "up" -> 38
            "arrowleft", "left" -> 37
            "arrowright", "right" -> 39
            "space", " " -> 32
            else -> 0
        }
        return """
            (function() {
              try {
                var target = document.activeElement || document.body || document.documentElement;
                var k = $escaped;
                var opts = { key: k, keyCode: $keyCode, which: $keyCode, bubbles: true, cancelable: true };
                target.dispatchEvent(new KeyboardEvent('keydown', opts));
                target.dispatchEvent(new KeyboardEvent('keypress', opts));
                target.dispatchEvent(new KeyboardEvent('keyup', opts));
                if (k === 'Enter' && target && target.form) {
                  if (typeof target.form.requestSubmit === 'function') target.form.requestSubmit();
                  else target.form.submit();
                }
                return JSON.stringify({ ok: true, key: k });
              } catch (e) {
                return JSON.stringify({ ok: false, error: String(e && e.message ? e.message : e) });
              }
            })();
        """.trimIndent()
    }

    fun buildScrollJs(direction: String, amountPx: Int): String {
        val px = amountPx.coerceIn(50, 4000)
        return when (direction.lowercase()) {
            "up" -> "(function(){ window.scrollBy(0, -$px); return JSON.stringify({ ok:true, scrollY: Math.round(window.scrollY) }); })();"
            "down" -> "(function(){ window.scrollBy(0, $px); return JSON.stringify({ ok:true, scrollY: Math.round(window.scrollY) }); })();"
            "top" -> "(function(){ window.scrollTo(0, 0); return JSON.stringify({ ok:true, scrollY: 0 }); })();"
            "bottom" -> "(function(){ window.scrollTo(0, document.documentElement.scrollHeight || document.body.scrollHeight || 0); return JSON.stringify({ ok:true, scrollY: Math.round(window.scrollY) }); })();"
            "left" -> "(function(){ window.scrollBy(-$px, 0); return JSON.stringify({ ok:true, scrollX: Math.round(window.scrollX) }); })();"
            "right" -> "(function(){ window.scrollBy($px, 0); return JSON.stringify({ ok:true, scrollX: Math.round(window.scrollX) }); })();"
            else -> "(function(){ window.scrollBy(0, $px); return JSON.stringify({ ok:true, scrollY: Math.round(window.scrollY) }); })();"
        }
    }

    fun buildTextCheckJs(needle: String): String {
        val escaped = escapeJsString(needle.lowercase())
        return """
            (function() {
              try {
                var txt = String((document.body && (document.body.innerText || document.body.textContent)) || '').toLowerCase();
                return txt.indexOf($escaped) !== -1 ? 'true' : 'false';
              } catch (_) { return 'false'; }
            })();
        """.trimIndent()
    }

    fun buildSafeEvalJs(userScript: String): String = """
        (function() {
          try {
            var res = (function() { return ($userScript); })();
            if (typeof res === 'undefined') return JSON.stringify({ ok: true, result: 'undefined' });
            var out = (typeof res === 'string') ? res : JSON.stringify(res);
            if (out && out.length > 4000) out = out.slice(0, 4000) + '…(truncated)';
            return JSON.stringify({ ok: true, result: out });
          } catch (e) {
            try {
              var res2 = (function() { $userScript })();
              var out2 = (typeof res2 === 'undefined') ? 'undefined' : ((typeof res2 === 'string') ? res2 : JSON.stringify(res2));
              if (out2 && out2.length > 4000) out2 = out2.slice(0, 4000) + '…(truncated)';
              return JSON.stringify({ ok: true, result: out2 });
            } catch (e2) {
              return JSON.stringify({ ok: false, error: String(e2 && e2.message ? e2.message : e2) });
            }
          }
        })();
    """.trimIndent()

    /**
     * Parses the JSON string returned by [buildInspectElementJs].
     */
    fun parseInspection(rawJson: String?): ElementInspection {
        val decoded = decodeEvaluateJavascriptString(rawJson) ?: return ElementInspection(found = false)
        val obj = runCatching { json.parseToJsonElement(decoded).jsonObject }.getOrNull()
            ?: return ElementInspection(found = false)
        return ElementInspection(
            found = obj["found"]?.jsonPrimitive?.booleanOrNull == true,
            stale = obj["stale"]?.jsonPrimitive?.booleanOrNull == true,
            tag = obj["tag"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            label = obj["label"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            isPassword = obj["isPassword"]?.jsonPrimitive?.booleanOrNull == true,
            isSubmit = obj["isSubmit"]?.jsonPrimitive?.booleanOrNull == true,
            isSensitive = obj["isSensitive"]?.jsonPrimitive?.booleanOrNull == true,
        )
    }

    /**
     * Formats the JSON returned by [buildSnapshotJs] into a compact, LLM-friendly text snapshot
     * with numbered elements `[id]` and visible page text, capped at [MAX_SNAPSHOT_CHARS].
     */
    fun formatSnapshot(rawJsResult: String?): String {
        val decoded = decodeEvaluateJavascriptString(rawJsResult)
            ?: return "Error: Failed to read page snapshot."
        val obj = runCatching { json.parseToJsonElement(decoded).jsonObject }.getOrNull()
            ?: return "Error: Malformed snapshot JSON."
        if (obj["ok"]?.jsonPrimitive?.booleanOrNull != true) {
            val err = obj["error"]?.jsonPrimitive?.contentOrNull ?: "unknown error"
            return "Error: Snapshot failed ($err)."
        }
        val url = obj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val scrollY = obj["scrollY"]?.jsonPrimitive?.intOrNull ?: 0
        val scrollH = obj["scrollHeight"]?.jsonPrimitive?.intOrNull ?: 0
        val viewportH = obj["viewportHeight"]?.jsonPrimitive?.intOrNull ?: 0
        val iframeCount = obj["iframeCount"]?.jsonPrimitive?.intOrNull ?: 0
        val elements = obj["elements"]?.jsonArray.orEmpty()
        val bodyText = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty()

        val body = buildString {
            appendLine("Viewport: scrollY=$scrollY / scrollHeight=$scrollH (viewport=$viewportH)")
            if (iframeCount > 0) {
                appendLine("Note: $iframeCount opaque iframe(s) present (main frame only).")
            }
            appendLine()
            appendLine("## Interactive & Heading Elements (${elements.size})")
            if (elements.isEmpty()) {
                appendLine("(none visible)")
            } else {
                for (el in elements) {
                    val o = el as? JsonObject ?: continue
                    val id = o["id"]?.jsonPrimitive?.intOrNull ?: continue
                    val tag = o["tag"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val label = o["label"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val type = o["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val value = o["value"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val href = o["href"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val disabled = o["disabled"]?.jsonPrimitive?.booleanOrNull == true
                    val checked = o["checked"]?.jsonPrimitive?.booleanOrNull == true
                    val sensitive = o["sensitive"]?.jsonPrimitive?.booleanOrNull == true
                    append("[$id] $tag")
                    if (type.isNotBlank()) append("($type)")
                    if (label.isNotBlank()) append(" \"$label\"")
                    if (value.isNotBlank()) append(" value=\"$value\"")
                    if (href.isNotBlank() && tag.startsWith("a")) append(" -> $href")
                    if (checked) append(" [checked]")
                    if (disabled) append(" [disabled]")
                    if (sensitive) append(" [sensitive]")
                    appendLine()
                }
            }
            if (bodyText.isNotBlank()) {
                appendLine()
                appendLine("## Visible Text")
                append(bodyText)
            }
        }
        val capped = if (body.length > MAX_SNAPSHOT_CHARS) {
            body.take(MAX_SNAPSHOT_CHARS) + "\n…(snapshot truncated)"
        } else body
        return BrowserPolicy.wrapUntrustedOutput(url, title, capped)
    }

    /**
     * Android `WebView.evaluateJavascript` returns a JSON-encoded value (so a JS string
     * comes back double-quoted & escaped, e.g. `"{\"ok\":true}"`). Unwraps it cleanly.
     */
    fun decodeEvaluateJavascriptString(raw: String?): String? {
        if (raw.isNullOrBlank() || raw == "null") return null
        val trimmed = raw.trim()
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return runCatching { json.parseToJsonElement(trimmed).jsonPrimitive.contentOrNull }.getOrNull()
        }
        return trimmed
    }

    fun escapeJsString(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\u2028' -> sb.append("\\u2028")
                '\u2029' -> sb.append("\\u2029")
                else -> if (ch.code < 0x20) {
                    sb.append(String.format("\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }
}
