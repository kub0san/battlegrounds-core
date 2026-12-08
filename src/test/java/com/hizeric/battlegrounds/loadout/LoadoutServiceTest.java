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
    void cursorHeldConsumableStillCountsAndIsReplacedOnce() {
        PlayerMock mock = server.addPlayer();
        loadouts.startPlayer(mock.getUniqueId(), baseWithSwordAndArrows(),
                PurchasedEquipment.empty());
        loadouts.applyTo(mock);

        // While a GUI is open the whole arrow stack can sit on the cursor.
        mock.getInventory().remove(Material.ARROW);
        mock.setItemOnCursor(stack(Material.ARROW, 16));

        // Excluding the cursor would silently delete these 16 arrows here.
        loadouts.reconcileConsumables(mock);
        assertEquals(16, loadouts.consumableCount(mock.getUniqueId(), Material.ARROW));

        // The cursor is cleared on close; the count must place the arrows back exactly once.
        mock.setItemOnCursor(null);
        assertTrue(loadouts.applyTo(mock));
        int total = 0;
        for (ItemStack stack : mock.getInventory().getStorageContents()) {
            if (stack != null && stack.getType() == Material.ARROW) total += stack.getAmount();
        }
        assertEquals(16, total);
    }

    @Test
    void durableDamageSurvivesRebuilds() {
        PlayerMock mock = server.addPlayer();
        loadouts.startPlayer(mock.getUniqueId(), baseWithSwordAndArrows(),
                PurchasedEquipment.empty());
        assertTrue(loadouts.applyTo(mock));

        ItemStack sword = mock.getInventory().getItem(0);
        var meta = sword.getItemMeta();
        org.junit.jupiter.api.Assertions.assertTrue(
                meta instanceof org.bukkit.inventory.meta.Damageable, "sword meta carries damage");
        ((org.bukkit.inventory.meta.Damageable) meta).setDamage(37);
        sword.setItemMeta(meta);

        // A rebuild (purchase/editor close/respawn) must not quietly repair the sword.
        assertTrue(loadouts.applyTo(mock));

        ItemStack rebuilt = mock.getInventory().getItem(0);
        var rebuiltMeta = rebuilt.getItemMeta();
        assertEquals(37, ((org.bukkit.inventory.meta.Damageable) rebuiltMeta).getDamage());
    }

    @Test
    void failedCompositionLeavesTheLiveInventoryUntouched() {
        ItemStack[] storage = new ItemStack[36];
        for (int i = 0; i < storage.length; i++) storage[i] = stack(Material.STONE, 64);
        PlayerMock mock = server.addPlayer();
        loadouts.startPlayer(mock.getUniqueId(),
                new BaseKitAssignment("ffa", storage, new ItemStack[4], null,
                        Map.of(stack(Material.ARROW, 1), 16)),
                PurchasedEquipment.empty());
        mock.getInventory().setItem(0, stack(Material.DIAMOND, 1));
        mock.setItemOnCursor(stack(Material.EMERALD, 1));

        // The arrows have nowhere to go: composition overflows and must not project at all.
        assertFalse(loadouts.applyTo(mock));

        org.junit.jupiter.api.Assertions.assertEquals(Material.DIAMOND,
                mock.getInventory().getItem(0).getType());
        org.junit.jupiter.api.Assertions.assertEquals(Material.EMERALD,
                mock.getItemOnCursor().getType());
        org.junit.jupiter.api.Assertions.assertNull(mock.getInventory().getItem(1));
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
    void placeDurableRoutesArmorToItsOwnSlot() {
        PurchasedEquipment purchased = PurchasedEquipment.empty();
        assertTrue(LoadoutService.placeDurable(purchased, stack(Material.DIAMOND_CHESTPLATE, 1)));
        assertTrue(LoadoutService.placeDurable(purchased, stack(Material.IRON_HELMET, 1)));
        assertTrue(LoadoutService.placeDurable(purchased, stack(Material.IRON_LEGGINGS, 1)));
        assertTrue(LoadoutService.placeDurable(purchased, stack(Material.IRON_BOOTS, 1)));
        assertTrue(LoadoutService.placeDurable(purchased, stack(Material.ELYTRA, 1)));

        ItemStack[] armor = purchased.arrangementArmor();
        assertEquals(Material.IRON_BOOTS, armor[0].getType());
        assertEquals(Material.IRON_LEGGINGS, armor[1].getType());
        assertEquals(Material.DIAMOND_CHESTPLATE, armor[2].getType());
        assertEquals(Material.IRON_HELMET, armor[3].getType());
        // Second chestplate piece cannot wear twice: it lands in storage instead.
        assertTrue(LoadoutService.placeDurable(purchased, stack(Material.NETHERITE_CHESTPLATE, 1)));
        assertEquals(Material.ELYTRA, purchased.arrangementStorage()[0].getType());
        assertEquals(Material.NETHERITE_CHESTPLATE, purchased.arrangementStorage()[1].getType());
    }

    @Test
    void purchasedChestplateOverridesBaseChestplateNotBoots() {
        ItemStack[] baseArmor = new ItemStack[4];
        baseArmor[2] = stack(Material.IRON_CHESTPLATE, 1);
        baseArmor[3] = stack(Material.IRON_HELMET, 1);
        var base = new BaseKitAssignment("ffa", new ItemStack[36], baseArmor, null, Map.of());
        ItemStack[] purchasedArmor = new ItemStack[4];
        purchasedArmor[2] = stack(Material.DIAMOND_CHESTPLATE, 1);
        var state = new RoundPlayerState(base,
                new PurchasedEquipment(new ItemStack[36], purchasedArmor, null, Map.of()),
                new java.util.HashMap<>());

        LoadoutService.Composed composed = loadouts.compose(state);

        assertEquals(Material.DIAMOND_CHESTPLATE, composed.armor()[2].getType());
        assertEquals(Material.IRON_HELMET, composed.armor()[3].getType());
        assertEquals(null, composed.armor()[0]);
        assertEquals(null, composed.armor()[1]);
    }

    @Test
    void arrangementRejectsArmorInWrongSlot() {
        ItemStack[] purchasedArmor = new ItemStack[4];
        purchasedArmor[2] = stack(Material.DIAMOND_CHESTPLATE, 1);
        loadouts.startPlayer(player, baseWithSwordAndArrows(),
                new PurchasedEquipment(new ItemStack[36], purchasedArmor, null, Map.of()));

        ItemStack[] wrongSlot = new ItemStack[4];
        wrongSlot[0] = stack(Material.DIAMOND_CHESTPLATE, 1);
        assertFalse(loadouts.commitArrangement(player, new ItemStack[36], wrongSlot, null));
        assertTrue(loadouts.commitArrangement(player, new ItemStack[36], purchasedArmor, null));
    }

    @Test
    void baseKitAccessorsReturnDefensiveCopies() {
        var base = new BaseKitAssignment("ffa", baseWithSwordAndArrows().storage(),
                new ItemStack[4], stack(Material.SHIELD, 1), Map.of());

        base.storage()[0].setAmount(9);
        base.storage()[0] = null;
        base.offhand().setAmount(9);

        assertEquals(1, base.storage()[0].getAmount());
        assertEquals(Material.SHIELD, base.offhand().getType());
        assertEquals(1, base.offhand().getAmount());
    }

    @Test
    void clearRoundDropsEverything() {
        loadouts.startPlayer(player, baseWithSwordAndArrows(), PurchasedEquipment.empty());
        loadouts.clearRound();
        assertFalse(loadouts.has(player));
    }
}
