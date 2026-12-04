package com.mirto.launcher;

import javafx.scene.Node;
import javafx.scene.Scene;

import java.util.prefs.Preferences;

/**
 * Light/dark theme: preference persistence, stylesheet wiring and the theme class
 * applied to scene roots (dialogs included). Extracted from the launcher class so
 * the rules stay in one place as more windows are added.
 */
public final class ThemeManager {

    private static final String PREF_KEY = "ui.theme.dark";
    private static final String STYLESHEET = "/css/mirto.css";

    private ThemeManager() {
    }

    public static boolean isDark() {
        return Preferences.userNodeForPackage(MirtoLinkLauncher.class).getBoolean(PREF_KEY, false);
    }

    public static void setDark(boolean dark) {
        Preferences.userNodeForPackage(MirtoLinkLauncher.class).putBoolean(PREF_KEY, dark);
    }

    /** CSS class that defines the {@code -m-*} colour tokens for the given theme. */
    static String themeClass(boolean dark) {
        return dark ? "theme-dark" : "theme-light";
    }

    /** Applies the Mirto stylesheet + current theme to any scene (dialogs included). */
    public static void applyToScene(Scene scene) {
        Node root = scene.getRoot();
        applyToRoot(root, isDark());
        String css = MirtoLinkLauncher.class.getResource(STYLESHEET).toExternalForm();
        if (!scene.getStylesheets().contains(css)) {
            scene.getStylesheets().add(css);
        }
    }

    /**
     * Sets the theme class without ever leaving the node with neither theme:
     * removing the old class first produced a CSS pass with no tokens defined.
     */
    static void applyToRoot(Node node, boolean dark) {
        if (node == null) {
            return;
        }
        String wanted = themeClass(dark);
        String other = themeClass(!dark);
        if (!node.getStyleClass().contains(wanted)) {
            node.getStyleClass().add(wanted);
        }
        node.getStyleClass().remove(other);
    }
}
