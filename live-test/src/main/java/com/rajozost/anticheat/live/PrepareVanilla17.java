package com.rajozost.anticheat.live;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Writer;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;

/**
 * Builds the jar the 1.7.10 physics oracle runs against: Mojang's vanilla 1.7.10 server with the MCP 1.7.10 names
 * (FML's {@code joined.srg} renamed through MCP's {@code methods.csv} and {@code fields.csv}). Nothing of it is
 * committed: the jar and the mapping files are downloaded and checked against their SHA-256, and SpecialSource (on
 * the classpath) renames.
 *
 * <p>Usage: {@code PrepareVanilla17 <cache dir>}; writes {@code <cache dir>/oracle/vanilla-1.7.10-mapped.jar}.
 */
public final class PrepareVanilla17 {

    public static final String SERVER_URL =
            "https://launcher.mojang.com/v1/objects/952438ac4e01b4d115c5fc38f891710c4941df29/server.jar";
    public static final String SERVER_SHA256 = "c70870f00c4024d829e154f7e5f4e885b02dd87991726a3308d81f513972f3fc";
    /** FML's 1.7.10 branch (archived): the SRG names and the MCP names of the stable 1.7.10 mappings. */
    public static final String CONF_URL = "https://raw.githubusercontent.com/MinecraftForge/FML/1.7.10/conf/";
    public static final String JOINED_SHA256 = "43d4376110b2638213d3096f80f8395c076eb05b58d6c0dbd22c0d999b37a357";
    public static final String METHODS_SHA256 = "63de115ead3e848e529de81e81ada9dff694e50fb5c6d92ec1e9037fe50ca191";
    public static final String FIELDS_SHA256 = "1d0d123cd80df147d613dc32c265e19daa594608ced33aa3b485162b2e5f6ade";
    public static final String MAPPED = "vanilla-1.7.10-mapped.jar";

    private PrepareVanilla17() {
    }

    public static void main(String[] args) throws Exception {
        Path dir = Paths.get(args[0]).resolve("oracle");
        Path mapped = dir.resolve(MAPPED);
        if (Files.exists(mapped)) {
            return;
        }
        Files.createDirectories(dir);
        Path server = TestServer.download(SERVER_URL, SERVER_SHA256, dir.resolve("server-1.7.10.jar"));
        Path joined = TestServer.download(CONF_URL + "joined.srg", JOINED_SHA256, dir.resolve("mcp-1.7.10-joined.srg"));
        Path methods = TestServer.download(CONF_URL + "methods.csv", METHODS_SHA256, dir.resolve("mcp-1.7.10-methods.csv"));
        Path fields = TestServer.download(CONF_URL + "fields.csv", FIELDS_SHA256, dir.resolve("mcp-1.7.10-fields.csv"));
        Path srg = dir.resolve("mcp-1.7.10.srg");
        writeMcpSrg(joined, names(methods), names(fields), srg);
        Path tmp = dir.resolve(MAPPED + ".part");
        Method ss = Class.forName("net.md_5.specialsource.SpecialSource").getMethod("main", String[].class);
        ss.invoke(null, (Object) new String[]{"map", "-q", "-i", server.toString(), "-m", srg.toString(),
                "-o", tmp.toString()});
        Files.move(tmp, mapped, StandardCopyOption.REPLACE_EXISTING);
    }

    /** {@code searge -> name} of an MCP csv ({@code searge,name,side,desc}). */
    static Map<String, String> names(Path csv) throws IOException {
        Map<String, String> out = new HashMap<>();
        try (BufferedReader r = Files.newBufferedReader(csv, StandardCharsets.UTF_8)) {
            r.readLine();
            for (String line; (line = r.readLine()) != null; ) {
                int a = line.indexOf(',');
                int b = line.indexOf(',', a + 1);
                if (a > 0 && b > a) {
                    out.put(line.substring(0, a), line.substring(a + 1, b));
                }
            }
        }
        return out;
    }

    /**
     * The SRG with each {@code func_}/{@code field_} target renamed to its MCP name (unnamed ones keep the SRG name).
     * {@code FD: a/b pkg/Cls/field_1_a} and {@code MD: a/b (desc) pkg/Cls/func_1_a (desc)}.
     */
    static void writeMcpSrg(Path joined, Map<String, String> methods, Map<String, String> fields, Path out)
            throws IOException {
        try (BufferedReader r = Files.newBufferedReader(joined, StandardCharsets.UTF_8);
             Writer w = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
            for (String line; (line = r.readLine()) != null; ) {
                String[] p = line.split(" ");
                if (line.startsWith("FD: ") && p.length == 3) {
                    p[2] = rename(p[2], fields);
                } else if (line.startsWith("MD: ") && p.length == 5) {
                    p[3] = rename(p[3], methods);
                }
                w.write(String.join(" ", p));
                w.write('\n');
            }
        }
    }

    private static String rename(String path, Map<String, String> names) {
        int slash = path.lastIndexOf('/');
        String name = names.get(path.substring(slash + 1));
        return name == null ? path : path.substring(0, slash + 1) + name;
    }
}
