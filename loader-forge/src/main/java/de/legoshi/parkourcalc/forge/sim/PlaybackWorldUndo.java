package de.legoshi.parkourcalc.forge.sim;

import de.legoshi.parkourcalc.forge.McClient;
import net.minecraft.client.Minecraft;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.world.WorldServer;

//? if >=1.12 {
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IWorldEventListener;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
//?}

public final class PlaybackWorldUndo {

    //? if >=1.12 {
    private static final int SILENT_FLAGS = 16;

    private static final class Change {
        final BlockPos pos;
        final IBlockState before;

        Change(BlockPos pos, IBlockState before) {
            this.pos = pos;
            this.before = before;
        }
    }

    private WorldServer world;
    private IntegratedServer captureServer;
    private IWorldEventListener listener;
    private final List<Change> changes = new ArrayList<>();
    private final Map<BlockPos, IBlockState> originalStates = new LinkedHashMap<>();
    private WorldServer pendingWorld;
    private IntegratedServer pendingServer;
    private List<Change> pendingChanges;
    private Map<BlockPos, IBlockState> pendingOriginalStates;
    //?} else {
    /*private static boolean warnedUnsupported;
    *///?}

    public void begin() {
        //? if >=1.12 {
        finishCapture();
        pendingWorld = null;
        pendingServer = null;
        pendingChanges = null;
        pendingOriginalStates = null;
        if (!Minecraft.getMinecraft().isSingleplayer()) return;
        IntegratedServer server = Minecraft.getMinecraft().getIntegratedServer();
        if (server == null || McClient.world() == null) return;
        captureServer = server;
        final int dimension = McClient.world().provider.getDimension();
        runOnServer(server, new Runnable() {
            @Override
            public void run() {
                world = server.getWorld(dimension);
                if (world == null) return;
                changes.clear();
                originalStates.clear();
                InvocationHandler handler = new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        if ("notifyBlockUpdate".equals(method.getName()) && args != null && args.length >= 4
                                && args[1] instanceof BlockPos && args[2] instanceof IBlockState
                                && args[3] instanceof IBlockState) {
                            BlockPos pos = new BlockPos((BlockPos) args[1]);
                            IBlockState before = (IBlockState) args[2];
                            IBlockState after = (IBlockState) args[3];
                            if (before != after) {
                                changes.add(new Change(pos, before));
                                originalStates.putIfAbsent(pos, before);
                            }
                        }
                        if (method.getDeclaringClass() == Object.class) {
                            if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
                            if ("equals".equals(method.getName())) return proxy == args[0];
                            if ("toString".equals(method.getName())) return "ParkourCalculatorPlaybackJournal";
                        }
                        return null;
                    }
                };
                listener = (IWorldEventListener) Proxy.newProxyInstance(
                        IWorldEventListener.class.getClassLoader(), new Class<?>[]{IWorldEventListener.class}, handler);
                world.eventListeners.add(listener);
            }
        });
        //?} else {
        /*if (!warnedUnsupported) {
            System.err.println("[ParkourCalculator] Replay world undo is unavailable on Forge 1.8.9.");
            warnedUnsupported = true;
        }
        *///?}
    }

    public void finishCapture() {
        //? if >=1.12 {
        final WorldServer capturedWorld = world;
        if (capturedWorld == null) return;
        final IntegratedServer server = captureServer;
        Runnable stopRecording = new Runnable() {
            @Override
            public void run() {
                IWorldEventListener capturedListener = listener;
                world = null;
                captureServer = null;
                listener = null;
                if (capturedListener != null) capturedWorld.eventListeners.remove(capturedListener);
                pendingWorld = capturedWorld;
                pendingServer = server;
                pendingChanges = new ArrayList<Change>(changes);
                pendingOriginalStates = new LinkedHashMap<BlockPos, IBlockState>(originalStates);
                changes.clear();
                originalStates.clear();
            }
        };
        if (server == null) stopRecording.run();
        else runOnServer(server, stopRecording);
        //?}
    }

    public void rollbackLast() {
        //? if >=1.12 {
        final WorldServer capturedWorld = pendingWorld;
        final IntegratedServer server = pendingServer;
        final List<Change> capturedChanges = pendingChanges;
        final Map<BlockPos, IBlockState> capturedOriginalStates = pendingOriginalStates;
        pendingWorld = null;
        pendingServer = null;
        pendingChanges = null;
        pendingOriginalStates = null;
        if (capturedWorld == null || capturedChanges == null || capturedOriginalStates == null) return;
        Runnable restore = new Runnable() {
            @Override
            public void run() {
                for (int i = capturedChanges.size() - 1; i >= 0; i--) {
                    Change change = capturedChanges.get(i);
                    capturedWorld.setBlockState(change.pos, change.before, SILENT_FLAGS);
                }
                for (Map.Entry<BlockPos, IBlockState> entry : capturedOriginalStates.entrySet()) {
                    IBlockState current = capturedWorld.getBlockState(entry.getKey());
                    if (current != entry.getValue()) {
                        capturedWorld.notifyBlockUpdate(entry.getKey(), current, current, 3);
                    }
                }
            }
        };
        if (server == null) restore.run();
        else runOnServer(server, restore);
        //?}
    }

    //? if >=1.12 {
    private static void runOnServer(IntegratedServer server, Runnable task) {
        if (server.isCallingFromMinecraftThread()) {
            task.run();
            return;
        }
        try {
            server.addScheduledTask(task).get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while applying replay world undo", interrupted);
        } catch (ExecutionException failed) {
            throw new IllegalStateException("Failed while applying replay world undo", failed.getCause());
        }
    }
    //?}
}
