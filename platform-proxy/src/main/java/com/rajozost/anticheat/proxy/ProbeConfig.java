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
    /** The plugin's folder names before it was named Cryon-Proxy (BungeeCord, Velocity). */
    static final String[] OLD_FOLDERS = {"AntiCheat189-Proxy", "anticheat189-proxy"};

    private ProbeConfig() {
    }

    /** The secret from the file; a new random one (written to the file) when it is missing or too short. */
    public static String secret(Path folder, Consumer<String> info) throws IOException {
        Path file = folder.resolve(FILE);
        Properties props = new Properties();
        Path from = file;
        if (!Files.isRegularFile(file) && folder.getParent() != null) {
            // First start after the rename: keep the secret every backend already has.
            for (String old : OLD_FOLDERS) {
                Path f = folder.getParent().resolve(old).resolve(FILE);
                if (Files.isRegularFile(f)) {
                    from = f;
                    break;
                }
            }
        }
        if (Files.isRegularFile(from)) {
            try (InputStream in = Files.newInputStream(from)) {
                props.load(in);
            }
        }
        if (from != file && ProbeProtocol.validSecret(props.getProperty("secret"))) {
            Files.createDirectories(folder);
            Files.copy(from, file);
            info.accept("BlinkG: secret taken over from " + from + " (the plugin is now named Cryon-Proxy)");
        }
        String secret = props.getProperty("secret");
        if (ProbeProtocol.validSecret(secret)) {
            return secret.trim();
        }
        secret = ProbeProtocol.newSecret(new SecureRandom());
        props.setProperty("secret", secret);
        Files.createDirectories(folder);
        try (OutputStream out = Files.newOutputStream(file)) {
            props.store(out, " Cryon-Proxy (BlinkG behind a proxy). Copy this secret to blinkg-proxy.secret in"
                    + " plugins/Cryon/config.yml on every backend server, then restart them.");
        }
        info.accept("BlinkG: new secret written to " + file + ": " + secret
                + " (copy it to blinkg-proxy.secret in every backend's Cryon config.yml)");
        return secret;
    }
}
