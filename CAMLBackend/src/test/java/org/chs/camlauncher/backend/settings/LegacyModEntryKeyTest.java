package org.chs.camlauncher.backend.settings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyModEntryKeyTest {
    @TempDir
    Path temp;

    @Test
    void t01OrdinaryLegacyKeyAndJarNameAreAccepted() {
        LegacyModEntryKey entry = new LegacyModEntryKey("legacy-instance", "old.jar");

        assertEquals("legacy-instance", entry.legacyInstanceKey());
        assertEquals("old.jar", entry.legacyFileName());
    }

    @Test
    void t02ToT06EqualityAndCaseSemanticsAreExact() {
        LegacyModEntryKey base = new LegacyModEntryKey("instance-a", "old.jar");
        LegacyModEntryKey same = new LegacyModEntryKey("instance-a", "old.jar");
        assertTrue(base.equals(same));
        assertEquals(base.hashCode(), same.hashCode());

        assertNotEquals(base, new LegacyModEntryKey("instance-b", "old.jar"));
        assertNotEquals(base, new LegacyModEntryKey("instance-a", "new.jar"));
        assertNotEquals(
                new LegacyModEntryKey("instance-a", "old.jar"),
                new LegacyModEntryKey("instance-a", "OLD.jar"));
        assertNotEquals(
                new LegacyModEntryKey("abc", "old.jar"),
                new LegacyModEntryKey("ABC", "old.jar"));
    }

    @Test
    void t07ToT09UnicodeIsPreservedWithoutNormalization() {
        LegacyModEntryKey chinese = new LegacyModEntryKey("实例-中文", "中文.jar");
        assertEquals("实例-中文", chinese.legacyInstanceKey());
        assertEquals("中文.jar", chinese.legacyFileName());

        LegacyModEntryKey emoji = new LegacyModEntryKey("instance-😀", "测试-😀.jar");
        assertEquals("instance-😀", emoji.legacyInstanceKey());
        assertEquals("测试-😀.jar", emoji.legacyFileName());

        LegacyModEntryKey precomposed = new LegacyModEntryKey("é", "é.jar");
        LegacyModEntryKey decomposed = new LegacyModEntryKey("e\u0301", "e\u0301.jar");
        assertEquals("é", precomposed.legacyInstanceKey());
        assertEquals("e\u0301", decomposed.legacyInstanceKey());
        assertNotEquals(precomposed, decomposed);
    }

    @Test
    void t10AndT11UnknownAndUnmodifiedInstanceKeysArePreserved() {
        LegacyModEntryKey unknown =
                new LegacyModEntryKey("unknown-instance-key-%%%", "old.jar");
        assertEquals("unknown-instance-key-%%%", unknown.legacyInstanceKey());

        LegacyModEntryKey spaced = new LegacyModEntryKey(" legacy ", "old.jar");
        assertEquals(" legacy ", spaced.legacyInstanceKey());

        LegacyModEntryKey paddedBase64 = new LegacyModEntryKey("abc==", "old.jar");
        assertEquals("abc==", paddedBase64.legacyInstanceKey());
    }

    @Test
    void t12AndT13NullInputsAreRejected() {
        assertThrows(NullPointerException.class,
                () -> new LegacyModEntryKey(null, "old.jar"));
        assertThrows(NullPointerException.class,
                () -> new LegacyModEntryKey("instance-a", null));
    }

    @Test
    void t14AndT15EmptyAndBlankValuesAreRejected() {
        for (String instanceKey : new String[]{"", " ", "\t", "\u3000"}) {
            assertRejected(instanceKey, "old.jar");
        }
        for (String fileName : new String[]{"", " ", "\t", "\u3000"}) {
            assertRejected("instance-a", fileName);
        }
    }

    @Test
    void t16LeadingOrTrailingFileNameWhitespaceIsRejected() {
        assertRejected("instance-a", " old.jar");
        assertRejected("instance-a", "old.jar ");
        assertRejected("instance-a", "\told.jar");
        assertRejected("instance-a", "old.jar\n");
    }

    @Test
    void t17AndT18NulIsRejectedAnywhere() {
        for (String fileName : new String[]{
                "\0old.jar", "old\0.jar", "old.jar\0"}) {
            assertRejected("instance-a", fileName);
        }
        for (String instanceKey : new String[]{
                "\0instance", "inst\0ance", "instance\0"}) {
            assertRejected(instanceKey, "old.jar");
        }
    }

    @Test
    void t19AndT20UnpairedSurrogatesAreRejected() {
        for (String value : new String[]{
                "\uD83D", "\uD83D.jar", "a\uD83Db.jar", "\uD83D\uD83D.jar"}) {
            assertRejected(value, "old.jar");
            assertRejected("instance-a", value);
        }
        for (String value : new String[]{
                "\uDE00", "\uDE00.jar", "a\uDE00b.jar", "\uDE00\uDE00.jar"}) {
            assertRejected(value, "old.jar");
            assertRejected("instance-a", value);
        }
    }

    @Test
    void t21NonJarFileNamesAreRejected() {
        for (String fileName : new String[]{
                "old.zip", "old.jar.txt", "old", ".jar.txt", "jar"}) {
            assertRejected("instance-a", fileName);
        }
    }

    @Test
    void t22UppercaseJarExtensionIsAcceptedAndPreserved() {
        LegacyModEntryKey upper = new LegacyModEntryKey("instance-a", "OLD.JAR");
        LegacyModEntryKey mixed = new LegacyModEntryKey("instance-a", "Mod.Jar");

        assertEquals("OLD.JAR", upper.legacyFileName());
        assertEquals("Mod.Jar", mixed.legacyFileName());
    }

    @Test
    void t23AndT24DisabledSuffixInAnyCaseOrRepeatedIsRejected() {
        for (String fileName : new String[]{
                "old.jar.disabled",
                "old.jar.DISABLED",
                "old.jar.Disabled",
                "old.jar.dIsAbLeD",
                "old.jar.disabled.disabled",
                "old.jar.DISABLED.disabled"}) {
            assertRejected("instance-a", fileName);
        }
    }

    @Test
    void t25AndT26PathSeparatorsTraversalAndAbsolutePathsAreRejected() {
        for (String fileName : new String[]{
                "../old.jar",
                "./old.jar",
                "dir/old.jar",
                "dir\\old.jar",
                "dir/../old.jar",
                "dir\\sub\\old.jar",
                "/tmp/old.jar",
                "//server/share/old.jar",
                "C:old.jar",
                "C:\\mods\\old.jar",
                "C:/mods/old.jar"}) {
            assertRejected("instance-a", fileName);
        }
    }

    @Test
    void t27ControlCharactersAreRejected() {
        for (String fileName : new String[]{
                "\u0001old.jar",
                "old\u0002.jar",
                "old.jar\u001F",
                "\u007Fold.jar",
                "old.jar\u0085"}) {
            assertRejected("instance-a", fileName);
        }
    }

    @Test
    void t28HashSetDeduplicatesEqualIdentities() {
        Set<LegacyModEntryKey> set = new HashSet<>();
        set.add(new LegacyModEntryKey("instance-a", "old.jar"));
        set.add(new LegacyModEntryKey("instance-a", "old.jar"));
        set.add(new LegacyModEntryKey("instance-b", "old.jar"));
        set.add(new LegacyModEntryKey("instance-a", "new.jar"));

        assertEquals(3, set.size());
        assertTrue(set.contains(new LegacyModEntryKey("instance-a", "old.jar")));
    }

    @Test
    void t29SettingsCodecInstanceKeyIsAcceptedLosslessly() {
        String raw = SettingsCodec.instanceKey(temp.resolve("t29/game"), "A");
        LegacyModEntryKey entry = new LegacyModEntryKey(raw, "old.jar");

        assertEquals(raw, entry.legacyInstanceKey());
    }

    @Test
    void t30DifferentDirectoriesProduceDifferentHistoricalKeys() {
        String first = SettingsCodec.instanceKey(temp.resolve("t30/game-a"), "A");
        String second = SettingsCodec.instanceKey(temp.resolve("t30/game-b"), "A");
        LegacyModEntryKey firstEntry = new LegacyModEntryKey(first, "old.jar");
        LegacyModEntryKey secondEntry = new LegacyModEntryKey(second, "old.jar");

        assertNotEquals(first, second);
        assertNotEquals(firstEntry, secondEntry);
    }

    @Test
    void t31RejectsAllAsciiDriveLetterPrefixes() {
        for (char c = 'A'; c <= 'Z'; c++) {
            assertRejected(
                    "instance-a",
                    c + ":old.jar");

            assertRejected(
                    "instance-a",
                    Character.toLowerCase(c) + ":old.jar");
        }
    }

    @Test
    void t32PreservesNonDrivePrefixesInLegacyNames() {
        for (String name : new String[]{
                "中:old.jar",
                "é:old.jar",
                "Ω:old.jar",
                "Ａ:old.jar",
                "𐐀:old.jar",
                "1:old.jar",
                "cc:old.jar"}) {

            LegacyModEntryKey key =
                    new LegacyModEntryKey(
                            "instance-a", name);

            assertEquals(name, key.legacyFileName());
            assertEquals(
                    "instance-a",
                    key.legacyInstanceKey());
        }
    }

    private static void assertRejected(String instanceKey, String fileName) {
        assertThrows(IllegalArgumentException.class,
                () -> new LegacyModEntryKey(instanceKey, fileName));
    }
}
