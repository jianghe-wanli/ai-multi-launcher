package com.seekstars.muselauncher;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class SitePresetTest {

    @Test
    public void normalizeUrl_acceptsAndFixesScheme() {
        assertEquals("https://cue.im/", SitePreset.normalizeUrl("cue.im"));
        assertEquals("https://muse.ai/chat/123", SitePreset.normalizeUrl("https://muse.ai/chat/123"));
        assertEquals("http://localhost.local:8080/app", SitePreset.normalizeUrl("http://localhost.local:8080/app"));
        assertNull(SitePreset.normalizeUrl(""));
        assertNull(SitePreset.normalizeUrl("javascript:alert(1)"));
        assertNull(SitePreset.normalizeUrl("not-a-domain"));
    }

    @Test
    public void matchByUrl_identifiesBuiltInPresets() {
        assertEquals(SitePreset.MUSE, SitePreset.matchByUrl("https://muse.ai/"));
        assertEquals(SitePreset.CUE, SitePreset.matchByUrl("https://app.cue.im/zh-cn"));
        assertEquals(SitePreset.CHATGPT, SitePreset.matchByUrl("https://chatgpt.com/c/123"));
        assertEquals(SitePreset.CLAUDE, SitePreset.matchByUrl("https://claude.ai/new"));
        assertEquals(SitePreset.GEMINI, SitePreset.matchByUrl("https://gemini.google.com/app"));
        assertEquals(SitePreset.DEEPSEEK, SitePreset.matchByUrl("https://chat.deepseek.com/"));
        assertNull(SitePreset.matchByUrl("https://perplexity.ai/"));
    }

    @Test
    public void hasLikelyLoginCookie_strictForMuseAndSmartForGeneric() {
        assertFalse(SitePreset.hasLikelyLoginCookie("https://muse.ai/", "hatch_native_auth_x=1; __cf_bm=abc"));
        assertTrue(SitePreset.hasLikelyLoginCookie("https://muse.ai/", "theme=dark; hatch_sess=token123"));

        assertFalse(SitePreset.hasLikelyLoginCookie("https://cue.im/", "__cf_bm=abc; _ga=GA1.2; theme=dark"));
        assertTrue(SitePreset.hasLikelyLoginCookie("https://cue.im/", "__cf_bm=abc; cue_session=xyz"));
        assertFalse(SitePreset.hasLikelyLoginCookie("https://cue.im/", ""));
    }

    @Test
    public void accountJsonCodec_preservesSiteAndDefaultsLegacy() {
        String legacyJson = "[{\"id\":1,\"name\":\"Muse 1\",\"avatar\":\"m\",\"proxy\":\"\",\"tags\":[]}]";
        List<Account> legacy = AccountJsonCodec.fromJsonOrNull(legacyJson);
        assertNotNull(legacy);
        assertEquals(1, legacy.size());
        assertEquals(SitePreset.ID_MUSE, legacy.get(0).siteId);
        assertEquals(SitePreset.MUSE_URL, legacy.get(0).url);

        Account cue = new Account(2, "Cue Work");
        cue.siteId = SitePreset.ID_CUE;
        cue.url = "https://cue.im/";
        cue.avatar = "C";
        String encoded = AccountJsonCodec.toJson(Arrays.asList(legacy.get(0), cue));
        List<Account> decoded = AccountJsonCodec.fromJsonOrNull(encoded);
        assertNotNull(decoded);
        assertEquals(2, decoded.size());
        assertEquals(SitePreset.ID_CUE, decoded.get(1).siteId);
        assertEquals("https://cue.im/", decoded.get(1).url);
    }

    @Test
    public void multiSiteUrlHelper_handlesCueAndCustomSites() {
        String cueUrl = "https://cue.im/";
        assertTrue(MuseUrlHelper.isAccountSitePage("https://cue.im/chat/1", cueUrl));
        assertTrue(MuseUrlHelper.isAccountSitePage("https://app.cue.im/tasks", cueUrl));
        assertFalse(MuseUrlHelper.isExternalPage("https://cue.im/chat/1", cueUrl));
        assertTrue(MuseUrlHelper.isExternalPage("https://example.com/article", cueUrl));
        assertTrue(MuseUrlHelper.isTrustedWebPermissionOrigin("https://cue.im", cueUrl));

        List<String> history = Arrays.asList(
                "https://cue.im/chat/1",
                "https://example.com/a",
                "https://example.com/b"
        );
        assertEquals(-2, MuseUrlHelper.findLastSiteHistoryStep(history, 2, cueUrl));
    }

    @Test
    public void accountsStore_addsPresetAndCustomAccounts() {
        AccountsStore store = new AccountsStore(new InMemoryStore());
        Account m1 = store.addForPreset(SitePreset.MUSE, "http://127.0.0.1:7890");
        Account c1 = store.addForPreset(SitePreset.CUE, "http://127.0.0.1:7890");
        Account c2 = store.addForPreset(SitePreset.CUE, null);
        Account custom = store.addCustom("perplexity.ai", "Perp", null);

        assertEquals("Muse 1", m1.name);
        assertEquals(SitePreset.ID_MUSE, m1.siteId);
        assertEquals("Cue 1", c1.name);
        assertEquals("https://cue.im/", c1.url);
        assertEquals("C", c1.avatar);
        assertEquals("http://127.0.0.1:7890", c1.proxy);
        assertEquals("Cue 2", c2.name);
        assertNotNull(custom);
        assertEquals("Perp", custom.name);
        assertEquals("https://perplexity.ai/", custom.url);
        assertEquals(SitePreset.ID_CUSTOM, custom.siteId);
    }

    private static final class InMemoryStore implements KeyValueStore {
        private final Map<String, Object> map = new HashMap<>();

        @Override
        public String getString(String key, String def) {
            Object v = map.get(key);
            return v instanceof String ? (String) v : def;
        }

        @Override
        public long getLong(String key, long def) {
            Object v = map.get(key);
            return v instanceof Long ? (Long) v : def;
        }

        @Override
        public boolean getBoolean(String key, boolean def) {
            Object v = map.get(key);
            return v instanceof Boolean ? (Boolean) v : def;
        }

        @Override
        public void putString(String key, String value) {
            map.put(key, value);
        }

        @Override
        public void putLong(String key, long value) {
            map.put(key, value);
        }

        @Override
        public void putBoolean(String key, boolean value) {
            map.put(key, value);
        }

        @Override
        public void putAll(Map<String, Object> values) {
            map.putAll(values);
        }

        @Override
        public boolean commitAll(Map<String, Object> values) {
            map.putAll(values);
            return true;
        }
    }
}
