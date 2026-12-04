package com.seekstars.muselauncher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.util.LruCache;

import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;

import java.util.Locale;

/**
 * 平台图标：siteId → 矢量图标、品牌强调色、徽章底色，以及渲染好的圆角徽章位图。
 * 未知 / 空 siteId 一律按自定义网站处理。
 */
final class SiteIconHelper {

    /** 徽章圆角占边长比例，与 bg_mtile / AvatarTile.image 一致 */
    static final float BADGE_CORNER_RATIO = 0.275f;
    /** 图标占徽章边长比例 */
    static final float BADGE_GLYPH_RATIO = 0.6f;

    private static final int DARK_SURFACE = 0xFF1B1E26;
    private static final int LIGHT_SURFACE = 0xFFFFFFFF;
    private static final LruCache<String, Bitmap> BADGE_CACHE = new LruCache<>(48);

    private SiteIconHelper() {
    }

    static void trimMemory() {
        BADGE_CACHE.evictAll();
    }

    @DrawableRes
    static int iconResId(String siteId) {
        switch (normalize(siteId)) {
            case SitePreset.ID_MUSE:
                return R.drawable.ic_site_muse;
            case SitePreset.ID_CUE:
                return R.drawable.ic_site_cue;
            case SitePreset.ID_CHATGPT:
                return R.drawable.ic_site_chatgpt;
            case SitePreset.ID_CLAUDE:
                return R.drawable.ic_site_claude;
            case SitePreset.ID_GEMINI:
                return R.drawable.ic_site_gemini;
            case SitePreset.ID_DEEPSEEK:
                return R.drawable.ic_site_deepseek;
            default:
                return R.drawable.ic_site_custom;
        }
    }

    @ColorInt
    static int accentColor(String siteId) {
        switch (normalize(siteId)) {
            case SitePreset.ID_MUSE:
                return 0xFF2F7CF6;
            case SitePreset.ID_CUE:
                return 0xFF0E8FD6;
            case SitePreset.ID_CHATGPT:
                return 0xFF10A37F;
            case SitePreset.ID_CLAUDE:
                return 0xFFD97757;
            case SitePreset.ID_GEMINI:
                return 0xFF8B6CF6;
            case SitePreset.ID_DEEPSEEK:
                return 0xFF4D6BFE;
            default:
                return 0xFF7C8AA5;
        }
    }

    /** 徽章底色：强调色淡淡地压在主题表面色上（不透明，可直接作背景）。 */
    @ColorInt
    static int badgeBgColor(String siteId, boolean isDark) {
        return blend(isDark ? DARK_SURFACE : LIGHT_SURFACE, accentColor(siteId),
                isDark ? 0.24f : 0.13f);
    }

    /** 徽章上图标的颜色：深色主题提亮、浅色主题略压暗，保证与底色的对比度。 */
    @ColorInt
    static int glyphColor(String siteId, boolean isDark) {
        int accent = accentColor(siteId);
        return isDark ? blend(accent, 0xFFFFFFFF, 0.28f) : blend(accent, 0xFF000000, 0.12f);
    }

    /** 着色后的平台图标（每次返回新的 mutate 实例，可自由改 bounds）。 */
    static Drawable tintedIcon(Context ctx, String siteId, @ColorInt int color) {
        Drawable d = ctx.getDrawable(iconResId(siteId)).mutate();
        d.setColorFilter(new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN));
        return d;
    }

    /**
     * 渲染 sizeDp 见方的平台徽章：圆角淡色底 + 居中的品牌色图标。
     * 结果按 siteId / 像素尺寸 / 主题缓存，调用方不要 recycle。
     */
    static Bitmap renderPlatformBadge(Context ctx, String siteId, int sizeDp, boolean isDark) {
        String id = normalize(siteId);
        int px = Math.max(1, Math.round(sizeDp * ctx.getResources().getDisplayMetrics().density));
        String key = id + '|' + px + '|' + isDark;
        Bitmap cached = BADGE_CACHE.get(key);
        if (cached != null && !cached.isRecycled()) return cached;

        Bitmap bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(badgeBgColor(id, isDark));
        float radius = px * BADGE_CORNER_RATIO;
        canvas.drawRoundRect(new RectF(0, 0, px, px), radius, radius, bg);

        int glyph = Math.round(px * BADGE_GLYPH_RATIO);
        int inset = (px - glyph) / 2;
        Drawable icon = tintedIcon(ctx, id, glyphColor(id, isDark));
        icon.setBounds(inset, inset, inset + glyph, inset + glyph);
        icon.draw(canvas);

        BADGE_CACHE.put(key, bmp);
        return bmp;
    }

    static String normalize(String siteId) {
        if (siteId == null) return SitePreset.ID_CUSTOM;
        String id = siteId.trim().toLowerCase(Locale.ROOT);
        return SitePreset.findById(id) != null ? id : SitePreset.ID_CUSTOM;
    }

    /** base 上叠 ratio 比例的 top，返回不透明色。 */
    @ColorInt
    static int blend(@ColorInt int base, @ColorInt int top, float ratio) {
        float t = Math.max(0f, Math.min(1f, ratio));
        int r = Math.round(((base >> 16) & 0xFF) * (1 - t) + ((top >> 16) & 0xFF) * t);
        int g = Math.round(((base >> 8) & 0xFF) * (1 - t) + ((top >> 8) & 0xFF) * t);
        int b = Math.round((base & 0xFF) * (1 - t) + (top & 0xFF) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }
}
