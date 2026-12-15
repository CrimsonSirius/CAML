package org.chs.camlauncher.backend.loader;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoaderMetaSupportTest {
    @Test
    void parseLoaderProfileRequiresNonBlankId() {
        assertTrue(LoaderMetaSupport.parseLoaderProfile("{\"id\":\"fabric-test\"}").isPresent());
        assertTrue(LoaderMetaSupport.parseLoaderProfile("{\"id\":\" \"}").isEmpty());
        assertTrue(LoaderMetaSupport.parseLoaderProfile("{}").isEmpty());
        assertTrue(LoaderMetaSupport.parseLoaderProfile("not-json").isEmpty());
    }

    @Test
    void parseModrinthApiVersionsKeepsQuiltVersionNumberRuleAndSortsNewestFirst() {
        String json = """
                [
                  {"name":"old","version_number":"1.0","date_published":"2024-01-01T00:00:00Z","status":"listed",
                   "files":[{"url":"https://example.com/old.jar","filename":"old.jar","hashes":{"sha1":"aaa"},"size":1,"primary":true}]},
                  {"name":"blank","version_number":" ","date_published":"2025-01-01T00:00:00Z","status":"listed",
                   "files":[{"url":"https://example.com/blank.jar","filename":"blank.jar","hashes":{"sha1":"bbb"},"size":1,"primary":true}]},
                  {"name":"new","version_number":"2.0","date_published":"2025-06-01T00:00:00Z","status":"listed",
                   "files":[{"url":"https://example.com/new.jar","filename":"new.jar","hashes":{"sha1":"ccc"},"size":2,"primary":true}]}
                ]
                """;

        List<LoaderMetaSupport.ModrinthRelease> fabric = LoaderMetaSupport
                .parseModrinthApiVersions(json, new Gson(), false)
                .orElseThrow();
        assertEquals(3, fabric.size());
        assertEquals("2.0", fabric.getFirst().versionNumber());
        assertEquals(" ", fabric.get(1).versionNumber());

        List<LoaderMetaSupport.ModrinthRelease> quilt = LoaderMetaSupport
                .parseModrinthApiVersions(json, new Gson(), true)
                .orElseThrow();
        assertEquals(2, quilt.size());
        assertTrue(quilt.stream().noneMatch(release -> release.versionNumber().isBlank()));
    }
}
