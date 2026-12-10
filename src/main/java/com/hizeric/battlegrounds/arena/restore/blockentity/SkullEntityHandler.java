package com.hizeric.battlegrounds.arena.restore.blockentity;

import com.destroystokyo.paper.profile.ProfileProperty;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
import org.bukkit.block.Skull;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Player and mob heads: owner profile (name, uuid, texture properties) and note block sound.
 *
 * <p>Comparison is deliberately lenient about what the server fills in on its own. A head captured
 * as just a name is later resolved by the server into a uuid and textures; if those extra fields
 * counted as a difference the head would be "restored" on every round and never converge. So a field
 * that is absent in the snapshot (no uuid, empty name, no properties) matches anything, while a field
 * that is present must match exactly.</p>
 */
public final class SkullEntityHandler implements BlockEntityHandler {

    private record Parsed(boolean hasProfile, UUID uuid, String name, List<ProfileProperty> properties, String sound) {
    }

    @Override
    public String id() {
        return "skull";
    }

    @Override
    public boolean supports(BlockState state) {
        return state instanceof Skull;
    }

    private static Parsed live(Skull skull) {
        NamespacedKey key = skull.getNoteBlockSound();
        String sound = key == null ? "" : key.toString();
        ResolvableProfile profile = skull.getProfile();
        if (profile == null) return new Parsed(false, null, "", List.of(), sound);
        String name = profile.name();
        return new Parsed(true, profile.uuid(), name == null ? "" : name,
                List.copyOf(profile.properties()), sound);
    }

    @Override
    public void write(BlockState state, DataOutputStream out) throws IOException {
        Parsed parsed = live((Skull) state);
        out.writeBoolean(parsed.hasProfile());
        if (parsed.hasProfile()) {
            out.writeBoolean(parsed.uuid() != null);
            if (parsed.uuid() != null) {
                out.writeLong(parsed.uuid().getMostSignificantBits());
                out.writeLong(parsed.uuid().getLeastSignificantBits());
            }
            out.writeUTF(parsed.name());
            out.writeInt(parsed.properties().size());
            for (ProfileProperty property : parsed.properties()) {
                out.writeUTF(property.getName());
                out.writeUTF(property.getValue());
                String signature = property.getSignature();
                out.writeBoolean(signature != null);
                if (signature != null) out.writeUTF(signature);
            }
        }
        out.writeUTF(parsed.sound());
    }

    private static Parsed read(DataInputStream in) throws IOException {
        boolean hasProfile = in.readBoolean();
        UUID uuid = null;
        String name = "";
        List<ProfileProperty> properties = new ArrayList<>();
        if (hasProfile) {
            if (in.readBoolean()) uuid = new UUID(in.readLong(), in.readLong());
            name = in.readUTF();
            int count = in.readInt();
            if (count < 0 || count > 64) throw new IOException("implausible skull property count " + count);
            for (int i = 0; i < count; i++) {
                String propertyName = in.readUTF();
                String value = in.readUTF();
                String signature = in.readBoolean() ? in.readUTF() : null;
                properties.add(new ProfileProperty(propertyName, value, signature));
            }
        }
        return new Parsed(hasProfile, uuid, name, properties, in.readUTF());
    }

    private static Set<String> flatten(List<ProfileProperty> properties) {
        Set<String> out = new HashSet<>();
        for (ProfileProperty property : properties) out.add(property.getName() + "=" + property.getValue());
        return out;
    }

    @Override
    public boolean matches(BlockState live, DataInputStream in) throws IOException {
        Parsed expected = read(in);
        Parsed actual = live((Skull) live);
        if (!expected.sound().equals(actual.sound())) return false;
        if (expected.hasProfile() != actual.hasProfile()) return false;
        if (!expected.hasProfile()) return true;
        if (expected.uuid() != null && !expected.uuid().equals(actual.uuid())) return false;
        if (!expected.name().isEmpty() && !expected.name().equals(actual.name())) return false;
        return expected.properties().isEmpty() || flatten(expected.properties()).equals(flatten(actual.properties()));
    }

    @Override
    public boolean apply(BlockState live, DataInputStream in) throws IOException {
        Skull skull = (Skull) live;
        Parsed expected = read(in);
        if (expected.hasProfile()) {
            ResolvableProfile.Builder builder = ResolvableProfile.resolvableProfile();
            if (!expected.name().isEmpty()) builder.name(expected.name());
            if (expected.uuid() != null) builder.uuid(expected.uuid());
            builder.addProperties(expected.properties());
            skull.setProfile(builder.build());
        } else {
            skull.setProfile(null);
        }
        skull.setNoteBlockSound(expected.sound().isEmpty() ? null : NamespacedKey.fromString(expected.sound()));
        return true;
    }
}
