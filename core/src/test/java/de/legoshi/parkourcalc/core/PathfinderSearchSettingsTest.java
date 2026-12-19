package de.legoshi.parkourcalc.core;

import de.legoshi.parkourcalc.core.ui.Settings;
import de.legoshi.parkourcalc.core.ui.SettingsIO;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PathfinderSearchSettingsTest {

    @Test
    public void newSettingsUseBalancedSearchAndEnableGpuRanking() {
        Settings settings = new Settings();
        assertEquals(PathfinderSearchProfile.BALANCED.settingId(), settings.pathfinderSearchProfile);
        assertEquals(PathfinderSearchProfile.BALANCED.defaultBudgetSeconds(), settings.pathfinderTimeBudgetSeconds);
        assertTrue(settings.pathfinderGpu);
    }

    @Test
    public void searchProfileBudgetAndGpuPreferencePersist() throws Exception {
        Path file = Files.createTempDirectory("pkc-pathfinder-settings").resolve("settings.json");
        Settings saved = new Settings();
        saved.pathfinderSearchProfile = PathfinderSearchProfile.MAXIMUM.settingId();
        saved.pathfinderTimeBudgetSeconds = 43200;
        saved.pathfinderGpu = false;
        SettingsIO.save(file, saved);

        Settings loaded = new Settings();
        SettingsIO.load(file, loaded);

        assertEquals(PathfinderSearchProfile.MAXIMUM.settingId(), loaded.pathfinderSearchProfile);
        assertEquals(43200, loaded.pathfinderTimeBudgetSeconds);
        assertFalse(loaded.pathfinderGpu);
    }

    @Test
    public void invalidSearchProfileAndOutOfRangeBudgetAreClamped() throws Exception {
        Path file = Files.createTempDirectory("pkc-pathfinder-clamp").resolve("settings.json");
        Files.write(file, "{\"pathfinderSearchProfile\":99,\"pathfinderTimeBudgetSeconds\":999999}"
                .getBytes("UTF-8"));

        Settings loaded = new Settings();
        SettingsIO.load(file, loaded);

        assertEquals(PathfinderSearchProfile.BALANCED.settingId(), loaded.pathfinderSearchProfile);
        assertEquals(PathfinderSearchProfile.MAX_BUDGET_SECONDS, loaded.pathfinderTimeBudgetSeconds);
    }
}
