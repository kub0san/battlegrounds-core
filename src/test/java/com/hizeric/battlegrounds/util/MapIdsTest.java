package com.hizeric.battlegrounds.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MapIdsTest {

    @Test
    void normalizesToLowercaseAndValidates() {
        assertEquals("arena-1", MapIds.normalize(" Arena-1 "));
        assertTrue(MapIds.isValid("arena-1"));
        assertTrue(MapIds.isValid("a"));
        assertFalse(MapIds.isValid("../arena"));
        assertFalse(MapIds.isValid("Arena"));
        assertFalse(MapIds.isValid(""));
        assertNull(MapIds.normalize(null));
    }
}
