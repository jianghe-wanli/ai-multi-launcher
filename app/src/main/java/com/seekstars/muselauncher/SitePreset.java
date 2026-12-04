package com.seekstars.muselauncher;

import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Built-in AI platform presets and generic site/cookie helpers (pure Java, unit-testable).
 */
public final class SitePreset {

    public static final String ID_MUSE = "muse";
    public static final String ID_CUE = "cue";
    public static final String ID_CHATGPT = "chatgpt";
    public static final String ID_CLAUDE = "claude";
    public static final String ID_GEMINI = "gemini";
    public static final String ID_DEEPSEEK = "deepseek";
    public static final String ID_CUSTOM = "custom";

    public static final String MUSE_URL = "https://muse.ai/";

    public final String id;
    public final String label;
    public final String url;
    public final String defaultAvatar;
    public final String baseDomain;
    public final List<String> authCookieMarkers;

    private SitePreset(String id, String label, String url, String defaultAvatar,
                       String baseDomain, String... authCookieMarkers) {
        this.id = id;
        this.label = label;
        this.url = url;
        this.defaultAvatar = defaultAvatar;
        this.baseDomain = baseDomain;
        this.authCookieMarkers = Collections.unmodifiableList(Arrays.asList(authCookieMarkers));
    }

    public static final SitePreset MUSE = new SitePreset(
            ID_MUSE, "Muse", MUSE_URL, "m", "muse.ai", "hatch_sess=");
    public static final SitePreset CUE = new SitePreset(
            ID_CUE, "Cue", "https://cue.im/", "C", "cue.im",
            "session=", "session_id=", "access_token=", "auth_token=", "sid=");
    public static final SitePreset CHATGPT = new SitePreset(
            ID_CHATGPT, "ChatGPT", "https://chatgpt.com/", "G", "chatgpt.com",
            "__Secure-next-auth.session-token=", "__Secure-next-auth.session-token.0=");
    public static final SitePreset CLAUDE = new SitePreset(
            ID_CLAUDE, "Claude", "https://claude.ai/", "Cl", "claude.ai", "sessionKey=");
    public static final SitePreset GEMINI = new SitePreset(
            ID_GEMINI, "Gemini", "https://gemini.google.com/", "Ge", "google.com",
            "__Secure-1PSID=", "SID=");
    public static final SitePreset DEEPSEEK = new SitePreset(
            ID_DEEPSEEK, "DeepSeek", "https://chat.deepseek.com/", "DS", "deepseek.com",
            "ds_session_id=", "userToken=");

    private static final List<SitePreset> PRESETS = Collections.unmodifiableList(Arrays.asList(
            MUSE, CUE, CHATGPT, CLAUDE, GEMINI, DEEPSEEK
    ));

    /** Anonymous/tracking/bot-protection cookie names that should not count as logged-in state. */
    private static final String[] IGNORED_COOKIE_PREFIXES = {
            "__cf_bm=", "_cfuvid=", "cf_clearance=", "__cflb=", "__cfruid=",
            "_ga=", "_ga_", "_gid=", "_gat", "amp_", "next_locale=",
            "theme=", "lang=", "locale=", "i18n", "csrftoken=", "_csrf=",
            "hatch_native_auth_", "datr=", "fr=", "sb=", "wd=",
            "_dd_s=", "__vercel", "device_id=", "visitor", "ph_", "intercom"
    };

    public static List<SitePreset> allPresets() {
        return PRESETS;
    }

    public static SitePreset findById(String id) {
        if (id == null || id.isEmpty()) return null;
        for (SitePreset p : PRESETS) {
            if (p.id.equalsIgnoreCase(id)) return p;
        }
        return null;
    }

    public static SitePreset matchByUrl(String url) {
        String host = MuseUrlHelper.extractHttpHost(url);
        if (host == null) return null;
        for (SitePreset p : PRESETS) {
            if (ID_GEMINI.equals(p.id)) {
                if (host.equals("gemini.google.com") || host.endsWith(".gemini.google.com")) {
                    return p;
                }
            } else if (host.equals(p.baseDomain) || host.endsWith("." + p.baseDomain)) {
                return p;
            }
        }
        return null;
    }

    public static String inferSiteId(String rawSiteId, String url) {
        SitePreset byUrl = matchByUrl(url);
        if (byUrl != null) return byUrl.id;
        SitePreset byId = findById(rawSiteId);
        if (byId != null && (url == null || url.trim().isEmpty())) return byId.id;
        return ID_CUSTOM;
    }

    /**
     * Normalize user-entered site URL to http(s)://...; returns null if invalid.
     */
    public static String normalizeUrl(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        if (!s.contains("://")) {
            s = "https://" + s;
        }
        try {
            URI uri = URI.create(s);
            String scheme = uri.getScheme();
            if (scheme == null) return null;
            String ls = scheme.toLowerCase(Locale.ROOT);
            if (!"http".equals(ls) && !"https".equals(ls)) return null;
            String host = uri.getHost();
            if (host == null || host.isEmpty() || !host.contains(".")) return null;
            if (uri.getRawPath() == null || uri.getRawPath().isEmpty()) {
                return s + "/";
            }
            return s;
        } catch (Exception e) {
            return null;
        }
    }

    public static String siteDisplayName(String siteId, String url) {
        SitePreset preset = matchByUrl(url);
        if (preset == null) preset = findById(siteId);
        if (preset != null) return preset.label;
        String host = MuseUrlHelper.extractHttpHost(url);
        if (host == null || host.isEmpty()) return "Web";
        if (host.startsWith("www.") && host.length() > 4) {
            host = host.substring(4);
        }
        return host;
    }

    public static String defaultAvatarFor(String siteId, String url) {
        SitePreset preset = matchByUrl(url);
        if (preset == null) preset = findById(siteId);
        if (preset != null) return preset.defaultAvatar;
        String host = MuseUrlHelper.extractHttpHost(url);
        if (host == null || host.isEmpty()) return "AI";
        if (host.startsWith("www.") && host.length() > 4) host = host.substring(4);
        int dot = host.indexOf('.');
        String core = dot > 0 ? host.substring(0, dot) : host;
        if (core.isEmpty()) return "AI";
        return core.substring(0, 1).toUpperCase(Locale.ROOT);
    }

    /**
     * Best-effort login cookie check per site.
     * - For presets with known session cookie markers (e.g. Muse hatch_sess=), match strictly.
     * - For generic sites (Cue, DeepSeek, custom), check if any non-anonymous cookie is present.
     */
    public static boolean hasLikelyLoginCookie(String accountUrl, String cookieHeader) {
        if (cookieHeader == null || cookieHeader.trim().isEmpty()) return false;
        SitePreset preset = matchByUrl(accountUrl);
        if (preset != null && !preset.authCookieMarkers.isEmpty()) {
            for (String marker : preset.authCookieMarkers) {
                if (cookieHeader.contains(marker)) return true;
            }
            return false;
        }
        String[] parts = cookieHeader.split(";");
        for (String raw : parts) {
            String item = raw.trim();
            if (item.isEmpty()) continue;
            int eq = item.indexOf('=');
            if (eq <= 0 || eq == item.length() - 1) continue;
            String lower = item.toLowerCase(Locale.ROOT);
            boolean ignored = false;
            for (String prefix : IGNORED_COOKIE_PREFIXES) {
                if (lower.startsWith(prefix)) {
                    ignored = true;
                    break;
                }
            }
            if (!ignored) return true;
        }
        return false;
    }
}
