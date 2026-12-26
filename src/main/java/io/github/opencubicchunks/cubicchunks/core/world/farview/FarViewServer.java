/*
 *  This file is part of Cubic Chunks Mod, licensed under the MIT License (MIT).
 *
 *  Copyright (c) 2026 Orthrus Research
 *
 *  Permission is hereby granted, free of charge, to any person obtaining a copy
 *  of this software and associated documentation files (the "Software"), to deal
 *  in the Software without restriction, including without limitation the rights
 *  to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 *  copies of the Software, and to permit persons to whom the Software is
 *  furnished to do so, subject to the following conditions:
 *
 *  The above copyright notice and this permission notice shall be included in
 *  all copies or substantial portions of the Software.
 *
 *  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 *  IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 *  FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 *  AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 *  LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 *  OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 *  THE SOFTWARE.
 */
package io.github.opencubicchunks.cubicchunks.core.world.farview;

import io.github.opencubicchunks.cubicchunks.api.change.ChangeApi;
import io.github.opencubicchunks.cubicchunks.api.change.ChangeFilter;
import io.github.opencubicchunks.cubicchunks.api.change.CubeChange;
import io.github.opencubicchunks.cubicchunks.api.change.CubeChangeBatch;
import io.github.opencubicchunks.cubicchunks.api.change.ICubeBlockCopy;
import io.github.opencubicchunks.cubicchunks.api.change.IWorldChangeBus;
import io.github.opencubicchunks.cubicchunks.api.change.IWorldChangeListener;
import io.github.opencubicchunks.cubicchunks.api.farview.FarPatch;
import io.github.opencubicchunks.cubicchunks.api.farview.FarTiles;
import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.world.IColumn;
import io.github.opencubicchunks.cubicchunks.api.world.IHeightMap;
import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.ICubicWorldInternal;
import io.github.opencubicchunks.cubicchunks.core.network.PacketDispatcher;
import io.github.opencubicchunks.cubicchunks.core.network.PacketFarViewIndex;
import io.github.opencubicchunks.cubicchunks.core.network.PacketFarViewPatch;
import io.github.opencubicchunks.cubicchunks.core.server.CubeProviderServer;
import io.github.opencubicchunks.cubicchunks.core.server.TickDiagnostics;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorld;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.annotation.Nullable;

/**
 * The far-view stream on the server (docs/CHANGE-BUS.md, milestone 3). It listens to the change bus for edits; on the
 * server thread it copies each edited cube and the surfaces around it, and on its one worker thread reduces the copy
 * ({@link CubeRuns}), keeps it in the world's {@link FarViewIndex}, answers clients' index and patch requests, and
 * once a second makes the notices of tiles whose versions moved for the players whose interest covers them. What the
 * worker sends goes out from the server thread at the end of the world's tick. Single player and a dedicated server
 * take the same path: the integrated server's messages stay in the process.
 *
 * <p>The index is saved with the world, in the dimension's folder as {@code cubature_far_view.bin}.
 */
public final class FarViewServer implements IWorldChangeListener {

    public static final FarViewServer INSTANCE = new FarViewServer();

    private static final Logger LOGGER = LogManager.getLogger("cubicchunks/farview");
    private static final boolean LOG = Boolean.getBoolean("cubature.farViewLog");
    private static final String FILE = "cubature_far_view.bin";
    private static final long SUMMARY_NANOS = 60_000_000_000L;

    /** One world's far view; its index and interests belong to the worker. */
    private static final class View {
        final WorldServer world;
        final int dimension;
        final File file;
        final FarViewIndex index = new FarViewIndex();
        final LongOpenHashSet changed = new LongOpenHashSet();
        final Map<UUID, int[]> interests = new HashMap<>();
        int noticeTick;

        View(WorldServer world) {
            this.world = world;
            this.dimension = world.provider.getDimension();
            this.file = new File(world.getChunkSaveLocation(), FILE);
        }
    }

    private record Outgoing(UUID player, int dimension, IMessage message) {
    }

    /** Server thread: the worlds with a far view. */
    private final Map<World, View> views = new IdentityHashMap<>();
    private final ConcurrentLinkedQueue<Outgoing> outgoing = new ConcurrentLinkedQueue<>();
    @Nullable private ExecutorService worker;
    @Nullable private IWorldChangeBus.Subscription subscription;
    @Nullable private MinecraftServer server;

    // Worker counts, for the summary line.
    private long reduced, reduceNanos, admitted, patches, patchCells, patchInts, answers, notices, requestsRefused;
    private long lastSummary;
    // Server-thread counts.
    private volatile long copies;

    private FarViewServer() {
    }

    /** Server start: subscribes to the change bus and starts the worker, when the far view is on. */
    public synchronized void serverStarting(MinecraftServer starting) {
        if (!CubicChunksConfig.farView) {
            return;
        }
        server = starting;
        worker = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "Cubature far view");
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            return thread;
        });
        subscription = ChangeApi.bus().subscribe(ChangeFilter.edits(), this);
        lastSummary = System.nanoTime();
        LOGGER.info("Far view: on, answering within {} blocks of a player", CubicChunksConfig.farViewRadius);
    }

    /** Server stopped: every world has saved its index; the worker ends. */
    public synchronized void serverStopped() {
        if (subscription != null) {
            subscription.close();
            subscription = null;
        }
        if (worker != null) {
            worker.shutdown();
            try {
                if (!worker.awaitTermination(30, TimeUnit.SECONDS)) {
                    LOGGER.warn("Far view: the worker did not end within 30 s of the server's stop");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            worker = null;
        }
        views.clear();
        outgoing.clear();
        server = null;
    }

    private boolean on() {
        return worker != null;
    }

    @Nullable
    private View view(World world) {
        if (!on() || !(world instanceof WorldServer) || !((ICubicWorld) world).isCubicWorld()) {
            return null;
        }
        View view = views.get(world);
        if (view == null) {
            View made = new View((WorldServer) world);
            view = made;
            views.put(world, view);
            worker.execute(() -> load(made));
        }
        return view;
    }

    private void load(View view) {
        if (!view.file.isFile()) {
            return;
        }
        long started = System.nanoTime();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(
                new FileInputStream(view.file))))) {
            view.index.read(in);
            LOGGER.info("Far view: dimension {} read {} edited cubes over {} tiles in {} ms", view.dimension,
                    view.index.size(), view.index.tileCount(), (System.nanoTime() - started) / 1_000_000);
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Far view: dimension {} could not read {}; its index starts empty", view.dimension, view.file, e);
        }
    }

    private void save(View view) {
        if (!view.index.dirty()) {
            return;
        }
        File temporary = new File(view.file.getPath() + ".tmp");
        try {
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(
                    new FileOutputStream(temporary))))) {
                view.index.write(out);
            }
            Files.move(temporary.toPath(), view.file.toPath(), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Far view: dimension {} could not write {}", view.dimension, view.file, e);
        }
    }

    /** The world saves: so does its index, on the worker. Server thread. */
    public void worldSaved(World world) {
        View view = views.get(world);
        if (view != null && worker != null) {
            worker.execute(() -> save(view));
        }
    }

    /** The world unloads: its index is saved and let go, and the server waits for that. Server thread. */
    public void worldUnloaded(World world) {
        View view = views.remove(world);
        if (view == null || worker == null) {
            return;
        }
        Future<?> saved = worker.submit(() -> save(view));
        try {
            saved.get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            LOGGER.error("Far view: dimension {} did not save its index at unload", view.dimension, e);
        }
    }

    /** A player joined a cubic world: tells the client that the far view answers here. Server thread. */
    public void joined(WorldServer world, EntityPlayerMP player) {
        if (view(world) != null) {
            PacketDispatcher.sendTo(PacketFarViewIndex.offer(world.provider.getDimension()), player);
        }
    }

    @Override
    public void onChanges(CubeChangeBatch batch) {
        View view = view(batch.world());
        if (view == null) {
            return;
        }
        TickDiagnostics.enter(TickDiagnostics.Phase.FAR_VIEW);
        try {
            CubeProviderServer cubes = ((ICubicWorldInternal.Server) view.world).getCubeCache();
            for (CubeChange change : batch.changes()) {
                CubePos pos = change.pos();
                ICubeBlockCopy copy = batch.snapshot(pos);
                if (copy == null) {
                    continue;
                }
                int[] surfaces = surfaces(cubes, pos);
                long version = change.version();
                long mask = change.mask();
                copies++;
                worker.execute(() -> reduce(view, pos, copy, surfaces, version, mask));
            }
        } finally {
            TickDiagnostics.exit();
        }
    }

    /** The surfaces of the cube's 18 by 18 columns, from the loaded columns' opacity height maps. */
    private static int[] surfaces(CubeProviderServer cubes, CubePos pos) {
        int[] surfaces = new int[CubeRuns.SURFACE_SIDE * CubeRuns.SURFACE_SIDE];
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                Chunk column = cubes.getLoadedColumn(pos.getX() + dx, pos.getZ() + dz);
                IHeightMap heights = column == null ? null : ((IColumn) column).getOpacityIndex();
                int fromX = dx < 0 ? 15 : 0, toX = dx > 0 ? 0 : 15;
                int fromZ = dz < 0 ? 15 : 0, toZ = dz > 0 ? 0 : 15;
                for (int lz = fromZ; lz <= toZ; lz++) {
                    for (int lx = fromX; lx <= toX; lx++) {
                        int surface = CubeRuns.UNKNOWN;
                        if (heights != null) {
                            int top = heights.getTopBlockY(lx, lz);
                            surface = top == Integer.MIN_VALUE ? Integer.MIN_VALUE + 1 : top + 1;
                        }
                        surfaces[CubeRuns.surface(lx + dx * 16, lz + dz * 16)] = surface;
                    }
                }
            }
        }
        return surfaces;
    }

    @SuppressWarnings("deprecation")
    private void reduce(View view, CubePos pos, ICubeBlockCopy copy, int[] surfaces, long version, long mask) {
        long started = System.nanoTime();
        int[] states = new int[4096];
        IBlockState last = null;
        int lastId = 0;
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    IBlockState state = copy.getBlockState(x, y, z);
                    if (state != last) {
                        last = state;
                        lastId = stateId(state);
                    }
                    states[y << 8 | z << 4 | x] = lastId;
                }
            }
        }
        int minY = pos.getMinBlockY();
        CubeRuns runs = CubeRuns.reduce(states, FarViewServer::space, surfaces, minY,
                stateId(Blocks.STONE.getDefaultState()));
        long tile = view.index.put(pos.getX(), pos.getY(), pos.getZ(), version, mask, runs, runs.sealed(surfaces, minY));
        reduced++;
        long spent = System.nanoTime() - started;
        reduceNanos += spent;
        if (tile != Long.MIN_VALUE) {
            admitted++;
            view.changed.add(tile);
        }
        if (LOG) {
            LOGGER.info("Far view: cube {} {} {} v{} reduced in {} us to {} runs, {} at {} (epoch ms)", pos.getX(),
                    pos.getY(), pos.getZ(), version, spent / 1000, runs.runCount(),
                    tile == Long.MIN_VALUE ? "left out as sealed rock" : "tile " + FarTiles.keyX(tile) + " " + FarTiles.keyZ(tile),
                    System.currentTimeMillis());
        }
        summary();
    }

    /**
     * A state's id in the game's 20-bit state numbering ({@code Block.BLOCK_STATE_IDS}), the one saves and block
     * packets use, not the 16-bit {@code getStateId}: far runs hold it as {@code stateId << 4}, 24 bits of an int.
     */
    @SuppressWarnings("deprecation")
    static int stateId(IBlockState state) {
        return Block.BLOCK_STATE_IDS.get(state);
    }

    /** The state of an id from {@link #stateId}; air for an id no state has. */
    @SuppressWarnings("deprecation")
    static IBlockState stateById(int id) {
        IBlockState state = Block.BLOCK_STATE_IDS.getByValue(id);
        return state == null ? Blocks.AIR.getDefaultState() : state;
    }

    /** Whether a state is space to the exposure rule: its material is not opaque. */
    static boolean space(int stateId) {
        return !stateById(stateId).getMaterial().isOpaque();
    }

    /** A client stated the square it draws far terrain over. Server thread. */
    public void interest(EntityPlayerMP player, int dimension, int centerX, int centerZ, int radius) {
        View view = view(player.world);
        if (view == null || view.dimension != dimension) {
            return;
        }
        UUID id = player.getUniqueID();
        int reach = CubicChunksConfig.farViewRadius;
        int r = Math.min(radius, reach);
        // The square stays within the server's reach of the player, wherever the client centers it.
        long px = (long) Math.floor(player.posX);
        long pz = (long) Math.floor(player.posZ);
        long minX = Math.max((long) centerX - r, px - reach);
        long maxX = Math.min((long) centerX + r, px + reach);
        long minZ = Math.max((long) centerZ - r, pz - reach);
        long maxZ = Math.min((long) centerZ + r, pz + reach);
        if (minX > maxX || minZ > maxZ) {
            return;
        }
        int[] square = {(int) Math.floorDiv(minX, FarTiles.CELLS), (int) Math.floorDiv(minZ, FarTiles.CELLS),
                (int) Math.floorDiv(maxX, FarTiles.CELLS), (int) Math.floorDiv(maxZ, FarTiles.CELLS)};
        worker.execute(() -> {
            view.interests.put(id, square);
            ArrayList<long[]> found = new ArrayList<>();
            view.index.answer(square[0], square[1], square[2], square[3], (tx, tz, v) -> found.add(new long[] {tx, tz, v}));
            send(id, view, PacketFarViewIndex.ANSWER, square, found);
            answers++;
        });
    }

    private void send(UUID player, View view, int kind, int[] square, ArrayList<long[]> tiles) {
        int count = tiles.size();
        int[] xs = new int[count];
        int[] zs = new int[count];
        long[] versions = new long[count];
        for (int i = 0; i < count; i++) {
            long[] tile = tiles.get(i);
            xs[i] = (int) tile[0];
            zs[i] = (int) tile[1];
            versions[i] = tile[2];
        }
        outgoing.add(new Outgoing(player, view.dimension, new PacketFarViewIndex(view.dimension, kind, square[0],
                square[1], square[2], square[3], count, xs, zs, versions)));
    }

    /** A client asked for patches. Server thread. */
    public void request(EntityPlayerMP player, int dimension, int count, int[] level, int[] tileX, int[] tileZ) {
        View view = view(player.world);
        if (view == null || view.dimension != dimension) {
            return;
        }
        UUID id = player.getUniqueID();
        long px = (long) Math.floor(player.posX);
        long pz = (long) Math.floor(player.posZ);
        long reach = CubicChunksConfig.farViewRadius;
        int[] levels = level.clone();
        int[] xs = tileX.clone();
        int[] zs = tileZ.clone();
        worker.execute(() -> {
            for (int i = 0; i < count; i++) {
                long side = (long) FarTiles.CELLS << levels[i];
                long ox = FarTiles.origin(levels[i], xs[i]);
                long oz = FarTiles.origin(levels[i], zs[i]);
                // A tile no part of which lies within the server's reach of the player is not answered.
                if (ox > px + reach || ox + side < px - reach || oz > pz + reach || oz + side < pz - reach) {
                    requestsRefused++;
                    continue;
                }
                FarViewIndex.Patch made = view.index.patch(levels[i], xs[i], zs[i]);
                patches++;
                patchCells += made.cells();
                patchInts += made.data().length;
                FarPatch patch = new FarPatch(view.dimension, levels[i], xs[i], zs[i], made.version(), made.cells(),
                        made.data());
                outgoing.add(new Outgoing(id, view.dimension, new PacketFarViewPatch(patch)));
                summary();
                if (LOG) {
                    LOGGER.info("Far view: patch level {} at {} {} v{} of {} cells made at {} (epoch ms)", levels[i],
                            xs[i], zs[i], made.version(), made.cells(), System.currentTimeMillis());
                }
            }
        });
    }

    /** The end of a cubic world's tick: sends what the worker made, and once a second asks for notices. Server thread. */
    public void tick(WorldServer world) {
        View view = views.get(world);
        if (view == null && outgoing.isEmpty()) {
            return;
        }
        TickDiagnostics.enter(TickDiagnostics.Phase.FAR_VIEW);
        try {
            if (view != null && ++view.noticeTick >= 20) {
                view.noticeTick = 0;
                worker.execute(() -> notices(view));
            }
            for (Iterator<Outgoing> it = outgoing.iterator(); it.hasNext();) {
                Outgoing next = it.next();
                it.remove();
                EntityPlayerMP player = server == null ? null : server.getPlayerList().getPlayerByUUID(next.player());
                if (player != null && player.world.provider.getDimension() == next.dimension()) {
                    PacketDispatcher.sendTo(next.message(), player);
                }
            }
        } finally {
            TickDiagnostics.exit();
        }
    }

    private void notices(View view) {
        if (view.changed.isEmpty()) {
            return;
        }
        for (Map.Entry<UUID, int[]> entry : view.interests.entrySet()) {
            int[] square = entry.getValue();
            ArrayList<long[]> found = new ArrayList<>();
            for (long tile : view.changed) {
                int tx = FarTiles.keyX(tile);
                int tz = FarTiles.keyZ(tile);
                if (tx >= square[0] && tx <= square[2] && tz >= square[1] && tz <= square[3]) {
                    found.add(new long[] {tx, tz, view.index.version(tile)});
                }
            }
            if (!found.isEmpty()) {
                send(entry.getKey(), view, PacketFarViewIndex.NOTICE, square, found);
                notices++;
            }
        }
        view.changed.clear();
    }

    /** A player left the server: its interests go. Server thread. */
    public void left(EntityPlayerMP player) {
        if (worker == null) {
            return;
        }
        UUID id = player.getUniqueID();
        ArrayList<View> all = new ArrayList<>(views.values());
        worker.execute(() -> {
            for (View view : all) {
                view.interests.remove(id);
            }
        });
    }

    /** Worker: a line of counts once a minute while anything happens. */
    private void summary() {
        long now = System.nanoTime();
        if (now - lastSummary < SUMMARY_NANOS) {
            return;
        }
        lastSummary = now;
        LOGGER.info("Far view: {} cubes reduced ({} admitted) at {} us each, {} patches of {} cells and {} ints, "
                        + "{} answers, {} notices, {} requests refused; {} cube copies on the server thread",
                reduced, admitted, reduced == 0 ? 0 : String.format("%.1f", reduceNanos / 1e3 / reduced), patches,
                patchCells, patchInts, answers, notices, requestsRefused, copies);
    }
}
