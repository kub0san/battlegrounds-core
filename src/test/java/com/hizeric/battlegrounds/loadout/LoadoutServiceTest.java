package com.hizeric.battlegrounds.loadout;

import com.hizeric.battlegrounds.loadout.LoadoutService.Loadout;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoadoutServiceTest {

    private ServerMock server;
    private LoadoutService loadouts;
    private UUID player;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        loadouts = new LoadoutService();
        player = UUID.randomUUID();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private Loadout withItem(Material material, int slot) {
        ItemStack[] storage = new ItemStack[36];
        storage[slot] = new ItemStack(material);
        return new Loadout(storage, new ItemStack[4], null);
    }

    @Test
    void snapshotIsIsolatedFromAuthoritativeState() {
        loadouts.start(player, withItem(Material.DIAMOND_SWORD, 0));
        Loadout snapshot = loadouts.snapshot(player).orElseThrow();
        snapshot.storage()[0].setAmount(7);
        snapshot.storage()[1] = new ItemStack(Material.EMERALD);

        Loadout again = loadouts.snapshot(player).orElseThrow();
        assertEquals(1, again.storage()[0].getAmount());
        assertEquals(null, again.storage()[1]);
    }

    @Test
    void addMergesIntoSimilarStacksThenEmptySlots() {
        ItemStack[] storage = new ItemStack[36];
        storage[0] = new ItemStack(Material.ARROW, 10);
        loadouts.start(player, new Loadout(storage, new ItemStack[4], null));

        assertTrue(loadouts.add(player, new ItemStack(Material.ARROW, 5)));
        Loadout after = loadouts.snapshot(player).orElseThrow();
        assertEquals(15, after.storage()[0].getAmount());
    }

    @Test
    void addToFullLoadoutFailsWithoutPartialGrant() {
        ItemStack[] storage = new ItemStack[36];
        for (int i = 0; i < storage.length; i++) storage[i] = new ItemStack(Material.STONE, 64);
        loadouts.start(player, new Loadout(storage, new ItemStack[4], null));

        assertFalse(loadouts.canFit(player, new ItemStack(Material.DIRT)));
        assertFalse(loadouts.add(player, new ItemStack(Material.DIRT)));
        Loadout after = loadouts.snapshot(player).orElseThrow();
        for (ItemStack stack : after.storage()) assertEquals(Material.STONE, stack.getType());
    }

    @Test
    void commitAcceptsRearrangedAndRejectsCreatedOrRemovedItems() {
        loadouts.start(player, withItem(Material.IRON_SWORD, 0));

        Loadout rearranged = loadouts.snapshot(player).orElseThrow();
        rearranged.storage()[5] = rearranged.storage()[0];
        rearranged.storage()[0] = null;
        assertTrue(loadouts.commitIfConserved(player, rearranged));
        assertEquals(Material.IRON_SWORD,
                loadouts.snapshot(player).orElseThrow().storage()[5].getType());

        Loadout created = loadouts.snapshot(player).orElseThrow();
        created.storage()[6] = new ItemStack(Material.DIAMOND);
        assertFalse(loadouts.commitIfConserved(player, created));

        Loadout removed = loadouts.snapshot(player).orElseThrow();
        removed.storage()[5] = null;
        assertFalse(loadouts.commitIfConserved(player, removed));
    }

    @Test
    void applyToOverwritesLiveInventory() {
        PlayerMock mock = server.addPlayer();
        loadouts.start(mock.getUniqueId(), withItem(Material.BOW, 2));

        assertTrue(loadouts.applyTo(mock));
        assertEquals(Material.BOW, mock.getInventory().getItem(2).getType());
        assertEquals(null, mock.getInventory().getItem(0));
    }

    @Test
    void clearRoundDropsEverything() {
        loadouts.start(player, withItem(Material.BOW, 0));
        loadouts.clearRound();
        assertFalse(loadouts.has(player));
    }
}
