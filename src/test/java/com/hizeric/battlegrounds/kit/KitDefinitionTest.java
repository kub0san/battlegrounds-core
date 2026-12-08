package com.hizeric.battlegrounds.kit;

import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

import java.util.Map;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KitDefinitionTest {

    @BeforeEach
    void setUp() {
        MockBukkit.mock();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    @Test
    void defaultsContainIronSwordAndArmor() {
        KitDefinition kit = KitDefinition.defaults();
        assertEquals(Material.IRON_SWORD, kit.storageTemplate()[0].getType());
        assertEquals(Material.IRON_HELMET, kit.armorTemplate()[3].getType());
        assertEquals(Material.IRON_CHESTPLATE, kit.armorTemplate()[2].getType());
    }

    @Test
    void templatesAreClones() {
        KitDefinition kit = KitDefinition.defaults();
        kit.storageTemplate()[0].setAmount(9);
        assertEquals(1, kit.storageTemplate()[0].getAmount());
    }

    @Test
    void parsesConfigAndSkipsInvalidEntries() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("ffa.kit.storage", java.util.List.of(
                Map.of("material", "DIAMOND_SWORD", "amount", 1, "slot", 4),
                Map.of("material", "NOT_A_REAL_ITEM", "amount", 1, "slot", 5),
                Map.of("material", "BOW", "amount", 1, "slot", 4),
                Map.of("material", "ARROW", "amount", 999, "slot", 6),
                Map.of("material", "STONE", "amount", 1, "slot", 99)));
        config.set("ffa.kit.armor", java.util.List.of(
                Map.of("material", "CHAINMAIL_HELMET", "slot", "HEAD"),
                Map.of("material", "STONE", "slot", "MIDDLE")));

        KitDefinition kit = KitDefinition.from(config, Logger.getLogger("test"));

        assertEquals(Material.DIAMOND_SWORD, kit.storageTemplate()[4].getType()); // first wins
        assertNull(kit.storageTemplate()[5]);
        assertEquals(64, kit.storageTemplate()[6].getAmount()); // clamped to max stack
        assertEquals(Material.CHAINMAIL_HELMET, kit.armorTemplate()[3].getType());
        assertNotNull(kit);
        assertTrue(true);
    }
}
