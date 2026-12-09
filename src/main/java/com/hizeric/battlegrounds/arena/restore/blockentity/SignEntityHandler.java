package com.hizeric.battlegrounds.arena.restore.blockentity;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.DyeColor;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** Standing, wall and hanging signs: both sides' text, dye colour, glow, and wax state. */
public final class SignEntityHandler implements BlockEntityHandler {

    private static final GsonComponentSerializer JSON = GsonComponentSerializer.gson();
    private static final Side[] SIDES = {Side.FRONT, Side.BACK};
    private static final int LINES = 4;

    @Override
    public String id() {
        return "sign";
    }

    @Override
    public boolean supports(BlockState state) {
        return state instanceof Sign;
    }

    @Override
    public void write(BlockState state, DataOutputStream out) throws IOException {
        Sign sign = (Sign) state;
        out.writeBoolean(sign.isWaxed());
        for (Side side : SIDES) {
            SignSide face = sign.getSide(side);
            DyeColor color = face.getColor();
            out.writeUTF(color == null ? "" : color.name());
            out.writeBoolean(face.isGlowingText());
            for (int i = 0; i < LINES; i++) out.writeUTF(JSON.serialize(face.line(i)));
        }
    }

    @Override
    public boolean matches(BlockState live, DataInputStream in) throws IOException {
        Sign sign = (Sign) live;
        boolean equal = sign.isWaxed() == in.readBoolean();
        for (Side side : SIDES) {
            SignSide face = sign.getSide(side);
            DyeColor color = face.getColor();
            equal &= (color == null ? "" : color.name()).equals(in.readUTF());
            equal &= face.isGlowingText() == in.readBoolean();
            for (int i = 0; i < LINES; i++) equal &= JSON.serialize(face.line(i)).equals(in.readUTF());
        }
        return equal;
    }

    @Override
    public boolean apply(BlockState live, DataInputStream in) throws IOException {
        Sign sign = (Sign) live;
        boolean waxed = in.readBoolean();
        for (Side side : SIDES) {
            SignSide face = sign.getSide(side);
            String color = in.readUTF();
            face.setColor(color.isEmpty() ? null : DyeColor.valueOf(color));
            face.setGlowingText(in.readBoolean());
            for (int i = 0; i < LINES; i++) {
                Component line = JSON.deserialize(in.readUTF());
                face.line(i, line);
            }
        }
        sign.setWaxed(waxed);
        return true;
    }
}
