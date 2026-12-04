package com.seekstars.muselauncher;

import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;

import java.util.Locale;

/**
 * 应用内多语言切换与规范化工具。
 *
 * <p>支持的偏好值：
 * <ul>
 *   <li>{@link #LANG_SYSTEM}：跟随系统（系统为中文时显示简体中文，其余回退英文）</li>
 *   <li>{@link #LANG_ZH}：简体中文</li>
 *   <li>{@link #LANG_EN}：English</li>
 * </ul>
 * 后续扩展其他语言时，只需新增 {@code res/values-<lang>/strings.xml} 并在本类登记即可。
 */
public final class LocaleHelper {
    public static final String LANG_SYSTEM = "system";
    public static final String LANG_ZH = "zh";
    public static final String LANG_EN = "en";

    private LocaleHelper() {}

    /** 将存储或输入的语言代码规范化为 system / zh / en。 */
    public static String normalize(String raw) {
        if (raw == null) return LANG_SYSTEM;
        String s = raw.trim().toLowerCase(Locale.ROOT).replace('_', '-');
        if (s.isEmpty() || LANG_SYSTEM.equals(s) || "auto".equals(s) || "default".equals(s)) {
            return LANG_SYSTEM;
        }
        if (s.equals(LANG_ZH) || s.startsWith("zh-")) {
            return LANG_ZH;
        }
        if (s.equals(LANG_EN) || s.startsWith("en-")) {
            return LANG_EN;
        }
        return LANG_SYSTEM;
    }

    /** 结合系统语言标签，解析最终生效的语言（zh 或 en）。 */
    public static String resolveEffectiveLanguage(String pref, String systemLanguageTag) {
        String norm = normalize(pref);
        if (LANG_ZH.equals(norm)) return LANG_ZH;
        if (LANG_EN.equals(norm)) return LANG_EN;
        if (systemLanguageTag != null) {
            String sys = systemLanguageTag.trim().toLowerCase(Locale.ROOT).replace('_', '-');
            if (sys.equals(LANG_ZH) || sys.startsWith("zh-")) {
                return LANG_ZH;
            }
        }
        return LANG_EN;
    }

    /** 转为 AppCompatDelegate.setApplicationLocales 使用的 LocaleListCompat。 */
    public static LocaleListCompat toLocaleListCompat(String pref) {
        String norm = normalize(pref);
        if (LANG_ZH.equals(norm)) {
            return LocaleListCompat.forLanguageTags("zh");
        }
        if (LANG_EN.equals(norm)) {
            return LocaleListCompat.forLanguageTags("en");
        }
        return LocaleListCompat.getEmptyLocaleList();
    }

    /** 应用语言设置；仅在目标语言列表与当前不一致时触发切换，避免无谓重建。 */
    public static boolean applyLanguage(String pref) {
        LocaleListCompat target = toLocaleListCompat(pref);
        LocaleListCompat current = AppCompatDelegate.getApplicationLocales();
        if (target.toLanguageTags().equals(current.toLanguageTags())) {
            return false;
        }
        AppCompatDelegate.setApplicationLocales(target);
        return true;
    }
}
