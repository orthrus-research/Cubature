/*
 *  This file is part of Cubic Chunks Mod, licensed under the MIT License (MIT).
 *
 *  Copyright (c) 2015-2021 OpenCubicChunks
 *  Copyright (c) 2015-2021 contributors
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
package io.github.opencubicchunks.cubicchunks.core.asm.mixin.core.common;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.opencubicchunks.cubicchunks.api.world.ICubeHold;
import io.github.opencubicchunks.cubicchunks.core.world.cube.BlankCube;
import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig;
import io.github.opencubicchunks.cubicchunks.core.world.hold.CubeHolds;
import io.github.opencubicchunks.cubicchunks.core.world.hold.ServerCubes;
import org.spongepowered.asm.mixin.Unique;
import io.github.opencubicchunks.cubicchunks.core.world.RandomTickListeners;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicRandomTickListener;
import static io.github.opencubicchunks.cubicchunks.api.util.Coords.cubeToMinBlock;
import static io.github.opencubicchunks.cubicchunks.core.util.ReflectionUtil.cast;

import io.github.opencubicchunks.cubicchunks.api.change.ChangeCauses;
import io.github.opencubicchunks.cubicchunks.api.change.ChangeScope;
import io.github.opencubicchunks.cubicchunks.api.change.CubeChange;
import io.github.opencubicchunks.cubicchunks.api.util.Coords;
import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.util.IntRange;
import io.github.opencubicchunks.cubicchunks.api.util.NotCubicChunksWorldException;
import io.github.opencubicchunks.cubicchunks.api.util.XYZMap;
import io.github.opencubicchunks.cubicchunks.api.util.XZMap;
import io.github.opencubicchunks.cubicchunks.api.world.IColumn;
import io.github.opencubicchunks.cubicchunks.api.world.ICube;
import io.github.opencubicchunks.cubicchunks.api.world.ICubeProviderServer;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorldServer;
import io.github.opencubicchunks.cubicchunks.api.worldgen.ICubeGenerator;
import io.github.opencubicchunks.cubicchunks.core.CubicChunks;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.ICubicWorldInternal;
import io.github.opencubicchunks.cubicchunks.core.lighting.LightingManager;
import io.github.opencubicchunks.cubicchunks.core.server.ChunkGc;
import io.github.opencubicchunks.cubicchunks.core.server.CubeProviderServer;
import io.github.opencubicchunks.cubicchunks.core.server.PlayerCubeMap;
import io.github.opencubicchunks.cubicchunks.core.server.TickDiagnostics;
import io.github.opencubicchunks.cubicchunks.core.server.delivery.ServerDeliveryMode;
import io.github.opencubicchunks.cubicchunks.core.server.SpawnCubes;
import io.github.opencubicchunks.cubicchunks.core.util.world.CubeSplitTickList;
import io.github.opencubicchunks.cubicchunks.core.util.world.CubeSplitTickSet;
import io.github.opencubicchunks.cubicchunks.core.world.CubeWorldEntitySpawner;
import io.github.opencubicchunks.cubicchunks.core.world.IWorldEntitySpawner;
import io.github.opencubicchunks.cubicchunks.core.world.change.ChangeJournal;
import io.github.opencubicchunks.cubicchunks.core.world.change.ChangeVersions;
import io.github.opencubicchunks.cubicchunks.core.world.change.CubeBlockCopy;
import io.github.opencubicchunks.cubicchunks.core.world.change.SettlingQueue;
import io.github.opencubicchunks.cubicchunks.core.world.change.WorldChangeBus;
import io.github.opencubicchunks.cubicchunks.core.world.chunkloader.CubicChunkManager;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import io.github.opencubicchunks.cubicchunks.core.world.provider.ICubicWorldProvider;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.EntityTracker;
import net.minecraft.entity.effect.EntityLightningBolt;
import net.minecraft.entity.passive.EntitySkeletonHorse;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.server.management.PlayerChunkMap;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.NextTickListEntry;
import net.minecraft.world.World;
import net.minecraft.world.WorldEntitySpawner;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.common.ForgeChunkManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Implements;
import org.spongepowered.asm.mixin.Interface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import javax.annotation.ParametersAreNonnullByDefault;

/**
 * Implementation of {@link ICubicWorldServer} interface.
 */
@MethodsReturnNonnullByDefault
@ParametersAreNonnullByDefault
@Mixin(WorldServer.class)
@Implements(@Interface(iface = ICubicWorldServer.class, prefix = "world$"))
public abstract class MixinWorldServer extends MixinWorld implements ICubicWorldInternal.Server {

    @Unique private final RandomTickListeners cubicchunks$randomTickListeners = new RandomTickListeners();
    @Unique private final ChangeJournal cubicchunks$changeJournal = new ChangeJournal();
    @Unique private final SettlingQueue<Cube> cubicchunks$settlingQueue = new SettlingQueue<>();

    @Shadow @Mutable @Final private PlayerChunkMap playerChunkMap;
    @Shadow @Mutable @Final private WorldEntitySpawner entitySpawner;
    private Map<Chunk, Set<ICube>> forcedChunksCubes;
    private XYZMap<ICube> forcedCubes;
    private XZMap<IColumn> forcedColumns;
    /** The holds mods put on this world's cubes. */
    @Unique private CubeHolds cubicchunks$holds;
    /**
     * Scheduled ticks that came due in loaded cubes that do not run. They leave the world's tick lists, which
     * must stay the same size, and wait here for the cube to run or unload; a cube's save takes them as well. A block
     * waits with one tick at most, its first, as the world schedules a block once: a neighbour that keeps changing
     * next to a cube that does not run makes the block schedule again each time, and those ticks must not pile up.
     */
    @Unique private final Map<CubePos, Set<NextTickListEntry>> cubicchunks$waitingTicks = new HashMap<>();
    /** The scheduled tick tickUpdates just looked at went to wait, so it is not scheduled again. */
    @Unique private boolean cubicchunks$tickWent;
    /** The tick the next given-back waiting tick is due at, and how many are due then already, to spread them. */
    @Unique private long cubicchunks$wakingSlot = Long.MIN_VALUE;
    @Unique private int cubicchunks$wakingSlotUsed;

    private ChunkGc worldChunkGc;
    private SpawnCubes spawnArea;
    private boolean runningCompatibilityGenerator;

    @Shadow protected abstract void playerCheckLight();

    @Shadow public abstract boolean addWeatherEffect(Entity entityIn);

    @Shadow @Mutable @Final private Set<NextTickListEntry> pendingTickListEntriesHashSet;
    @Shadow @Final private TreeSet<NextTickListEntry> pendingTickListEntriesTreeSet;
    @Shadow @Mutable @Final private List<NextTickListEntry> pendingTickListEntriesThisTick;


    @Shadow protected abstract boolean canAddEntity(Entity entityIn);

    @Override public void initCubicWorldServer(IntRange heightRange, IntRange generationRange) {
        super.initCubicWorld(heightRange, generationRange);
        this.isCubicWorld = true;
        IWorldEntitySpawner spawner = new CubeWorldEntitySpawner();
        IWorldEntitySpawner.Handler spawnHandler = cast(entitySpawner);
        spawnHandler.setEntitySpawner(spawner);

        this.chunkProvider = new CubeProviderServer((WorldServer) (Object) this,
                ((ICubicWorldProvider) this.provider).createCubeGenerator(), ServerDeliveryMode.get());

        this.playerChunkMap = new PlayerCubeMap((WorldServer) (Object) this);

        this.forcedChunksCubes = new HashMap<>();
        this.forcedCubes = new XYZMap<>(0.75f, 64*1024);
        this.forcedColumns = new XZMap<>(0.75f, 2048);

        this.pendingTickListEntriesHashSet = new CubeSplitTickSet();
        this.pendingTickListEntriesThisTick = new CubeSplitTickList();
        this.worldChunkGc = new ChunkGc(getCubeCache());

        this.lightingManager = new LightingManager((World) (Object) this);
        this.cubicchunks$holds = new CubeHolds(new ServerCubes((WorldServer) (Object) this, (CubeProviderServer) this.chunkProvider));
    }

    @Override public void setSpawnArea(SpawnCubes spawn) {
        this.spawnArea = spawn;
    }

    @Override public SpawnCubes getSpawnArea() {
        return spawnArea;
    }

    @Override public CubeSplitTickSet getScheduledTicks() {
        return (CubeSplitTickSet) pendingTickListEntriesHashSet;
    }

    @Override public CubeSplitTickList getThisTickScheduledTicks() {
        return (CubeSplitTickList) pendingTickListEntriesThisTick;
    }

    @Override public void tickCubicWorld() {
        if (!this.isCubicWorld()) {
            throw new NotCubicChunksWorldException();
        }
        this.cubicchunks$holds.tick();
        getLightingManager().onTick();
        if (this.spawnArea != null) {
            this.spawnArea.update((World) (Object) this);
        }
        cubicchunks$dispatchChanges();
        io.github.opencubicchunks.cubicchunks.core.world.farview.FarViewServer.INSTANCE.tick((WorldServer) (Object) this);
    }

    /** The end of the tick: this tick's block changes become one batch on the change bus. */
    @Unique private void cubicchunks$dispatchChanges() {
        long now = this.worldInfo.getWorldTotalTime();
        this.cubicchunks$settlingQueue.expire(now, cube -> cube.onSettlingDeadline(now));
        ChangeJournal journal = this.cubicchunks$changeJournal;
        if (journal.isEmpty()) {
            return;
        }
        World world = (World) (Object) this;
        List<CubeChange> changes = journal.drain(ChangeVersions.of(world)::next);
        CubeProviderServer cubes = getCubeCache();
        WorldChangeBus.INSTANCE.dispatch(world, this.provider.getDimension(), this.worldInfo.getWorldTotalTime(), changes, pos -> {
            Cube cube = cubes.getLoadedCube(pos);
            return cube == null ? null : CubeBlockCopy.of(pos, cube.getStorage());
        });
    }

    @Override public ChangeJournal getChangeJournal() {
        return this.cubicchunks$changeJournal;
    }

    @Override public SettlingQueue<Cube> getSettlingQueue() {
        return this.cubicchunks$settlingQueue;
    }

    @Override public CubeProviderServer getCubeCache() {
        if (!this.isCubicWorld()) {
            throw new NotCubicChunksWorldException();
        }
        return (CubeProviderServer) this.chunkProvider;
    }

    @Override public ICubeGenerator getCubeGenerator() {
        return getCubeCache().getCubeGenerator();
    }

    
    @Override public void removeForcedCube(ICube cube) {
        if (!forcedChunksCubes.get(cube.getColumn()).remove(cube)) {
            CubicChunks.LOGGER.error("Trying to remove forced cube " + cube.getCoords() + ", but it's not forced!");
        }
        forcedCubes.remove(cube);
        if (forcedChunksCubes.get(cube.getColumn()).isEmpty()) {
            forcedChunksCubes.remove(cube.getColumn());
            forcedColumns.remove(cube.getColumn());
        }
    }

    @Override public void addForcedCube(ICube cube) {
        if (!forcedChunksCubes.computeIfAbsent(cube.getColumn(), chunk -> new HashSet<>()).add(cube)) {
            CubicChunks.LOGGER.error("Trying to add forced cube " + cube.getCoords() + ", but it's already forced!");
        }
        forcedCubes.put(cube);
        forcedColumns.put(cube.getColumn());
        onCubeRunning((Cube) cube);
    }

    @Override public XYZMap<ICube> getForcedCubes() {
        return forcedCubes;
    }

    /**
     * A world without players stops updating its entities and block entities after fifteen seconds unless a mod
     * forces a column of it. A cube a ticket keeps running forces no column that Forge knows of, so it counts too.
     */
    @ModifyExpressionValue(method = "updateEntities",
            at = @At(value = "INVOKE", target = "Lcom/google/common/collect/ImmutableSetMultimap;isEmpty()Z", remap = false))
    private boolean noColumnAndNoCubeIsForced(boolean noColumnIsForced) {
        return noColumnIsForced && (forcedCubes == null || forcedCubes.getSize() == 0);
    }

    /**
     * A scheduled tick that comes due in a loaded cube that does not run waits for the cube instead of happening.
     * Vanilla schedules a tick it cannot run again; this one goes to wait and is not scheduled again.
     */
    @WrapOperation(method = "tickUpdates",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/WorldServer;isAreaLoaded(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/util/math/BlockPos;)Z"),
            require = 1)
    private boolean cubicchunks$waitWhereNotRunning(WorldServer world, BlockPos from, BlockPos to, Operation<Boolean> original,
            @Local NextTickListEntry entry) {
        boolean loaded = original.call(world, from, to);
        if (!loaded || !this.isCubicWorld()) {
            return loaded;
        }
        Cube cube = ((CubeProviderServer) this.chunkProvider).getLoadedCube(CubePos.fromBlockCoords(entry.position));
        if (cube == null || cube instanceof BlankCube || cube.isRunning(this.worldInfo.getWorldTotalTime())) {
            return loaded;
        }
        cubicchunks$waitingTicks.computeIfAbsent(cube.getCoords(), pos -> new LinkedHashSet<>()).add(entry);
        cubicchunks$tickWent = true;
        return false;
    }

    @WrapOperation(method = "tickUpdates",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/WorldServer;scheduleUpdate(Lnet/minecraft/util/math/BlockPos;Lnet/minecraft/block/Block;I)V"),
            require = 1)
    private void cubicchunks$notAgainIfWaiting(WorldServer world, BlockPos pos, Block block, int delay, Operation<Void> original) {
        if (cubicchunks$tickWent) {
            cubicchunks$tickWent = false;
            return;
        }
        original.call(world, pos, block, delay);
    }

    @Override public Collection<NextTickListEntry> getWaitingTicks(CubePos cube) {
        Set<NextTickListEntry> waiting = cubicchunks$waitingTicks.get(cube);
        return waiting == null ? Collections.emptySet() : waiting;
    }

    @Override public void onCubeRunning(Cube cube) {
        cubicchunks$restoreWaitingTicks(cube.getCoords());
    }

    @Override public boolean hasScheduledTicks(CubePos cube) {
        return cubicchunks$waitingTicks.containsKey(cube) || !getScheduledTicks().getForCube(cube).isEmpty()
                || !getThisTickScheduledTicks().getForCube(cube).isEmpty();
    }

    /**
     * Vanilla leaves the scheduled ticks of a chunk that unloads in its lists until they come due, then drops them
     * one by one; when many cubes unload together that is a tick spent on nothing. They are in the cube's save.
     */
    @Override public void onCubeUnloaded(Cube cube) {
        CubePos pos = cube.getCoords();
        cubicchunks$waitingTicks.remove(pos);
        Set<NextTickListEntry> scheduled = getScheduledTicks().getForCube(pos);
        if (scheduled.isEmpty()) {
            return;
        }
        for (NextTickListEntry entry : new ArrayList<>(scheduled)) {
            pendingTickListEntriesTreeSet.remove(entry);
            pendingTickListEntriesHashSet.remove(entry);
        }
    }

    /**
     * The waiting ticks of a cube that starts running go back to the tick lists, spread over the next ticks: at most
     * {@code wakingScheduledTicksPerTick} come due at each tick across all cubes, so that many cubes starting at once
     * (a player arriving, a teleport) do not run every tick they waited with in one tick. A tick a block scheduled
     * again while its first one waited stays scheduled once.
     */
    @Unique private void cubicchunks$restoreWaitingTicks(CubePos pos) {
        Set<NextTickListEntry> waiting = cubicchunks$waitingTicks.remove(pos);
        if (waiting == null) {
            return;
        }
        long next = this.worldInfo.getWorldTotalTime() + 1;
        int perTick = Math.max(1, CubicChunksConfig.wakingScheduledTicksPerTick);
        for (NextTickListEntry entry : waiting) {
            if (cubicchunks$wakingSlot < next) {
                cubicchunks$wakingSlot = next;
                cubicchunks$wakingSlotUsed = 0;
            } else if (cubicchunks$wakingSlotUsed >= perTick) {
                cubicchunks$wakingSlot++;
                cubicchunks$wakingSlotUsed = 0;
            }
            cubicchunks$wakingSlotUsed++;
            entry.setScheduledTime(Math.max(entry.scheduledTime, cubicchunks$wakingSlot));
            if (pendingTickListEntriesHashSet.add(entry)) {
                pendingTickListEntriesTreeSet.add(entry);
            }
        }
    }

    @Override public boolean isCubeRunning(int cubeX, int cubeY, int cubeZ) {
        if (!this.isCubicWorld()) {
            return this.chunkProvider.getLoadedChunk(cubeX, cubeZ) != null; // a world of columns runs what it has loaded
        }
        Cube cube = ((CubeProviderServer) this.chunkProvider).getLoadedCube(cubeX, cubeY, cubeZ);
        return cube != null && !(cube instanceof BlankCube) && cube.isRunning(this.worldInfo.getWorldTotalTime());
    }

    @Override public ICubeHold newCubeHold(boolean running) {
        if (!this.isCubicWorld()) {
            throw new NotCubicChunksWorldException();
        }
        return this.cubicchunks$holds.newHold(running);
    }

    @Override public void closeCubeHolds() {
        if (this.cubicchunks$holds != null) {
            this.cubicchunks$holds.close();
        }
    }

    @Override public XZMap<IColumn> getForcedColumns() {
        return forcedColumns;
    }

    @Override public void unloadOldCubes() {
        worldChunkGc.chunkGc();
    }


    /**
     * CubicChunks equivalent of {@link ForgeChunkManager#forceChunk(ForgeChunkManager.Ticket, ChunkPos)}.
     *
     * Can accept tickets from different worlds.
     */
    @Override
    public void forceChunk(ForgeChunkManager.Ticket ticket, CubePos chunk) {
        CubicChunkManager.forceChunk(ticket, chunk);
    }

    /**
     * CubicChunks equivalent of {@link ForgeChunkManager#reorderChunk(ForgeChunkManager.Ticket, ChunkPos)}
     *
     * Can accept tickets from different worlds.
     */
    @Override
    public void reorderChunk(ForgeChunkManager.Ticket ticket, CubePos chunk) {
        CubicChunkManager.reorderChunk(ticket, chunk);
    }

    /**
     * CubicChunks equivalent of {@link ForgeChunkManager#unforceChunk(ForgeChunkManager.Ticket, ChunkPos)}
     *
     * Can accept tickets from different worlds.
     */
    @Override
    public void unforceChunk(ForgeChunkManager.Ticket ticket, CubePos chunk) {
        CubicChunkManager.unforceChunk(ticket, chunk);
    }

    @Override
    public void addRandomTickListener(ICubicRandomTickListener listener) {
        requireServerThread();
        cubicchunks$randomTickListeners.add(listener);
    }

    @Override
    public boolean removeRandomTickListener(ICubicRandomTickListener listener) {
        requireServerThread();
        return cubicchunks$randomTickListeners.remove(listener);
    }

    @Override
    public boolean isCubeWatched(int cubeX, int cubeY, int cubeZ) {
        if (!this.isCubicWorld()) {
            // a world of whole columns is watched by the column
            return this.playerChunkMap.contains(cubeX, cubeZ);
        }
        return ((PlayerCubeMap) this.playerChunkMap).isCubeWatched(cubeX, cubeY, cubeZ);
    }

    @Override
    public boolean isPlayerWatchingCube(EntityPlayerMP player, int cubeX, int cubeY, int cubeZ) {
        if (!this.isCubicWorld()) {
            return this.playerChunkMap.isPlayerWatchingChunk(player, cubeX, cubeZ);
        }
        return ((PlayerCubeMap) this.playerChunkMap).isPlayerWatchingCube(player, cubeX, cubeY, cubeZ);
    }

    @Override
    public int getVerticalViewDistance() {
        if (!this.isCubicWorld()) {
            // every cube of a watched column is watched
            return Integer.MAX_VALUE;
        }
        return ((PlayerCubeMap) this.playerChunkMap).getVerticalViewDistance();
    }

    private void requireServerThread() {
        if (!((WorldServer) (Object) this).getMinecraftServer().isCallingFromMinecraftThread())
            throw new IllegalStateException("Random-tick listeners change only on the server thread");
    }


    @Override
    public CompatGenerationScope doCompatibilityGeneration() {
        runningCompatibilityGenerator = true;
        return () -> runningCompatibilityGenerator = false;
    }

    @Override
    public boolean isCompatGenerationScope() {
        return runningCompatibilityGenerator;
    }

    /**
     * Handles cubic chunks world block updates.
     *
     * @param cbi callback info
     * @author Barteks2x
     */
    @Inject(method = "updateBlocks", at = @At("HEAD"), cancellable = true)
    private void updateBlocksCubicChunks(CallbackInfo cbi) {
        if (!isCubicWorld()) {
            return;
        }
        cbi.cancel();
        TickDiagnostics.enter(TickDiagnostics.Phase.BLOCK_TICKS);
        ChangeScope.push(ChangeCauses.NATURAL);
        try {
            this.playerCheckLight();

            int tickSpeed = this.getGameRules().getInt("randomTickSpeed");
            boolean raining = this.isRaining();
            boolean thundering = this.isThundering();
            this.profiler.startSection("pollingChunks");

            // CubicChunks - iterate over PlayerCubeMap.TickableChunkContainer instead of Chunks, getTickableChunks already includes forced chunks
            PlayerCubeMap.TickableChunkContainer chunks = ((PlayerCubeMap) this.playerChunkMap).getTickableChunks();
            for (Chunk chunk : chunks.columns()) {
                tickColumn(raining, thundering, chunk);
            }
            this.profiler.endStartSection("pollingCubes");

            if (tickSpeed > 0) {
                long worldTime = worldInfo.getWorldTotalTime();
                // CubicChunks - iterate over cubes instead of storage array from Chunk
                for (ICube cube : chunks.forcedCubes()) {
                    tickCube(tickSpeed, cube, worldTime);
                }
                for (ICube cube : chunks.playerTickableCubes()) {
                    if (cube == null) { // this is the internal array from the arraylist, anything beyond the size is null
                        break;
                    }
                    tickCube(tickSpeed, cube, worldTime);
                }
            }

            this.profiler.endSection();
        } finally {
            ChangeScope.pop();
            TickDiagnostics.exit();
        }
    }

    private void tickCube(int tickSpeed, ICube cube, long worldTime) {
        if (!((Cube) cube).checkAndUpdateTick(worldTime)) {
            return;
        }
        int chunkBlockX = cubeToMinBlock(cube.getX());
        int chunkBlockZ = cubeToMinBlock(cube.getZ());

        this.profiler.startSection("tickBlocks");
        ExtendedBlockStorage ebs = cube.getStorage();
        if (ebs != Chunk.NULL_BLOCK_STORAGE && ebs.needsRandomTick()) {
            ICubicRandomTickListener[] listeners = cubicchunks$randomTickListeners.current();
            if (listeners.length == 0) {
                for (int i = 0; i < tickSpeed; ++i) {
                    tickNextBlock(chunkBlockX, chunkBlockZ, ebs);
                }
            } else {
                tickCubeWithListeners(listeners, tickSpeed, cube, chunkBlockX, chunkBlockZ, ebs);
            }
        }
        this.profiler.endSection();
    }

    /** The same draws in the same order as tickNextBlock, with the listeners asked about the cube and each draw. */
    private void tickCubeWithListeners(ICubicRandomTickListener[] listeners, int tickSpeed, ICube cube, int chunkBlockX, int chunkBlockZ,
            ExtendedBlockStorage ebs) {
        World world = (World) (Object) this;
        boolean admitted;
        TickDiagnostics.enter(TickDiagnostics.Phase.TICK_LISTENERS);
        try {
            admitted = RandomTickListeners.admit(listeners, world, cube);
        } finally {
            TickDiagnostics.exit();
        }
        if (!admitted) {
            return;
        }
        for (int i = 0; i < tickSpeed; ++i) {
            this.updateLCG = this.updateLCG * 3 + 1013904223;
            int rand = this.updateLCG >> 2;
            int localX = rand & 15;
            int localZ = rand >> 8 & 15;
            int localY = rand >> 16 & 15;
            IBlockState state = ebs.get(localX, localY, localZ);
            BlockPos pos = new BlockPos(localX + chunkBlockX, localY + ebs.getYLocation(), localZ + chunkBlockZ);
            boolean tick;
            TickDiagnostics.enter(TickDiagnostics.Phase.TICK_LISTENERS);
            try {
                tick = RandomTickListeners.draw(listeners, world, cube, pos, state);
            } finally {
                TickDiagnostics.exit();
            }
            Block block = state.getBlock();
            this.profiler.startSection("randomTick");
            if (tick && block.getTickRandomly()) {
                block.randomTick(world, pos, state, this.rand);
            }
            this.profiler.endSection();
        }
    }

    private void tickNextBlock(int chunkBlockX, int chunkBlockZ, ExtendedBlockStorage ebs) {
        this.updateLCG = this.updateLCG * 3 + 1013904223;
        int rand = this.updateLCG >> 2;
        int localX = rand & 15;
        int localZ = rand >> 8 & 15;
        int localY = rand >> 16 & 15;
        IBlockState state = ebs.get(localX, localY, localZ);
        Block block = state.getBlock();
        this.profiler.startSection("randomTick");

        if (block.getTickRandomly()) {
            block.randomTick((World) (Object) this,
                    new BlockPos(localX + chunkBlockX, localY + ebs.getYLocation(), localZ + chunkBlockZ), state, this.rand);
        }

        this.profiler.endSection();
    }

    private void tickColumn(boolean raining, boolean thundering, Chunk chunk) {
        int chunkBlockX = chunk.x * 16;
        int chunkBlockZ = chunk.z * 16;
        this.profiler.startSection("checkNextLight");
        chunk.enqueueRelightChecks();
        this.profiler.endStartSection("tickChunk");
        chunk.onTick(false);
        this.profiler.endStartSection("thunder");

        if (this.provider.canDoLightning(chunk) && raining && thundering && this.rand.nextInt(100000) == 0) {
            this.updateLCG = this.updateLCG * 3 + 1013904223;
            int rand = this.updateLCG >> 2;
            BlockPos strikePos =
                    this.adjustPosToNearbyEntityCubicChunks(new BlockPos(chunkBlockX + (rand & 15), 0, chunkBlockZ + (rand >> 8 & 15)));

            if (strikePos != null && this.isRainingAt(strikePos)) {
                DifficultyInstance difficultyinstance = this.getDifficultyForLocation(strikePos);

                if (this.getGameRules().getBoolean("doMobSpawning")
                        && this.rand.nextDouble() < (double) difficultyinstance.getAdditionalDifficulty() * 0.01D) {
                    EntitySkeletonHorse skeletonHorse = new EntitySkeletonHorse((World) (Object) this);
                    skeletonHorse.setTrap(true);
                    skeletonHorse.setGrowingAge(0);
                    skeletonHorse.setPosition((double) strikePos.getX(), (double) strikePos.getY(), (double) strikePos.getZ());
                    if (this.canAddEntity(skeletonHorse)) {
                        this.spawnEntity(skeletonHorse);
                    }
                    this.addWeatherEffect(new EntityLightningBolt((World) (Object) this,
                            (double) strikePos.getX(), (double) strikePos.getY(), (double) strikePos.getZ(), true));
                } else {
                    this.addWeatherEffect(new EntityLightningBolt((World) (Object) this,
                            (double) strikePos.getX(), (double) strikePos.getY(), (double) strikePos.getZ(), false));
                }
            }
        }

        this.profiler.endStartSection("iceandsnow");

        if (this.provider.canDoRainSnowIce(chunk) && this.rand.nextInt(16) == 0) {
            this.updateLCG = this.updateLCG * 3 + 1013904223;
            int j2 = this.updateLCG >> 2;
            BlockPos block = this.getPrecipitationHeight(new BlockPos(chunkBlockX + (j2 & 15), 0, chunkBlockZ + (j2 >> 8 & 15)));
            BlockPos blockBelow = block.down();

            if (this.isAreaLoaded(blockBelow, 1)) { // Forge: check area to avoid loading neighbors in unloaded chunks
                if (this.canBlockFreezeNoWater(blockBelow)) {
                    this.setBlockState(blockBelow, Blocks.ICE.getDefaultState());
                }
            }

            // CubicChunks - isBlockLoaded check
            if (raining && isBlockLoaded(block) && this.canSnowAt(block, true)) {
                this.setBlockState(block, Blocks.SNOW_LAYER.getDefaultState());
            }

            // CubicChunks - isBlockLoaded check
            if (raining && isBlockLoaded(blockBelow) && this.getBiome(blockBelow).canRain()) {
                this.getBlockState(blockBelow).getBlock().fillWithRain((World) (Object) this, blockBelow);
            }
        }
        this.profiler.endSection();
    }

    private BlockPos adjustPosToNearbyEntityCubicChunks(BlockPos strikeTarget) {
        Chunk column = this.getCubeCache().getColumn(Coords.blockToCube(strikeTarget.getX()), Coords.blockToCube(strikeTarget.getZ()),
                ICubeProviderServer.Requirement.GET_CACHED);
        strikeTarget = column.getPrecipitationHeight(strikeTarget);
        Cube cube = this.getCubeCache().getLoadedCube(CubePos.fromBlockCoords(strikeTarget));
        if (cube == null) {
            return null;
        }
        AxisAlignedBB aabb = (new AxisAlignedBB(strikeTarget)).grow(3.0D);

        Iterable<EntityLivingBase> setOfLiving = cube.getEntityContainer().getEntitySet().getByClass(EntityLivingBase.class);
        for (EntityLivingBase entity : setOfLiving) {
            if (!entity.isEntityAlive()) {
                continue;
            }
            BlockPos entityPos = entity.getPosition();
            if (entityPos.getY() < column.getHeightValue(Coords.blockToLocal(entityPos.getX()), Coords.blockToLocal(entityPos.getZ()))) {
                continue;
            }
            if (entity.getEntityBoundingBox().intersects(aabb)) {
                return entityPos;
            }
        }
        return strikeTarget;
    }
}
