package io.github.libreluoka.naruru;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AppLabelResolverTest {
    @Test
    public void sanitizeFallsBackForNullAndBlankLabels() {
        assertEquals("com.example.app", AppLabelResolver.sanitize(null, "com.example.app"));
        assertEquals("com.example.app", AppLabelResolver.sanitize("", "com.example.app"));
        assertEquals("com.example.app", AppLabelResolver.sanitize(" \n\t\r ", "com.example.app"));
    }

    @Test
    public void sanitizeCollapsesNewlinesAndControlCharacters() {
        assertEquals("My App", AppLabelResolver.sanitize("  My\nApp\r\n", "com.example.app"));
        assertEquals("Line One Two",
                AppLabelResolver.sanitize("Line\tOne\n\nTwo", "com.example.app"));
        assertEquals("应用 🐾 名称",
                AppLabelResolver.sanitize("应用\n🐾\t名称", "com.example.app"));
    }

    @Test
    public void sanitizeStripsFormatCharactersAndCapsCodePointLength() {
        assertEquals("SafeApp",
                AppLabelResolver.sanitize("\u202ESafe\u200BApp\u200E", "com.example.app"));

        StringBuilder longEmoji = new StringBuilder();
        for (int i = 0; i < 80; i++) {
            longEmoji.append("🐾");
        }
        String capped = AppLabelResolver.sanitize(longEmoji.toString(), "com.example.app");
        assertEquals(AppLabelResolver.MAX_LABEL_CODE_POINTS,
                capped.codePointCount(0, capped.length()));
        // Verify no surrogate pair was split.
        assertEquals(AppLabelResolver.MAX_LABEL_CODE_POINTS * 2, capped.length());
    }

    @Test
    public void multiUserLookupRestrictedToManagerUser() {
        assertTrue(AppLabelResolver.canQueryPackageManager(0, 0));
        assertTrue(AppLabelResolver.canQueryPackageManager(10, 10));
        assertFalse(AppLabelResolver.canQueryPackageManager(10, 0));
        assertFalse(AppLabelResolver.canQueryPackageManager(-1, 0));
    }
}
