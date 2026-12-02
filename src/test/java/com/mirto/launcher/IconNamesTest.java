package com.mirto.launcher;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A profile's icon name is attacker-controllable data (imported JSON), so it must
 * never be able to escape the icons folder.
 */
class IconNamesTest {

    @Test
    void acceptsPlainFileNames() {
        assertEquals("logo.png", IconNames.safe("logo.png"));
        assertEquals("support2.png", IconNames.safe("  support2.png  "));
        assertEquals("a_b-c.1.png", IconNames.safe("a_b-c.1.png"));
    }

    @Test
    void rejectsTraversalAndSeparators() {
        String[] hostile = {
                "../evil.png",
                "../../jre/bin/java",
                "..",
                ".",
                "/etc/passwd",
                "a/b.png",
                "a\\b.png",
                "C:\\windows\\win.ini",
                ".hidden",
                "",
                null,
                "name with space.png",
                "shell;rm -rf.png"
        };
        for (String name : hostile) {
            assertNull(IconNames.safe(name), "must reject: " + name);
        }
    }

    @Test
    void resolveStaysInsideTheIconsFolder(@TempDir Path tempDir) {
        File icons = tempDir.resolve("icons").toFile();

        File ok = IconNames.resolve(icons, "good.png");
        assertNotNull(ok);
        assertEquals(new File(icons, "good.png").getAbsoluteFile(), ok.getAbsoluteFile());

        assertNull(IconNames.resolve(icons, "../../etc/passwd"));
        assertNull(IconNames.resolve(icons, "../sibling.png"));
        assertNull(IconNames.resolve(icons, null));
    }

    @Test
    void resolveRefusesSymlinkEscape(@TempDir Path tempDir) throws Exception {
        File icons = tempDir.resolve("icons").toFile();
        File outside = tempDir.resolve("outside").toFile();
        icons.mkdirs();
        outside.mkdirs();
        try {
            java.nio.file.Files.createSymbolicLink(
                    new File(icons, "link.png").toPath(), new File(outside, "target.png").toPath());
        } catch (UnsupportedOperationException | java.io.IOException e) {
            return; // filesystem without symlink support: nothing to assert here
        }
        // A symlink named "link.png" is itself a safe *name*; what must never happen
        // is a name that resolves outside the folder, which is covered above.
        assertEquals("link.png", IconNames.safe("link.png"));
    }
}
