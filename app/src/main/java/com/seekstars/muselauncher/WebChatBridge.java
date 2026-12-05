package com.seekstars.muselauncher;

import org.json.JSONObject;

import java.net.URI;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 面向多 AI 网页版（Muse / Cue / ChatGPT / Claude / Gemini / DeepSeek / 通用聊天页）的
 * WebView JS 注入与回复抓取桥接器。
 *
 * <p>所有 build*Script 返回的 JS 都是同步求值的 IIFE，结果是一段 JSON 字符串，
 * 用 {@link #parseJsJson(String)} 解析。选择器顺序：站点专属在前，通用兜底在后。
 */
public final class WebChatBridge {

    static final String SITE_MUSE = "muse";
    static final String SITE_CUE = "cue";
    static final String SITE_CHATGPT = "chatgpt";
    static final String SITE_CLAUDE = "claude";
    static final String SITE_GEMINI = "gemini";
    static final String SITE_DEEPSEEK = "deepseek";

    // 下列正则同时被 Java 与注入的 JS 使用，只用两边通用的语法；匹配对象是 URL path。
    private static final String ID = "[A-Za-z0-9_-]";
    private static final String THREAD_CHATGPT = "^/(?:g/[^/]+/)?c/" + ID + "{6,}(?:/|$)";
    private static final String THREAD_CLAUDE = "^/chat/" + ID + "{6,}(?:/|$)";
    private static final String THREAD_GEMINI = "^/(?:u/[0-9]+/)?(?:app|gem/[^/]+)/" + ID + "{6,}(?:/|$)";
    private static final String THREAD_DEEPSEEK = "^/a/chat/s/" + ID + "{6,}(?:/|$)";
    /** Muse / Cue / 自定义站点：…/chat/<id>、…/c/<id>、…/thread/<id> 之类。 */
    private static final String THREAD_GENERIC =
            "^/(?:[^/]+/)*(?:c|chat|chats|thread|threads|conversation|conversations|session|sessions|s|t)/"
                    + "(?!new(?:/|$))" + ID + "{3,}(?:/|$)";
    /** 匹配小写化后的 path。 */
    private static final String LOGIN_PATH =
            "/(?:log-?in|sign-?in|sign_in|sign-?up|auth|oauth|authorize|sso)(?:[/._-]|$)";
    /** 匹配小写 host。 */
    private static final String LOGIN_HOST = "^(?:accounts|auth|auth0|login|sso)\\.";

    private static final Pattern LOGIN_PATH_RE = Pattern.compile(LOGIN_PATH);
    private static final Pattern LOGIN_HOST_RE = Pattern.compile(LOGIN_HOST);

    private static final String[] GENERIC_INPUT = {
            "textarea[placeholder]",
            "textarea",
            "div[contenteditable=\"true\"][role=\"textbox\"]",
            "div[contenteditable=\"true\"]",
            "[contenteditable=\"true\"]"
    };
    private static final String[] GENERIC_SEND = {
            "button[data-testid=\"send-button\"]",
            "button[aria-label*=\"Send\" i]",
            "button[aria-label*=\"发送\"]",
            "button[type=\"submit\"]",
            "div[role=\"button\"][aria-label*=\"Send\" i]",
            "div[role=\"button\"][aria-label*=\"发送\"]"
    };
    private static final String[] GENERIC_MESSAGE = {
            "[data-message-author-role=\"assistant\"]",
            ".font-claude-response, .font-claude-message",
            "model-response, .model-response-text",
            ".ds-markdown, .ds-markdown--block",
            "article .markdown, .markdown-body, .prose",
            "[class*=\"assistant\" i][class*=\"message\" i], [class*=\"ai\" i][class*=\"message\" i]"
    };
    private static final String[] GENERIC_STOP = {
            "button[data-testid=\"stop-button\"]",
            "button[aria-label*=\"Stop\" i]",
            "button[aria-label*=\"停止\"]"
    };
    private static final String[] GENERIC_NEW_CHAT = {
            "[data-testid*=\"new-chat\" i]",
            "a[aria-label*=\"New chat\" i], button[aria-label*=\"New chat\" i]",
            "a[aria-label*=\"New conversation\" i], button[aria-label*=\"New conversation\" i]",
            "[aria-label*=\"新建对话\"], [aria-label*=\"新对话\"], [aria-label*=\"新聊天\"]",
            "[title*=\"New chat\" i], [title*=\"新建对话\"], [title*=\"新对话\"]"
    };

    private WebChatBridge() {
    }

    // ---------------------------------------------------------------- 站点表

    private static String norm(String siteId) {
        return siteId == null ? "" : siteId.trim().toLowerCase(Locale.ROOT);
    }

    private static String[] siteInput(String site) {
        switch (site) {
            case SITE_CHATGPT:
                return new String[]{
                        "#prompt-textarea",
                        "textarea[data-testid=\"prompt-textarea\"]",
                        "div.ProseMirror[contenteditable=\"true\"]"};
            case SITE_CLAUDE:
                return new String[]{
                        "div.ProseMirror[contenteditable=\"true\"]",
                        "div[contenteditable=\"true\"][data-testid=\"chat-input\"]",
                        "fieldset div[contenteditable=\"true\"]"};
            case SITE_GEMINI:
                return new String[]{
                        "rich-textarea div.ql-editor[contenteditable=\"true\"]",
                        "rich-textarea div[contenteditable=\"true\"]",
                        "div.ql-editor[contenteditable=\"true\"]"};
            case SITE_DEEPSEEK:
                return new String[]{
                        "textarea#chat-input",
                        "textarea[placeholder]"};
            case SITE_MUSE:
            case SITE_CUE:
                return new String[]{
                        "textarea[data-testid*=\"input\" i]",
                        "form textarea",
                        "div[contenteditable=\"true\"][data-lexical-editor=\"true\"]",
                        "div.ProseMirror[contenteditable=\"true\"]"};
            default:
                return new String[]{
                        "#prompt-textarea",
                        "div.ProseMirror[contenteditable=\"true\"]",
                        "rich-textarea div[contenteditable=\"true\"]"};
        }
    }

    private static String[] siteSend(String site) {
        switch (site) {
            case SITE_CHATGPT:
                return new String[]{
                        "button[data-testid=\"send-button\"]",
                        "#composer-submit-button"};
            case SITE_CLAUDE:
                return new String[]{
                        "button[aria-label=\"Send message\"]",
                        "fieldset button[aria-label*=\"Send\" i]"};
            case SITE_GEMINI:
                return new String[]{
                        "button.send-button",
                        "button[aria-label*=\"Send message\" i]",
                        "button[aria-label*=\"发送\"]"};
            default:
                return new String[0];
        }
    }

    private static String[] siteMessage(String site) {
        switch (site) {
            case SITE_CHATGPT:
                return new String[]{"[data-message-author-role=\"assistant\"]"};
            case SITE_CLAUDE:
                return new String[]{".font-claude-response", ".font-claude-message"};
            case SITE_GEMINI:
                return new String[]{"model-response message-content", "model-response", ".model-response-text"};
            case SITE_DEEPSEEK:
                return new String[]{".ds-markdown"};
            case SITE_MUSE:
            case SITE_CUE:
                return new String[]{
                        "[data-role=\"assistant\"], [data-message-role=\"assistant\"]",
                        "[data-testid*=\"assistant\" i]"};
            default:
                return new String[0];
        }
    }

    private static String[] siteStop(String site) {
        switch (site) {
            case SITE_CLAUDE:
                return new String[]{"[data-is-streaming=\"true\"]", "button[aria-label*=\"Stop response\" i]"};
            case SITE_GEMINI:
                return new String[]{"button.send-button.stop", "button[aria-label*=\"Stop response\" i]"};
            default:
                return new String[0];
        }
    }

    private static String[] siteNewChat(String site) {
        switch (site) {
            case SITE_CHATGPT:
                return new String[]{
                        "[data-testid=\"create-new-chat-button\"]",
                        "button[aria-label=\"New chat\"]"};
            case SITE_CLAUDE:
                return new String[]{"a[href=\"/new\"]"};
            case SITE_GEMINI:
                return new String[]{
                        "[data-test-id=\"new-chat-button\"] button",
                        "button[aria-label*=\"New chat\" i]",
                        "button[aria-label*=\"发起新对话\"]"};
            default:
                return new String[0];
        }
    }

    private static String[] siteHosts(String site) {
        switch (site) {
            case SITE_MUSE:
                return new String[]{"muse.ai"};
            case SITE_CUE:
                return new String[]{"cue.im"};
            case SITE_CHATGPT:
                return new String[]{"chatgpt.com", "chat.openai.com"};
            case SITE_CLAUDE:
                return new String[]{"claude.ai"};
            case SITE_GEMINI:
                return new String[]{"gemini.google.com"};
            case SITE_DEEPSEEK:
                return new String[]{"chat.deepseek.com"};
            default:
                return new String[0];
        }
    }

    private static String threadPattern(String site) {
        switch (site) {
            case SITE_CHATGPT:
                return THREAD_CHATGPT;
            case SITE_CLAUDE:
                return THREAD_CLAUDE;
            case SITE_GEMINI:
                return THREAD_GEMINI;
            case SITE_DEEPSEEK:
                return THREAD_DEEPSEEK;
            default:
                return THREAD_GENERIC;
        }
    }

    /**
     * 该平台“干净的新对话”入口地址；未知站点返回 null（JS 侧会退回到当前 origin 的根路径）。
     */
    public static String newChatUrl(String siteId) {
        switch (norm(siteId)) {
            case SITE_MUSE:
                return "https://muse.ai/";
            case SITE_CUE:
                return "https://cue.im/";
            case SITE_CHATGPT:
                return "https://chatgpt.com/";
            case SITE_CLAUDE:
                return "https://claude.ai/new";
            case SITE_GEMINI:
                return "https://gemini.google.com/app";
            case SITE_DEEPSEEK:
                return "https://chat.deepseek.com/";
            default:
                return null;
        }
    }

    // ---------------------------------------------------------------- 纯 Java 辅助

    /**
     * url 是否指向某个具体会话线程（而不是首页 / 新对话页 / 登录页）。
     * 已知平台还要求 host 属于该平台；未知 siteId 用通用路径规则判断。
     */
    public static boolean isSpecificThreadUrl(String siteId, String url) {
        if (url == null) return false;
        String site = norm(siteId);
        String host;
        String path;
        try {
            URI uri = new URI(url.trim());
            String scheme = uri.getScheme();
            if (scheme == null) return false;
            scheme = scheme.toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) return false;
            host = uri.getHost();
            path = uri.getRawPath();
        } catch (Exception e) {
            return false;
        }
        if (host == null || host.isEmpty()) return false;
        host = host.toLowerCase(Locale.ROOT);
        if (path == null || path.isEmpty()) path = "/";

        String[] hosts = siteHosts(site);
        if (hosts.length > 0) {
            boolean hostOk = false;
            for (String h : hosts) {
                if (host.equals(h) || host.endsWith("." + h)) {
                    hostOk = true;
                    break;
                }
            }
            if (!hostOk) return false;
        }
        if (LOGIN_HOST_RE.matcher(host).find()) return false;
        if (LOGIN_PATH_RE.matcher(path.toLowerCase(Locale.ROOT)).find()) return false;
        return Pattern.compile(threadPattern(site)).matcher(path).find();
    }

    /** 解析 WebView.evaluateJavascript 返回的引号包裹 JSON 字符串 */
    public static JSONObject parseJsJson(String rawJsResult) {
        if (rawJsResult == null) return null;
        String s = rawJsResult.trim();
        if (s.isEmpty() || "null".equals(s) || "undefined".equals(s)) return null;
        try {
            if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
                // Unquote JS string literal via JSONArray wrapper
                s = new org.json.JSONArray("[" + s + "]").getString(0);
            }
            return new JSONObject(s);
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- JS 片段

    private static String jsArray(String[] first, String[] second) {
        Set<String> all = new LinkedHashSet<>();
        for (String s : first) all.add(s);
        for (String s : second) all.add(s);
        StringBuilder sb = new StringBuilder("[");
        boolean head = true;
        for (String s : all) {
            if (!head) sb.append(',');
            sb.append(JSONObject.quote(s));
            head = false;
        }
        return sb.append(']').toString();
    }

    /** 所有脚本共用的 DOM 工具函数。 */
    private static String jsCommon(String site) {
        return ""
                + "    var INPUT_SELS = " + jsArray(siteInput(site), GENERIC_INPUT) + ";\n"
                + "    var MSG_SELS = " + jsArray(siteMessage(site), GENERIC_MESSAGE) + ";\n"
                + "    var THREAD_RE = new RegExp(" + JSONObject.quote(threadPattern(site)) + ");\n"
                + "    var LOGIN_PATH_RE = new RegExp(" + JSONObject.quote(LOGIN_PATH) + ");\n"
                + "    var LOGIN_HOST_RE = new RegExp(" + JSONObject.quote(LOGIN_HOST) + ");\n"
                + "    function q(sel, root) {\n"
                + "      try { return (root || document).querySelectorAll(sel); } catch (e) { return []; }\n"
                + "    }\n"
                + "    function shown(el, minW, minH) {\n"
                + "      if (!el || !el.getBoundingClientRect) return false;\n"
                + "      var r = el.getBoundingClientRect();\n"
                + "      if (r.width < minW || r.height < minH) return false;\n"
                + "      var cs = window.getComputedStyle ? window.getComputedStyle(el) : null;\n"
                + "      return !(cs && (cs.display === 'none' || cs.visibility === 'hidden'));\n"
                + "    }\n"
                + "    function enabled(el) {\n"
                + "      return !el.disabled && !el.readOnly && el.getAttribute('aria-disabled') !== 'true';\n"
                + "    }\n"
                + "    function pick(sels, minW, minH, root) {\n"
                + "      for (var i = 0; i < sels.length; i++) {\n"
                + "        var cand = q(sels[i], root);\n"
                + "        for (var j = cand.length - 1; j >= 0; j--) {\n"
                + "          if (shown(cand[j], minW, minH) && enabled(cand[j])) return cand[j];\n"
                + "        }\n"
                + "      }\n"
                + "      return null;\n"
                + "    }\n"
                + "    function findInput() { return pick(INPUT_SELS, 40, 16); }\n"
                + "    function messages() {\n"
                + "      for (var i = 0; i < MSG_SELS.length; i++) {\n"
                + "        var found = q(MSG_SELS[i]);\n"
                + "        if (!found.length) continue;\n"
                + "        var out = [];\n"
                + "        for (var j = 0; j < found.length; j++) {\n"
                + "          var p = found[j].parentElement, nested = false;\n"
                + "          while (p && !nested) { nested = p.matches && p.matches(MSG_SELS[i]); p = p.parentElement; }\n"
                + "          if (!nested) out.push(found[j]);\n"
                + "        }\n"
                + "        if (out.length) return out;\n"
                + "      }\n"
                + "      return [];\n"
                + "    }\n"
                + "    function loginUrl() {\n"
                + "      return LOGIN_HOST_RE.test(String(location.hostname).toLowerCase())\n"
                + "          || LOGIN_PATH_RE.test(String(location.pathname).toLowerCase());\n"
                + "    }\n";
    }

    private static String iife(String site, String body, String errorJson) {
        return "(function(){\n"
                + "  try {\n"
                + jsCommon(site)
                + body
                + "  } catch(e) { return JSON.stringify(" + errorJson + "); }\n"
                + "})();";
    }

    // ---------------------------------------------------------------- 脚本

    /**
     * 探测页面是否已可发消息，用来替代切换 WebView 后的固定等待。
     * 返回 JSON: {ready, hasInput, loginLikely, readyState, url}；
     * ready = DOM 已 interactive/complete 且有可见可用的输入框且不像登录页。
     */
    public static String buildReadyProbeScript(String siteId) {
        String site = norm(siteId);
        String body = ""
                + "    var rs = document.readyState;\n"
                + "    var domReady = rs === 'interactive' || rs === 'complete';\n"
                + "    var hasInput = !!findInput();\n"
                + "    var loginLikely = loginUrl();\n"
                + "    if (!loginLikely && !hasInput) {\n"
                + "      loginLikely = !!pick(['input[type=\"password\"]'], 20, 10);\n"
                + "      if (!loginLikely) {\n"
                + "        var cta = q('a, button, [role=\"button\"]');\n"
                + "        var re = /^(log ?in|sign ?in|sign ?up|get started|continue with .{1,20}|登录|登入|登錄|注册|註冊|登录 ?\\/ ?注册|立即登录)$/i;\n"
                + "        for (var i = 0; i < cta.length && i < 400 && !loginLikely; i++) {\n"
                + "          var t = (cta[i].innerText || cta[i].textContent || '').trim();\n"
                + "          if (t.length <= 40 && re.test(t) && shown(cta[i], 20, 10)) loginLikely = true;\n"
                + "        }\n"
                + "      }\n"
                + "    }\n"
                + "    return JSON.stringify({ready: domReady && hasInput && !loginLikely, hasInput: hasInput,\n"
                + "      loginLikely: loginLikely, readyState: rs, url: location.href});\n";
        return iife(site, body,
                "{ready:false, hasInput:false, loginLikely:false, readyState:'', url:'', reason:String(e)}");
    }

    /**
     * 让页面进入一个全新的对话，避免不同群聊房间共用同一条网页会话。
     * 返回 JSON: {ok, action, url}，action 取值：
     * already_new（当前已是空白新对话）、clicked（点了“新建对话”）、navigated（跳转到新对话入口，
     * 页面会重新加载，调用方需重新探测就绪）、error。
     */
    public static String buildNewChatScript(String siteId) {
        String site = norm(siteId);
        String baseUrl = newChatUrl(site);
        String body = ""
                + "    var BTN_SELS = " + jsArray(siteNewChat(site), GENERIC_NEW_CHAT) + ";\n"
                + "    var HOSTS = " + jsArray(siteHosts(site), new String[0]) + ";\n"
                + "    var BASE = " + (baseUrl == null ? "null" : JSONObject.quote(baseUrl)) + ";\n"
                + "    var path = String(location.pathname);\n"
                + "    var host = String(location.hostname).toLowerCase(), onSite = false;\n"
                + "    for (var h = 0; h < HOSTS.length; h++) {\n"
                + "      if (host === HOSTS[h] || host.slice(-(HOSTS[h].length + 1)) === '.' + HOSTS[h]) onSite = true;\n"
                + "    }\n"
                + "    var usable = !loginUrl() && (HOSTS.length === 0 || onSite);\n"
                + "    if (usable && !THREAD_RE.test(path) && findInput() && messages().length === 0) {\n"
                + "      return JSON.stringify({ok:true, action:'already_new', url:location.href});\n"
                + "    }\n"
                + "    var btn = usable ? pick(BTN_SELS, 12, 12) : null;\n"
                + "    if (!btn && usable) {\n"
                + "      var re = /^(new chat|new conversation|新建对话|新对话|开启新对话|发起新对话|新聊天|新建聊天)$/i;\n"
                + "      var cand = q('a, button, [role=\"button\"]');\n"
                + "      for (var i = 0; i < cand.length && i < 600; i++) {\n"
                + "        var t = (cand[i].innerText || cand[i].textContent || '').trim();\n"
                + "        if (t.length <= 24 && re.test(t) && shown(cand[i], 12, 12) && enabled(cand[i])) { btn = cand[i]; break; }\n"
                + "      }\n"
                + "    }\n"
                + "    if (btn) {\n"
                + "      btn.click();\n"
                + "      return JSON.stringify({ok:true, action:'clicked', url:location.href});\n"
                + "    }\n"
                + "    var target = BASE;\n"
                + "    if (!target) {\n"
                + "      target = location.origin + '/';\n"
                + "    } else if (onSite) {\n"
                + "      var tail = BASE.replace(/^https?:\\/\\/[^\\/]+/, '');\n"
                + "      var acct = /^\\/u\\/[0-9]+(?=\\/)/.exec(path);\n"
                + "      target = location.origin + (acct ? acct[0] : '') + tail;\n"
                + "    }\n"
                + "    location.assign(target);\n"
                + "    return JSON.stringify({ok:true, action:'navigated', url:target});\n";
        return iife(site, body, "{ok:false, action:'error', url:'', reason:String(e)}");
    }

    /** 读取当前页面地址。返回 JSON: {url} */
    public static String buildCurrentUrlScript() {
        return "(function(){\n"
                + "  try { return JSON.stringify({url: String(window.location.href)}); }\n"
                + "  catch(e) { return JSON.stringify({url:''}); }\n"
                + "})();";
    }

    /** 生成向当前 WebView 输入框填词并触发发送的 JS（返回 JSON: {ok, reason}） */
    public static String buildSendScript(String siteId, String promptText) {
        String site = norm(siteId);
        String quotedText = JSONObject.quote(promptText != null ? promptText : "");
        String body = ""
                + "    var text = " + quotedText + ";\n"
                + "    var SEND_SELS = " + jsArray(siteSend(site), GENERIC_SEND) + ";\n"
                + "    var el = findInput();\n"
                + "    if (!el) return JSON.stringify({ok:false, reason: loginUrl() ? 'login_required' : 'no_input'});\n"
                + "    el.focus();\n"
                + "    if (el.tagName === 'TEXTAREA' || el.tagName === 'INPUT') {\n"
                // React 受控输入框：必须走原生 value setter，否则 React 的值追踪器会吞掉这次修改
                + "      var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;\n"
                + "      var setter = Object.getOwnPropertyDescriptor(proto, 'value');\n"
                + "      if (setter && setter.set) setter.set.call(el, text); else el.value = text;\n"
                + "      el.dispatchEvent(new Event('input', {bubbles:true}));\n"
                + "      el.dispatchEvent(new Event('change', {bubbles:true}));\n"
                + "    } else {\n"
                // ProseMirror / Lexical / Quill：先选中编辑器内全部内容，再按“用户输入”的路径写入
                + "      var norm = function(s) { return String(s || '').replace(/\\s+/g, ''); };\n"
                + "      var want = norm(text);\n"
                + "      var has = function() { return want === '' || norm(el.innerText || el.textContent).indexOf(want) >= 0; };\n"
                + "      var sel = window.getSelection ? window.getSelection() : null;\n"
                + "      if (sel && document.createRange) {\n"
                + "        var range = document.createRange();\n"
                + "        range.selectNodeContents(el);\n"
                + "        sel.removeAllRanges();\n"
                + "        sel.addRange(range);\n"
                + "      }\n"
                + "      var done = false;\n"
                + "      try { done = document.execCommand('insertText', false, text) && has(); } catch (e1) {}\n"
                + "      if (!done) {\n"
                + "        try {\n"
                + "          el.dispatchEvent(new InputEvent('beforeinput', {bubbles:true, cancelable:true, inputType:'insertText', data:text}));\n"
                + "          done = has();\n"
                + "        } catch (e2) {}\n"
                + "      }\n"
                + "      if (!done) {\n"
                + "        try {\n"
                + "          var dt = new DataTransfer();\n"
                + "          dt.setData('text/plain', text);\n"
                + "          el.dispatchEvent(new ClipboardEvent('paste', {bubbles:true, cancelable:true, clipboardData:dt}));\n"
                + "          done = has();\n"
                + "        } catch (e3) {}\n"
                + "      }\n"
                + "      if (!done) {\n"
                + "        while (el.firstChild) el.removeChild(el.firstChild);\n"
                + "        var lines = text.split('\\n');\n"
                + "        for (var li = 0; li < lines.length; li++) {\n"
                + "          var pEl = document.createElement('p');\n"
                + "          if (lines[li]) pEl.textContent = lines[li]; else pEl.appendChild(document.createElement('br'));\n"
                + "          el.appendChild(pEl);\n"
                + "        }\n"
                + "        el.dispatchEvent(new InputEvent('input', {bubbles:true, inputType:'insertText', data:text}));\n"
                + "      }\n"
                + "    }\n"
                // 发送按钮通常在框架处理完 input 事件后才启用，轮询几次再退回到回车
                + "    var tries = 0;\n"
                + "    var scope = el.closest ? el.closest('form') : null;\n"
                + "    var fire = function() {\n"
                + "      var btn = (scope && pick(SEND_SELS, 12, 12, scope)) || pick(SEND_SELS, 12, 12);\n"
                + "      if (btn) { btn.click(); return; }\n"
                + "      if (++tries < 8) { setTimeout(fire, 150); return; }\n"
                + "      var opts = {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true, cancelable:true};\n"
                + "      el.dispatchEvent(new KeyboardEvent('keydown', opts));\n"
                + "      el.dispatchEvent(new KeyboardEvent('keypress', opts));\n"
                + "      el.dispatchEvent(new KeyboardEvent('keyup', opts));\n"
                + "    };\n"
                + "    setTimeout(fire, 180);\n"
                + "    return JSON.stringify({ok:true});\n";
        return iife(site, body, "{ok:false, reason:String(e)}");
    }

    /**
     * 读取当前聊天页最新一条 AI 回复的文本快照与流式输出状态。
     * 返回 JSON: {count, lastText, streaming}
     */
    public static String buildSnapshotScript(String siteId) {
        String site = norm(siteId);
        String body = ""
                + "    var STOP_SELS = " + jsArray(siteStop(site), GENERIC_STOP) + ";\n"
                + "    var nodes = messages();\n"
                + "    var count = nodes.length;\n"
                + "    var lastText = '';\n"
                + "    if (count > 0) {\n"
                + "      lastText = (nodes[count - 1].innerText || nodes[count - 1].textContent || '').trim();\n"
                + "    }\n"
                + "    var streaming = false;\n"
                + "    for (var i = 0; i < STOP_SELS.length && !streaming; i++) {\n"
                + "      streaming = q(STOP_SELS[i]).length > 0;\n"
                + "    }\n"
                + "    return JSON.stringify({count:count, lastText:lastText, streaming:streaming});\n";
        return iife(site, body, "{count:0, lastText:'', streaming:false}");
    }
}
