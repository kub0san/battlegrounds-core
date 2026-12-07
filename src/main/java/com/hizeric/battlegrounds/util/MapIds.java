package com.hizeric.battlegrounds.util;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Single source of truth for arena map ids.
 *
 * <p>An id is also a directory name under {@code battleground/arena/<id>/}, so a lowercase
 * {@code [a-z0-9][a-z0-9._-]*} id cannot traverse a path or collide by case on a
 * case-insensitive filesystem. Input is normalized before validation.</p>
 */
public final class MapIds {

    /** The map id used before an admin names one. */
    public static final String DEFAULT_MAP_ID = "default";

    private static final Pattern VALID = Pattern.compile("[a-z0-9][a-z0-9._-]*");

    private MapIds() {
    }

    public static boolean isValid(String id) {
        return id != null && VALID.matcher(id).matches();
    }

    /** Trim + lowercase; {@code null} stays {@code null}. */
    public static String normalize(String id) {
        return id == null ? null : id.trim().toLowerCase(Locale.ROOT);
    }
}
