package com.hizeric.battlegrounds.arena;

import java.util.Locale;
import java.util.regex.Pattern;

/** Map id helpers: lowercase, 1-32 characters of [a-z0-9_-]. Replaces the former util.MapIds. */
public final class ArenaMapIds {

    public static final String DEFAULT_MAP_ID = "default";
    private static final Pattern VALID = Pattern.compile("[a-z0-9_-]{1,32}");

    private ArenaMapIds() {
    }

    public static String normalize(String id) {
        return id == null ? null : id.trim().toLowerCase(Locale.ROOT);
    }

    public static boolean isValid(String id) {
        return id != null && VALID.matcher(id).matches();
    }
}
