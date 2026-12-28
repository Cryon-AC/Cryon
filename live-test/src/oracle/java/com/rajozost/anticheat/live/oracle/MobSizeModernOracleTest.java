package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.live.TestServer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * {@link MobSizes} for 1.9+ clients against the numbers in Mojang's own jars ({@link MojangMobs}): each type has the
 * width and height of the largest mob ViaVersion can show it as.
 */
class MobSizeModernOracleTest {

    private static final Map<Integer, List<String>> SHOWN_AS = new TreeMap<>();

    private static void shown(int type, String... names) {
        SHOWN_AS.put(type, Arrays.asList(names));
    }

    static {
        shown(50, "creeper");
        shown(51, "skeleton", "witherskeleton");
        shown(52, "spider");
        shown(54, "zombie", "zombievillager");
        shown(57, "pigzombie", "zombiepigman", "zombifiedpiglin");
        shown(58, "enderman");
        shown(59, "cavespider");
        shown(60, "silverfish");
        shown(61, "blaze");
        shown(66, "witch");
        shown(67, "endermite");
        shown(90, "pig");
        shown(91, "sheep");
        shown(92, "cow");
        shown(93, "chicken");
        shown(95, "wolf");
        shown(96, "mushroomcow", "mooshroom");
        shown(97, "snowman", "snowgolem");
        shown(98, "ozelot", "ocelot", "cat");
        shown(99, "villagergolem", "irongolem");
        shown(100, "entityhorse", "horse", "donkey", "mule", "skeletonhorse", "zombiehorse");
        shown(101, "rabbit");
        shown(120, "villager");
        shown(MobSizes.ENDER_CRYSTAL, "endercrystal", "endcrystal");
    }

    /** One release of every box model since 1.9; the other releases have the same numbers (docs/PHYSICS-ORACLE.md). */
    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "1.10.2, 210, https://launcher.mojang.com/v1/objects/3d501b23df53c548254f5e3f66492d178a48db63/server.jar,"
                    + "195f468227c5f9218f3919538b9b16ba34adced67fc7d7b652c508a5e8d07a21",
            "1.13.2, 404, https://launcher.mojang.com/v1/objects/3737db93722a9e39eeada7c27e7aca28b144ffa7/server.jar,"
                    + "ffd3aa2c25c5ba68a706b59f2abdc69ac1748e115ca9d3b47941e197736f088e",
            "1.16.5, 754, https://launcher.mojang.com/v1/objects/1b557e7b033b583cd9f66746b7a9ab1ec1673ced/server.jar,"
                    + "58f329c7d2696526f948470aa6fd0b45545039b64cb75015e64c12194b373da6",
            "1.20.4, 765, https://piston-data.mojang.com/v1/objects/8dd1a28015f51b1803213892b50b7b4fc76e594d/server.jar,"
                    + "c03fa6f39daa69ddf413c965a3a83084db746a7a138ce535a693293b5472d363",
            "1.21.11, 774, https://piston-data.mojang.com/v1/objects/64bb6d763bed0a9f1d632ec347938594144943ed/server.jar,"
                    + "f83b8e093865806f931c7e34aae41b177d4c076335263dd124c75d6d65dd1726",
            "26.4.1, 778, https://piston-data.mojang.com/v1/objects/20079a472e74225dc17f924ae69eb7710b372f58/server.jar,"
                    + "ca9ff6a1b27e603d4abb3660eb00884019675471f8cfe99a4f4659d2c79ffa96"})
    void everyMobHasMojangsSize(String release, int protocol, String url, String sha256) throws IOException {
        Path dir = Files.createDirectories(Paths.get(System.getProperty("oracle.jars")));
        Path jar = TestServer.download(url, sha256, dir.resolve("server-" + release + ".jar"));
        List<String> names = new ArrayList<>(Arrays.asList("slime", "ghast", "bat", "squid"));
        SHOWN_AS.values().forEach(names::addAll);
        MojangMobs mobs = new MojangMobs(jar, names);
        for (Map.Entry<Integer, List<String>> e : SHOWN_AS.entrySet()) {
            int type = e.getKey();
            float width = 0.0F;
            float height = 0.0F;
            for (String name : e.getValue()) {
                float[] size = mobs.size(name);
                width = size == null ? width : Math.max(width, size[0]);
                height = size == null ? height : Math.max(height, size[1]);
            }
            assertEquals((double) (width / 2.0F), MobSizes.halfWidth(type, protocol), e.getValue() + ": half width");
            assertEquals((double) height, MobSizes.height(type, protocol), e.getValue() + ": height");
        }
        slimes(mobs, protocol);
    }

    private static void slimes(MojangMobs mobs, int protocol) {
        float[] type = mobs.size("slime");
        assertNotNull(type);
        float base = protocol >= Protocols.V1_14 ? type[0] : 1.0F; // older ones set the size alone
        for (int size = 1; size <= 127; size++) {
            float width = base * (mobs.slimeFactor * (float) size);
            assertEquals((double) width, MobSizes.slimeWidth(size, protocol), "slime of size " + size);
            assertEquals((double) (width / 2.0F), MobSizes.slimeHalfWidth(size, protocol), "slime of size " + size);
        }
    }
}
