package com.hizeric.battlegrounds.arena.restore.blockentity;

import com.destroystokyo.paper.profile.ProfileProperty;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.DyeColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.BrushableBlock;
import org.bukkit.block.Chest;
import org.bukkit.block.DecoratedPot;
import org.bukkit.block.Sign;
import org.bukkit.block.Skull;
import org.bukkit.block.sign.Side;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootContext;
import org.bukkit.loot.LootTable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.block.state.ChestStateMock;
import org.mockbukkit.mockbukkit.block.state.SignStateMock;
import org.mockbukkit.mockbukkit.block.state.SkullStateMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Per-family capture -> mutate -> apply round trips through the public registry envelope.
 *
 * <p>MockBukkit leaves a few tile-state methods unimplemented (loot tables, sign wax), so the
 * affected families run against small subclasses that implement just those accessors, and each
 * family is registered with only its own handler. Loot tables cannot be re-bound by key in a mock
 * server, so the loot family round trip covers the unopened state plus serialization/comparison of
 * a bound table.</p>
 */
class BlockEntityHandlerTest {

    private ServerMock server;
    private WorldMock world;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("arena");
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private Block blockAt(Material material) {
        world.getBlockAt(0, 60, 0).setType(material);
        return world.getBlockAt(0, 60, 0);
    }

    private static BlockEntityRegistry registry(BlockEntityHandler handler) {
        return new BlockEntityRegistry().register(handler);
    }

    private static byte[] capture(BlockEntityRegistry registry, BlockState state) throws IOException {
        byte[] payload = registry.capture(state);
        assertTrue(payload != null, "the registry must handle " + state.getType());
        return payload;
    }

    @Test
    void inventoryFamilyRoundTripsContainerContents() throws IOException {
        BlockEntityRegistry registry = registry(new InventoryEntityHandler());
        Chest chest = (Chest) blockAt(Material.CHEST).getState();
        chest.getSnapshotInventory().setItem(0, new ItemStack(Material.DIAMOND, 3));
        chest.getSnapshotInventory().setItem(4, new ItemStack(Material.SHIELD));
        byte[] payload = capture(registry, chest);

        chest.getSnapshotInventory().clear();
        assertFalse(registry.matches(chest, payload), "an emptied chest must not match the capture");

        assertTrue(registry.apply(chest, payload));
        assertEquals(Material.DIAMOND, chest.getSnapshotInventory().getItem(0).getType());
        assertEquals(3, chest.getSnapshotInventory().getItem(0).getAmount());
        assertEquals(Material.SHIELD, chest.getSnapshotInventory().getItem(4).getType());
        assertTrue(registry.matches(chest, payload));
    }

    @Test
    void lootFamilyRoundTripsTheUnopenedStateAndComparesABoundTable() throws IOException {
        BlockEntityRegistry registry = registry(new LootableEntityHandler());
        TestChest chest = new TestChest(blockAt(Material.CHEST));
        byte[] unopened = capture(registry, chest);
        assertTrue(registry.matches(chest, unopened));

        chest.setLootTable(new TestLootTable(NamespacedKey.minecraft("empty")), 7L);
        assertFalse(registry.matches(chest, unopened));
        byte[] opened = capture(registry, chest);
        assertTrue(registry.matches(chest, opened));

        assertTrue(registry.apply(chest, unopened));
        assertFalse(chest.hasLootTable());
    }

    @Test
    void signFamilyRoundTripsBothSides() throws IOException {
        BlockEntityRegistry registry = registry(new SignEntityHandler());
        Sign sign = new TestSign(blockAt(Material.OAK_SIGN));
        sign.getSide(Side.FRONT).line(0, Component.text("front line"));
        sign.getSide(Side.FRONT).setColor(DyeColor.RED);
        sign.getSide(Side.FRONT).setGlowingText(true);
        sign.getSide(Side.BACK).line(1, Component.text("back line"));
        sign.setWaxed(true);
        byte[] payload = capture(registry, sign);

        sign.getSide(Side.FRONT).line(0, Component.text("changed"));
        sign.getSide(Side.FRONT).setColor(DyeColor.BLUE);
        sign.getSide(Side.BACK).line(1, Component.empty());
        sign.setWaxed(false);
        assertFalse(registry.matches(sign, payload));

        assertTrue(registry.apply(sign, payload));
        assertEquals("front line", plain(sign.getSide(Side.FRONT).line(0)));
        assertEquals(DyeColor.RED, sign.getSide(Side.FRONT).getColor());
        assertTrue(sign.getSide(Side.FRONT).isGlowingText());
        assertEquals("back line", plain(sign.getSide(Side.BACK).line(1)));
        assertTrue(sign.isWaxed());
        assertTrue(registry.matches(sign, payload));
    }

    @Test
    void skullFamilyRoundTripsTheOwnerProfileAndSound() throws IOException {
        BlockEntityRegistry registry = registry(new SkullEntityHandler());
        Skull skull = new TestSkull(blockAt(Material.PLAYER_HEAD));
        UUID owner = UUID.randomUUID();
        skull.setProfile(ResolvableProfile.resolvableProfile()
                .name("Notch")
                .uuid(owner)
                .addProperty(new ProfileProperty("textures", "value", "signature"))
                .build());
        skull.setNoteBlockSound(NamespacedKey.minecraft("block.note_block.pling"));
        byte[] payload = capture(registry, skull);

        skull.setProfile(ResolvableProfile.resolvableProfile().name("Other").build());
        skull.setNoteBlockSound(null);
        assertFalse(registry.matches(skull, payload));

        assertTrue(registry.apply(skull, payload));
        assertEquals("Notch", skull.getProfile().name());
        assertEquals(owner, skull.getProfile().uuid());
        assertEquals(List.of(new ProfileProperty("textures", "value", "signature")),
                List.copyOf(skull.getProfile().properties()));
        assertEquals(NamespacedKey.minecraft("block.note_block.pling"), skull.getNoteBlockSound());
        assertTrue(registry.matches(skull, payload));
    }

    @Test
    void decoratedPotFamilyRoundTripsTheSherds() throws IOException {
        BlockEntityRegistry registry = registry(new DecoratedPotEntityHandler());
        DecoratedPot pot = (DecoratedPot) blockAt(Material.DECORATED_POT).getState();
        pot.setSherd(DecoratedPot.Side.FRONT, Material.SHELTER_POTTERY_SHERD);
        pot.setSherd(DecoratedPot.Side.BACK, Material.BRICK);
        byte[] payload = capture(registry, pot);

        pot.setSherd(DecoratedPot.Side.FRONT, null);
        pot.setSherd(DecoratedPot.Side.BACK, null);
        assertFalse(registry.matches(pot, payload));

        assertTrue(registry.apply(pot, payload));
        assertEquals(Material.SHELTER_POTTERY_SHERD, pot.getSherd(DecoratedPot.Side.FRONT));
        assertEquals(Material.BRICK, pot.getSherd(DecoratedPot.Side.BACK));
        assertTrue(registry.matches(pot, payload));
    }

    @Test
    void brushableFamilyRoundTripsTheHiddenItem() throws IOException {
        BlockEntityRegistry registry = registry(new BrushableEntityHandler());
        BrushableBlock brushable = (BrushableBlock) blockAt(Material.SUSPICIOUS_SAND).getState();
        brushable.setItem(new ItemStack(Material.EMERALD, 2));
        byte[] payload = capture(registry, brushable);

        brushable.setItem(new ItemStack(Material.COAL));
        assertFalse(registry.matches(brushable, payload));

        assertTrue(registry.apply(brushable, payload));
        assertEquals(Material.EMERALD, brushable.getItem().getType());
        assertEquals(2, brushable.getItem().getAmount());
        assertTrue(registry.matches(brushable, payload));

        brushable.setItem(null);
        assertTrue(registry.apply(brushable, payload));
        assertEquals(Material.EMERALD, brushable.getItem().getType());
    }

    @Test
    void threeBytePayloadIsNotTreatedAsLegacy() throws IOException {
        BlockEntityRegistry registry = registry(new InventoryEntityHandler());
        Chest chest = (Chest) blockAt(Material.CHEST).getState();
        // Exactly 3 bytes: the old guard let this through and then read payload[3], throwing
        // ArrayIndexOutOfBounds. If it were still classified as a legacy envelope, legacyMatches
        // would read the UTF id "A", find no handler and return true; with the fixed guard it is a
        // truncated segmented envelope and is rejected as corrupt instead.
        byte[] threeBytes = {0, 1, 'A'};
        assertThrows(IOException.class, () -> registry.matches(chest, threeBytes));
        assertThrows(IOException.class, () -> registry.apply(chest, threeBytes));
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    /** MockBukkit's chest loot accessors are unimplemented; this one keeps them in memory. */
    private static final class TestChest extends ChestStateMock {
        private LootTable table;
        private long seed;

        TestChest(Block block) {
            super(block);
        }

        @Override
        public boolean hasLootTable() {
            return table != null;
        }

        @Override
        public LootTable getLootTable() {
            return table;
        }

        @Override
        public void setLootTable(LootTable table) {
            this.table = table;
        }

        @Override
        public void setLootTable(LootTable table, long seed) {
            this.table = table;
            this.seed = seed;
        }

        @Override
        public void clearLootTable() {
            table = null;
        }

        @Override
        public long getSeed() {
            return seed;
        }

        @Override
        public void setSeed(long seed) {
            this.seed = seed;
        }
    }

    /** MockBukkit's sign wax accessors are unimplemented; this one keeps the flag in memory. */
    private static final class TestSign extends SignStateMock {
        private boolean waxed;

        TestSign(Block block) {
            super(block);
        }

        @Override
        public boolean isWaxed() {
            return waxed;
        }

        @Override
        public void setWaxed(boolean waxed) {
            this.waxed = waxed;
        }
    }

    /** MockBukkit's skull profile/sound accessors are unimplemented; this one keeps them in memory. */
    private static final class TestSkull extends SkullStateMock {
        private ResolvableProfile profile;
        private NamespacedKey sound;

        TestSkull(Block block) {
            super(block);
        }

        @Override
        public ResolvableProfile getProfile() {
            return profile;
        }

        @Override
        public void setProfile(ResolvableProfile profile) {
            this.profile = profile;
        }

        @Override
        public NamespacedKey getNoteBlockSound() {
            return sound;
        }

        @Override
        public void setNoteBlockSound(NamespacedKey sound) {
            this.sound = sound;
        }
    }

    private record TestLootTable(NamespacedKey key) implements LootTable {
        @Override
        public Collection<ItemStack> populateLoot(Random random, LootContext context) {
            return List.of();
        }

        @Override
        public void fillInventory(org.bukkit.inventory.Inventory inventory,
                                  Random random, LootContext context) {
        }

        @Override
        public NamespacedKey getKey() {
            return key;
        }
    }
}
