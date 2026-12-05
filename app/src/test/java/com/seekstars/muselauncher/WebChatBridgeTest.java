package com.seekstars.muselauncher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

public class WebChatBridgeTest {

    private static final String[] SITES = {"muse", "cue", "chatgpt", "claude", "gemini", "deepseek"};
    private static final String[] SITES_AND_FALLBACK =
            {"muse", "cue", "chatgpt", "claude", "gemini", "deepseek", "custom", null};

    @Before
    @After
    public void resetCustomRules() {
        WebChatBridge.clearAllCustomSiteRules();
    }

    // ---------------------------------------------------------------- parseJsJson

    @Test
    public void parseJsJson_quotedJsonString() {
        JSONObject o = WebChatBridge.parseJsJson("\"{\\\"ok\\\":true,\\\"reason\\\":\\\"a\\\\nb\\\"}\"");
        assertNotNull(o);
        assertTrue(o.optBoolean("ok"));
        assertEquals("a\nb", o.optString("reason"));
    }

    @Test
    public void parseJsJson_quotedJsonWithUnicodeEscapes() {
        JSONObject o = WebChatBridge.parseJsJson("\"{\\\"lastText\\\":\\\"\\u4f60\\u597d \\u003Cb>\\\",\\\"count\\\":2}\"");
        assertNotNull(o);
        assertEquals("你好 <b>", o.optString("lastText"));
        assertEquals(2, o.optInt("count"));
    }

    @Test
    public void parseJsJson_unquotedJson() {
        JSONObject o = WebChatBridge.parseJsJson(" {\"count\":3,\"streaming\":false} ");
        assertNotNull(o);
        assertEquals(3, o.optInt("count"));
        assertFalse(o.optBoolean("streaming", true));
    }

    @Test
    public void parseJsJson_nullEmptyMalformed() {
        assertNull(WebChatBridge.parseJsJson(null));
        assertNull(WebChatBridge.parseJsJson(""));
        assertNull(WebChatBridge.parseJsJson("   "));
        assertNull(WebChatBridge.parseJsJson("null"));
        assertNull(WebChatBridge.parseJsJson("undefined"));
        assertNull(WebChatBridge.parseJsJson("\""));
        assertNull(WebChatBridge.parseJsJson("\"not json\""));
        assertNull(WebChatBridge.parseJsJson("{broken"));
        assertNull(WebChatBridge.parseJsJson("\"{\\\"ok\\\":\""));
        assertNull(WebChatBridge.parseJsJson("[1,2]"));
        assertNull(WebChatBridge.parseJsJson("42"));
    }

    // ---------------------------------------------------------------- isSpecificThreadUrl

    @Test
    public void threadUrl_chatgpt() {
        assertTrue(WebChatBridge.isSpecificThreadUrl("chatgpt",
                "https://chatgpt.com/c/67f1a2b3-1234-8001-9abc-0123456789ab"));
        assertTrue(WebChatBridge.isSpecificThreadUrl("chatgpt",
                "https://chatgpt.com/g/g-abc123-helper/c/67f1a2b3-1234-8001-9abc-0123456789ab"));
        assertTrue(WebChatBridge.isSpecificThreadUrl("ChatGPT",
                "https://chat.openai.com/c/67f1a2b3-1234?model=gpt-4o#x"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("chatgpt", "https://chatgpt.com/"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("chatgpt", "https://chatgpt.com"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("chatgpt", "https://chatgpt.com/?model=gpt-4o"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("chatgpt", "https://chatgpt.com/c/"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("chatgpt", "https://chatgpt.com/gpts"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("chatgpt", "https://chatgpt.com/auth/login"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("chatgpt", "https://auth.openai.com/log-in"));
    }

    @Test
    public void threadUrl_claude() {
        assertTrue(WebChatBridge.isSpecificThreadUrl("claude",
                "https://claude.ai/chat/0b1c2d3e-4f50-6172-8394-a5b6c7d8e9f0"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("claude", "https://claude.ai/"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("claude", "https://claude.ai/new"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("claude", "https://claude.ai/chats"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("claude", "https://claude.ai/login?returnTo=%2Fchat%2Fabcdef12"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("claude", "https://claude.ai/project/0b1c2d3e"));
    }

    @Test
    public void threadUrl_gemini() {
        assertTrue(WebChatBridge.isSpecificThreadUrl("gemini", "https://gemini.google.com/app/1a2b3c4d5e6f7a8b"));
        assertTrue(WebChatBridge.isSpecificThreadUrl("gemini", "https://gemini.google.com/u/1/app/1a2b3c4d5e6f7a8b"));
        assertTrue(WebChatBridge.isSpecificThreadUrl("gemini", "https://gemini.google.com/gem/coach/1a2b3c4d5e6f7a8b"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("gemini", "https://gemini.google.com/"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("gemini", "https://gemini.google.com/app"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("gemini", "https://gemini.google.com/u/1/app/"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("gemini",
                "https://accounts.google.com/v3/signin/identifier?continue=https%3A%2F%2Fgemini.google.com%2Fapp%2F1a2b3c4d"));
    }

    @Test
    public void threadUrl_deepseek() {
        assertTrue(WebChatBridge.isSpecificThreadUrl("deepseek",
                "https://chat.deepseek.com/a/chat/s/9f8e7d6c-5b4a-3210-fedc-ba9876543210"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("deepseek", "https://chat.deepseek.com/"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("deepseek", "https://chat.deepseek.com/a/chat"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("deepseek", "https://chat.deepseek.com/sign_in"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("deepseek", "https://www.deepseek.com/a/chat/s/9f8e7d6c-5b4a"));
    }

    @Test
    public void threadUrl_museAndCue() {
        assertTrue(WebChatBridge.isSpecificThreadUrl("muse", "https://muse.ai/chat/c100?ref=1#top"));
        assertTrue(WebChatBridge.isSpecificThreadUrl("muse", "https://app.muse.ai/space/demo/chat/c200"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("muse", "https://muse.ai/"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("muse", "https://muse.ai/chat"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("muse", "https://muse.ai/chat/new"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("muse", "https://muse.ai/login"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("muse", "https://muse.ai/space/demo"));

        assertTrue(WebChatBridge.isSpecificThreadUrl("cue", "https://cue.im/chat/8fj29dk3"));
        assertTrue(WebChatBridge.isSpecificThreadUrl("cue", "https://cue.im/c/8fj29dk3/"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("cue", "https://cue.im/"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("cue", "https://cue.im/signin"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("cue", "https://cue.im/auth/callback/chat/8fj29dk3"));
    }

    @Test
    public void threadUrl_rejectsWrongHostBadSchemeAndGarbage() {
        String thread = "https://chatgpt.com/c/67f1a2b3-1234-8001";
        assertFalse(WebChatBridge.isSpecificThreadUrl("claude", thread));
        assertFalse(WebChatBridge.isSpecificThreadUrl("chatgpt", "https://evilchatgpt.com/c/67f1a2b3-1234-8001"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("chatgpt", "about:blank"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("chatgpt", "javascript:void(0)"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("chatgpt", "file:///c/67f1a2b3-1234-8001"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("chatgpt", "/c/67f1a2b3-1234-8001"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("chatgpt", "not a url"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("chatgpt", ""));
        assertFalse(WebChatBridge.isSpecificThreadUrl("chatgpt", null));
    }

    @Test
    public void threadUrl_unknownSiteUsesGenericRule() {
        assertTrue(WebChatBridge.isSpecificThreadUrl(null, "https://chat.example.com/conversation/abc123"));
        assertTrue(WebChatBridge.isSpecificThreadUrl("custom", "http://example.com/app/thread/42x/"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("custom", "https://example.com/"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("custom", "https://example.com/pricing"));
        assertFalse(WebChatBridge.isSpecificThreadUrl("custom", "https://example.com/login/chat/abc123"));
    }

    @Test
    public void newChatUrl_isNeverAThreadUrl() {
        for (String site : SITES) {
            String url = WebChatBridge.newChatUrl(site);
            assertNotNull(site, url);
            assertTrue(site, url.startsWith("https://"));
            assertFalse(site, WebChatBridge.isSpecificThreadUrl(site, url));
        }
        assertNull(WebChatBridge.newChatUrl("custom"));
        assertNull(WebChatBridge.newChatUrl(null));
    }

    // ---------------------------------------------------------------- 脚本生成

    private static void assertWellFormedScript(String label, String js) {
        assertNotNull(label, js);
        assertTrue(label, js.startsWith("(function(){"));
        assertTrue(label, js.endsWith("})();"));
        assertTrue(label, js.contains("JSON.stringify("));
        assertBalanced(label, js);
    }

    /** 忽略字符串与正则字面量后，括号必须成对。 */
    private static void assertBalanced(String label, String js) {
        java.util.ArrayDeque<Character> stack = new java.util.ArrayDeque<>();
        char quote = 0;
        boolean regex = false;
        boolean inClass = false;
        char prevSig = '(';
        for (int i = 0; i < js.length(); i++) {
            char c = js.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) quote = 0;
                continue;
            }
            if (regex) {
                if (c == '\\') i++;
                else if (c == '[') inClass = true;
                else if (c == ']') inClass = false;
                else if (c == '/' && !inClass) regex = false;
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '/' && "(,=:[!&|?{};".indexOf(prevSig) >= 0) {
                regex = true;
            } else if (c == '(' || c == '[' || c == '{') {
                stack.push(c);
            } else if (c == ')' || c == ']' || c == '}') {
                assertFalse(label + " unbalanced at " + i, stack.isEmpty());
                char open = stack.pop();
                assertEquals(label + " mismatched at " + i, open == '(' ? ')' : open == '[' ? ']' : '}', c);
            }
            if (!Character.isWhitespace(c)) prevSig = c;
        }
        assertEquals(label + " unterminated string", 0, quote);
        assertFalse(label + " unterminated regex", regex);
        assertTrue(label + " unclosed brackets", stack.isEmpty());
    }

    private static void assertBefore(String label, String js, String first, String second) {
        int a = js.indexOf(first);
        int b = js.indexOf(second);
        assertTrue(label + " missing " + first, a >= 0);
        assertTrue(label + " missing " + second, b >= 0);
        assertTrue(label + ": " + first + " should precede " + second, a < b);
    }

    @Test
    public void readyProbeScript_sanity() {
        for (String site : new String[]{"muse", "cue", "chatgpt", "claude", "gemini", "deepseek", "custom", null}) {
            String js = WebChatBridge.buildReadyProbeScript(site);
            assertWellFormedScript("probe:" + site, js);
            for (String key : new String[]{"ready:", "hasInput:", "loginLikely:", "readyState:", "url:"}) {
                assertTrue(key, js.contains(key));
            }
            assertTrue(js.contains("document.readyState"));
            assertTrue(js.contains("'interactive'"));
            assertTrue(js.contains("'complete'"));
            assertTrue(js.contains("input[type=\"password\"]"));
            assertTrue(js.contains("log-?in"));
            assertTrue(js.contains("textarea"));
        }
    }

    @Test
    public void scripts_putSiteSelectorsBeforeGenericOnes() {
        String generic = "\"textarea\"";
        assertBefore("chatgpt", WebChatBridge.buildReadyProbeScript("chatgpt"), "#prompt-textarea", generic);
        assertBefore("claude", WebChatBridge.buildSendScript("claude", "x"), "div.ProseMirror", generic);
        assertBefore("gemini", WebChatBridge.buildSendScript("gemini", "x"), "rich-textarea div.ql-editor", generic);
        assertBefore("deepseek", WebChatBridge.buildSendScript("deepseek", "x"), "textarea#chat-input", generic);
        assertBefore("muse", WebChatBridge.buildSendScript("muse", "x"), "form textarea", generic);
        assertBefore("cue", WebChatBridge.buildNewChatScript("cue"), "data-lexical-editor", generic);

        assertBefore("deepseek msg", WebChatBridge.buildSnapshotScript("deepseek"),
                "\".ds-markdown\"", "data-message-author-role");
        assertBefore("gemini msg", WebChatBridge.buildSnapshotScript("gemini"),
                "model-response message-content", "data-message-author-role");
        assertBefore("claude msg", WebChatBridge.buildSnapshotScript("claude"),
                "\".font-claude-response\"", "data-message-author-role");
        assertBefore("chatgpt send", WebChatBridge.buildSendScript("chatgpt", "x"),
                "#composer-submit-button", "button[type=\\\"submit\\\"]");
        assertBefore("claude new", WebChatBridge.buildNewChatScript("claude"),
                "a[href=\\\"/new\\\"]", "data-testid*=\\\"new-chat\\\"");
    }

    @Test
    public void sendScript_embedsPromptSafelyAndHandlesBothEditorKinds() {
        String prompt = "第一行\n\"quoted\" 'single' \\ back </script> \u2028 end";
        for (String site : new String[]{"muse", "cue", "chatgpt", "claude", "gemini", "deepseek", "custom", null}) {
            String js = WebChatBridge.buildSendScript(site, prompt);
            assertWellFormedScript("send:" + site, js);
            assertTrue(js.contains("var text = " + JSONObject.quote(prompt) + ";"));
            // React 受控 textarea
            assertTrue(js.contains("HTMLTextAreaElement.prototype"));
            assertTrue(js.contains("new Event('input', {bubbles:true})"));
            assertTrue(js.contains("new Event('change', {bubbles:true})"));
            // contenteditable 编辑器
            assertTrue(js.contains("execCommand('insertText'"));
            assertTrue(js.contains("'beforeinput'"));
            assertTrue(js.contains("selectNodeContents"));
            assertTrue(js.contains("no_input"));
            assertTrue(js.contains("key:'Enter'"));
        }
        // 原始换行不能出现在 JS 字符串字面量里
        String line = WebChatBridge.buildSendScript("chatgpt", "a\nb");
        assertTrue(line.contains("var text = \"a\\nb\";"));
    }

    @Test
    public void sendScript_nullPromptBecomesEmptyString() {
        String js = WebChatBridge.buildSendScript("chatgpt", null);
        assertWellFormedScript("send:null", js);
        assertTrue(js.contains("var text = \"\";"));
    }

    @Test
    public void snapshotScript_sanity() {
        for (String site : new String[]{"muse", "cue", "chatgpt", "claude", "gemini", "deepseek", "custom", null}) {
            String js = WebChatBridge.buildSnapshotScript(site);
            assertWellFormedScript("snapshot:" + site, js);
            assertTrue(js.contains("{ok:true, count:count, lastText:lastText, streaming:generating,"));
            assertTrue(js.contains("generating:generating, busy:busy}"));
            assertTrue(js.contains(
                    "{ok:false, count:0, lastText:'', streaming:false, generating:false, busy:false, reason:String(e)}"));
            assertTrue(js.contains("stop-button"));
            assertTrue(js.contains("data-message-author-role"));
        }
    }

    @Test
    public void newChatScript_sanity() {
        for (String site : SITES) {
            String js = WebChatBridge.buildNewChatScript(site);
            assertWellFormedScript("newChat:" + site, js);
            assertTrue(site, js.contains("var BASE = " + JSONObject.quote(WebChatBridge.newChatUrl(site)) + ";"));
            for (String action : new String[]{"already_new", "clicked", "navigated", "error"}) {
                assertTrue(action, js.contains("action:'" + action + "'"));
            }
            assertTrue(js.contains("location.assign(target)"));
            assertTrue(js.contains("新建对话"));
        }
        String custom = WebChatBridge.buildNewChatScript("custom");
        assertWellFormedScript("newChat:custom", custom);
        assertTrue(custom.contains("var BASE = null;"));
        assertTrue(custom.contains("var HOSTS = [];"));
    }

    @Test
    public void currentUrlScript_sanity() {
        String js = WebChatBridge.buildCurrentUrlScript();
        assertWellFormedScript("url", js);
        assertTrue(js.contains("window.location.href"));
        assertTrue(js.contains("{url:"));
    }

    @Test
    public void scripts_areCaseInsensitiveOnSiteId() {
        assertEquals(WebChatBridge.buildSnapshotScript("gemini"), WebChatBridge.buildSnapshotScript(" Gemini "));
        assertEquals(WebChatBridge.buildNewChatScript("deepseek"), WebChatBridge.buildNewChatScript("DEEPSEEK"));
    }

    // ---------------------------------------------------------------- 生成中检测

    /** 取出脚本里 `var NAME = [...]` 这一行。 */
    private static String jsVar(String js, String name) {
        String head = "var " + name + " = ";
        int a = js.indexOf(head);
        assertTrue("missing " + name, a >= 0);
        int b = js.indexOf('\n', a);
        return js.substring(a + head.length(), b);
    }

    @Test
    public void snapshotScript_reportsGeneratingOnAllSites() {
        for (String site : SITES_AND_FALLBACK) {
            String js = WebChatBridge.buildSnapshotScript(site);
            String label = "snapshot:" + site;
            // 停止按钮：通用兜底在所有站点都有
            String stop = jsVar(js, "STOP_SELS");
            assertTrue(label, stop.contains("button[data-testid=\\\"stop-button\\\"]"));
            assertTrue(label, stop.contains("button[aria-label*=\\\"Stop\\\" i]"));
            assertTrue(label, stop.contains("button[aria-label*=\\\"停止\\\"]"));
            assertTrue(label, stop.contains("[role=\\\"button\\\"][aria-label*=\\\"Stop\\\" i]"));
            // 流式 / 正在输入指示器
            String busy = jsVar(js, "BUSY_SELS");
            assertTrue(label, busy.contains("[data-is-streaming=\\\"true\\\"]"));
            assertTrue(label, busy.contains(".result-streaming"));
            assertTrue(label, busy.contains("typing-indicator"));
            // aria-busy 只看最后一条回复及其祖先 / 后代
            assertTrue(label, js.contains("last.closest('[aria-busy=\"true\"]')"));
            assertTrue(label, js.contains("q('[aria-busy=\"true\"]', last)"));
            assertTrue(label, js.contains("var stopShown = anyPresent(STOP_SELS);"));
            assertTrue(label, js.contains("var busy = anyPresent(BUSY_SELS);"));
            assertTrue(label, js.contains("var generating = stopShown || busy;"));
            // 隐藏的停止按钮不算
            assertTrue(label, js.contains("cs.display === 'none' || cs.visibility === 'hidden'"));
        }
    }

    @Test
    public void snapshotScript_siteSpecificStopAndBusySelectors() {
        String[][] expected = {
                {"chatgpt", "STOP_SELS", "#composer-submit-button[aria-label*=\\\"Stop\\\" i]"},
                {"chatgpt", "STOP_SELS", "Stop streaming"},
                {"chatgpt", "BUSY_SELS", ".result-thinking"},
                {"claude", "STOP_SELS", "button[aria-label*=\\\"Stop response\\\" i]"},
                {"claude", "BUSY_SELS", "[data-is-streaming=\\\"true\\\"]"},
                {"gemini", "STOP_SELS", "button.send-button.stop"},
                {"gemini", "STOP_SELS", "mat-icon[fonticon=\\\"stop\\\"]"},
                {"gemini", "BUSY_SELS", "message-content[aria-busy=\\\"true\\\"]"},
                {"deepseek", "STOP_SELS", "[role=\\\"button\\\"][class*=\\\"stop\\\" i]"},
                {"deepseek", "BUSY_SELS", ".ds-loading"},
                {"muse", "STOP_SELS", "button[data-testid*=\\\"stop\\\" i]"},
                {"muse", "BUSY_SELS", "[data-streaming=\\\"true\\\"]"},
                {"cue", "STOP_SELS", "button[data-testid*=\\\"stop\\\" i]"},
                {"cue", "BUSY_SELS", "[data-role=\\\"assistant\\\"][aria-busy=\\\"true\\\"]"},
        };
        for (String[] e : expected) {
            String line = jsVar(WebChatBridge.buildSnapshotScript(e[0]), e[1]);
            assertTrue(e[0] + " " + e[1] + " missing " + e[2], line.contains(e[2]));
        }
        // 站点专属排在通用兜底之前
        assertBefore("chatgpt stop", jsVar(WebChatBridge.buildSnapshotScript("chatgpt"), "STOP_SELS"),
                "#composer-submit-button", "button[title*=");
        assertBefore("gemini stop", jsVar(WebChatBridge.buildSnapshotScript("gemini"), "STOP_SELS"),
                "button.send-button.stop", "stop-button");
        assertBefore("deepseek busy", jsVar(WebChatBridge.buildSnapshotScript("deepseek"), "BUSY_SELS"),
                ".ds-loading", ".result-streaming");
    }

    @Test
    public void snapshotScript_skipsButtonsAndToolbarsWhenReadingText() {
        for (String site : SITES_AND_FALLBACK) {
            String js = WebChatBridge.buildSnapshotScript(site);
            String chrome = jsVar(js, "CHROME_SEL");
            for (String sel : new String[]{"button", "[role=\\\"button\\\"]", "[role=\\\"toolbar\\\"]", ".sr-only"}) {
                assertTrue(sel, chrome.contains(sel));
            }
            // 正文容器（pre / code）不能被当成界面元素
            assertFalse(chrome.contains("pre"));
            assertFalse(chrome.matches(".*(^|[\\s,\"])code([\\s,\"]|$).*"));
            assertTrue(js.contains("var lastText = last ? readText(last) : '';"));
            // 临时隐藏后必须恢复原 style
            assertTrue(js.contains("style.setProperty('display', 'none', 'important')"));
            assertBefore("restore", js, "} finally {", "chrome[k].removeAttribute('style')");
            assertTrue(js.contains("chrome[k].setAttribute('style', saved[k])"));
            assertTrue(js.contains("var NOISE_RE = new RegExp("));
            assertTrue(js.contains("thought for"));
            assertTrue(js.contains("重新生成"));
        }
    }

    @Test
    public void selectors_coverResilientFallbacksOnAllSites() {
        for (String site : SITES_AND_FALLBACK) {
            String send = WebChatBridge.buildSendScript(site, "x");
            String input = jsVar(send, "INPUT_SELS");
            assertTrue(site + " textarea", input.contains("\"textarea\""));
            assertTrue(site + " contenteditable", input.contains("[contenteditable=\\\"true\\\"]"));
            assertTrue(site + " ProseMirror", input.contains("ProseMirror"));
            assertTrue(site + " textbox", input.contains("[role=\\\"textbox\\\"]"));
            String btn = jsVar(send, "SEND_SELS");
            assertTrue(site + " submit", btn.contains("button[type=\\\"submit\\\"]"));
            assertTrue(site + " aria Send", btn.contains("button[aria-label*=\\\"Send\\\" i]"));
            assertTrue(site + " aria 发送", btn.contains("button[aria-label*=\\\"发送\\\"]"));
            assertTrue(site + " send testid", btn.contains("send-button"));
            String msg = jsVar(WebChatBridge.buildSnapshotScript(site), "MSG_SELS");
            assertTrue(site + " msg", msg.contains("data-message-author-role"));
            assertTrue(site + " msg", msg.contains(".ds-markdown"));
            assertTrue(site + " msg", msg.contains("model-response"));
            assertTrue(site + " msg", msg.contains(".font-claude-response"));
        }
        assertTrue(jsVar(WebChatBridge.buildSendScript("gemini", "x"), "SEND_SELS")
                .startsWith("[\"button.send-button:not(.stop)\""));
        assertTrue(jsVar(WebChatBridge.buildSendScript("deepseek", "x"), "SEND_SELS")
                .startsWith("[\"button[type=\\\"submit\\\"]\""));
        assertTrue(jsVar(WebChatBridge.buildSendScript("muse", "x"), "SEND_SELS")
                .startsWith("[\"button[data-testid*=\\\"send\\\" i]\""));
    }

    // ---------------------------------------------------------------- cleanCapturedReply

    @Test
    public void cleanCapturedReply_nullAndPlainText() {
        assertEquals("", WebChatBridge.cleanCapturedReply(null));
        assertEquals("", WebChatBridge.cleanCapturedReply(""));
        assertEquals("", WebChatBridge.cleanCapturedReply("  \n \n"));
        assertEquals("你好，世界", WebChatBridge.cleanCapturedReply("你好，世界"));
        assertEquals("line 1\n\nline 2", WebChatBridge.cleanCapturedReply("\n\nline 1\r\n\r\nline 2\n\n"));
    }

    @Test
    public void cleanCapturedReply_stripsEachTrailingNoiseLine() {
        String[] noise = {
                "Copy", "copy", "COPY", "Copy code", "Copy text", "Copied!", "复制", "复制代码", "已复制",
                "点赞", "踩", "点踩", "重新生成", "重试", "Regenerate", "Regenerate response", "Retry", "Try again",
                "Share", "分享", "Edit", "编辑", "Read aloud", "朗读", "Good response", "Bad response",
                "Thought for 8s", "Thought for 12 seconds", "Thought for 1m 5s", "Thought for a few seconds",
                "已思考", "已深度思考（用时 12 秒）", "已思考 (用时 3 秒)",
                "  Copy  ", "\u00a0复制\u200b"
        };
        for (String n : noise) {
            assertEquals(n, "答案是 42。", WebChatBridge.cleanCapturedReply("答案是 42。\n" + n));
            assertEquals(n, "答案是 42。", WebChatBridge.cleanCapturedReply("答案是 42。\n\n" + n + "\n  \n"));
        }
    }

    @Test
    public void cleanCapturedReply_stripsStackedTrailingToolbar() {
        String raw = "第一段\n\n第二段\n\nCopy\nGood response\nBad response\nRead aloud\nShare\nRegenerate\n";
        assertEquals("第一段\n\n第二段", WebChatBridge.cleanCapturedReply(raw));
        assertEquals("好的。", WebChatBridge.cleanCapturedReply("好的。\n复制\n点赞\n踩\n重新生成\n分享"));
        assertEquals("Done.", WebChatBridge.cleanCapturedReply("Done.\r\nCopy\r\nRetry\r\nEdit\r\n"));
    }

    @Test
    public void cleanCapturedReply_stripsLeadingThoughtLine() {
        assertEquals("Answer", WebChatBridge.cleanCapturedReply("Thought for 23s\n\nAnswer\nCopy"));
        assertEquals("回答", WebChatBridge.cleanCapturedReply("已深度思考（用时 5 秒）\n回答"));
        // 只有“思考”行会从开头去掉，其它词不动
        assertEquals("Copy\nthis file to /tmp", WebChatBridge.cleanCapturedReply("Copy\nthis file to /tmp"));
        assertEquals("Share\nyour screen", WebChatBridge.cleanCapturedReply("Share\nyour screen"));
    }

    @Test
    public void cleanCapturedReply_keepsNoiseWordsInsideSentencesAndMiddleLines() {
        String[] keep = {
            "Click Copy to continue",
            "Copy the file, then Retry.",
            "请点击复制按钮",
            "Copy\nis the first step",
            "Step 1\nCopy\nStep 2",
            "I thought for 5s about it",
            "Thought for food",
            "Copy code:",
            "- Edit\n- Share\n- Done",
            "Edit: fixed typo"
        };
        for (String k : keep) {
            assertEquals(k, k, WebChatBridge.cleanCapturedReply(k));
        }
    }

    @Test
    public void cleanCapturedReply_preservesCodeBlocks() {
        String code = "示例：\n\n```python\ndef retry():\n    copy = 1\n    return copy\n```";
        assertEquals(code, WebChatBridge.cleanCapturedReply(code));
        assertEquals(code, WebChatBridge.cleanCapturedReply(code + "\nCopy code\nRegenerate"));

        // 围栏内与围栏之间的噪音词是正文
        String inner = "```\nCopy\nRetry\n```\nafter";
        assertEquals(inner, WebChatBridge.cleanCapturedReply(inner));

        // 尚未闭合的围栏（流式输出中途）里，结尾的 Copy / Retry 属于代码
        String open = "```sh\necho start\nRetry\nCopy";
        assertEquals(open, WebChatBridge.cleanCapturedReply(open));
        String tilde = "~~~\nShare";
        assertEquals(tilde, WebChatBridge.cleanCapturedReply(tilde));

        // 缩进与空行保持原样
        String indented = "```java\nif (x) {\n\n    y();\n}\n```";
        assertEquals(indented, WebChatBridge.cleanCapturedReply(indented + "\n\n复制代码\n"));

        // 以围栏结尾：围栏行不是噪音，后面的工具栏才是
        assertEquals("```\nls\n```", WebChatBridge.cleanCapturedReply("```\nls\n```\n复制\n重新生成"));
    }

    @Test
    public void cleanCapturedReply_neverReturnsEmptyForNoiseOnlyReply() {
        assertEquals("Copy", WebChatBridge.cleanCapturedReply("Copy"));
        assertEquals("重新生成", WebChatBridge.cleanCapturedReply("  重新生成\n"));
        assertEquals("Edit\nShare", WebChatBridge.cleanCapturedReply("Edit\nShare"));
        assertEquals("Thought for 3s\n\nRetry", WebChatBridge.cleanCapturedReply("Thought for 3s\n\nRetry\n"));
    }

    @Test
    public void cleanCapturedReply_isIdempotent() {
        String raw = "Thought for 9s\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\n**done**\nCopy\n点赞\n";
        String once = WebChatBridge.cleanCapturedReply(raw);
        assertEquals("| a | b |\n|---|---|\n| 1 | 2 |\n\n**done**", once);
        assertEquals(once, WebChatBridge.cleanCapturedReply(once));
    }

    // ---------------------------------------------------------------- CustomSiteRule

    private static final String C_INPUT = "#my-input, textarea.custom[data-x=\"1\"]";
    private static final String C_SEND = "button.my-send";
    private static final String C_REPLY = "div.my-reply > .body";

    private static String quoted(String sel) {
        return JSONObject.quote(sel);
    }

    @Test
    public void customRule_trimsAndTreatsBlankAsNull() {
        WebChatBridge.CustomSiteRule rule = new WebChatBridge.CustomSiteRule("  #in  ", "", "   ");
        assertEquals("#in", rule.inputSelector);
        assertNull(rule.sendSelector);
        assertNull(rule.replySelector);
        assertFalse(rule.isEmpty());
        assertTrue(new WebChatBridge.CustomSiteRule(null, " ", "").isEmpty());
        assertEquals(new WebChatBridge.CustomSiteRule("#in", null, null), rule);
        assertEquals(new WebChatBridge.CustomSiteRule("#in", null, null).hashCode(), rule.hashCode());
        assertFalse(rule.equals(new WebChatBridge.CustomSiteRule("#in", "b", null)));
    }

    @Test
    public void customRule_registrySetGetClear() {
        assertNull(WebChatBridge.getCustomSiteRule("chatgpt"));
        WebChatBridge.CustomSiteRule rule = new WebChatBridge.CustomSiteRule(C_INPUT, C_SEND, C_REPLY);
        WebChatBridge.setCustomSiteRule(" ChatGPT ", rule);
        assertEquals(rule, WebChatBridge.getCustomSiteRule("chatgpt"));
        assertEquals(rule, WebChatBridge.getCustomSiteRule("CHATGPT"));
        assertNull(WebChatBridge.getCustomSiteRule("claude"));

        WebChatBridge.clearCustomSiteRule("Chatgpt");
        assertNull(WebChatBridge.getCustomSiteRule("chatgpt"));

        // null / 全空规则等同于清除
        WebChatBridge.setCustomSiteRule("claude", rule);
        WebChatBridge.setCustomSiteRule("claude", null);
        assertNull(WebChatBridge.getCustomSiteRule("claude"));
        WebChatBridge.setCustomSiteRule("claude", rule);
        WebChatBridge.setCustomSiteRule("claude", new WebChatBridge.CustomSiteRule("", null, " "));
        assertNull(WebChatBridge.getCustomSiteRule("claude"));

        WebChatBridge.setCustomSiteRule("gemini", rule);
        WebChatBridge.setCustomSiteRule("deepseek", rule);
        WebChatBridge.clearAllCustomSiteRules();
        assertNull(WebChatBridge.getCustomSiteRule("gemini"));
        assertEquals("{}", WebChatBridge.exportCustomRulesJson());
    }

    @Test
    public void customRule_takesPriorityInAllThreeScriptsOnEverySite() {
        for (String site : SITES_AND_FALLBACK) {
            String before = WebChatBridge.buildSendScript(site, "x");
            WebChatBridge.setCustomSiteRule(site, new WebChatBridge.CustomSiteRule(C_INPUT, C_SEND, C_REPLY));
            String label = "site:" + site;

            String send = WebChatBridge.buildSendScript(site, "hi");
            assertWellFormedScript(label, send);
            assertTrue(label, jsVar(send, "INPUT_SELS").startsWith("[" + quoted(C_INPUT) + ","));
            assertTrue(label, jsVar(send, "SEND_SELS").startsWith("[" + quoted(C_SEND) + ","));
            assertEquals(label, "[" + quoted(C_SEND) + "];", jsVar(send, "CUSTOM_SEND"));
            // 自定义发送按钮先于 form 内的内置按钮被尝试
            assertBefore(label, send, "pick(CUSTOM_SEND, 12, 12)", "pick(SEND_SELS, 12, 12, scope)");

            String snap = WebChatBridge.buildSnapshotScript(site);
            assertWellFormedScript(label, snap);
            assertTrue(label, jsVar(snap, "MSG_SELS").startsWith("[" + quoted(C_REPLY) + ","));
            assertTrue(label, jsVar(snap, "INPUT_SELS").startsWith("[" + quoted(C_INPUT) + ","));

            String probe = WebChatBridge.buildReadyProbeScript(site);
            assertWellFormedScript(label, probe);
            assertTrue(label, jsVar(probe, "INPUT_SELS").startsWith("[" + quoted(C_INPUT) + ","));

            String newChat = WebChatBridge.buildNewChatScript(site);
            assertWellFormedScript(label, newChat);
            assertTrue(label, jsVar(newChat, "MSG_SELS").startsWith("[" + quoted(C_REPLY) + ","));

            // 内置选择器仍作为兜底保留
            assertTrue(label, jsVar(send, "INPUT_SELS").contains("\"textarea\""));
            assertTrue(label, jsVar(send, "SEND_SELS").contains("button[type=\\\"submit\\\"]"));
            assertTrue(label, jsVar(snap, "MSG_SELS").contains("data-message-author-role"));

            // 清除后脚本恢复原样
            WebChatBridge.clearCustomSiteRule(site);
            assertEquals(label, before, WebChatBridge.buildSendScript(site, "x"));
            assertEquals(label, "[];", jsVar(before, "CUSTOM_SEND"));
        }
    }

    @Test
    public void customRule_partialRuleOnlyOverridesGivenFields() {
        String sendBefore = WebChatBridge.buildSendScript("claude", "x");
        String snapBefore = WebChatBridge.buildSnapshotScript("claude");
        WebChatBridge.setCustomSiteRule("claude", new WebChatBridge.CustomSiteRule(null, null, C_REPLY));

        String send = WebChatBridge.buildSendScript("claude", "x");
        assertEquals(jsVar(sendBefore, "INPUT_SELS"), jsVar(send, "INPUT_SELS"));
        assertEquals(jsVar(sendBefore, "SEND_SELS"), jsVar(send, "SEND_SELS"));
        assertEquals("[];", jsVar(send, "CUSTOM_SEND"));
        String snap = WebChatBridge.buildSnapshotScript("claude");
        assertTrue(jsVar(snap, "MSG_SELS").startsWith("[" + quoted(C_REPLY) + ",\".font-claude-response\""));
        assertFalse(snapBefore.contains("div.my-reply"));
    }

    @Test
    public void customRule_doesNotLeakToOtherSites() {
        WebChatBridge.setCustomSiteRule("gemini", new WebChatBridge.CustomSiteRule(C_INPUT, C_SEND, C_REPLY));
        for (String site : new String[]{"muse", "cue", "chatgpt", "claude", "deepseek", "custom", null}) {
            assertFalse(WebChatBridge.buildSendScript(site, "x").contains("my-send"));
            assertFalse(WebChatBridge.buildSnapshotScript(site).contains("my-reply"));
            assertFalse(WebChatBridge.buildReadyProbeScript(site).contains("my-input"));
        }
        assertTrue(WebChatBridge.buildSendScript("Gemini", "x").contains("my-send"));
    }

    @Test
    public void customRule_selectorIsEmbeddedAsSafeJsString() {
        String nasty = "div[title=\"a'b\\\\c\"] </script>\n.x";
        WebChatBridge.setCustomSiteRule("deepseek", new WebChatBridge.CustomSiteRule(nasty, nasty, nasty));
        String send = WebChatBridge.buildSendScript("deepseek", "x");
        String snap = WebChatBridge.buildSnapshotScript("deepseek");
        assertWellFormedScript("nasty send", send);
        assertWellFormedScript("nasty snap", snap);
        assertWellFormedScript("nasty probe", WebChatBridge.buildReadyProbeScript("deepseek"));
        assertTrue(jsVar(send, "INPUT_SELS").startsWith("[" + quoted(nasty) + ","));
        assertTrue(jsVar(snap, "MSG_SELS").startsWith("[" + quoted(nasty) + ","));
        assertFalse(send.contains("</script>"));
    }

    @Test
    public void customRules_jsonRoundTrip() throws Exception {
        WebChatBridge.CustomSiteRule full = new WebChatBridge.CustomSiteRule(C_INPUT, C_SEND, C_REPLY);
        WebChatBridge.CustomSiteRule partial = new WebChatBridge.CustomSiteRule(null, "按钮.发送", null);
        WebChatBridge.setCustomSiteRule("chatgpt", full);
        WebChatBridge.setCustomSiteRule("DeepSeek", partial);

        String json = WebChatBridge.exportCustomRulesJson();
        JSONObject root = new JSONObject(json);
        assertEquals(2, root.length());
        assertEquals(C_INPUT, root.getJSONObject("chatgpt").getString("inputSelector"));
        assertEquals(C_SEND, root.getJSONObject("chatgpt").getString("sendSelector"));
        assertEquals(C_REPLY, root.getJSONObject("chatgpt").getString("replySelector"));
        assertEquals("按钮.发送", root.getJSONObject("deepseek").getString("sendSelector"));
        assertFalse(root.getJSONObject("deepseek").has("inputSelector"));

        String snapWith = WebChatBridge.buildSnapshotScript("chatgpt");
        WebChatBridge.clearAllCustomSiteRules();
        assertNull(WebChatBridge.getCustomSiteRule("chatgpt"));

        assertEquals(2, WebChatBridge.importCustomRulesJson(json));
        assertEquals(full, WebChatBridge.getCustomSiteRule("chatgpt"));
        assertEquals(partial, WebChatBridge.getCustomSiteRule("deepseek"));
        assertEquals(snapWith, WebChatBridge.buildSnapshotScript("chatgpt"));
        assertEquals(new JSONObject(json).toString(), new JSONObject(WebChatBridge.exportCustomRulesJson()).toString());
    }

    @Test
    public void customRules_importReplacesExistingAndNormalizesKeys() {
        WebChatBridge.setCustomSiteRule("muse", new WebChatBridge.CustomSiteRule("#old", null, null));
        int n = WebChatBridge.importCustomRulesJson(
                "{\" Claude \":{\"replySelector\":\" .r \"},\"cue\":{},\"gemini\":\"oops\",\"x\":{\"other\":1}}");
        assertEquals(1, n);
        assertNull(WebChatBridge.getCustomSiteRule("muse"));
        assertNull(WebChatBridge.getCustomSiteRule("cue"));
        assertNull(WebChatBridge.getCustomSiteRule("gemini"));
        assertEquals(new WebChatBridge.CustomSiteRule(null, null, ".r"), WebChatBridge.getCustomSiteRule("claude"));
    }

    @Test
    public void customRules_importInvalidKeepsExistingAndEmptyClears() {
        WebChatBridge.CustomSiteRule rule = new WebChatBridge.CustomSiteRule("#in", null, null);
        WebChatBridge.setCustomSiteRule("muse", rule);
        assertEquals(-1, WebChatBridge.importCustomRulesJson("{broken"));
        assertEquals(-1, WebChatBridge.importCustomRulesJson("[1,2]"));
        assertEquals(rule, WebChatBridge.getCustomSiteRule("muse"));

        assertEquals(0, WebChatBridge.importCustomRulesJson("{}"));
        assertNull(WebChatBridge.getCustomSiteRule("muse"));
        WebChatBridge.setCustomSiteRule("muse", rule);
        assertEquals(0, WebChatBridge.importCustomRulesJson(null));
        assertNull(WebChatBridge.getCustomSiteRule("muse"));
        WebChatBridge.setCustomSiteRule("muse", rule);
        assertEquals(0, WebChatBridge.importCustomRulesJson("  "));
        assertNull(WebChatBridge.getCustomSiteRule("muse"));
    }

    @Test
    public void customRules_registryIsThreadSafe() throws Exception {
        final int threads = 8;
        final int rounds = 300;
        final CountDownLatch go = new CountDownLatch(1);
        final AtomicInteger errors = new AtomicInteger();
        List<Thread> pool = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            final int id = t;
            Thread th = new Thread(() -> {
                try {
                    go.await();
                    for (int i = 0; i < rounds; i++) {
                        String site = "site" + id;
                        WebChatBridge.setCustomSiteRule(site,
                                new WebChatBridge.CustomSiteRule("#in" + i, "#send" + i, "#reply" + i));
                        new JSONObject(WebChatBridge.exportCustomRulesJson());
                        WebChatBridge.buildSnapshotScript(SITES[i % SITES.length]);
                        WebChatBridge.CustomSiteRule got = WebChatBridge.getCustomSiteRule(site);
                        if (got == null || !("#in" + i).equals(got.inputSelector)) errors.incrementAndGet();
                        if (i % 7 == 0) WebChatBridge.clearCustomSiteRule("shared");
                        else WebChatBridge.setCustomSiteRule("shared", got);
                    }
                } catch (Throwable e) {
                    errors.incrementAndGet();
                }
            });
            pool.add(th);
            th.start();
        }
        go.countDown();
        for (Thread th : pool) th.join(30000);
        assertEquals(0, errors.get());
        for (int t = 0; t < threads; t++) {
            assertEquals("#in" + (rounds - 1), WebChatBridge.getCustomSiteRule("site" + t).inputSelector);
        }
    }

    @Test
    public void existingPublicApi_stillBehavesWithoutCustomRules() {
        for (String site : SITES_AND_FALLBACK) {
            assertFalse(WebChatBridge.buildSendScript(site, "x").contains("my-"));
            assertEquals("[];", jsVar(WebChatBridge.buildSendScript(site, "x"), "CUSTOM_SEND"));
            assertTrue(WebChatBridge.buildSnapshotScript(site).contains("streaming:generating"));
        }
    }
}
