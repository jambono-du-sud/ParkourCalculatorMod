package de.legoshi.parkourcalc.core;

import de.legoshi.parkourcalc.core.ports.BlockPatcher;
import de.legoshi.parkourcalc.core.render.BlockOverrideOutlines;
import de.legoshi.parkourcalc.core.sim.BlockOverride;
import de.legoshi.parkourcalc.core.sim.BlockPatch;
import de.legoshi.parkourcalc.core.ui.InputData;
import de.legoshi.parkourcalc.core.ui.SelectionManager;
import de.legoshi.parkourcalc.core.ui.Settings;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BlockOverrideOverlayTest {

    @Test
    public void playerPlacementsRemainVisibleDuringReplayWithoutShowingOtherOverrides() {
        InputData data = new InputData();
        data.addRows(0, 2);
        data.getBlockOverrides().add(new BlockOverride(1, BlockOverride.NO_END, 1, 64, 1, "stone", "air", true));
        BlockOverrideWorld world = new BlockOverrideWorld(data, new SelectionManager(new FakeMinecraftAccess()));
        world.setPatcher(new BlockPatcher() {
            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public boolean apply(List<BlockPatch> patches) {
                return true;
            }
        });
        world.setReplayRow(0);
        Settings settings = new Settings();
        settings.showPlayerPlacementOverlays = false;

        assertFalse(BlockOverrideOutlines.shouldRender(settings, world));
        settings.showPlayerPlacementOverlays = true;
        assertTrue(BlockOverrideOutlines.shouldRender(settings, world));
        settings.showPlayerPlacementOverlays = false;
        settings.viewBlockOverrides = true;
        assertFalse(BlockOverrideOutlines.shouldRender(settings, world));
    }

    @Test
    public void playerPlacementsRenderWhenBlockPatchingIsUnavailable() {
        InputData data = new InputData();
        data.addRows(0, 1);
        data.getBlockOverrides().add(new BlockOverride(1, BlockOverride.NO_END, 1, 64, 1, "stone", "air", true));
        BlockOverrideWorld world = new BlockOverrideWorld(data, new SelectionManager(new FakeMinecraftAccess()));
        Settings settings = new Settings();
        settings.showPlayerPlacementOverlays = true;

        assertFalse(world.isAvailable());
        assertTrue(BlockOverrideOutlines.shouldRender(settings, world));
    }
}
