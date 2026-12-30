package com.rajozost.anticheat.spigot.menu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.jar.JarFile;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Opcodes;

/** Every item of the menu exists on every server. */
class IconTest {

    @ParameterizedTest
    @EnumSource(Icon.class)
    void existsOnA18Server(Icon icon) {
        assertTrue(icon.stack().getType() != Material.AIR);
    }

    @Test
    void a18ServerGetsTheColourAsData() {
        ItemStack on = Icon.toggle(true).stack();
        assertEquals(Material.INK_SACK, on.getType());
        assertEquals(10, on.getDurability());
        assertEquals(Material.BRICK, Icon.BRICKS.stack().getType());
    }

    @ParameterizedTest
    @ValueSource(strings = {"serverapi.oldest", "serverapi.newest"})
    void existsOnAModernServer(String api) throws Exception {
        Set<String> materials = new HashSet<>();
        try (JarFile jar = new JarFile(System.getProperty(api));
             InputStream in = jar.getInputStream(jar.getEntry("org/bukkit/Material.class"))) {
            new ClassReader(in).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public FieldVisitor visitField(int access, String name, String type, String signature, Object value) {
                    materials.add(name);
                    return null;
                }
            }, ClassReader.SKIP_CODE);
        }
        for (Icon icon : Icon.values()) {
            assertTrue(materials.contains(icon.name()), icon.name());
        }
    }
}
