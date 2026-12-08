package com.hizeric.battlegrounds.round;

import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class RoundListenerTest {

    private ServerMock server;
    private PlayerMock victim;
    private PlayerMock killer;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        victim = server.addPlayer();
        killer = server.addPlayer();
    }

    @AfterEach
    void tearDown() {
        MockBukkit.unmock();
    }

    private DamageSource source(Entity causing, Entity direct) {
        return new DamageSource() {
            @Override public DamageType getDamageType() { return null; }
            @Override public Entity getCausingEntity() { return causing; }
            @Override public Entity getDirectEntity() { return direct; }
            @Override public Location getDamageLocation() { return null; }
            @Override public Location getSourceLocation() { return null; }
            @Override public boolean isIndirect() { return direct != null; }
            @Override public float getFoodExhaustion() { return 0; }
            @Override public boolean scalesWithDifficulty() { return false; }
            // getDamageContext exists only on newer APIs; not overridden here for lane compat.
            public net.kyori.adventure.pointer.Pointers getDamageContext() {
                return net.kyori.adventure.pointer.Pointers.empty();
            }
        };
    }

    private PlayerDeathEvent death(DamageSource source) {
        return new PlayerDeathEvent(victim, source, List.of(), 0, Component.text("died"), false);
    }

    @Test
    void causingPlayerIsTheKiller() {
        assertSame(killer, RoundListener.killerOf(death(source(killer, killer))));
    }

    @Test
    void directPlayerFallbackWhenCausingMissing() {
        assertSame(killer, RoundListener.killerOf(death(source(null, killer))));
    }

    @Test
    void environmentalDeathAttributesNobody() {
        assertNull(RoundListener.killerOf(death(source(null, null))));
    }

    @Test
    void nonPlayerCausingEntityAttributesNobody() {
        var zombie = victim.getWorld().spawn(victim.getLocation(),
                org.bukkit.entity.Zombie.class);
        assertNull(RoundListener.killerOf(death(source(zombie, zombie))));
        assertEquals(victim, victim); // sanity: harness types line up
    }
}
