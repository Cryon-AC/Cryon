package com.rajozost.anticheat.proxy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProbeConfigTest {

    @TempDir
    Path plugins;

    /** The first start as Cryon-Proxy keeps the secret the backends already have. */
    @Test
    void takesOverTheSecretFromTheOldFolder() throws Exception {
        List<String> log = new ArrayList<>();
        String old = ProbeConfig.secret(plugins.resolve("AntiCheat189-Proxy"), log::add);
        String now = ProbeConfig.secret(plugins.resolve("Cryon-Proxy"), log::add);
        assertEquals(old, now);
        assertTrue(Files.isRegularFile(plugins.resolve("Cryon-Proxy").resolve(ProbeConfig.FILE)));
        assertEquals(now, ProbeConfig.secret(plugins.resolve("Cryon-Proxy"), log::add));
    }

    @Test
    void velocityFolderToo() throws Exception {
        String old = ProbeConfig.secret(plugins.resolve("anticheat189-proxy"), s -> { });
        assertEquals(old, ProbeConfig.secret(plugins.resolve("cryon-proxy"), s -> { }));
    }

    @Test
    void newSecretWithoutAnOldFolder() throws Exception {
        String a = ProbeConfig.secret(plugins.resolve("Cryon-Proxy"), s -> { });
        String b = ProbeConfig.secret(plugins.resolve("other").resolve("Cryon-Proxy"), s -> { });
        assertNotEquals(a, b);
    }
}
