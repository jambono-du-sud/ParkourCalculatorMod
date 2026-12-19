package de.legoshi.parkourcalc.core.ui;

import de.legoshi.parkourcalc.core.imgui.RenderInterface;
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

        void start(int firstTick, int lastTick, boolean unlimited, int budgetSeconds, boolean gpu);

        void cancel();
    }

    private static final int MAX_BUDGET_SECONDS = 3600;

    private final Host host;
    private final Settings settings;
    private final Runnable saveSettings;
    private final ImInt startTick = new ImInt(1);
    private final ImInt endTick = new ImInt(1);
    private final ImInt budgetSeconds = new ImInt(30);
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
            budgetSeconds.set(Math.max(1, settings.pathfinderTimeBudgetSeconds));
            initialized = true;
        }
        float scale = ThemeManager.uiScale();
        ImGui.setNextWindowSize(420f * scale, 360f * scale, ImGuiCond.FirstUseEver);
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

        if (ImGui.checkbox("Unlimited time budget", settings.pathfinderUnlimitedBudget)) {
            settings.pathfinderUnlimitedBudget = !settings.pathfinderUnlimitedBudget;
            saveSettings.run();
        }
        if (!settings.pathfinderUnlimitedBudget) {
            ImGui.inputInt("Time budget (seconds)", budgetSeconds);
            budgetSeconds.set(Math.max(1, Math.min(MAX_BUDGET_SECONDS, budgetSeconds.get())));
            if (settings.pathfinderTimeBudgetSeconds != budgetSeconds.get()) {
                settings.pathfinderTimeBudgetSeconds = budgetSeconds.get();
                saveSettings.run();
            }
        }
        if (ImGui.checkbox("GPU candidate ranking", settings.pathfinderGpu)) {
            settings.pathfinderGpu = !settings.pathfinderGpu;
            saveSettings.run();
        }
        ImGui.textWrapped("GPU ranks candidate states only; Minecraft collision simulation stays on the CPU.");
        ImGui.textWrapped("Yaw is searched per tick. Pitch is searched per tick around the target-facing angle and smoothed; pitch does not change walking or jumping physics.");

        if (host.isBusy()) {
            if (ImGui.button("Cancel search")) host.cancel();
        } else if (ImGui.button("Solve")) {
            host.start(startTick.get(), endTick.get(), settings.pathfinderUnlimitedBudget,
                    budgetSeconds.get(), settings.pathfinderGpu);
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
