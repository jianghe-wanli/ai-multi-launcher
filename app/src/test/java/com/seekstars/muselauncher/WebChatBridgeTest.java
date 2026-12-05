package com.seekstars.muselauncher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

public class WebChatBridgeTest {

    private static final String[] SITES = {"muse", "cue", "chatgpt", "claude", "gemini", "deepseek"};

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
            assertTrue(js.contains("{count:count, lastText:lastText, streaming:streaming}"));
            assertTrue(js.contains("{count:0, lastText:'', streaming:false}"));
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
}
