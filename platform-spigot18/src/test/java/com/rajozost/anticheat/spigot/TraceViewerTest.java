package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.replay.TraceFormat;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The staff viewer page (docs/VIEWER.md) reads every record type the plugin writes, and /ac view fills its slot. */
class TraceViewerTest {

    private static String page() throws Exception {
        return new TraceViewer(new java.io.File("unused")).template();
    }

    @Test
    void viewerKnowsEveryRecordType() throws Exception {
        Matcher block = Pattern.compile("const REC = \\{([^}]*)\\}").matcher(page());
        assertTrue(block.find(), "const REC table in viewer.html");
        Map<String, Integer> viewer = new TreeMap<>();
        Matcher entry = Pattern.compile("([A-Z_]+):\\s*(\\d+)").matcher(block.group(1));
        while (entry.find()) {
            viewer.put(entry.group(1), Integer.parseInt(entry.group(2)));
        }
        Map<String, Integer> format = new TreeMap<>();
        for (Field f : TraceFormat.class.getFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == byte.class) {
                format.put(f.getName(), Byte.toUnsignedInt(f.getByte(null))); // as the viewer reads it
            }
        }
        assertEquals(format, viewer, "viewer.html REC must match TraceFormat (add the record to the viewer's parser)");
    }

    @Test
    void exportFillsTheSlotOnce() throws Exception {
        String page = page();
        assertEquals(page.indexOf(TraceViewer.SLOT), page.lastIndexOf(TraceViewer.SLOT));
        byte[] trace = {0x41, 0x43, 0x54, 0x52, 0, 1, (byte) 0xFF};
        String filled = TraceViewer.embed(page, "0012_a\"b<c>.actrace", trace);
        assertTrue(!filled.contains(TraceViewer.SLOT));
        Matcher m = Pattern.compile("<script id=\"actrace-data\" type=\"application/octet-stream\" data-name=\"([^\"]*)\">"
                + "([A-Za-z0-9+/=]*)</script>").matcher(filled);
        assertTrue(m.find());
        assertEquals("0012_a&quot;b&lt;c&gt;.actrace", m.group(1));
        assertArrayEquals(trace, Base64.getDecoder().decode(m.group(2).getBytes(StandardCharsets.US_ASCII)));
        assertEquals(page.length() - TraceViewer.SLOT.length(), filled.length() - m.group(0).length());
    }
}
