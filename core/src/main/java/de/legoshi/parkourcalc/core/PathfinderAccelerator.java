package de.legoshi.parkourcalc.core;

public final class PathfinderAccelerator {

    public interface Scorer extends AutoCloseable {
        void score(float[] features, float[] scores);

        @Override
        void close();
    }

    public interface Factory {
        Scorer open();

        String describe();
    }

    private static volatile Factory factory;
    private static volatile String lastError;

    private PathfinderAccelerator() {
    }

    public static void register(Factory value) {
        factory = value;
    }

    public static Scorer open() {
        Factory current = factory;
        if (current == null) return null;
        try {
            lastError = null;
            return current.open();
        } catch (RuntimeException | LinkageError e) {
            lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return null;
        }
    }

    public static String status() {
        String error = lastError;
        if (error != null) return "GPU compute unavailable (" + error + "); ranking on CPU";
        Factory current = factory;
        return current == null ? "GPU compute unavailable; ranking on CPU" : current.describe();
    }

    public static void recordFailure(Throwable error) {
        lastError = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }
}
