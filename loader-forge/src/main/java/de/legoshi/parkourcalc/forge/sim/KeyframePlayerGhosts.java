package de.legoshi.parkourcalc.forge.sim;

import de.legoshi.parkourcalc.core.sim.TickState;
import de.legoshi.parkourcalc.core.sim.Vec3dCore;
import de.legoshi.parkourcalc.core.ui.BoxController;
import de.legoshi.parkourcalc.forge.McClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;

public final class KeyframePlayerGhosts {

    private static final int FIRST_ENTITY_ID = -2_000_000_000;

    private final List<KeyframePlayerGhost> ghosts = new ArrayList<KeyframePlayerGhost>();
    private World world;

    public void update(BoxController boxes, boolean enabled) {
        EntityPlayerSP player = McClient.player();
        World currentWorld = McClient.world();
        if (!enabled || currentWorld == null || player == null || boxes.isEmpty()) {
            clear();
            return;
        }
        if (world != currentWorld) {
            clear();
            world = currentWorld;
        }

        List<TickState> states = boxes.getStates();
        while (ghosts.size() < states.size()) {
            int index = ghosts.size();
            KeyframePlayerGhost ghost = new KeyframePlayerGhost(currentWorld, player.getGameProfile());
            ghost.copyLocationAndAnglesFrom(player);
            currentWorld.addEntityToWorld(FIRST_ENTITY_ID + index, ghost);
            ghosts.add(ghost);
        }
        while (ghosts.size() > states.size()) {
            remove(ghosts.remove(ghosts.size() - 1));
        }

        for (int i = 0; i < states.size(); i++) {
            TickState state = states.get(i);
            Vec3dCore pos = state.position;
            int facingIndex = Math.min(i + 1, states.size() - 1);
            float yaw = boxes.getYaw(facingIndex);
            float pitch = boxes.getPitch(facingIndex);
            KeyframePlayerGhost ghost = ghosts.get(i);
            ghost.setLocationAndAngles(pos.x, pos.y, pos.z, yaw, pitch);
            ghost.prevPosX = ghost.lastTickPosX = pos.x;
            ghost.prevPosY = ghost.lastTickPosY = pos.y;
            ghost.prevPosZ = ghost.lastTickPosZ = pos.z;
            ghost.prevRotationYaw = yaw;
            ghost.prevRotationPitch = pitch;
            ghost.renderYawOffset = ghost.prevRenderYawOffset = yaw;
            ghost.rotationYawHead = ghost.prevRotationYawHead = yaw;
            ghost.motionX = ghost.motionY = ghost.motionZ = 0.0;
            ghost.onGround = state.onGround;
            ghost.setSneaking(state.sneaking);
        }
    }

    public void clear() {
        for (KeyframePlayerGhost ghost : ghosts) {
            remove(ghost);
        }
        ghosts.clear();
        world = null;
    }

    private void remove(KeyframePlayerGhost ghost) {
        World owner = world;
        if (owner != null && ghost.world == owner) {
            owner.removeEntityFromWorld(ghost.getEntityId());
        }
    }
}
