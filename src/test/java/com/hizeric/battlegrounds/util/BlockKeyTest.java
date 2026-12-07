package com.hizeric.battlegrounds.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class BlockKeyTest {

    @Test
    void packsAndUnpacksWorldCoordinates() {
        int[][] points = {{0, 0, 0}, {-1234, -64, 5678}, {29_999_999, 319, -29_999_999}, {-1, -1, -1}};
        for (int[] p : points) {
            long key = BlockKey.pack(p[0], p[1], p[2]);
            assertArrayEquals(p, new int[]{BlockKey.unpackX(key), BlockKey.unpackY(key), BlockKey.unpackZ(key)});
        }
    }
}
