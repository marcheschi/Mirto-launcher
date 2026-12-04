package com.mirto.launcher;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Theme class mapping and preference round-trip (no JavaFX toolkit needed). */
class ThemeManagerTest {

    @Test
    void themeClassMatchesTheme() {
        assertEquals("theme-dark", ThemeManager.themeClass(true));
        assertEquals("theme-light", ThemeManager.themeClass(false));
    }

    @Test
    void preferenceRoundTrips() {
        boolean original = ThemeManager.isDark();
        try {
            ThemeManager.setDark(true);
            assertTrue(ThemeManager.isDark());
            ThemeManager.setDark(false);
            assertFalse(ThemeManager.isDark());
        } finally {
            ThemeManager.setDark(original);
        }
    }
}
