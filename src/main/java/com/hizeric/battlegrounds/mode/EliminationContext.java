package com.hizeric.battlegrounds.mode;

import org.bukkit.entity.Player;

/**
 * Authoritative facts about one participant death, taken from server-side event data.
 * {@code killer} is the attributed player, or null for environmental/self deaths and any
 * context the server cannot attribute to a player. Never derived from death messages.
 */
public record EliminationContext(Player victim, Player killer) {
}
