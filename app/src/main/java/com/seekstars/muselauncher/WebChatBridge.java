package com.seekstars.muselauncher;

import org.json.JSONObject;

/**
 * 面向多 AI 网页版（Muse / Cue / ChatGPT / Claude / Gemini / DeepSeek / 通用聊天页）的
 * WebView JS 注入与回复抓取桥接器。
 */
public final class WebChatBridge {

    private WebChatBridge() {
    }

    /** 生成向当前 WebView 输入框填词并触发发送的 JS（返回 JSON: {ok, reason}） */
    public static String buildSendScript(String siteId, String promptText) {
        String quotedText = JSONObject.quote(promptText != null ? promptText : "");
        return "(function(){\n"
                + "  try {\n"
                + "    var text = " + quotedText + ";\n"
                + "    var sels = [\n"
                + "      '#prompt-textarea',\n"
                + "      'div.ProseMirror[contenteditable=\"true\"]',\n"
                + "      'rich-textarea div[contenteditable=\"true\"]',\n"
                + "      'textarea[placeholder]',\n"
                + "      'textarea',\n"
                + "      'div[contenteditable=\"true\"][role=\"textbox\"]',\n"
                + "      'div[contenteditable=\"true\"]'\n"
                + "    ];\n"
                + "    var el = null;\n"
                + "    for (var i = 0; i < sels.length; i++) {\n"
                + "      var cand = document.querySelectorAll(sels[i]);\n"
                + "      for (var j = cand.length - 1; j >= 0; j--) {\n"
                + "        var c = cand[j];\n"
                + "        var r = c.getBoundingClientRect();\n"
                + "        if (r.width > 40 && r.height > 16 && !c.disabled && !c.readOnly) { el = c; break; }\n"
                + "      }\n"
                + "      if (el) break;\n"
                + "    }\n"
                + "    if (!el) return JSON.stringify({ok:false, reason:'no_input'});\n"
                + "    el.focus();\n"
                + "    if (el.tagName === 'TEXTAREA' || el.tagName === 'INPUT') {\n"
                + "      var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;\n"
                + "      var setter = Object.getOwnPropertyDescriptor(proto, 'value');\n"
                + "      if (setter && setter.set) setter.set.call(el, text); else el.value = text;\n"
                + "      el.dispatchEvent(new Event('input', {bubbles:true}));\n"
                + "      el.dispatchEvent(new Event('change', {bubbles:true}));\n"
                + "    } else {\n"
                + "      document.execCommand('selectAll', false, null);\n"
                + "      if (!document.execCommand('insertText', false, text)) {\n"
                + "        el.textContent = text;\n"
                + "        el.dispatchEvent(new InputEvent('input', {bubbles:true, inputType:'insertText', data:text}));\n"
                + "      }\n"
                + "    }\n"
                + "    setTimeout(function(){\n"
                + "      var btnSels = [\n"
                + "        'button[data-testid=\"send-button\"]',\n"
                + "        'button[aria-label*=\"Send\" i]',\n"
                + "        'button[aria-label*=\"发送\"]',\n"
                + "        'button[type=\"submit\"]',\n"
                + "        'div[role=\"button\"][aria-label*=\"Send\" i]',\n"
                + "        'div[role=\"button\"][aria-label*=\"发送\"]'\n"
                + "      ];\n"
                + "      var btn = null;\n"
                + "      for (var k = 0; k < btnSels.length; k++) {\n"
                + "        var bs = document.querySelectorAll(btnSels[k]);\n"
                + "        for (var m = bs.length - 1; m >= 0; m--) {\n"
                + "          var b = bs[m];\n"
                + "          var br = b.getBoundingClientRect();\n"
                + "          if (br.width > 12 && br.height > 12 && !b.disabled) { btn = b; break; }\n"
                + "        }\n"
                + "        if (btn) break;\n"
                + "      }\n"
                + "      if (btn) { btn.click(); } else {\n"
                + "        el.dispatchEvent(new KeyboardEvent('keydown', {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true}));\n"
                + "      }\n"
                + "    }, 180);\n"
                + "    return JSON.stringify({ok:true});\n"
                + "  } catch(e) { return JSON.stringify({ok:false, reason:String(e)}); }\n"
                + "})();";
    }

    /**
     * 读取当前聊天页最新一条 AI 回复的文本快照与流式输出状态。
     * 返回 JSON: {count, lastText, streaming}
     */
    public static String buildSnapshotScript(String siteId) {
        return "(function(){\n"
                + "  try {\n"
                + "    var msgSels = [\n"
                + "      '[data-message-author-role=\"assistant\"]',\n"
                + "      '.font-claude-message, .font-claude-response',\n"
                + "      'model-response, .model-response-text',\n"
                + "      '.ds-markdown, .ds-markdown--block',\n"
                + "      'article .markdown, .markdown-body, .prose',\n"
                + "      '[class*=\"assistant\" i][class*=\"message\" i], [class*=\"ai\" i][class*=\"message\" i]'\n"
                + "    ];\n"
                + "    var nodes = [];\n"
                + "    for (var i = 0; i < msgSels.length; i++) {\n"
                + "      var found = document.querySelectorAll(msgSels[i]);\n"
                + "      if (found && found.length > 0) { nodes = found; break; }\n"
                + "    }\n"
                + "    var count = nodes.length;\n"
                + "    var lastText = '';\n"
                + "    if (count > 0) {\n"
                + "      lastText = (nodes[count - 1].innerText || nodes[count - 1].textContent || '').trim();\n"
                + "    }\n"
                + "    var streaming = !!document.querySelector(\n"
                + "      'button[data-testid=\"stop-button\"], button[aria-label*=\"Stop\" i], button[aria-label*=\"停止\"]'\n"
                + "    );\n"
                + "    return JSON.stringify({count:count, lastText:lastText, streaming:streaming});\n"
                + "  } catch(e) { return JSON.stringify({count:0, lastText:'', streaming:false}); }\n"
                + "})();";
    }

    /** 解析 WebView.evaluateJavascript 返回的引号包裹 JSON 字符串 */
    public static JSONObject parseJsJson(String rawJsResult) {
        if (rawJsResult == null || rawJsResult.isEmpty() || "null".equals(rawJsResult)) return null;
        try {
            String s = rawJsResult;
            if (s.startsWith("\"") && s.endsWith("\"")) {
                // Unquote JS string literal via JSONArray wrapper
                s = new org.json.JSONArray("[" + s + "]").getString(0);
            }
            return new JSONObject(s);
        } catch (Exception e) {
            return null;
        }
    }
}
