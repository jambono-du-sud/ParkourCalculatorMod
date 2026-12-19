package de.legoshi.parkourcalc.fabric.sim;

import com.mojang.authlib.GameProfile;
import net.minecraft.client.multiplayer.ClientLevel;

public final class KeyframePlayerGhost extends GhostPlayerEntity {

    public KeyframePlayerGhost(ClientLevel level, GameProfile profile) {
        super(level, profile);
        noPhysics = true;
    }

    @Override
    public void tick() {
    }
}
