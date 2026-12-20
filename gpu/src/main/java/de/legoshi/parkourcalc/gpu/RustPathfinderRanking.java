package de.legoshi.parkourcalc.gpu;

import de.legoshi.parkourcalc.core.PathfinderAccelerator;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Optional Rust native candidate ranker. It ranks states after the Minecraft
 * simulator has executed them; it does not simulate or certify Minecraft physics.
 */
public final class RustPathfinderRanking {

    private static final String RESOURCE = "/native/linux-x86_64/libpathfinder_rust.so";
    private static volatile boolean loaded;
    private static volatile String loadError;

    private RustPathfinderRanking() {
    }

    public static final class Factory implements PathfinderAccelerator.Factory {
        @Override
        public PathfinderAccelerator.Scorer open() {
            if (loadNative()) {
                return new PathfinderAccelerator.Scorer() {
                    @Override
                    public void score(float[] features, float[] scores) {
                        if (features == null || scores == null || features.length != scores.length * 6) {
                            throw new IllegalArgumentException("Expected six features per candidate");
                        }
                        for (int i = 0; i < scores.length; i++) {
                            int p = i * 6;
                            scores[i] = scoreNative(features[p], features[p + 1], features[p + 2],
                                    features[p + 3], features[p + 4], features[p + 5]);
                        }
                    }

                    @Override
                    public void close() {
                    }
                };
            }
            // Preserve the existing OpenGL ranker as a fallback on unsupported
            // platforms or when the bundled native library cannot be loaded.
            return new OpenGlPathfinderRanking.Factory().open();
        }

        @Override
        public String describe() {
            if (loaded) return "Rust native ranker (Linux x86_64)";
            if (loadError != null) return "Rust ranker unavailable (" + loadError + "); trying OpenGL/CPU";
            return "Rust ranker not loaded; trying OpenGL/CPU";
        }
    }

    private static synchronized boolean loadNative() {
        if (loaded) return true;
        if (loadError != null) return false;
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        String arch = System.getProperty("os.arch", "").toLowerCase(java.util.Locale.ROOT);
        if (!os.contains("linux") || !(arch.equals("amd64") || arch.equals("x86_64"))) {
            loadError = "no bundled native for " + os + "/" + arch;
            return false;
        }

        InputStream input = RustPathfinderRanking.class.getResourceAsStream(RESOURCE);
        if (input == null) {
            loadError = "bundled library missing";
            return false;
        }
        File extracted = null;
        try {
            extracted = File.createTempFile("parkour-pathfinder-rust-", ".so");
            extracted.deleteOnExit();
            FileOutputStream output = new FileOutputStream(extracted);
            try {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            } finally {
                output.close();
                input.close();
            }
            System.load(extracted.getAbsolutePath());
            loaded = true;
            return true;
        } catch (IOException | LinkageError | SecurityException e) {
            loadError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            if (input != null) {
                try { input.close(); } catch (IOException ignored) { }
            }
            if (extracted != null) extracted.delete();
            return false;
        }
    }

    static boolean ensureNativeLoaded() {
        return loadNative();
    }

    private static native float scoreNative(double dx, double dy, double dz,
                                            double vx, double vz, double lookahead);
}
