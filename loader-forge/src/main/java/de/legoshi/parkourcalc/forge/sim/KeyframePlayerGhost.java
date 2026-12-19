package de.legoshi.parkourcalc.forge.sim;

import com.mojang.authlib.GameProfile;
import net.minecraft.world.World;

import java.util.UUID;

public final class KeyframePlayerGhost extends GhostPlayerEntity {

    public KeyframePlayerGhost(World world, GameProfile profile) {
        super(world, profile);
        //? if >=1.12
        setUniqueId(UUID.randomUUID());
    }

    @Override
    public void onUpdate() {
    }
}
