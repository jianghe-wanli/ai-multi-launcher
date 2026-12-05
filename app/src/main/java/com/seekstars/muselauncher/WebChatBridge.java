package com.seekstars.muselauncher;

import org.json.JSONObject;

import java.net.URI;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 面向多 AI 网页版（Muse / Cue / ChatGPT / Claude / Gemini / DeepSeek / 通用聊天页）的
 * WebView JS 注入与回复抓取桥接器。
 *
 * <p>所有 build*Script 返回的 JS 都是同步求值的 IIFE，结果是一段 JSON 字符串，
 * 用 {@link #parseJsJson(String)} 解析。选择器顺序：用户自定义规则（{@link CustomSiteRule}）最先，
 * 站点专属其次，通用兜底在后。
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
            "[contenteditable=\"true\"]",
            ".ProseMirror[contenteditable]",
            "[contenteditable=\"plaintext-only\"]",
            "[role=\"textbox\"][contenteditable]:not([contenteditable=\"false\"])"
    };
    private static final String[] GENERIC_SEND = {
            "button[data-testid=\"send-button\"]",
            "button[aria-label*=\"Send\" i]",
            "button[aria-label*=\"发送\"]",
            "button[type=\"submit\"]",
            "div[role=\"button\"][aria-label*=\"Send\" i]",
            "div[role=\"button\"][aria-label*=\"发送\"]",
            "button[data-testid*=\"send\" i]",
            "button[aria-label*=\"Submit\" i], button[aria-label*=\"提交\"]",
            "button[title*=\"Send\" i], button[title*=\"发送\"]",
            "[role=\"button\"][aria-label*=\"Send\" i], [role=\"button\"][aria-label*=\"发送\"]"
    };
    private static final String[] GENERIC_MESSAGE = {
            "[data-message-author-role=\"assistant\"]",
            ".font-claude-response, .font-claude-message",
            "model-response, .model-response-text",
            ".ds-markdown, .ds-markdown--block",
            "article .markdown, .markdown-body, .prose",
            "[class*=\"assistant\" i][class*=\"message\" i], [class*=\"ai\" i][class*=\"message\" i]",
            "[data-role=\"assistant\"], [data-message-role=\"assistant\"], [data-author=\"assistant\"]",
            "[data-testid*=\"assistant\" i]",
            "[class*=\"bot\" i][class*=\"message\" i]"
    };
    private static final String[] GENERIC_STOP = {
            "button[data-testid=\"stop-button\"]",
            "button[aria-label*=\"Stop\" i]",
            "button[aria-label*=\"停止\"]",
            "button[data-testid*=\"stop\" i]",
            "button[title*=\"Stop\" i], button[title*=\"停止\"]",
            "[role=\"button\"][aria-label*=\"Stop\" i], [role=\"button\"][aria-label*=\"停止\"]"
    };
    /** 流式输出 / 正在输入指示器（不是按钮），任何平台都会检查。 */
    private static final String[] GENERIC_BUSY = {
            "[data-is-streaming=\"true\"]",
            "[data-streaming=\"true\"]",
            "[data-state=\"streaming\"], [data-status=\"streaming\"]",
            ".result-streaming",
            "[class*=\"typing-indicator\" i]",
            "[class*=\"is-streaming\" i], [class*=\"is-typing\" i]",
            "[class*=\"streaming-cursor\" i], [class*=\"blinking-cursor\" i]"
    };
    /** 回复容器里不属于正文的界面元素：读取文本时先隐藏。 */
    private static final String[] MESSAGE_CHROME = {
            "button",
            "[role=\"button\"]",
            "[role=\"toolbar\"]",
            "[role=\"menu\"]",
            "[role=\"tooltip\"]",
            ".sr-only",
            ".visually-hidden",
            ".cdk-visually-hidden",
            "message-actions",
            "[data-testid*=\"action-bar\" i]",
            "[data-testid*=\"copy\" i]",
            "[class*=\"code-block-decoration\" i]",
            "[class*=\"md-code-block-banner\" i]"
    };

    // 下列两条正则同时被 Java 与注入的 JS 使用（整行匹配、忽略大小写），只用两边通用的语法。
    private static final String THOUGHT_LINE =
            "thought for (?:\\d+(?:\\.\\d+)?\\s*(?:seconds?|secs?|s|minutes?|mins?|m|hours?|h)\\s*)+"
                    + "|thought for (?:a few seconds|a couple of seconds|a second|a moment|less than a second)"
                    + "|已(?:深度)?思考(?:\\s*[（(]?\\s*(?:用时)?\\s*\\d+\\s*秒\\s*[）)]?)?";
    private static final String NOISE_LINE = "^(?:"
            + "copy(?: code| text| message)?|copied!?|复制(?:代码)?|已复制|複製"
            + "|点赞|踩|点踩|重新生成|重试|regenerate(?: response)?|retry|try again"
            + "|share|分享|edit|编辑|read aloud|朗读|good response|bad response"
            + "|" + THOUGHT_LINE
            + ")$";
    private static final Pattern NOISE_LINE_RE =
            Pattern.compile(NOISE_LINE, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern THOUGHT_LINE_RE =
            Pattern.compile("^(?:" + THOUGHT_LINE + ")$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    /** 行首尾要忽略的空白（含 nbsp、零宽字符）；同样两边通用。 */
    private static final String EDGE_SPACE = "^[\\s\\u00a0\\u200b\\ufeff]+|[\\s\\u00a0\\u200b\\ufeff]+$";
    private static final Pattern EDGE_SPACE_RE = Pattern.compile(EDGE_SPACE);
    private static final Pattern TAIL_SPACE_RE = Pattern.compile("[\\s\\u00a0\\u200b\\ufeff]+$");

    private static final Object RULES_LOCK = new Object();
    private static final Map<String, CustomSiteRule> CUSTOM_RULES = new LinkedHashMap<>();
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
                        "div.ProseMirror[contenteditable=\"true\"]",
                        "form div[contenteditable=\"true\"]",
                        "textarea[name=\"prompt-textarea\"]",
                        "textarea[placeholder*=\"Message\" i]"};
            case SITE_CLAUDE:
                return new String[]{
                        "div.ProseMirror[contenteditable=\"true\"]",
                        "div[contenteditable=\"true\"][data-testid=\"chat-input\"]",
                        "fieldset div[contenteditable=\"true\"]",
                        "div[contenteditable=\"true\"][aria-label*=\"prompt\" i]",
                        "div[contenteditable=\"true\"][role=\"textbox\"]",
                        "[data-testid=\"chat-input\"]"};
            case SITE_GEMINI:
                return new String[]{
                        "rich-textarea div.ql-editor[contenteditable=\"true\"]",
                        "rich-textarea div[contenteditable=\"true\"]",
                        "div.ql-editor[contenteditable=\"true\"]",
                        ".text-input-field div[contenteditable=\"true\"]",
                        "div[contenteditable=\"true\"][role=\"textbox\"]",
                        "textarea[aria-label*=\"prompt\" i]"};
            case SITE_DEEPSEEK:
                return new String[]{
                        "textarea#chat-input",
                        "textarea[placeholder]",
                        "div[contenteditable=\"true\"][role=\"textbox\"]"};
            case SITE_MUSE:
            case SITE_CUE:
                return new String[]{
                        "textarea[data-testid*=\"input\" i]",
                        "form textarea",
                        "div[contenteditable=\"true\"][data-lexical-editor=\"true\"]",
                        "div.ProseMirror[contenteditable=\"true\"]",
                        "textarea[aria-label]",
                        "div[contenteditable=\"true\"][role=\"textbox\"]"};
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
                        "#composer-submit-button",
                        "button[aria-label*=\"Send prompt\" i]",
                        "form button[type=\"submit\"]"};
            case SITE_CLAUDE:
                return new String[]{
                        "button[aria-label=\"Send message\"]",
                        "fieldset button[aria-label*=\"Send\" i]",
                        "button[aria-label*=\"Send message\" i]",
                        "button[aria-label*=\"发送\"]",
                        "fieldset button[type=\"submit\"]"};
            case SITE_GEMINI:
                return new String[]{
                        "button.send-button:not(.stop)",
                        "button[aria-label*=\"Send message\" i]",
                        "button[aria-label*=\"发送\"]",
                        ".send-button-container button:not(.stop)",
                        "button[mattooltip*=\"Send\" i]"};
            case SITE_DEEPSEEK:
                return new String[]{
                        "button[type=\"submit\"]",
                        "[role=\"button\"][aria-label*=\"Send\" i]",
                        "[role=\"button\"][aria-label*=\"发送\"]"};
            case SITE_MUSE:
            case SITE_CUE:
                return new String[]{
                        "button[data-testid*=\"send\" i]",
                        "form button[type=\"submit\"]",
                        "button[aria-label*=\"Send\" i]",
                        "button[aria-label*=\"发送\"]"};
            default:
                return new String[0];
        }
    }

    private static String[] siteMessage(String site) {
        switch (site) {
            case SITE_CHATGPT:
                return new String[]{
                        "[data-message-author-role=\"assistant\"]",
                        "article[data-turn=\"assistant\"] .markdown",
                        "article[data-testid^=\"conversation-turn\"] .markdown",
                        ".agent-turn .markdown"};
            case SITE_CLAUDE:
                return new String[]{
                        ".font-claude-response",
                        ".font-claude-message",
                        "div[data-is-streaming]",
                        "[data-testid*=\"assistant\" i]"};
            case SITE_GEMINI:
                return new String[]{
                        "model-response message-content",
                        "model-response",
                        ".model-response-text",
                        "[id^=\"model-response-message-content\"]",
                        ".response-container .markdown"};
            case SITE_DEEPSEEK:
                return new String[]{
                        ".ds-markdown",
                        ".ds-markdown--block",
                        "[class*=\"ds-markdown\" i]"};
            case SITE_MUSE:
            case SITE_CUE:
                return new String[]{
                        "[data-role=\"assistant\"], [data-message-role=\"assistant\"]",
                        "[data-testid*=\"assistant\" i]",
                        "[data-author=\"assistant\"], [data-sender=\"assistant\"]",
                        "[class*=\"assistant\" i] .markdown, [class*=\"assistant\" i] .prose",
                        "[class*=\"bot-message\" i], [class*=\"ai-message\" i]"};
            default:
                return new String[0];
        }
    }

    /** “停止生成”按钮。 */
    private static String[] siteStop(String site) {
        switch (site) {
            case SITE_CHATGPT:
                return new String[]{
                        "button[data-testid=\"stop-button\"]",
                        "#composer-submit-button[aria-label*=\"Stop\" i]",
                        "button[aria-label*=\"Stop streaming\" i]",
                        "button[aria-label*=\"Stop generating\" i]"};
            case SITE_CLAUDE:
                return new String[]{
                        "button[aria-label*=\"Stop response\" i]",
                        "fieldset button[aria-label*=\"Stop\" i]"};
            case SITE_GEMINI:
                return new String[]{
                        "button.send-button.stop",
                        "button[aria-label*=\"Stop response\" i]",
                        "button[aria-label*=\"停止回答\"]",
                        "button mat-icon[fonticon=\"stop\"]",
                        "button mat-icon[data-mat-icon-name=\"stop\"]"};
            case SITE_DEEPSEEK:
                return new String[]{
                        "[role=\"button\"][aria-label*=\"Stop\" i]",
                        "[role=\"button\"][aria-label*=\"停止\"]",
                        "[role=\"button\"][class*=\"stop\" i]"};
            case SITE_MUSE:
            case SITE_CUE:
                return new String[]{
                        "button[data-testid*=\"stop\" i]",
                        "button[aria-label*=\"Stop\" i]",
                        "button[aria-label*=\"停止\"]"};
            default:
                return new String[0];
        }
    }

    /** 站点专属的流式输出 / 正在输入指示器。 */
    private static String[] siteBusy(String site) {
        switch (site) {
            case SITE_CHATGPT:
                return new String[]{
                        ".result-streaming",
                        ".result-thinking",
                        "[data-message-author-role=\"assistant\"] .streaming-animation"};
            case SITE_CLAUDE:
                return new String[]{"[data-is-streaming=\"true\"]"};
            case SITE_GEMINI:
                return new String[]{
                        "message-content[aria-busy=\"true\"]",
                        "model-response [aria-busy=\"true\"]",
                        ".response-container[aria-busy=\"true\"]"};
            case SITE_DEEPSEEK:
                return new String[]{
                        ".ds-loading",
                        ".ds-markdown [class*=\"cursor\" i]"};
            case SITE_MUSE:
            case SITE_CUE:
                return new String[]{
                        "[data-streaming=\"true\"]",
                        "[data-role=\"assistant\"][aria-busy=\"true\"], [data-message-role=\"assistant\"][aria-busy=\"true\"]",
                        "[data-state=\"streaming\"], [data-status=\"streaming\"]"};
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

    private static String strip(String line) {
        return EDGE_SPACE_RE.matcher(line).replaceAll("");
    }

    /**
     * 去掉抓到的回复文本里混入的界面文字：开头的 “Thought for 12s / 已思考” 行，以及结尾独占一行的
     * Copy / 复制 / 点赞 / 踩 / 重新生成 / Regenerate / Retry / Share / Edit / Read aloud /
     * Good response / Bad response 等。正文中间的内容、未闭合代码围栏里的行一律不动；
     * 如果整段文本都像界面文字（例如回复本身就是 “Copy”），原样返回。
     */
    public static String cleanCapturedReply(String raw) {
        if (raw == null) return "";
        String text = raw.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = text.split("\n", -1);
        int start = 0;
        int end = lines.length;
        while (start < end && strip(lines[start]).isEmpty()) start++;
        int from = start;
        while (from < end && THOUGHT_LINE_RE.matcher(strip(lines[from])).matches()) {
            from++;
            while (from < end && strip(lines[from]).isEmpty()) from++;
        }
        int to = end;
        while (to > from) {
            String t = strip(lines[to - 1]);
            if (t.isEmpty()) {
                to--;
            } else if (NOISE_LINE_RE.matcher(t).matches() && !insideOpenFence(lines, from, to - 1)) {
                to--;
            } else {
                break;
            }
        }
        if (to <= from) return strip(text);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            if (i > from) sb.append('\n');
            sb.append(lines[i]);
        }
        return TAIL_SPACE_RE.matcher(sb).replaceAll("");
    }

    /** lines[index] 是否位于一个尚未闭合的 ``` / ~~~ 代码围栏内。 */
    private static boolean insideOpenFence(String[] lines, int from, int index) {
        boolean open = false;
        for (int i = from; i < index; i++) {
            String t = strip(lines[i]);
            if (t.startsWith("```") || t.startsWith("~~~")) open = !open;
        }
        return open;
    }

    // ---------------------------------------------------------------- 自定义选择器

    /**
     * 某个站点的自定义 CSS 选择器；平台改版导致内置选择器失效时用它覆盖。
     * 三个字段都可为 null（表示该项沿用内置选择器），每个字段可以是逗号分隔的选择器列表。
     */
    public static final class CustomSiteRule {
        public final String inputSelector;
        public final String sendSelector;
        public final String replySelector;

        public CustomSiteRule(String inputSelector, String sendSelector, String replySelector) {
            this.inputSelector = clean(inputSelector);
            this.sendSelector = clean(sendSelector);
            this.replySelector = clean(replySelector);
        }

        private static String clean(String s) {
            if (s == null) return null;
            String t = s.trim();
            return t.isEmpty() ? null : t;
        }

        public boolean isEmpty() {
            return inputSelector == null && sendSelector == null && replySelector == null;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                if (inputSelector != null) o.put("inputSelector", inputSelector);
                if (sendSelector != null) o.put("sendSelector", sendSelector);
                if (replySelector != null) o.put("replySelector", replySelector);
            } catch (Exception ignored) {
            }
            return o;
        }

        public static CustomSiteRule fromJson(JSONObject o) {
            if (o == null) return null;
            return new CustomSiteRule(
                    o.optString("inputSelector", ""),
                    o.optString("sendSelector", ""),
                    o.optString("replySelector", ""));
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof CustomSiteRule)) return false;
            CustomSiteRule r = (CustomSiteRule) other;
            return eq(inputSelector, r.inputSelector) && eq(sendSelector, r.sendSelector)
                    && eq(replySelector, r.replySelector);
        }

        private static boolean eq(String a, String b) {
            return a == null ? b == null : a.equals(b);
        }

        @Override
        public int hashCode() {
            int h = inputSelector == null ? 0 : inputSelector.hashCode();
            h = 31 * h + (sendSelector == null ? 0 : sendSelector.hashCode());
            return 31 * h + (replySelector == null ? 0 : replySelector.hashCode());
        }

        @Override
        public String toString() {
            return "CustomSiteRule" + toJson();
        }
    }

    /** 设置某站点的自定义选择器（siteId 不区分大小写）；rule 为 null 或全空等同于清除。 */
    public static void setCustomSiteRule(String siteId, CustomSiteRule rule) {
        String site = norm(siteId);
        synchronized (RULES_LOCK) {
            if (rule == null || rule.isEmpty()) CUSTOM_RULES.remove(site);
            else CUSTOM_RULES.put(site, rule);
        }
    }

    /** 没有自定义规则时返回 null。 */
    public static CustomSiteRule getCustomSiteRule(String siteId) {
        synchronized (RULES_LOCK) {
            return CUSTOM_RULES.get(norm(siteId));
        }
    }

    public static void clearCustomSiteRule(String siteId) {
        synchronized (RULES_LOCK) {
            CUSTOM_RULES.remove(norm(siteId));
        }
    }

    public static void clearAllCustomSiteRules() {
        synchronized (RULES_LOCK) {
            CUSTOM_RULES.clear();
        }
    }

    /** 导出全部自定义规则：{"siteId": {"inputSelector": …, "sendSelector": …, "replySelector": …}, …} */
    public static String exportCustomRulesJson() {
        JSONObject root = new JSONObject();
        synchronized (RULES_LOCK) {
            for (Map.Entry<String, CustomSiteRule> e : CUSTOM_RULES.entrySet()) {
                try {
                    root.put(e.getKey(), e.getValue().toJson());
                } catch (Exception ignored) {
                }
            }
        }
        return root.toString();
    }

    /**
     * 用 {@link #exportCustomRulesJson()} 格式的 JSON 整体替换当前规则表。
     * 返回导入的规则条数；JSON 无法解析时返回 -1 且不改动现有规则。null / 空串视为清空。
     */
    public static int importCustomRulesJson(String json) {
        Map<String, CustomSiteRule> parsed = new LinkedHashMap<>();
        if (json != null && !json.trim().isEmpty()) {
            try {
                JSONObject root = new JSONObject(json.trim());
                Iterator<String> keys = root.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    CustomSiteRule rule = CustomSiteRule.fromJson(root.optJSONObject(key));
                    if (rule != null && !rule.isEmpty()) parsed.put(norm(key), rule);
                }
            } catch (Exception e) {
                return -1;
            }
        }
        synchronized (RULES_LOCK) {
            CUSTOM_RULES.clear();
            CUSTOM_RULES.putAll(parsed);
        }
        return parsed.size();
    }

    // ---------------------------------------------------------------- JS 片段

    private static String jsArray(String[] first, String[] second) {
        return jsArray(null, first, second);
    }

    /** custom（用户自定义选择器，可为 null）永远排在最前。 */
    private static String jsArray(String custom, String[] first, String[] second) {
        Set<String> all = new LinkedHashSet<>();
        if (custom != null) all.add(custom);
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
        CustomSiteRule rule = getCustomSiteRule(site);
        String customInput = rule == null ? null : rule.inputSelector;
        String customReply = rule == null ? null : rule.replySelector;
        return ""
                + "    var INPUT_SELS = " + jsArray(customInput, siteInput(site), GENERIC_INPUT) + ";\n"
                + "    var MSG_SELS = " + jsArray(customReply, siteMessage(site), GENERIC_MESSAGE) + ";\n"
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
        CustomSiteRule rule = getCustomSiteRule(site);
        String customSend = rule == null ? null : rule.sendSelector;
        String body = ""
                + "    var text = " + quotedText + ";\n"
                + "    var CUSTOM_SEND = " + (customSend == null ? "[]" : "[" + JSONObject.quote(customSend) + "]") + ";\n"
                + "    var SEND_SELS = " + jsArray(customSend, siteSend(site), GENERIC_SEND) + ";\n"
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
                + "      var btn = pick(CUSTOM_SEND, 12, 12) || (scope && pick(SEND_SELS, 12, 12, scope)) || pick(SEND_SELS, 12, 12);\n"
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
     * 读取当前聊天页最新一条 AI 回复的文本快照与生成状态。
     * 返回 JSON: {ok, count, lastText, streaming, generating, busy}
     * <ul>
     * <li>lastText：最新一条回复的正文，已跳过按钮 / 工具栏等界面元素并去掉结尾的界面文字行；</li>
     * <li>busy：回复容器带 aria-busy 或页面上有流式输出 / 正在输入指示器；</li>
     * <li>generating：有“停止生成”按钮或 busy，为 true 时回复还没写完，不要取走 lastText；</li>
     * <li>streaming：与 generating 相同，保留给旧调用方。</li>
     * </ul>
     */
    public static String buildSnapshotScript(String siteId) {
        String site = norm(siteId);
        StringBuilder chrome = new StringBuilder();
        for (String sel : MESSAGE_CHROME) {
            if (chrome.length() > 0) chrome.append(", ");
            chrome.append(sel);
        }
        String body = ""
                + "    var STOP_SELS = " + jsArray(siteStop(site), GENERIC_STOP) + ";\n"
                + "    var BUSY_SELS = " + jsArray(siteBusy(site), GENERIC_BUSY) + ";\n"
                + "    var CHROME_SEL = " + JSONObject.quote(chrome.toString()) + ";\n"
                + "    var NOISE_RE = new RegExp(" + JSONObject.quote(NOISE_LINE) + ", 'i');\n"
                + "    var THOUGHT_RE = new RegExp(" + JSONObject.quote("^(?:" + THOUGHT_LINE + ")$") + ", 'i');\n"
                + "    var EDGE_RE = new RegExp(" + JSONObject.quote(EDGE_SPACE) + ", 'g');\n"
                + "    function strip(s) { return String(s || '').replace(EDGE_RE, ''); }\n"
                + "    function present(el) {\n"
                + "      if (!el || el.hidden || el.getAttribute('aria-hidden') === 'true') return false;\n"
                + "      var cs = window.getComputedStyle ? window.getComputedStyle(el) : null;\n"
                + "      return !(cs && (cs.display === 'none' || cs.visibility === 'hidden'));\n"
                + "    }\n"
                + "    function anyPresent(sels, root) {\n"
                + "      for (var i = 0; i < sels.length; i++) {\n"
                + "        var found = q(sels[i], root);\n"
                + "        for (var j = 0; j < found.length; j++) { if (present(found[j])) return true; }\n"
                + "      }\n"
                + "      return false;\n"
                + "    }\n"
                // 读正文时把按钮 / 工具栏临时隐藏（读完立即恢复），这样 innerText 仍保留换行又不含界面文字
                + "    function readText(node) {\n"
                + "      var text = '';\n"
                + "      if (typeof node.innerText === 'string') {\n"
                + "        var chrome = q(CHROME_SEL, node), saved = [];\n"
                + "        try {\n"
                + "          for (var i = 0; i < chrome.length; i++) {\n"
                + "            saved.push(chrome[i].getAttribute('style'));\n"
                + "            chrome[i].style.setProperty('display', 'none', 'important');\n"
                + "          }\n"
                + "          text = node.innerText;\n"
                + "        } finally {\n"
                + "          for (var k = 0; k < saved.length; k++) {\n"
                + "            if (saved[k] === null) chrome[k].removeAttribute('style');\n"
                + "            else chrome[k].setAttribute('style', saved[k]);\n"
                + "          }\n"
                + "        }\n"
                + "      } else {\n"
                + "        var copy = node.cloneNode(true), junk = q(CHROME_SEL, copy);\n"
                + "        for (var m = 0; m < junk.length; m++) {\n"
                + "          if (junk[m].parentNode) junk[m].parentNode.removeChild(junk[m]);\n"
                + "        }\n"
                + "        text = copy.textContent;\n"
                + "      }\n"
                + "      return cleanText(text);\n"
                + "    }\n"
                + "    function cleanText(raw) {\n"
                + "      var lines = String(raw || '').replace(/\\r\\n?/g, '\\n').split('\\n');\n"
                + "      var start = 0, end = lines.length;\n"
                + "      while (start < end && strip(lines[start]) === '') start++;\n"
                + "      var from = start;\n"
                + "      while (from < end && THOUGHT_RE.test(strip(lines[from]))) {\n"
                + "        from++;\n"
                + "        while (from < end && strip(lines[from]) === '') from++;\n"
                + "      }\n"
                + "      var to = end;\n"
                + "      while (to > from) {\n"
                + "        var t = strip(lines[to - 1]);\n"
                + "        if (t === '' || NOISE_RE.test(t)) to--; else break;\n"
                + "      }\n"
                + "      if (to <= from) { from = start; to = end; }\n"
                + "      return strip(lines.slice(from, to).join('\\n'));\n"
                + "    }\n"
                + "    var nodes = messages();\n"
                + "    var count = nodes.length;\n"
                + "    var last = count > 0 ? nodes[count - 1] : null;\n"
                + "    var lastText = last ? readText(last) : '';\n"
                + "    var stopShown = anyPresent(STOP_SELS);\n"
                + "    var busy = anyPresent(BUSY_SELS);\n"
                + "    if (!busy && last) {\n"
                + "      var holder = last.closest ? last.closest('[aria-busy=\"true\"]') : null;\n"
                + "      if (holder === document.body || holder === document.documentElement) holder = null;\n"
                + "      busy = !!holder || q('[aria-busy=\"true\"]', last).length > 0;\n"
                + "    }\n"
                + "    var generating = stopShown || busy;\n"
                + "    return JSON.stringify({ok:true, count:count, lastText:lastText, streaming:generating,\n"
                + "      generating:generating, busy:busy});\n";
        return iife(site, body,
                "{ok:false, count:0, lastText:'', streaming:false, generating:false, busy:false, reason:String(e)}");
    }
}
