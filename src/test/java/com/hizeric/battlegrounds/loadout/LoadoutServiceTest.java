package com.hizeric.battlegrounds.loadout;

import com.hizeric.battlegrounds.config.PluginSettings;
import com.hizeric.battlegrounds.config.SettingsHolder;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoadoutServiceTest {

    private ServerMock server;
    private SettingsHolder settings;
    private LoadoutService loadouts;
    private UUID player;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        settings = new SettingsHolder(PluginSettings.defaults());
        loadouts = new LoadoutService(settings::get);
        player = UUID.randomUUID();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private static ItemStack stack(Material material, int amount) {
        return new ItemStack(material, amount);
    }

    private BaseKitAssignment baseWithSwordAndArrows() {
        ItemStack[] storage = new ItemStack[36];
        storage[0] = stack(Material.IRON_SWORD, 1);
        return new BaseKitAssignment("ffa", storage, new ItemStack[4], null,
                Map.of(stack(Material.ARROW, 1), 16));
    }

    @Test
    void compositionPlacesBaseThenPurchasedThenConsumables() {
        ItemStack[] purchasedStorage = new ItemStack[36];
        purchasedStorage[0] = stack(Material.BOW, 1); // collides with base sword slot
        loadouts.startPlayer(player, baseWithSwordAndArrows(),
                new PurchasedEquipment(purchasedStorage, new ItemStack[4], null, Map.of()));

        PlayerMock mock = server.addPlayer();
        loadouts.startPlayer(mock.getUniqueId(), baseWithSwordAndArrows(),
                new PurchasedEquipment(purchasedStorage, new ItemStack[4], null, Map.of()));
        assertTrue(loadouts.applyTo(mock));

        assertEquals(Material.IRON_SWORD, mock.getInventory().getItem(0).getType());
        assertEquals(Material.BOW, mock.getInventory().getItem(1).getType()); // displaced
        assertEquals(Material.ARROW, mock.getInventory().getItem(2).getType());
        assertEquals(16, mock.getInventory().getItem(2).getAmount());
    }

    @Test
    void consumableReconciliationOnlyDecreases() {
        PlayerMock mock = server.addPlayer();
        loadouts.startPlayer(mock.getUniqueId(), baseWithSwordAndArrows(),
                PurchasedEquipment.empty());
        loadouts.applyTo(mock);
        // Live inventory now holds 16 arrows. Player shoots 6 (3 stacks worth removed).
        mock.getInventory().setItem(1, stack(Material.ARROW, 10));

        loadouts.reconcileConsumables(mock);
        assertEquals(10, loadouts.consumableCount(mock.getUniqueId(), Material.ARROW));

        // Picking up world arrows afterwards must not raise the authoritative count.
        mock.getInventory().setItem(2, stack(Material.ARROW, 64));
        loadouts.reconcileConsumables(mock);
        assertEquals(10, loadouts.consumableCount(mock.getUniqueId(), Material.ARROW));
    }

    @Test
    void arrangementCommitConservesPurchasedDurablesOnly() {
        ItemStack[] purchasedStorage = new ItemStack[36];
        purchasedStorage[3] = stack(Material.SHIELD, 1);
        loadouts.startPlayer(player, baseWithSwordAndArrows(),
                new PurchasedEquipment(purchasedStorage, new ItemStack[4], null, Map.of()));

        ItemStack[] rearranged = new ItemStack[36];
        rearranged[7] = stack(Material.SHIELD, 1);
        assertTrue(loadouts.commitArrangement(player, rearranged, new ItemStack[4], null));

        ItemStack[] created = new ItemStack[36];
        created[7] = stack(Material.SHIELD, 1);
        created[8] = stack(Material.DIAMOND, 1);
        assertFalse(loadouts.commitArrangement(player, created, new ItemStack[4], null));

        ItemStack[] withBaseKitItem = new ItemStack[36];
        withBaseKitItem[7] = stack(Material.SHIELD, 1);
        withBaseKitItem[9] = stack(Material.IRON_SWORD, 1);
        assertFalse(loadouts.commitArrangement(player, withBaseKitItem, new ItemStack[4], null));
    }

    @Test
    void arrangementRejectsNonArmorInArmorSlots() {
        loadouts.startPlayer(player, baseWithSwordAndArrows(),
                new PurchasedEquipment(new ItemStack[36], new ItemStack[4],
                        stack(Material.SHIELD, 1), Map.of()));

        ItemStack[] armor = new ItemStack[4];
        armor[2] = stack(Material.SHIELD, 1);
        assertFalse(loadouts.commitArrangement(player, new ItemStack[36], armor, null));
        assertTrue(loadouts.commitArrangement(player, new ItemStack[36],
                new ItemStack[4], stack(Material.SHIELD, 1)));
    }

    @Test
    void fitsRejectsOverfullComposition() {
        ItemStack[] baseStorage = new ItemStack[36];
        for (int i = 0; i < 36; i++) baseStorage[i] = stack(Material.STONE, 64);
        ItemStack[] baseArmor = new ItemStack[4];
        for (int i = 0; i < 4; i++) baseArmor[i] = stack(Material.STONE, 64);
        ItemStack[] purchasedStorage = new ItemStack[36];
        purchasedStorage[0] = stack(Material.DIRT, 1);
        RoundPlayerState state = new RoundPlayerState(
                new BaseKitAssignment("ffa", baseStorage, baseArmor,
                        stack(Material.STONE, 64), Map.of()),
                new PurchasedEquipment(purchasedStorage, new ItemStack[4], null, Map.of()),
                new java.util.HashMap<>());
        assertFalse(loadouts.fits(state));
    }

    @Test
    void snapshotStateIsIsolated() {
        loadouts.startPlayer(player, baseWithSwordAndArrows(), PurchasedEquipment.empty());
        RoundPlayerState copy = loadouts.snapshotState(player).orElseThrow();
        copy.baseKit().storage()[0].setAmount(9);
        copy.purchased().consumableCounts().clear();

        RoundPlayerState again = loadouts.snapshotState(player).orElseThrow();
        assertEquals(1, again.baseKit().storage()[0].getAmount());
        assertEquals(16, loadouts.consumableCount(player, Material.ARROW));
    }

    @Test
    void clearRoundDropsEverything() {
        loadouts.startPlayer(player, baseWithSwordAndArrows(), PurchasedEquipment.empty());
        loadouts.clearRound();
        assertFalse(loadouts.has(player));
    }
}
