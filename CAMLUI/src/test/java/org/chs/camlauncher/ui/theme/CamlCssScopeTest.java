package org.chs.camlauncher.ui.theme;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CamlCssScopeTest {
    @Test
    void genericSelectorsAreScopedToCamlRoot() throws Exception {
        String css;
        try (InputStream input = getClass().getResourceAsStream(
                "/org/chs/camlauncher/ui/caml.css")) {
            assertNotNull(input, "缺少 caml.css");
            css = new String(input.readAllBytes(), StandardCharsets.UTF_8)
                    .replaceAll("(?s)/\\*.*?\\*/", "");
        }

        List<String> selectors = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int depth = 0;
        for (int index = 0; index < css.length(); index++) {
            char ch = css.charAt(index);
            if (depth == 0) {
                if (ch == '{') {
                    String selectorList = current.toString().trim();
                    for (String selector : selectorList.split(",")) {
                        selectors.add(selector.trim());
                    }
                    current.setLength(0);
                    depth = 1;
                } else {
                    current.append(ch);
                }
            } else if (ch == '{') {
                depth++;
            } else if (ch == '}') {
                depth--;
            }
        }

        assertFalse(selectors.isEmpty(), "未解析到任何选择器");
        for (String selector : selectors) {
            if (selector.startsWith(".caml-")) {
                continue;
            }
            assertTrue(selector.equals(".caml-root") || selector.startsWith(".caml-root "),
                    () -> "通用 JavaFX 选择器未限定到 .caml-root: " + selector);
        }
        assertTrue(selectors.contains(".caml-root .scroll-pane"));
        assertTrue(selectors.contains(".caml-root .tooltip"));
        assertTrue(selectors.contains(".caml-root .combo-box-popup .list-view"));
    }
}
