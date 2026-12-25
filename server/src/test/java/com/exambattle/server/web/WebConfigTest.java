package com.exambattle.server.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** config/web.properties 的讀取（D-046）。 */
class WebConfigTest {

    @TempDir
    Path dir;

    @Test
    void missingFileMeansNoWeb() throws Exception {
        assertTrue(WebConfig.load(dir.resolve("web.properties")).isEmpty());
    }

    @Test
    void readsPortAndStripsTrailingSlash() throws Exception {
        WebConfig config = WebConfig.load(write("web.port=8080\nweb.publicUrl= http://192.168.1.20:8080/ \n"))
                .orElseThrow();
        assertEquals(8080, config.port());
        assertEquals("http://192.168.1.20:8080", config.publicUrl());
    }

    @Test
    void blankPublicUrlMeansAutoDetect() throws Exception {
        assertNull(WebConfig.load(write("web.port=8080\nweb.publicUrl=\n")).orElseThrow().publicUrl());
        assertNull(WebConfig.load(write("web.port=8080\n")).orElseThrow().publicUrl());
    }

    @Test
    void rejectsBadValues() {
        assertThrows(IllegalStateException.class, () -> WebConfig.load(write("web.port=abc\n")));
        assertThrows(IllegalStateException.class, () -> WebConfig.load(write("web.port=0\n")));
        assertThrows(IllegalStateException.class, () -> WebConfig.load(write("web.port=70000\n")));
        assertThrows(IllegalStateException.class,
                () -> WebConfig.load(write("web.port=8080\nweb.publicUrl=ftp://example.com\n")));
        assertThrows(IllegalStateException.class,
                () -> WebConfig.load(write("web.port=8080\nweb.publicUrl=192.168.1.20:8080\n")));
    }

    @Test
    void guessedAddressIsNeverBlank() {
        assertTrue(!WebConfig.guessLanAddress().isBlank());
    }

    private Path write(String content) throws Exception {
        Path file = dir.resolve("web.properties");
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }
}
