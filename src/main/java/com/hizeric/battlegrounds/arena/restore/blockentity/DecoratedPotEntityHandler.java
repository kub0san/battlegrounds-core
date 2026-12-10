package com.hizeric.battlegrounds.arena.restore.blockentity;

import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.block.DecoratedPot;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** The four sherds of a decorated pot. The stored item is covered by the inventory handler. */
public final class DecoratedPotEntityHandler implements BlockEntityHandler {

    @Override
    public String id() {
        return "pot";
    }

    @Override
    public boolean supports(BlockState state) {
        return state instanceof DecoratedPot;
    }

    @Override
    public void write(BlockState state, DataOutputStream out) throws IOException {
        DecoratedPot pot = (DecoratedPot) state;
        for (DecoratedPot.Side side : DecoratedPot.Side.values()) {
            Material sherd = pot.getSherd(side);
            out.writeUTF(sherd == null ? "" : sherd.name());
        }
    }

    @Override
    public boolean matches(BlockState live, DataInputStream in) throws IOException {
        DecoratedPot pot = (DecoratedPot) live;
        boolean equal = true;
        for (DecoratedPot.Side side : DecoratedPot.Side.values()) {
            Material sherd = pot.getSherd(side);
            equal &= (sherd == null ? "" : sherd.name()).equals(in.readUTF());
        }
        return equal;
    }

    @Override
    public boolean apply(BlockState live, DataInputStream in) throws IOException {
        DecoratedPot pot = (DecoratedPot) live;
        for (DecoratedPot.Side side : DecoratedPot.Side.values()) {
            String name = in.readUTF();
            pot.setSherd(side, name.isEmpty() ? null : Material.valueOf(name));
        }
        return true;
    }
}
