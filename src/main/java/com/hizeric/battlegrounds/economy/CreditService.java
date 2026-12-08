package com.hizeric.battlegrounds.economy;

import com.hizeric.battlegrounds.config.PluginSettings;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Round-scoped credit balances. Main-thread only (all callers are event/command handlers).
 * Balances survive death and disconnect-rejoin within a round; {@link #clearRound()} at round
 * end discards everything. Unregistered players have no account and cannot be paid or charged.
 */
public final class CreditService {

    private final Supplier<PluginSettings> settings;
    private final Map<UUID, Integer> balances = new HashMap<>();

    public CreditService(Supplier<PluginSettings> settings) {
        this.settings = settings;
    }

    public void clearRound() {
        balances.clear();
    }

    /** Gives a participant the configured starting balance (once; rejoining keeps the balance). */
    public void register(UUID player) {
        if (player != null) balances.putIfAbsent(player, settings.get().startingCredits());
    }

    public boolean isRegistered(UUID player) {
        return player != null && balances.containsKey(player);
    }

    public int balance(UUID player) {
        return player == null ? 0 : balances.getOrDefault(player, 0);
    }

    /** Credits a registered player. Returns false for unregistered players or non-positive amounts. */
    public boolean award(UUID player, int amount) {
        if (player == null || amount <= 0 || !balances.containsKey(player)) return false;
        long updated = (long) balances.get(player) + amount;
        balances.put(player, (int) Math.min(Integer.MAX_VALUE, updated));
        return true;
    }

    /** Atomically checks and deducts. A zero amount always succeeds for a registered player. */
    public boolean trySpend(UUID player, int amount) {
        if (player == null || amount < 0 || !balances.containsKey(player)) return false;
        int balance = balances.get(player);
        if (balance < amount) return false;
        balances.put(player, balance - amount);
        return true;
    }
}
