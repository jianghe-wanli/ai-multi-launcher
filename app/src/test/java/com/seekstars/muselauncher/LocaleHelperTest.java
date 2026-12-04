package com.seekstars.muselauncher;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class LocaleHelperTest {

    private static final class MemoryStore implements KeyValueStore {
        private final Map<String, Object> data = new HashMap<>();

        @Override public String getString(String key, String def) {
            Object v = data.get(key);
            return v instanceof String ? (String) v : def;
        }
        @Override public long getLong(String key, long def) {
            Object v = data.get(key);
            return v instanceof Long ? (Long) v : def;
        }
        @Override public boolean getBoolean(String key, boolean def) {
            Object v = data.get(key);
            return v instanceof Boolean ? (Boolean) v : def;
        }
        @Override public void putString(String key, String val) { data.put(key, val); }
        @Override public void putLong(String key, long val) { data.put(key, val); }
        @Override public void putBoolean(String key, boolean val) { data.put(key, val); }
        @Override public void putAll(Map<String, Object> values) { data.putAll(values); }
        @Override public boolean commitAll(Map<String, Object> values) {
            data.putAll(values);
            return true;
        }
    }

    @Test
    public void normalizeHandlesVariantsAndFallbacks() {
        assertEquals(LocaleHelper.LANG_SYSTEM, LocaleHelper.normalize(null));
        assertEquals(LocaleHelper.LANG_SYSTEM, LocaleHelper.normalize(""));
        assertEquals(LocaleHelper.LANG_SYSTEM, LocaleHelper.normalize("  "));
        assertEquals(LocaleHelper.LANG_SYSTEM, LocaleHelper.normalize("system"));
        assertEquals(LocaleHelper.LANG_SYSTEM, LocaleHelper.normalize("AUTO"));
        assertEquals(LocaleHelper.LANG_SYSTEM, LocaleHelper.normalize("fr-FR"));

        assertEquals(LocaleHelper.LANG_ZH, LocaleHelper.normalize("zh"));
        assertEquals(LocaleHelper.LANG_ZH, LocaleHelper.normalize("zh-CN"));
        assertEquals(LocaleHelper.LANG_ZH, LocaleHelper.normalize("zh_CN"));
        assertEquals(LocaleHelper.LANG_ZH, LocaleHelper.normalize("ZH-Hans"));

        assertEquals(LocaleHelper.LANG_EN, LocaleHelper.normalize("en"));
        assertEquals(LocaleHelper.LANG_EN, LocaleHelper.normalize("en-US"));
        assertEquals(LocaleHelper.LANG_EN, LocaleHelper.normalize("en_GB"));
    }

    @Test
    public void resolveEffectiveLanguageFollowsSystemOrExplicit() {
        assertEquals(LocaleHelper.LANG_ZH, LocaleHelper.resolveEffectiveLanguage("zh", "en-US"));
        assertEquals(LocaleHelper.LANG_EN, LocaleHelper.resolveEffectiveLanguage("en", "zh-CN"));
        assertEquals(LocaleHelper.LANG_ZH, LocaleHelper.resolveEffectiveLanguage("system", "zh-CN"));
        assertEquals(LocaleHelper.LANG_ZH, LocaleHelper.resolveEffectiveLanguage("system", "zh_TW"));
        assertEquals(LocaleHelper.LANG_EN, LocaleHelper.resolveEffectiveLanguage("system", "en-US"));
        assertEquals(LocaleHelper.LANG_EN, LocaleHelper.resolveEffectiveLanguage("system", "ja-JP"));
        assertEquals(LocaleHelper.LANG_EN, LocaleHelper.resolveEffectiveLanguage("system", null));
    }

    @Test
    public void accountsStorePersistsLanguagePreference() {
        MemoryStore kv = new MemoryStore();
        AccountsStore store = new AccountsStore(kv);
        assertEquals(LocaleHelper.LANG_SYSTEM, store.getLanguage());

        store.setLanguage("en-US");
        assertEquals(LocaleHelper.LANG_EN, store.getLanguage());

        store.setLanguage("zh_CN");
        assertEquals(LocaleHelper.LANG_ZH, store.getLanguage());

        store.setLanguage("unknown");
        assertEquals(LocaleHelper.LANG_SYSTEM, store.getLanguage());
    }

    @Test
    public void stringResourcesHaveMatchingKeysAndPlaceholders() throws Exception {
        File enFile = new File("src/main/res/values/strings.xml");
        File zhFile = new File("src/main/res/values-zh/strings.xml");
        assertTrue("Expected values/strings.xml", enFile.exists());
        assertTrue("Expected values-zh/strings.xml", zhFile.exists());

        Map<String, String> en = parseStrings(enFile);
        Map<String, String> zh = parseStrings(zhFile);

        Set<String> enKeys = new TreeSet<>(en.keySet());
        Set<String> zhKeys = new TreeSet<>(zh.keySet());
        assertEquals("String resource keys must match between default (en) and zh", enKeys, zhKeys);

        Pattern fmt = Pattern.compile("%(?:\\d+\\$)?[sd]");
        for (String key : enKeys) {
            List<String> enPh = extractPlaceholders(fmt, en.get(key));
            List<String> zhPh = extractPlaceholders(fmt, zh.get(key));
            assertEquals("Format placeholders mismatch for key: " + key, enPh, zhPh);
        }
    }

    private static Map<String, String> parseStrings(File file) throws Exception {
        Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file);
        NodeList nodes = doc.getElementsByTagName("string");
        Map<String, String> result = new HashMap<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            result.put(el.getAttribute("name"), el.getTextContent());
        }
        return result;
    }

    private static List<String> extractPlaceholders(Pattern p, String text) {
        List<String> out = new ArrayList<>();
        Matcher m = p.matcher(text == null ? "" : text);
        while (m.find()) out.add(m.group());
        return out;
    }
}
