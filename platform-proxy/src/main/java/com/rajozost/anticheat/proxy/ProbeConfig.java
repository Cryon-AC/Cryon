package com.rajozost.anticheat.proxy;

import com.rajozost.anticheat.proxyprobe.ProbeProtocol;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Properties;
import java.util.function.Consumer;

/** {@code config.properties} in the plugin's folder: the secret shared with every backend's config.yml. */
public final class ProbeConfig {

    public static final String FILE = "config.properties";

    private ProbeConfig() {
    }

    /** The secret from the file; a new random one (written to the file) when it is missing or too short. */
    public static String secret(Path folder, Consumer<String> info) throws IOException {
        Path file = folder.resolve(FILE);
        Properties props = new Properties();
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                props.load(in);
            }
        }
        String secret = props.getProperty("secret");
        if (ProbeProtocol.validSecret(secret)) {
            return secret.trim();
        }
        secret = ProbeProtocol.newSecret(new SecureRandom());
        props.setProperty("secret", secret);
        Files.createDirectories(folder);
        try (OutputStream out = Files.newOutputStream(file)) {
            props.store(out, " AntiCheat189-Proxy (BlinkG behind a proxy). Copy this secret to blinkg-proxy.secret in"
                    + " plugins/AntiCheat189/config.yml on every backend server, then restart them.");
        }
        info.accept("BlinkG: new secret written to " + file + ": " + secret
                + " (copy it to blinkg-proxy.secret in every backend's AntiCheat189 config.yml)");
        return secret;
    }
}
