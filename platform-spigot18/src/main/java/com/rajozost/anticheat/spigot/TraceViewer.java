package com.rajozost.anticheat.spigot;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Base64;

/**
 * The staff viewer ({@code viewer/viewer.html} in the jar, docs/VIEWER.md): a single offline web page that replays an
 * {@code .actrace} in 3D. The plain page goes to {@code plugins/AntiCheat189/viewer/viewer.html}; {@code /ac view}
 * writes a copy with one trace inside, which opens with a double click and can be sent to a player on appeal.
 * File work only; callers run it off the main thread.
 */
final class TraceViewer {

    static final String RESOURCE = "viewer/viewer.html";
    /** The empty data slot in the page; the plugin fills it with the trace as base64. */
    static final String SLOT = "<script id=\"actrace-data\" type=\"application/octet-stream\" data-name=\"\"></script>";

    private final File dir;
    private volatile String template;

    TraceViewer(File dir) {
        this.dir = dir;
    }

    File dir() {
        return dir;
    }

    /** The page from the jar (read once). */
    String template() throws IOException {
        String t = template;
        if (t == null) {
            try (InputStream in = TraceViewer.class.getClassLoader().getResourceAsStream(RESOURCE)) {
                if (in == null) {
                    throw new IOException("missing " + RESOURCE + " in the plugin jar");
                }
                t = new String(readAll(in), StandardCharsets.UTF_8);
            }
            if (!t.contains(SLOT)) {
                throw new IOException(RESOURCE + " has no data slot");
            }
            template = t;
        }
        return t;
    }

    /** Writes the plain viewer, unless the same page is already there. Returns the file. */
    File installBlank() throws IOException {
        File out = new File(dir, "viewer.html");
        byte[] page = template().getBytes(StandardCharsets.UTF_8);
        if (out.isFile() && out.length() == page.length && Arrays.equals(Files.readAllBytes(out.toPath()), page)) {
            return out;
        }
        write(out, page);
        return out;
    }

    /** Writes {@code viewer/<trace name>.html} with the trace inside. Returns the file. */
    File export(File trace) throws IOException {
        byte[] bytes = Files.readAllBytes(trace.toPath());
        String name = trace.getName();
        String page = embed(template(), name, bytes);
        String base = name.endsWith(".actrace") ? name.substring(0, name.length() - ".actrace".length()) : name;
        File out = new File(dir, base + ".html");
        write(out, page.getBytes(StandardCharsets.UTF_8));
        return out;
    }

    /** The page with {@code trace} in its data slot. */
    static String embed(String template, String name, byte[] trace) {
        String filled = "<script id=\"actrace-data\" type=\"application/octet-stream\" data-name=\"" + attribute(name)
                + "\">" + Base64.getEncoder().encodeToString(trace) + "</script>";
        int at = template.indexOf(SLOT);
        return template.substring(0, at) + filled + template.substring(at + SLOT.length());
    }

    private static String attribute(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }

    private void write(File out, byte[] data) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("cannot create " + dir);
        }
        File tmp = new File(dir, out.getName() + ".tmp");
        Files.write(tmp.toPath(), data);
        Files.move(tmp.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 16);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
