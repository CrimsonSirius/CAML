package org.chs.camlauncher.backend.system;

import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UrlOpenerTest {

    @Test
    void acceptsHttpAndHttpsLinks() throws Exception {
        assertEquals("https://github.com/CrimsonSirius/CAML",
                UrlOpener.validate("https://github.com/CrimsonSirius/CAML").toString());
        assertEquals("http://example.com/",
                UrlOpener.validate("http://example.com/").toString());
    }

    @Test
    void rejectsNonHttpLinks() {
        assertThrows(IOException.class, () -> UrlOpener.validate(null));
        assertThrows(IOException.class, () -> UrlOpener.validate("   "));
        assertThrows(IOException.class, () -> UrlOpener.validate("file:///tmp/test"));
        assertThrows(IOException.class, () -> UrlOpener.validate("javascript:alert(1)"));
        assertThrows(IOException.class, () -> UrlOpener.validate("https://"));
    }
}
