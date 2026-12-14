package com.hizeric.battlegrounds.arena;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArenaMapIdsTest {

    @Test
    void normalizesToLowercaseAndValidates() {
        assertEquals("arena-1", ArenaMapIds.normalize(" Arena-1 "));
        assertTrue(ArenaMapIds.isValid("arena-1"));
        assertTrue(ArenaMapIds.isValid("a"));
        assertTrue(ArenaMapIds.isValid("a".repeat(32)));
        assertFalse(ArenaMapIds.isValid("../arena"));
        assertFalse(ArenaMapIds.isValid("a.b"));
        assertFalse(ArenaMapIds.isValid("a".repeat(33)));
        assertFalse(ArenaMapIds.isValid("Arena"));
        assertFalse(ArenaMapIds.isValid(""));
        assertNull(ArenaMapIds.normalize(null));
    }
}
