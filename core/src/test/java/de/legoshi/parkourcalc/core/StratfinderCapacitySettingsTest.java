package de.legoshi.parkourcalc.core;

import de.legoshi.parkourcalc.core.anglesolver.noturn.StructurePoolDriver;
import de.legoshi.parkourcalc.core.ui.Settings;
import de.legoshi.parkourcalc.core.ui.SettingsIO;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class StratfinderCapacitySettingsTest {

    @Test
    public void gpuScreenAndLargerSearchDefaultsAreEnabledForNewSettings() {
        Settings settings = new Settings();
        assertTrue(settings.stratfinderGpu);
        assertEquals(Settings.STRATFINDER_DEFAULT_SEARCH_MINUTES, settings.stratfinderSearchMinutes);
        assertEquals(Settings.STRATFINDER_DEFAULT_POOL_CAP, settings.stratfinderPoolCap);
        assertEquals(Settings.STRATFINDER_DEFAULT_GPU_BATCH_K, settings.stratfinderGpuBatchK);
    }

    @Test
    public void searchCapacityPreferencesPersist() throws Exception {
        Path file = Files.createTempDirectory("pkc-stratfinder").resolve("settings.json");
        Settings saved = new Settings();
        saved.stratfinderGpu = false;
        saved.stratfinderDeepSearch = true;
        saved.stratfinderPlayable = false;
        saved.stratfinderDeepMinutes = 720;
        saved.stratfinderOptimizeSeconds = 45;
        saved.stratfinderSearchMinutes = 90;
        saved.stratfinderPoolCap = 24000;
        saved.stratfinderThreads = 12;
        saved.stratfinderGpuBatchK = 192;
        SettingsIO.save(file, saved);

        Settings loaded = new Settings();
        SettingsIO.load(file, loaded);

        assertFalse(loaded.stratfinderGpu);
        assertTrue(loaded.stratfinderDeepSearch);
        assertFalse(loaded.stratfinderPlayable);
        assertEquals(720, loaded.stratfinderDeepMinutes);
        assertEquals(45, loaded.stratfinderOptimizeSeconds);
        assertEquals(90, loaded.stratfinderSearchMinutes);
        assertEquals(24000, loaded.stratfinderPoolCap);
        assertEquals(12, loaded.stratfinderThreads);
        assertEquals(192, loaded.stratfinderGpuBatchK);
    }

    @Test
    public void searchCapacitySettingsAreClampedAndReachTheDriver() throws Exception {
        Path file = Files.createTempDirectory("pkc-stratfinder-clamp").resolve("settings.json");
        Files.write(file, ("{\"stratfinderDeepMinutes\":9999,\"stratfinderOptimizeSeconds\":0,"
                + "\"stratfinderSearchMinutes\":9999,\"stratfinderPoolCap\":-1,"
                + "\"stratfinderThreads\":999,\"stratfinderGpuBatchK\":1}").getBytes("UTF-8"));
        Settings loaded = new Settings();
        SettingsIO.load(file, loaded);

        assertEquals(Settings.STRATFINDER_MAX_DEEP_MINUTES, loaded.stratfinderDeepMinutes);
        assertEquals(Settings.STRATFINDER_MIN_OPTIMIZE_SECONDS, loaded.stratfinderOptimizeSeconds);
        assertEquals(Settings.STRATFINDER_MAX_SEARCH_MINUTES, loaded.stratfinderSearchMinutes);
        assertEquals(Settings.STRATFINDER_MIN_POOL_CAP, loaded.stratfinderPoolCap);
        assertEquals(Settings.STRATFINDER_MAX_THREADS, loaded.stratfinderThreads);
        assertEquals(Settings.STRATFINDER_MIN_GPU_BATCH_K, loaded.stratfinderGpuBatchK);

        StructurePoolDriver.Config cfg = NoTurnSearchController.poolConfig(true, loaded);
        assertEquals(loaded.stratfinderSearchMinutes * 60_000_000_000L, cfg.totalBudgetNanos);
        assertEquals(loaded.stratfinderPoolCap, cfg.poolCap);
        assertEquals(loaded.stratfinderThreads, cfg.threads);
        assertEquals(loaded.stratfinderGpuBatchK * 1024, cfg.gpuBatchSize);
        assertTrue(cfg.playable);
    }
}
