package de.legoshi.parkourcalc.core.ui;

import de.legoshi.parkourcalc.core.PathfinderSearchProfile;
import de.legoshi.parkourcalc.core.imgui.RenderInterface;
import de.legoshi.parkourcalc.core.ui.theme.Controls;
import de.legoshi.parkourcalc.core.ui.theme.ThemeManager;
import imgui.ImGui;
import imgui.ImGuiIO;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImInt;

public final class PathfinderWindow implements RenderInterface {

    public interface Host {
        int rowCount();

        int selectedTick();

        String startBlockLabel();

        String targetBlockLabel();

        boolean captureStartBlock();

        boolean captureTargetBlock();

        boolean isBusy();

        String status();

        String stage();

        double progress();

        double elapsedSeconds();

        void start(int firstTick, int lastTick, PathfinderSearchProfile profile, int budgetSeconds, boolean gpu);

        void cancel();
    }

    private static final String[] PROFILE_LABELS = PathfinderSearchProfile.labels();

    private final Host host;
    private final Settings settings;
    private final Runnable saveSettings;
    private final ImInt startTick = new ImInt(1);
    private final ImInt endTick = new ImInt(1);
    private final ImInt searchProfile = new ImInt(PathfinderSearchProfile.BALANCED.settingId());
    private final ImInt budgetSeconds = new ImInt(PathfinderSearchProfile.BALANCED.defaultBudgetSeconds());
    private boolean initialized;

    public PathfinderWindow(Host host, Settings settings, Runnable saveSettings) {
        this.host = host;
        this.settings = settings;
        this.saveSettings = saveSettings;
    }

    @Override
    public void render(ImGuiIO io) {
        if (!settings.viewPathfinder) return;
        if (!initialized) {
            endTick.set(Math.max(1, host.rowCount()));
            searchProfile.set(PathfinderSearchProfile.fromSettingId(settings.pathfinderSearchProfile).settingId());
            budgetSeconds.set(Math.max(1, settings.pathfinderTimeBudgetSeconds));
            initialized = true;
        }
        float scale = ThemeManager.uiScale();
        ImGui.setNextWindowSize(420f * scale, 410f * scale, ImGuiCond.FirstUseEver);
        ImGui.setNextWindowPos(io.getDisplaySizeX() * 0.5f - 210f * scale, 110f, ImGuiCond.FirstUseEver);
        boolean visible = ImGui.begin("Pathfinder###pathfinder", ImGuiWindowFlags.NoCollapse);
        if (visible) renderBody();
        ImGui.end();
    }

    private void renderBody() {
        ImGui.textWrapped("Full-physics beam search for an early landing within the chosen tick range. It keeps a diverse set of candidate routes, but is heuristic and can miss valid jumps.");
        ImGui.textWrapped("Click and teleport keyframes are not simulated; remove them from the interval before solving.");
        ImGui.separator();
        ImGui.text("Start surface: " + host.startBlockLabel());
        ImGui.sameLine();
        if (ImGui.button("Capture start")) host.captureStartBlock();
        ImGui.text("Target block: " + host.targetBlockLabel());
        ImGui.sameLine();
        if (ImGui.button("Capture target")) host.captureTargetBlock();

        int selected = host.selectedTick();
        if (selected > 0) {
            if (ImGui.button("Use selected tick as start")) startTick.set(selected);
            ImGui.sameLine();
            if (ImGui.button("Use selected tick as end")) endTick.set(selected);
        }
        ImGui.inputInt("Start tick", startTick);
        ImGui.inputInt("End tick (deadline)", endTick);
        startTick.set(Math.max(1, startTick.get()));
        endTick.set(Math.max(startTick.get(), Math.min(Math.max(1, host.rowCount()), endTick.get())));

        boolean busy = host.isBusy();
        if (busy) ImGui.beginDisabled(true);
        if (Controls.combo("Search profile", searchProfile, PROFILE_LABELS, 170f)) {
            PathfinderSearchProfile profile = PathfinderSearchProfile.fromSettingId(searchProfile.get());
            searchProfile.set(profile.settingId());
            settings.pathfinderSearchProfile = profile.settingId();
            budgetSeconds.set(profile.defaultBudgetSeconds());
            settings.pathfinderTimeBudgetSeconds = budgetSeconds.get();
            saveSettings.run();
        }
        PathfinderSearchProfile profile = PathfinderSearchProfile.fromSettingId(searchProfile.get());
        ImGui.textWrapped(profile.description());
        ImGui.textWrapped(String.format(java.util.Locale.ROOT,
                "Beam width: %d; candidate cap: %,d per tick layer; default budget: %,d seconds.",
                profile.beamWidth(), profile.maxCandidatesPerLayer(), profile.defaultBudgetSeconds()));
        ImGui.textWrapped("The end tick sets maximum search depth. The beam search is heuristic and can miss valid routes.");
        ImGui.inputInt("Time budget (seconds)", budgetSeconds);
        budgetSeconds.set(Math.max(PathfinderSearchProfile.MIN_BUDGET_SECONDS,
                Math.min(PathfinderSearchProfile.MAX_BUDGET_SECONDS, budgetSeconds.get())));
        if (settings.pathfinderTimeBudgetSeconds != budgetSeconds.get()) {
            settings.pathfinderTimeBudgetSeconds = budgetSeconds.get();
            saveSettings.run();
        }
        if (Controls.checkbox("GPU candidate ranking (OpenGL)", settings.pathfinderGpu)) {
            settings.pathfinderGpu = !settings.pathfinderGpu;
            saveSettings.run();
        }
        if (busy) ImGui.endDisabled();
        ImGui.textWrapped("OpenGL compute ranks candidates only; Minecraft collision simulation stays on the CPU. "
                + "Requires OpenGL 4.3; unsupported systems use CPU ranking.");
        ImGui.textWrapped("Yaw is searched per tick. Pitch is searched per tick around the target-facing angle and smoothed; pitch does not change walking or jumping physics.");

        if (busy) {
            if (ImGui.button("Cancel search")) host.cancel();
        } else if (ImGui.button("Search")) {
            host.start(startTick.get(), endTick.get(), profile, budgetSeconds.get(), settings.pathfinderGpu);
        }

        String stage = host.stage();
        if (stage != null && !stage.isEmpty()) {
            ImGui.textWrapped(stage + String.format(java.util.Locale.ROOT, " (%.1f s)", host.elapsedSeconds()));
            ImGui.progressBar((float) host.progress(), -1f, 0f, "");
        }
        ImGui.separator();
        ImGui.textWrapped(host.status());
    }
}
