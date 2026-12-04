package com.seekstars.muselauncher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

public class SiteIconHelperTest {

    @Test
    public void everyPresetHasItsOwnIconAndAccent() {
        Set<Integer> icons = new HashSet<>();
        Set<Integer> accents = new HashSet<>();
        for (SitePreset p : SitePreset.allPresets()) {
            assertNotEquals(p.id, R.drawable.ic_site_custom, SiteIconHelper.iconResId(p.id));
            assertTrue(p.id, icons.add(SiteIconHelper.iconResId(p.id)));
            assertTrue(p.id, accents.add(SiteIconHelper.accentColor(p.id)));
        }
    }

    @Test
    public void unknownSiteFallsBackToCustom() {
        for (String id : new String[]{null, "", "  ", "nope", SitePreset.ID_CUSTOM}) {
            assertEquals(R.drawable.ic_site_custom, SiteIconHelper.iconResId(id));
            assertEquals(SiteIconHelper.accentColor(SitePreset.ID_CUSTOM),
                    SiteIconHelper.accentColor(id));
        }
        assertEquals(R.drawable.ic_site_claude, SiteIconHelper.iconResId(" Claude "));
    }

    @Test
    public void badgeColorsAreOpaqueAndContrastWithGlyph() {
        String[] ids = {"muse", "cue", "chatgpt", "claude", "gemini", "deepseek", "custom"};
        for (String id : ids) {
            for (boolean dark : new boolean[]{true, false}) {
                int bg = SiteIconHelper.badgeBgColor(id, dark);
                int fg = SiteIconHelper.glyphColor(id, dark);
                assertEquals(id, 0xFF, bg >>> 24);
                assertEquals(id, 0xFF, fg >>> 24);
                double ratio = contrast(bg, fg);
                assertTrue(id + " dark=" + dark + " contrast " + ratio, ratio >= 3.0);
            }
            assertTrue(id, luminance(SiteIconHelper.badgeBgColor(id, true)) < 0.1);
            assertTrue(id, luminance(SiteIconHelper.badgeBgColor(id, false)) > 0.7);
        }
    }

    @Test
    public void blendClampsRatio() {
        assertEquals(0xFF000000, SiteIconHelper.blend(0xFF000000, 0xFFFFFFFF, -1f));
        assertEquals(0xFFFFFFFF, SiteIconHelper.blend(0xFF000000, 0xFFFFFFFF, 2f));
        assertEquals(0xFF808080, SiteIconHelper.blend(0xFF000000, 0xFFFFFFFF, 0.5f));
    }

    private static double contrast(int a, int b) {
        double la = luminance(a);
        double lb = luminance(b);
        return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
    }

    private static double luminance(int c) {
        return 0.2126 * lin((c >> 16) & 0xFF) + 0.7152 * lin((c >> 8) & 0xFF)
                + 0.0722 * lin(c & 0xFF);
    }

    private static double lin(int v) {
        double s = v / 255.0;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }
}
