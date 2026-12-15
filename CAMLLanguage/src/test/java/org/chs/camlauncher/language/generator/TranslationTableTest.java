package org.chs.camlauncher.language.generator;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

class TranslationTableTest {
    @Test
    void translationTableRejectsDuplicateKeys() {
        TranslationTable table = new TranslationTable();
        table.put("duplicate.key", "first");

        assertThrows(IllegalArgumentException.class,
                () -> table.put("duplicate.key", "second"));
    }
}
