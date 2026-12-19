package de.legoshi.parkourcalc.fabric.sim;

import de.legoshi.parkourcalc.core.sim.TickState;
import de.legoshi.parkourcalc.core.sim.Vec3dCore;
import de.legoshi.parkourcalc.core.ui.BoxController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

public final class KeyframePlayerGhosts {

    private static final int FIRST_ENTITY_ID = -2_000_000_000;

    private final List<KeyframePlayerGhost> ghosts = new ArrayList<>();
    private ClientLevel level;

    public void update(BoxController boxes, boolean enabled) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel currentLevel = minecraft.level;
        LocalPlayer player = minecraft.player;
        if (!enabled || currentLevel == null || player == null || boxes.isEmpty()) {
            clear();
            return;
        }
        if (level != currentLevel) {
            clear();
            level = currentLevel;
        }

        List<TickState> states = boxes.getStates();
        while (ghosts.size() < states.size()) {
            int index = ghosts.size();
            KeyframePlayerGhost ghost = new KeyframePlayerGhost(currentLevel, player.getGameProfile());
            ghost.setId(FIRST_ENTITY_ID + index);
            ghost.copyModelCustomisationFrom(player);
            currentLevel.addEntity(ghost);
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
            ghost.setPos(pos.x, pos.y, pos.z);
            ghost.setOldPosAndRot();
            ghost.setYRot(yaw);
            ghost.yRotO = yaw;
            ghost.setXRot(pitch);
            ghost.xRotO = pitch;
            ghost.setYBodyRot(yaw);
            ghost.yBodyRotO = yaw;
            ghost.setYHeadRot(yaw);
            ghost.yHeadRotO = yaw;
            ghost.setShiftKeyDown(state.sneaking);
            ghost.setOnGround(state.onGround);
            ghost.setDeltaMovement(Vec3.ZERO);
        }
    }

    public void clear() {
        for (KeyframePlayerGhost ghost : ghosts) {
            remove(ghost);
        }
        ghosts.clear();
        level = null;
    }

    private void remove(KeyframePlayerGhost ghost) {
        ClientLevel owner = level;
        if (owner != null && ghost.level() == owner) {
            owner.removeEntity(ghost.getId(), Entity.RemovalReason.DISCARDED);
        }
    }
}
