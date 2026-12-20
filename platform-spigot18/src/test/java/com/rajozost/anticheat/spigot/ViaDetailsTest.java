package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ViaDetailsTest {

    private static byte[] json(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void readsViaVersionsPlayerDetails() {
        // As ViaVersion 5 on Velocity writes them (ConnectionDetails.sendPlayerDetails, Gson, compact).
        byte[] details = json("{\"specVersion\":1,\"platformName\":\"Velocity\",\"platformVersion\":\"5.4.0\","
                + "\"version\":769,\"versionName\":\"1.21.4\",\"versionType\":\"RELEASE\"}");
        assertEquals(769, ViaDetails.version(details));
        assertEquals("1.21.4", ViaDetails.name(details));
        byte[] spaced = json(" { \"versionName\" : \"1.7.6-1.7.10\" , \"version\" : 5 } ");
        assertEquals(5, ViaDetails.version(spaced));
        assertEquals("1.7.6-1.7.10", ViaDetails.name(spaced));
    }

    @Test
    void otherKeysEndingInVersionAreNotTheVersion() {
        assertEquals(-1, ViaDetails.version(json("{\"specVersion\":1,\"platformVersion\":\"769\"}")));
        assertEquals(-1, ViaDetails.version(json("{\"name\":\"\\\"version\\\":769\"}")));
    }

    @Test
    void anythingElseIsNotRead() {
        assertEquals(-1, ViaDetails.version(null));
        assertEquals(-1, ViaDetails.version(json("")));
        assertEquals(-1, ViaDetails.version(json("[769]")));
        assertEquals(-1, ViaDetails.version(json("{\"version\":-5}")));
        assertEquals(-1, ViaDetails.version(json("{\"version\":99999999999}")));
        assertEquals(-1, ViaDetails.version(json("{\"a\":{\"version\":769}}")));
        assertEquals(-1, ViaDetails.version(json("{\"version\":\"unterminated}")));
        assertEquals(-1, ViaDetails.version(new byte[2048]));
        assertNull(ViaDetails.name(json("{\"versionName\":\"bad\u0001\"}")));
        assertNull(ViaDetails.name(json("{\"versionName\":\"" + new String(new char[40]).replace('\0', 'a')
                + "\"}")));
    }
}
