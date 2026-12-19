package de.legoshi.parkourcalc.core;

public enum PathfinderSearchProfile {
    QUICK(0, "Quick", 16, 512, 15,
            "Small beam and candidate cap for quick checks."),
    BALANCED(1, "Balanced", 64, 4096, 60,
            "Moderate search breadth and a one-minute default budget."),
    DEEP(2, "Deep", 128, 8192, 600,
            "Wider beam and candidate pool with a ten-minute default budget."),
    MAXIMUM(3, "Maximum", 256, 16384, 86400,
            "Largest bounded search with up to 24 hours of search time.");

    public static final int MIN_BUDGET_SECONDS = 1;
    public static final int MAX_BUDGET_SECONDS = 86400;

    private final int settingId;
    private final String label;
    private final int beamWidth;
    private final int maxCandidatesPerLayer;
    private final int defaultBudgetSeconds;
    private final String description;

    PathfinderSearchProfile(int settingId, String label, int beamWidth, int maxCandidatesPerLayer,
                            int defaultBudgetSeconds, String description) {
        this.settingId = settingId;
        this.label = label;
        this.beamWidth = beamWidth;
        this.maxCandidatesPerLayer = maxCandidatesPerLayer;
        this.defaultBudgetSeconds = defaultBudgetSeconds;
        this.description = description;
    }

    public int settingId() {
        return settingId;
    }

    public String label() {
        return label;
    }

    public int beamWidth() {
        return beamWidth;
    }

    public int maxCandidatesPerLayer() {
        return maxCandidatesPerLayer;
    }

    public int defaultBudgetSeconds() {
        return defaultBudgetSeconds;
    }

    public String description() {
        return description;
    }

    public static PathfinderSearchProfile fromSettingId(int value) {
        for (PathfinderSearchProfile profile : values()) {
            if (profile.settingId == value) return profile;
        }
        return BALANCED;
    }

    public static String[] labels() {
        PathfinderSearchProfile[] profiles = values();
        String[] result = new String[profiles.length];
        for (int i = 0; i < profiles.length; i++) result[i] = profiles[i].label;
        return result;
    }
}
