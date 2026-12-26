/*
 *  This file is part of Cubature, licensed under the MIT License (MIT).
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
package io.github.opencubicchunks.cubicchunks.core.world.cube;

import static io.github.opencubicchunks.cubicchunks.api.util.Coords.blockToCube;
import static io.github.opencubicchunks.cubicchunks.api.util.Coords.blockToLocal;
import static io.github.opencubicchunks.cubicchunks.api.util.Coords.cubeToMaxBlock;
import static io.github.opencubicchunks.cubicchunks.api.util.Coords.cubeToMinBlock;
import static io.github.opencubicchunks.cubicchunks.api.util.Coords.localToBlock;
import static net.minecraftforge.common.MinecraftForge.EVENT_BUS;

import io.github.opencubicchunks.cubicchunks.api.change.ChangeScope;
import io.github.opencubicchunks.cubicchunks.api.change.CubeChange;
import io.github.opencubicchunks.cubicchunks.api.util.Coords;
import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.world.CubeEvent;
import io.github.opencubicchunks.cubicchunks.api.world.IColumn;
import io.github.opencubicchunks.cubicchunks.api.world.ICube;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorld;
import io.github.opencubicchunks.cubicchunks.api.world.IHeightMap;
import io.github.opencubicchunks.cubicchunks.api.world.word.BlockWordVisitor;
import io.github.opencubicchunks.cubicchunks.api.world.word.BlockWords;
import io.github.opencubicchunks.cubicchunks.api.world.word.CubeWordsListener;
import io.github.opencubicchunks.cubicchunks.api.world.word.FoundWords;
import io.github.opencubicchunks.cubicchunks.api.worldgen.CubePrimer;
import io.github.opencubicchunks.cubicchunks.api.worldgen.ICubeClassification;
import io.github.opencubicchunks.cubicchunks.api.worldgen.ICubeGenerator;
import io.github.opencubicchunks.cubicchunks.core.CubicChunks;
import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.ICubicWorldInternal;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.core.common.IBlockStateContainer;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.core.common.IExtendedBlockStorage;
import io.github.opencubicchunks.cubicchunks.core.lighting.LightingManager;
import io.github.opencubicchunks.cubicchunks.core.server.CubeWatcher;
import io.github.opencubicchunks.cubicchunks.core.server.SpawnCubes;
import io.github.opencubicchunks.cubicchunks.core.server.delivery.SaveSettling;
import io.github.opencubicchunks.cubicchunks.core.util.AddressTools;
import io.github.opencubicchunks.cubicchunks.core.util.ticket.ITicket;
import io.github.opencubicchunks.cubicchunks.core.util.ticket.TicketList;
import io.github.opencubicchunks.cubicchunks.core.world.EntityContainer;
import io.github.opencubicchunks.cubicchunks.core.world.IColumnInternal;
import io.github.opencubicchunks.cubicchunks.core.world.ServerHeightMap;
import io.github.opencubicchunks.cubicchunks.core.world.change.ChangeJournal;
import io.github.opencubicchunks.cubicchunks.core.world.change.CubeBaselines;
import io.github.opencubicchunks.cubicchunks.core.world.change.PendingChange;
import io.github.opencubicchunks.cubicchunks.core.world.change.SettlingQueue;
import io.github.opencubicchunks.cubicchunks.core.world.change.SurfaceReduction;
import io.github.opencubicchunks.cubicchunks.core.world.chunkloader.ICubicTicketInternal;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.BitArray;
import net.minecraft.util.ClassInheritanceMultiMap;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;
import net.minecraftforge.event.AttachCapabilitiesEvent;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Supplier;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

/**
 * A cube is our extension of minecraft's chunk system to three dimensions. Each cube encloses a cubic area in the world
 * with a side length of {@link Cube#SIZE}, aligned to multiples of that length and stored within columns.
 */
@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
public class Cube implements ICube {

    @Nullable
    protected static final ExtendedBlockStorage NULL_STORAGE = null;

    @Nullable
    private byte[] blockBiomeArray = null;

    /**
     * Client only, for the cube source: the cube's version, the versions at which its blocks or
     * biomes and its light last changed, and the copy made of it at that version.
     */
    public long sourceVersion;
    /** Server only: whether a light write since the last tick queued this cube for its watcher to look at. */
    public volatile boolean lightTouched;
    /** Server only: whether the cube has been sent, so its light writes are recorded block by block. */
    public volatile boolean lightTracked;
    /** Server only: the blocks whose light was written since it was last sent on its own, or null. */
    @Nullable public volatile LightChanges lightChanges;
    public long sourceBlockVersion;
    public long sourceLightVersion;
    @Nullable public Object sourceCopy;

    /**
     * Tickets keep this chunk loaded and ticking. See the docs of {@link TicketList} and {@link ITicket} for additional information.
     */
    @Nonnull
    private final TicketList tickets; // tickets prevent this Cube from being unloaded
    /** The last world time a player was near enough for this cube to run. */
    private long simulatedAt = Long.MIN_VALUE;
    /**
     * Has anything within the cube changed since it was loaded from disk?
     */
    private boolean isModified = false;
    /** World times of this cube's saving: its last change, its first change since its last save, and its last save. */
    private long changedAt = SaveSettling.NEVER, dirtySince = SaveSettling.NEVER, savedAt;

    /**
     * The generator that made this cube this session, while the cube was never saved and the
     * generator classifies cubes; null otherwise. See {@link #markGenerated}.
     */
    @Nullable private ICubeClassification generatedBy;
    /** Whether {@link #generatedBy} reported this cube regenerable; an EMPTY answer stays true. */
    private boolean regenerable;

    /**
     * Has the cube generator's populate() method been called for this cube?
     */
    private boolean isPopulated = false;
    /**
     * Has the cube generator's populate() method been called for every cube potentially writing to this cube during
     * population?
     */
    private boolean isFullyPopulated = false;
    /**
     * Has the initial light map been calculated?
     */
    private boolean isInitialLightingDone = false;
    /**
     * The world of this cube
     */
    @Nonnull
    private final World world;
    /**
     * The column of this cube
     */
    @Nonnull
    private final Chunk column;
    /**
     * The position of this cube, in cube space
     */
    @Nonnull
    private final CubePos coords;
    /**
     * Blocks in this cube
     */
    @Nullable
    private ExtendedBlockStorage storage;
    /**
     * Entities in this cube
     */
    @Nonnull
    private final EntityContainer entities;
    /**
     * The position of tile entities in this cube, and their corresponding tile entity
     */
    @Nonnull
    private final Map<BlockPos, TileEntity> tileEntityMap;
    private final ICubeLightTrackingInfo cubeLightData;

    /**
     * Is this cube loaded and not queued for unload
     */
    private boolean isCubeLoaded;

    /**
     * True only if all the blocks have been added to server height map. Always true clientside.
     */
    private boolean isSurfaceTracked = false;

    /**
     * Whether the column's height map holds a change from this cube that no snapshot of the cube holds yet: a block
     * whose opacity went from zero to not zero or back in a tracked cube, or the tracking of its surface from blocks.
     * While it is set, saving the cube saves its column with it, as one unit (AsyncBatchingCubeIO). Server thread.
     */
    private boolean unsavedOpacityChange;

    /**
     * Design F: which height-map change of this cube its column's height map holds, as the column records it
     * ({@link IColumnInternal#getSurfaceRecord}); 0 for none. A new random value each time the cube's part of the
     * height map changes after a save. A tracked cube that loads with no record, or with another than its column
     * holds, was saved apart from its column, and is tracked again from its blocks. Server thread.
     */
    private long surfaceRecord;
    private static long surfaceHeals;
    /** Time the heals took on the server thread, tracking and marking, not the relight they schedule. */
    private static long surfaceHealNanos;

    /**
     * This is used as an optimization to avoid putting all the cubes to tick in a set (which turns out to be very slow because of huge amount of
     * cubes), or iterating over all loaded cubes, which can also be very expensive in case of very big render distance, where not many cubes are
     * actually ticked, but hundreds of thousands of them can be loaded.
     * <p>
     * Instead, cubes for players are added into a simple arraylist, and forced cubes are iterated separately, and double-ticking is avoided by
     * checking this lastTicked field instead of deduplication by putting them all into a Set.
     */
    private long lastTicked = Long.MIN_VALUE;

    private final CapabilityDispatcher capabilities;

    private static final ResourceLocation[] NO_CAUSES = new ResourceLocation[0];

    /** This cube's writes since the last change-bus drain; made on the first write. Server only. */
    @Nullable private PendingChange pendingChange;

    /** The version of this cube's latest drained change, 0 for none. Saved. */
    private long editVersion;

    /** The causes of this cube's latest drained change. Saved. */
    private ResourceLocation[] editCauses = NO_CAUSES;

    /** World time until which writes are settling after population, not edits. Not saved: a reload ends settling. */
    private long settlingUntil = Long.MIN_VALUE;

    /** The surface reduction when settling ended ({@link CubeBaselines}); null before, or for a cube saved without. Saved. */
    @Nullable private int[] baseline;

    /** Block words; null while every word is zero. Saved, sent with the blocks. */
    @Nullable private WordArray words;
    /** The word {@link #onStateWrite} gives the next state written at {@link #atomicIndex}, set by an atomic set. */
    private int atomicIndex = -1;
    private int atomicWord;
    /** Words that state changes cleared during {@link #removedTick}: index and word, in order of clearing. */
    @Nullable private int[] removed;
    private int removedCount;
    private long removedTick = Long.MIN_VALUE;

    /**
     * Create a new cube in the specified column at the specified location. The newly created cube will only contain air
     * blocks.
     *
     * @param column column of this cube
     * @param cubeY  cube y position
     */
    public Cube(Chunk column, int cubeY) {
        this.world = column.getWorld();
        this.column = column;
        this.coords = new CubePos(column.x, cubeY, column.z);
        // Made now, or read from what was saved: its data is as saved, or as made.
        this.savedAt = this.world.getTotalWorldTime();

        this.tickets = new TicketList(this);

        this.entities = new EntityContainer();
        this.tileEntityMap = new HashMap<>();

        this.cubeLightData = ((ICubicWorldInternal) world).getLightingManager().createLightData(this);

        this.storage = NULL_STORAGE;

        AttachCapabilitiesEvent<ICube> event = new AttachCapabilitiesEvent<>(ICube.class, this);
        MinecraftForge.EVENT_BUS.post(event);
        this.capabilities = event.getCapabilities().size() > 0 ? new CapabilityDispatcher(event.getCapabilities(), null) : null;
    }

    /**
     * Create a new cube at the specified location by copying blocks from a cube primer.
     *
     * @param column column of this cube
     * @param cubeY  cube y position
     * @param primer primer containing the blocks for this cube
     */
    @SuppressWarnings("deprecation") // when a block is generated, does it really have any extra
    // information it could give us about its opacity by knowing its location?
    public Cube(Chunk column, int cubeY, CubePrimer primer) {
        this(column, cubeY);

        copyBlocks(primer, () -> {
            newStorage();
            return storage;
        });
        this.words = wordsOf(primer);
        if (primer.hasBiomes()) {
            for (int biomeX = 0; biomeX < 4; biomeX++) {
                for (int biomeY = 0; biomeY < 4; biomeY++) {
                    for (int biomeZ = 0; biomeZ < 4; biomeZ++) {
                        Biome biome = primer.getBiome(biomeX, biomeY, biomeZ);
                        if (biome != null) {
                            setBiome(biomeX, biomeY, biomeZ, biome);
                        }
                    }
                }
            }
        }
        markDirty();
    }

    /** A primer's block words, packed, or null when it has none but zero. Server thread, with the blocks. */
    @Nullable
    public static WordArray wordsOf(CubePrimer primer) {
        if (!primer.hasWords()) {
            return null;
        }
        int[] primed = new int[WordArray.SIZE];
        for (int i = 0; i < WordArray.SIZE; i++) {
            primed[i] = primer.getWord(i & 15, i >> 8, i >> 4 & 15);
        }
        WordArray made = WordArray.of(primed);
        return made.allZero() ? null : made;
    }

    /**
     * {@code -Dcubature.checkCubeConstruction=true}: every block's material is also asked of the block itself, a block
     * where it parts from the material asked once for its run is counted and logged, and every cube is also copied a
     * block at a time, the game's way, and set beside the copy by runs: blocks, both counts and the bits. Partings
     * are counted and logged, with the cubes seen, every 4,096 cubes.
     */
    private static final boolean CHECK_CONSTRUCTION = Boolean.getBoolean("cubature.checkCubeConstruction");
    private static long checkedCubes;
    private static long checkedParted;

    /**
     * What a cube built a run of blocks at a time reaches inside its storage: the container's bits, and the storage's
     * counts of blocks and of randomly ticking blocks. Where the game runs, the core Mixins' accessors give them.
     */
    interface StorageAccess {
        BitArray bits(ExtendedBlockStorage storage);

        void addCounts(ExtendedBlockStorage storage, int blocks, int ticking);
    }

    /**
     * The accessors' way in, where the core Mixins are applied, as they always are where the game runs; null outside
     * the game (in unit tests of other parts), where a cube's blocks are then set one by one.
     */
    @Nullable
    private static final StorageAccess ACCESSORS = IExtendedBlockStorage.class.isAssignableFrom(ExtendedBlockStorage.class)
            ? new StorageAccess() {
                @Override public BitArray bits(ExtendedBlockStorage storage) {
                    return ((IBlockStateContainer) storage.getData()).getStorage();
                }

                @Override public void addCounts(ExtendedBlockStorage storage, int blocks, int ticking) {
                    IExtendedBlockStorage counts = (IExtendedBlockStorage) storage;
                    counts.setBlockRefCount(counts.getBlockRefCount() + blocks);
                    counts.setTickRefCount(counts.getTickRefCount() + ticking);
                }
            }
            : null;

    @Nullable
    static ExtendedBlockStorage copyBlocks(CubePrimer primer, Supplier<ExtendedBlockStorage> newStorage) {
        ExtendedBlockStorage filled = copyBlocks(primer, newStorage, ACCESSORS);
        if (CHECK_CONSTRUCTION) {
            checkConstruction(primer, filled);
        }
        return filled;
    }

    /**
     * Copies a primer's blocks into a storage made by {@code newStorage} at the first block whose material is not air,
     * top layer first and each layer by z then x, so each state enters the storage's palette where the game's per-block
     * copy puts it. A block of air material is left as the storage's air. The material is asked once for each run of
     * one state: a state's material is its block's answer for that state.
     *
     * <p>The first block of each run goes through the storage's own {@code set}, so a state enters the palette, and the
     * palette grows and its bits are written anew, exactly where the per-block copy does it. The rest of the run is
     * written as that state's number straight into the bits, which no resize can change until the next run begins, and
     * counted once at the end: the storage starts as air, so no block is ever counted down, and whether a block ticks
     * randomly is its block's answer. The blocks, the palette, its order, the bits and both counts are the per-block
     * copy's, so a cube saves and sends the same bytes.
     *
     * @param access the storage's bits and counts, or null to set every block through the storage's {@code set}
     * @return the storage filled, or null if no block's material is anything but air
     */
    @SuppressWarnings("deprecation")
    @Nullable
    static ExtendedBlockStorage copyBlocks(CubePrimer primer, Supplier<ExtendedBlockStorage> newStorage,
            @Nullable StorageAccess access) {
        ExtendedBlockStorage filled = null;
        IBlockState last = null;
        boolean lastAir = true;
        // The run's state number in the bits, or -1 before its first block is set; its bits; whether it ticks.
        int runNumber = -1;
        BitArray bits = null;
        boolean runTicks = false;
        int moreBlocks = 0;
        int moreTicking = 0;
        for (int y = Cube.SIZE - 1; y >= 0; y--) {
            for (int z = 0; z < Cube.SIZE; z++) {
                for (int x = 0; x < Cube.SIZE; x++) {
                    IBlockState newstate = primer.getBlockState(x, y, z);
                    if (newstate != last) {
                        last = newstate;
                        lastAir = newstate.getMaterial() == Material.AIR;
                        runNumber = -1;
                    }
                    if (CHECK_CONSTRUCTION && lastAir != (newstate.getMaterial() == Material.AIR)) {
                        checkedParted++;
                        CubicChunks.LOGGER.error("Cube construction check: {} at {} {} {} is {} for its run and {} itself",
                                newstate, x, y, z, lastAir ? "air" : "not air", lastAir ? "not air" : "air");
                    }
                    if (lastAir) {
                        continue;
                    }
                    if (filled == null) {
                        filled = newStorage.get();
                    }
                    int index = y << 8 | z << 4 | x;
                    if (access == null) {
                        filled.set(x, y, z, newstate);
                    } else if (runNumber < 0) {
                        filled.set(x, y, z, newstate);
                        bits = access.bits(filled);
                        runNumber = bits.getAt(index);
                        runTicks = newstate.getBlock().getTickRandomly();
                    } else {
                        bits.setAt(index, runNumber);
                        moreBlocks++;
                        if (runTicks) {
                            moreTicking++;
                        }
                    }
                }
            }
        }
        if (filled != null && moreBlocks > 0) {
            access.addCounts(filled, moreBlocks, moreTicking);
        }
        return filled;
    }

    /** The copy as the game makes it, a block at a time, for the construction check. */
    @SuppressWarnings("deprecation")
    @Nullable
    static ExtendedBlockStorage copyBlocksOneByOne(CubePrimer primer) {
        ExtendedBlockStorage storage = null;
        for (int y = Cube.SIZE - 1; y >= 0; y--) {
            for (int z = 0; z < Cube.SIZE; z++) {
                for (int x = 0; x < Cube.SIZE; x++) {
                    IBlockState state = primer.getBlockState(x, y, z);
                    if (state.getMaterial() != Material.AIR) {
                        if (storage == null) {
                            storage = new CubeSection(0, true);
                        }
                        storage.set(x, y, z, state);
                    }
                }
            }
        }
        return storage;
    }

    /** Sets the copy by runs beside the copy a block at a time: blocks, counts and bits. */
    private static void checkConstruction(CubePrimer primer, @Nullable ExtendedBlockStorage filled) {
        ExtendedBlockStorage expected = copyBlocksOneByOne(primer);
        String parted = null;
        if ((expected == null) != (filled == null)) {
            parted = expected == null ? "a storage where none was due" : "no storage where one was due";
        } else if (expected != null) {
            IExtendedBlockStorage want = (IExtendedBlockStorage) expected;
            IExtendedBlockStorage got = (IExtendedBlockStorage) filled;
            if (want.getBlockRefCount() != got.getBlockRefCount() || want.getTickRefCount() != got.getTickRefCount()) {
                parted = "counts " + got.getBlockRefCount() + "/" + got.getTickRefCount() + " against "
                        + want.getBlockRefCount() + "/" + want.getTickRefCount();
            } else if (!java.util.Arrays.equals(ACCESSORS.bits(expected).getBackingLongArray(),
                    ACCESSORS.bits(filled).getBackingLongArray())) {
                parted = "bits";
            } else {
                for (int i = 0; i < 4096 && parted == null; i++) {
                    if (expected.get(i & 15, i >> 8, i >> 4 & 15) != filled.get(i & 15, i >> 8, i >> 4 & 15)) {
                        parted = "block " + (i & 15) + " " + (i >> 8) + " " + (i >> 4 & 15);
                    }
                }
            }
        }
        if (parted != null) {
            checkedParted++;
            CubicChunks.LOGGER.error("Cube construction check: the copy by runs parted from the copy a block at a time: {}", parted);
        }
        if (++checkedCubes % 4096 == 0) {
            CubicChunks.LOGGER.info("Cube construction check: {} cubes, {} where the copies or a run and its blocks parted",
                    checkedCubes, checkedParted);
        }
    }

    /**
     * Constructor to be used from subclasses to provide all field values
     *
     * @param tickets cube ticket list
     * @param world the world instance
     * @param column the column this cube belongs to
     * @param coords position of this cube
     * @param storage block storage
     * @param entities entity container
     * @param tileEntityMap tile entity storage
     * @param cubeLightData cube light tracking data
     */
    protected Cube(TicketList tickets, World world, Chunk column, CubePos coords, ExtendedBlockStorage storage,
                   EntityContainer entities, Map<BlockPos, TileEntity> tileEntityMap, ICubeLightTrackingInfo cubeLightData) {
        this.tickets = tickets;
        this.world = world;
        this.column = column;
        this.coords = coords;
        this.storage = storage;
        this.entities = entities;
        this.tileEntityMap = tileEntityMap;
        this.cubeLightData = cubeLightData;

        AttachCapabilitiesEvent<ICube> event = new AttachCapabilitiesEvent<>(ICube.class, this);
        MinecraftForge.EVENT_BUS.post(event);
        this.capabilities = event.getCapabilities().size() > 0 ? new CapabilityDispatcher(event.getCapabilities(), null) : null;

    }

    //======================================
    //========Chunk vanilla methods=========
    //======================================

    @Override
    public IBlockState getBlockState(BlockPos pos) {
        return this.getBlockState(pos.getX(), pos.getY(), pos.getZ());
    }

    @Override
    @Nullable
    public IBlockState setBlockState(BlockPos pos, IBlockState newstate) {
        return column.setBlockState(pos, newstate);
    }

    @Override
    public IBlockState getBlockState(int blockX, int localOrBlockY, int blockZ) {
        if (storage == NULL_STORAGE) {
            return Blocks.AIR.getDefaultState();
        }
        return storage.get(blockToLocal(blockX), blockToLocal(localOrBlockY), blockToLocal(blockZ));
    }

    @Override
    public int getLightFor(EnumSkyBlock type, BlockPos pos) {
        ((ICubicWorldInternal) world).getLightingManager().onGetLight(type, pos);
        return getCachedLightFor(type, pos);
    }

    public int getCachedLightFor(EnumSkyBlock type, BlockPos pos) {
        int x = blockToLocal(pos.getX());
        int y = blockToLocal(pos.getY());
        int z = blockToLocal(pos.getZ());
        ExtendedBlockStorage storage = this.storage;

        if (storage == null) {
            return type == EnumSkyBlock.SKY
                    ? io.github.opencubicchunks.cubicchunks.core.lighting.LightingRules.emptySkyLight(
                            world.provider.hasSkyLight(), ((IColumnInternal) column).getTopYWithStaging(x, z), pos.getY())
                    : 0;
        } else if (type == EnumSkyBlock.SKY) {
            return !this.world.provider.hasSkyLight() ? 0 : storage.getSkyLight(x, y, z);
        } else {
            return type == EnumSkyBlock.BLOCK ? storage.getBlockLight(x, y, z) : type.defaultLightValue;
        }
    }

    /** The cube's record of changed light, made once even when two threads ask together. */
    private static LightChanges lightChangesOf(Cube cube) {
        synchronized (cube) {
            LightChanges changes = cube.lightChanges;
            if (changes == null) {
                changes = new LightChanges();
                cube.lightChanges = changes;
            }
            return changes;
        }
    }

    @Override
    public void setLightFor(EnumSkyBlock lightType, BlockPos pos, int light) {
        column.setLightFor(lightType, pos, light);
        if (lightTracked) {
            LightChanges changes = lightChanges;
            if (changes == null) {
                changes = lightChangesOf(this);
            }
            changes.mark(blockToLocal(pos.getY()) << 8 | blockToLocal(pos.getZ()) << 4 | blockToLocal(pos.getX()));
        }
        if (!lightTouched && world instanceof net.minecraft.world.WorldServer
                && ((net.minecraft.world.WorldServer) world).getPlayerChunkMap()
                        instanceof io.github.opencubicchunks.cubicchunks.core.server.PlayerCubeMap) {
            // Once a tick at most: the watcher decides whether the player needs this cube's light again.
            lightTouched = true;
            ((io.github.opencubicchunks.cubicchunks.core.server.PlayerCubeMap)
                    ((net.minecraft.world.WorldServer) world).getPlayerChunkMap()).lightWritten(this);
        }
    }

    @Override
    @Nullable
    public TileEntity getTileEntity(BlockPos pos, Chunk.EnumCreateEntityType createType) {
        return column.getTileEntity(pos, createType);
    }

    // have a copy of addTileEntity in Cube because sometimes some mods will access blocks from outside of
    // the cube being loaded while loading it's tile entity, causing a StackOverflowError when the cube set at
    // the start of loading TEs in column gets changed.
    @Override
    public void addTileEntity(TileEntity tileEntityIn) {
        this.addTileEntity(tileEntityIn.getPos(), tileEntityIn);
        if (this.isCubeLoaded) {
            this.world.addTileEntity(tileEntityIn);
        }
    }

    private void addTileEntity(BlockPos pos, TileEntity tileEntityIn) {
        if (tileEntityIn.getWorld() != this.world) { //Forge don't call unless it's changed, could screw up bad mods.
            tileEntityIn.setWorld(this.world);
        }
        tileEntityIn.setPos(pos);

        if (this.getBlockState(pos).getBlock().hasTileEntity(this.getBlockState(pos))) {
            if (this.tileEntityMap.containsKey(pos)) {
                this.tileEntityMap.get(pos).invalidate();
            }

            tileEntityIn.validate();
            this.tileEntityMap.put(pos, tileEntityIn);
        }
    }

    /**
     * @return biome or null if {@link #blockBiomeArray} is not generated by
     * cube generator
     */
    @Override
    public Biome getBiome(BlockPos pos) {
        if (this.blockBiomeArray == null)
            return this.getColumn().getBiome(pos, world.getBiomeProvider());
        int biomeX = Coords.blockToLocalBiome3d(pos.getX());
        int biomeY = Coords.blockToLocalBiome3d(pos.getY());
        int biomeZ = Coords.blockToLocalBiome3d(pos.getZ());
        int biomeId = this.blockBiomeArray[AddressTools.getBiomeAddress3d(biomeX, biomeY, biomeZ)] & 255;
        return Biome.getBiome(biomeId);
    }

    @Override
    public void setBiome(int localBiomeX, int localBiomeY, int localBiomeZ, Biome biome) {
        if (this.blockBiomeArray == null)
            this.blockBiomeArray = new byte[4 * 4 * 4];

        this.blockBiomeArray[AddressTools.getBiomeAddress3d(localBiomeX, localBiomeY, localBiomeZ)] = (byte) Biome.REGISTRY.getIDForObject(biome);
    }

    @Nullable
    public byte[] getBiomeArray() {
        return this.blockBiomeArray;
    }

    public void setBiomeArray(byte[] biomeArray) {
        if (this.blockBiomeArray == null)
            this.blockBiomeArray = biomeArray;
        if (this.blockBiomeArray.length != biomeArray.length) {
            CubicChunks.LOGGER.warn("Could not set level cube biomes, array length is {} instead of {}", Integer.valueOf(biomeArray.length),
                    Integer.valueOf(this.blockBiomeArray.length));
        } else {
            System.arraycopy(biomeArray, 0, this.blockBiomeArray, 0, this.blockBiomeArray.length);
        }
    }
    //=================================
    //=========Other methods===========
    //=================================

    @Override
    public boolean isEmpty() {
        return storage == null || this.storage.isEmpty();
    }

    @Override
    public BlockPos localAddressToBlockPos(int localAddress) {
        int x = localToBlock(this.coords.getX(), AddressTools.getLocalX(localAddress));
        int y = localToBlock(this.coords.getY(), AddressTools.getLocalY(localAddress));
        int z = localToBlock(this.coords.getZ(), AddressTools.getLocalZ(localAddress));
        return new BlockPos(x, y, z);
    }

    @SuppressWarnings("unchecked")
    public <T extends World & ICubicWorld> T getWorld() {
        return (T) this.world;
    }

    @SuppressWarnings({"unchecked", "deprecation", "RedundantSuppression"})
    @Override
    public <T extends Chunk & IColumn> T getColumn() {
        return (T) this.column;
    }

    @Override
    public int getX() {
        return this.coords.getX();
    }

    @Override
    public int getY() {
        return this.coords.getY();
    }

    @Override
    public int getZ() {
        return this.coords.getZ();
    }

    @Override
    public CubePos getCoords() {
        return this.coords;
    }

    @Override
    public boolean containsBlockPos(BlockPos blockPos) {
        return this.coords.getX() == blockToCube(blockPos.getX())
                && this.coords.getY() == blockToCube(blockPos.getY())
                && this.coords.getZ() == blockToCube(blockPos.getZ());
    }

    @Override
    @Nullable
    public ExtendedBlockStorage getStorage() {
        return this.storage;
    }

    @Nullable
    public ExtendedBlockStorage setStorage(@Nullable ExtendedBlockStorage ebs) {
        markDirty();
        this.storage = ebs;
        if (ebs != null) {
            ((ICubicWorldInternal) world).getLightingManager().onCreateCubeStorage(this, ebs);
        }
        return ebs;
    }

    // ==============================================
    //                 block words
    // ==============================================

    @Override
    public int getWord(BlockPos pos) {
        return getWord(WordArray.index(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15));
    }

    public int getWord(int index) {
        WordArray w = this.words;
        return w == null ? 0 : w.get(index);
    }

    @Override
    public void setWord(BlockPos pos, int word) {
        setWord(WordArray.index(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15), word);
    }

    /** Sets a word and nothing else; returns the word it replaced. Zero-cost again once every word is zero. */
    public int setWord(int index, int word) {
        WordArray w = this.words;
        if (w == null) {
            if (word == 0) {
                return 0;
            }
            w = this.words = new WordArray();
        }
        int old = w.set(index, word);
        if (w.allZero()) {
            this.words = null;
        }
        return old;
    }

    /** The words, or null when all are zero. Live: copy before handing them to another thread or a save. */
    @Nullable
    public WordArray getWords() {
        return this.words;
    }

    /** Replaces every word, as a save or a whole-cube packet holds them; null for all zero. */
    public void setWords(@Nullable WordArray words) {
        this.words = words == null || words.allZero() ? null : words;
        if (this.world != null && this.world.isRemote) {
            WordAsks.cubeReplaced(this.world, this.coords); // the server's words: no guess of the client's is left
        }
    }

    @Override
    public void forEachWord(Block block, BlockWordVisitor visitor) {
        WordArray w = this.words;
        if (w == null) {
            return;
        }
        Found found = new Found();
        ExtendedBlockStorage s = this.storage;
        w.forEachNonZero((index, word) -> {
            IBlockState state = stateAt(s, index);
            if (state.getBlock() == block) {
                found.add(index, state, word);
            }
        });
        for (int i = 0; i < found.size; i++) {
            visitor.visit(found.x(i), found.y(i), found.z(i), found.states[i], found.words[i]);
        }
    }

    /**
     * Tells each block that listens for words ({@link BlockWords#listen}) of its positions in this cube, reading the
     * words once for all of them. On the server only, as the cube loads and as it unloads.
     */
    void dispatchWords(boolean loaded) {
        WordArray w = this.words;
        if (w == null || this.world.isRemote || !BlockWords.hasListeners()) {
            return;
        }
        Map<Block, Found> byBlock = new IdentityHashMap<>();
        ExtendedBlockStorage s = this.storage;
        w.forEachNonZero((index, word) -> {
            IBlockState state = stateAt(s, index);
            Block block = state.getBlock();
            Found found = byBlock.get(block);
            if (found == null) {
                if (BlockWords.listenerFor(block) == null) {
                    return;
                }
                byBlock.put(block, found = new Found());
            }
            found.add(index, state, word);
        });
        for (Map.Entry<Block, Found> e : byBlock.entrySet()) {
            CubeWordsListener listener = BlockWords.listenerFor(e.getKey());
            try {
                if (loaded) {
                    listener.loaded(this, e.getValue());
                } else {
                    listener.unloading(this, e.getValue());
                }
            } catch (RuntimeException | LinkageError ex) {
                CubicChunks.LOGGER.error("The words listener of {} failed for cube {} as it {}", e.getKey().getRegistryName(),
                        getCoords(), loaded ? "loaded" : "unloaded", ex);
            }
        }
    }

    private static IBlockState stateAt(@Nullable ExtendedBlockStorage s, int index) {
        return s == null ? Blocks.AIR.getDefaultState() : s.get(index & 15, index >> 8, (index >> 4) & 15);
    }

    /** The positions of one block found in a read of the words, in the order read. */
    private final class Found implements FoundWords {
        int size;
        int[] indexes = new int[16];
        int[] words = new int[16];
        IBlockState[] states = new IBlockState[16];

        void add(int index, IBlockState state, int word) {
            if (size == indexes.length) {
                indexes = Arrays.copyOf(indexes, size * 2);
                words = Arrays.copyOf(words, size * 2);
                states = Arrays.copyOf(states, size * 2);
            }
            indexes[size] = index;
            words[size] = word;
            states[size++] = state;
        }

        private int at(int i) {
            if (i < 0 || i >= size) {
                throw new IndexOutOfBoundsException("Found " + size + " positions, asked for " + i);
            }
            return indexes[i];
        }

        @Override public int size() {
            return size;
        }

        @Override public int x(int i) {
            return at(i) & 15;
        }

        @Override public int y(int i) {
            return at(i) >> 8;
        }

        @Override public int z(int i) {
            return (at(i) >> 4) & 15;
        }

        @Override public BlockPos pos(int i) {
            CubePos c = getCoords();
            return new BlockPos(cubeToMinBlock(c.getX()) + x(i), cubeToMinBlock(c.getY()) + y(i), cubeToMinBlock(c.getZ()) + z(i));
        }

        @Override public IBlockState state(int i) {
            at(i);
            return states[i];
        }

        @Override public int word(int i) {
            at(i);
            return words[i];
        }
    }

    /**
     * The state at a position is about to be written and differ from the one there: its word goes back to zero, or
     * takes the word an atomic set gave with the state, and the word cleared is kept for {@link #removedWord} this
     * tick. Called by the column's {@code setBlockState} just before the storage write, on both sides.
     *
     * <p>On a client, a write that brings no word may be of a block whose word the server holds: the position is
     * noted, to be asked for ({@link WordAsks}).
     */
    public void onStateWrite(BlockPos pos) {
        int index = WordArray.index(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
        int next = 0;
        if (this.atomicIndex == index) {
            next = this.atomicWord;
            this.atomicIndex = -1;
            if (this.world != null && this.world.isRemote) {
                WordAsks.replaced(this.world, pos);
            }
        } else if (this.world != null && this.world.isRemote) {
            WordAsks.written(this.world, pos);
        }
        int old = setWord(index, next);
        if (this.world != null) {
            long tick = this.world.getTotalWorldTime();
            // Keep zero too once this tick has a record, so an earlier word cannot answer for a later change.
            if (old != 0 || this.removedTick == tick && this.removedCount > 0) {
                recordRemoved(index, old, tick);
            }
        }
    }

    /**
     * Gives a client cube a word that the client did not set by a block change of its own: the server's word for a
     * position, or the word from before a guess that the server sent no word for. The state stays, so the change is
     * sent on to the cube source as a block change, and the cube is copied and remeshed again. A block whose light or
     * opacity at the position differs for the two words is relit: the client may have relit the position for a word
     * of its own guess, which the server took back without its own light ever changing.
     *
     * @return whether the word changed
     */
    public boolean takeWord(BlockPos pos, int word) {
        if (getWord(pos) == word) {
            return false;
        }
        if (this.world == null) {
            setWord(pos, word);
            return true;
        }
        IBlockState state = getBlockState(pos);
        int light = state.getLightValue(this.world, pos);
        int opacity = state.getLightOpacity(this.world, pos);
        setWord(pos, word);
        this.world.notifyBlockUpdate(pos, state, state, 3);
        if (state.getLightValue(this.world, pos) != light || state.getLightOpacity(this.world, pos) != opacity) {
            this.world.checkLight(pos);
        }
        return true;
    }

    /** The next state written at this position takes this word, not zero; {@link #clearAtomicWord} ends the offer. */
    public void offerAtomicWord(BlockPos pos, int word) {
        this.atomicIndex = WordArray.index(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
        this.atomicWord = word;
    }

    public void clearAtomicWord() {
        this.atomicIndex = -1;
    }

    void recordRemoved(int index, int word, long tick) {
        if (this.removedTick != tick) {
            this.removedTick = tick;
            this.removedCount = 0;
        }
        if (this.removed == null) {
            this.removed = new int[8];
        } else if (this.removedCount * 2 == this.removed.length) {
            this.removed = java.util.Arrays.copyOf(this.removed, this.removed.length * 2);
        }
        this.removed[this.removedCount * 2] = index;
        this.removed[this.removedCount * 2 + 1] = word;
        this.removedCount++;
    }

    /** The word the latest state change at this position cleared during world tick {@code tick}, or 0. */
    public int removedWord(BlockPos pos, long tick) {
        if (this.removedTick != tick || this.removed == null) {
            return 0;
        }
        int index = WordArray.index(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15);
        for (int r = this.removedCount - 1; r >= 0; r--) {
            if (this.removed[r * 2] == index) {
                return this.removed[r * 2 + 1];
            }
        }
        return 0;
    }

    public void setStorageFromSave(@Nullable ExtendedBlockStorage ebs) {
        this.storage = ebs;
    }

    private void newStorage() {
        storage = new CubeSection(cubeToMinBlock(getY()), world.provider.hasSkyLight());
    }

    @Override
    public Map<BlockPos, TileEntity> getTileEntityMap() {
        return this.tileEntityMap;
    }

    @Override
    public ClassInheritanceMultiMap<Entity> getEntitySet() {
        return this.entities.getEntitySet();
    }

    @Override
    public void addEntity(Entity entity) {
        this.entities.addEntity(entity);
    }

    @Override
    public boolean removeEntity(Entity entity) {
        return this.entities.remove(entity);
    }

    public EntityContainer getEntityContainer() {
        return this.entities;
    }

    /**
     * Returns true if the cube still needs to be ticked this tick.
     *
     * @param totalTime world time
     * @return true if cube still needs to be ticked at this world time
     */
    public boolean checkAndUpdateTick(long totalTime) {
        boolean ret = totalTime != this.lastTicked;
        this.lastTicked = totalTime;
        return ret;
    }

    /**
     * A player is near enough for this cube to run at this world time; called once a tick for each such cube.
     *
     * @return true if the cube did not run a tick ago, so it starts running now
     */
    public boolean markSimulated(long totalTime) {
        boolean wasRunning = isRunning(totalTime);
        this.simulatedAt = totalTime;
        return !wasRunning;
    }

    /**
     * Whether this cube runs at this world time: a player was near enough this tick or the last, a ticket that runs
     * holds it, or it settles after its population. The last tick counts because the world marks its cubes after it
     * runs its scheduled ticks. Settling is part of making the cube, so its springs, falling blocks and fluids finish
     * then, as they would have in a cube nobody stood near, instead of waiting for a player to arrive.
     */
    public boolean isRunning(long totalTime) {
        return simulatedAt >= totalTime - 1 || settlingUntil >= totalTime || tickets.shouldTick();
    }

    /**
     * Finish the cube loading process
     */
    public void onLoad() {
        if (isCubeLoaded) {
            CubicChunks.LOGGER.error("Attempting to load already loaded cube at " + this.getCoords());
            return;
        }
        // tell the world about tile entities
        this.world.addTileEntities(this.tileEntityMap.values());
        this.world.loadEntities(this.entities.getEntities());
        this.isCubeLoaded = true;
        if (!isSurfaceTracked) {
            ((IColumnInternal) getColumn()).addToStagingHeightmap(this);
        } else {
            // Before onCubeLoad, unlike the untracked path, whose tracking comes later: both only schedule the
            // height-change relight (tryScheduleOnLoadHeightChangeRelight), and onCubeLoad adds the boundary checks,
            // so the order changes no light.
            healSurfaceIfApart();
        }
        ((ICubicWorldInternal) world).getLightingManager().onCubeLoad(this);
        dispatchWords(true);
        EVENT_BUS.post(new CubeEvent.Load(this));
    }

    /** A concrete sky-lit cube whose implicit air lies above every staged column top. */
    public static boolean isStorageLessAboveSurface(ICube cube) {
        if (cube.getClass() != Cube.class) return false;
        Cube value = (Cube) cube;
        if (value.storage != null || !value.world.provider.hasSkyLight()) return false;
        int minimumY = value.coords.getMinBlockY();
        IColumnInternal column = (IColumnInternal) value.column;
        for (int x = 0; x < SIZE; x++) for (int z = 0; z < SIZE; z++)
            if (column.getTopYWithStaging(x, z) >= minimumY) return false;
        return true;
    }

    public void trackSurface() {
        if (isStorageLessAboveSurface(this)) { column.setModified(true); finishTrackingSurface(); }
        else trackSurfaceFromBlocks();
    }

    /**
     * {@code -Dcubature.checkSurfaceRuns=true}: every cube's surface is also tracked a block at a time into a copy of
     * the column's height map taken before, and the two maps are compared; partings are logged, with the cubes seen
     * every 4,096 cubes.
     */
    private static final boolean CHECK_SURFACE_RUNS = Boolean.getBoolean("cubature.checkSurfaceRuns");
    private static long surfaceChecked;
    private static long surfaceParted;

    @SuppressWarnings("deprecation")
    private void trackSurfaceFromBlocks() {
        IHeightMap opindex = ((IColumn) column).getOpacityIndex();
        int miny = getCoords().getMinBlockY();
        column.setModified(true); //TODO: maybe ServerHeightMap needs its own isModified?
        if (!(opindex instanceof ServerHeightMap)) {
            for (int x = 0; x < Cube.SIZE; x++) {
                for (int z = 0; z < Cube.SIZE; z++) {
                    for (int y = Cube.SIZE - 1; y >= 0; y--) {
                        opindex.onOpacityChange(x, miny + y, z, this.getBlockState(x, y, z).getLightOpacity());
                    }
                }
            }
            finishTrackingSurface();
            return;
        }
        ServerHeightMap heights = (ServerHeightMap) opindex;
        ServerHeightMap before = CHECK_SURFACE_RUNS ? heights.copy() : null;
        // A block column's 16 opacities as bits, asking a state its opacity once for each run of that state.
        IBlockState last = null;
        boolean lastOpaque = false;
        for (int x = 0; x < Cube.SIZE; x++) {
            for (int z = 0; z < Cube.SIZE; z++) {
                int opaque = 0;
                for (int y = Cube.SIZE - 1; y >= 0; y--) {
                    IBlockState state = this.getBlockState(x, y, z);
                    if (state != last) {
                        last = state;
                        lastOpaque = state.getLightOpacity() != 0;
                    }
                    if (lastOpaque) {
                        opaque |= 1 << y;
                    }
                }
                heights.onOpacityRun(x, miny, z, opaque);
            }
        }
        if (before != null) {
            checkSurfaceRuns(before, heights, miny);
        }
        finishTrackingSurface();
    }

    /** Tracks the cube's surface a block at a time into the copy taken before, and sets it beside the map by runs. */
    @SuppressWarnings("deprecation")
    private void checkSurfaceRuns(ServerHeightMap before, ServerHeightMap byRuns, int miny) {
        for (int x = 0; x < Cube.SIZE; x++) {
            for (int z = 0; z < Cube.SIZE; z++) {
                for (int y = Cube.SIZE - 1; y >= 0; y--) {
                    before.onOpacityChange(x, miny + y, z, this.getBlockState(x, y, z).getLightOpacity());
                }
            }
        }
        if (!java.util.Arrays.equals(before.getData(), byRuns.getData())) {
            surfaceParted++;
            CubicChunks.LOGGER.error("Surface runs check: cube {} tracked by runs parted from the cube tracked a block at a time",
                    getCoords());
        }
        if (++surfaceChecked % 4096 == 0) {
            CubicChunks.LOGGER.info("Surface runs check: {} cubes, {} where the two parted", surfaceChecked, surfaceParted);
        }
    }

    private void finishTrackingSurface() {
        markOpacityChanged();
        isSurfaceTracked = true;
        ((IColumnInternal) getColumn()).removeFromStagingHeightmap(this);
        ((ICubicWorldInternal) world).getLightingManager().onTrackCubeSurface(this);
    }

    /**
     * Mark this cube as no longer part of this world
     */
    public void onUnload() {
        ((ICubicWorldInternal) this.world).getLightingManager().onCubeUnload(this);
        if (this.world.isRemote) {
            WordAsks.cubeReplaced(this.world, this.coords); // a guess at a word here goes with the cube
        }

        if (!isCubeLoaded) {
            CubicChunks.LOGGER.error("Attempting to unload already unloaded cube at " + this.getCoords());
            return;
        }
        //first mark as unloaded so that entity list and tile entity map isn't modified while iterating
        //and it also preserves all entities/time entities so they can be saved
        this.isCubeLoaded = false;

        // tell the world to forget about entities
        this.world.unloadEntities(this.entities.getEntities());

        for (Entity entity : this.entities.getEntities()) {
            //CHECKED: 1.10.2-12.18.1.2092
            entity.addedToChunk = false; // World tries to remove entities from Cubes
            // if (addedToCube || Column is loaded)
            // so we need to set addedToChunk to false as a hack!
            // else World would reload this Cube!
        }

        // tell the world to forget about tile entities
        for (TileEntity blockEntity : this.tileEntityMap.values()) {
            this.world.markTileEntityForRemoval(blockEntity);
        }
        ((IColumnInternal) getColumn()).removeFromStagingHeightmap(this);
        dispatchWords(false);
        EVENT_BUS.post(new CubeEvent.Unload(this));
    }

    @Override
    public boolean needsSaving() {
        if (regeneratesUnchanged()) return false;
        return this.entities.needsSaving(true, this.world.getTotalWorldTime(), this.isModified) || cubeLightData.needsSaving(this);
    }

    /**
     * Whether this cube is written when it is unloaded or the server stops. The game writes every chunk it unloads,
     * marked or not, and block entities are written to lean on that: one that counts progress, or fills a tank,
     * between two marks is saved because its chunk is. A cube that holds a block entity is therefore written when it
     * leaves memory even if nothing marked it.
     */
    public boolean needsSavingBeforeItIsDropped() {
        return needsSaving() || !this.tileEntityMap.isEmpty();
    }

    /** Whether this cube itself changed since it was last saved: its blocks, its light or its own state. */
    public boolean changedSinceSave() {
        return this.isModified || this.cubeLightData.needsSaving(this);
    }

    /** Whether this cube has entities it has not saved this tick, which may have moved since. */
    public boolean entitiesNeedSaving() {
        return this.entities.needsSaving(true, this.world.getTotalWorldTime(), false);
    }

    /**
     * Mark this cube as made by its generator this session. While it is never saved and holds
     * nothing generation would not give it again, it is not saved if the generator reports it
     * {@link ICubeClassification#regenerable}; the question is asked when saving is considered, by
     * which time the neighbouring data a classification needs is usually held.
     */
    public void markGenerated(@Nullable ICubeClassification generator) {
        this.generatedBy = generator;
    }

    /**
     * Whether this cube may go unsaved: made by its generator this session, never saved since,
     * holding nothing the generator would not make again, and reported regenerable. Once saved, it
     * saves like any other cube, so its stored copy never goes stale.
     */
    private boolean regeneratesUnchanged() {
        if (this.generatedBy == null || !holdsOnlyGeneratedNothing()) return false;
        if (!this.regenerable) this.regenerable = this.generatedBy.regenerable(this.coords.getX(), this.coords.getY(), this.coords.getZ());
        return this.regenerable;
    }

    private boolean holdsOnlyGeneratedNothing() {
        return this.storage == null
                && this.blockBiomeArray == null
                && this.entities.size() == 0
                && this.tileEntityMap.isEmpty()
                && this.capabilities == null
                && this.cubeLightData instanceof LightingManager.CubeLightData light
                && light.neighborLightChecksSky == 0
                && light.neighborLightChecksBlock == 0;
    }

    /**
     * Mark this cube as saved to disk
     */
    public void markSaved() {
        long now = this.world.getTotalWorldTime();
        this.entities.markSaved(now);
        this.isModified = false;
        this.savedAt = now;
        this.dirtySince = SaveSettling.NEVER;
        this.generatedBy = null;
        this.cubeLightData.markSaved(this);
        this.unsavedOpacityChange = false;
    }

    /** Whether saving this cube must save its column with it; see {@link #markOpacityChanged}. */
    public boolean hasUnsavedOpacityChange() {
        return this.unsavedOpacityChange;
    }

    /**
     * A block of this tracked cube changed between opaque and not opaque, so the column's height map changed with it:
     * until the cube is saved again, it is saved together with its column. Server thread.
     */
    public void markOpacityChanged() {
        if (this.unsavedOpacityChange) return;
        this.unsavedOpacityChange = true;
        long record;
        do {
            record = java.util.concurrent.ThreadLocalRandom.current().nextLong();
        } while (record == 0);
        this.surfaceRecord = record;
        ((IColumnInternal) this.column).setSurfaceRecord(this.coords.getY(), record);
    }

    /** Design F: see {@link #surfaceRecord}. */
    public long getSurfaceRecord() {
        return this.surfaceRecord;
    }

    /** Intended only for deserialization. */
    public void setSurfaceRecord(long record) {
        this.surfaceRecord = record;
    }

    /** Cubes tracked again on load because their column's height map did not hold their blocks (Design F). */
    public static long surfaceHeals() {
        return surfaceHeals;
    }

    /** Nanoseconds the heals took on the server thread (tracking and marking), not the relight they schedule. */
    public static long surfaceHealNanos() {
        return surfaceHealNanos;
    }

    /**
     * Design F, as a tracked cube loads: one saved with no surface record (by a build before records, or a format
     * 1.0 world), or with another than its column holds, was saved apart from its column. Its blocks are tracked into
     * the column again, the light follows the heights it changed, and the cube is saved again, with its column.
     */
    private void healSurfaceIfApart() {
        if (this.world.isRemote || this.surfaceRecord != 0
                && this.surfaceRecord == ((IColumnInternal) this.column).getSurfaceRecord(this.coords.getY())) {
            return;
        }
        long start = System.nanoTime();
        long heals = ++surfaceHeals;
        this.unsavedOpacityChange = false; // a new record, which the column takes
        trackSurfaceFromBlocks();
        markDirty();
        surfaceHealNanos += System.nanoTime() - start;
        if (heals == 1 || heals % 4096 == 0) {
            CubicChunks.LOGGER.info("Cubature tracked {} cubes again as they loaded, as their column's height map did not "
                    + "record them (a save from before save units, or a cube and column saved apart), {} microseconds each on "
                    + "average; last {}", heals, surfaceHealNanos / heals / 1000, this.coords);
        }
    }

    /**
     * Whether this cube holds nothing generating it again would not give back, and need not be saved: no blocks, so
     * nothing of it is in its column's height map either.
     */
    public boolean regeneratesAsItIs() {
        return regeneratesUnchanged();
    }

    /**
     * Mark this cube as one, who need to be saved to disk
     */
    public void markDirty() {
        this.isModified = true;
        long now = this.world.getTotalWorldTime();
        this.changedAt = now;
        if (this.dirtySince == SaveSettling.NEVER) this.dirtySince = now;
    }

    /**
     * Whether the background save of deliveryMode SETTLE writes this cube now, if it needs saving: see
     * {@link SaveSettling#settled}.
     */
    public boolean settledForSaving(long now, int quietTicks, int maxDelayTicks) {
        return SaveSettling.settled(now, changedSinceSave(), this.changedAt, this.dirtySince, this.savedAt, quietTicks, maxDelayTicks);
    }

    // ==============================================
    //                 change bus
    // ==============================================

    /**
     * A block of this cube changed through {@code setBlockState}: the feed of the change bus. Called once for each
     * block that really changes, beside {@link #markDirty()}, on the server and on the client.
     */
    public void onBlockWritten(BlockPos pos) {
        // The game makes its own section when a block is first set in a cube that had none, and writes the block
        // through its own reference to it. That write is done by now, so the cube takes the section over here.
        ExtendedBlockStorage written = this.storage;
        if (written != null && !(written instanceof CubeSection)) {
            this.storage = CubeSection.adopt(written);
        }
        if (this.world.isRemote) {
            return;
        }
        journal(1L << CubeChange.subBlockIndex(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15), ChangeScope.current());
    }

    @Override
    public void markEdited(long mask, ResourceLocation cause) {
        if (this.world.isRemote) {
            return;
        }
        journal(mask == 0 ? -1L : mask, cause);
    }

    private void journal(long bits, ResourceLocation cause) {
        if (!ChangeJournal.admits(cause, CubicChunksConfig.changeCountNaturalTicks, this.isFullyPopulated,
                this.settlingUntil, this.world.getTotalWorldTime())) {
            // A write while the cube settles is part of its baseline, taken when settling ends.
            return;
        }
        PendingChange pending = this.pendingChange;
        if (pending == null) {
            pending = this.pendingChange = new PendingChange(this.coords, this::commitChange);
        }
        ((ICubicWorldInternal.Server) this.world).getChangeJournal().record(pending, bits, cause);
    }

    private void commitChange(long version, ResourceLocation[] causes) {
        this.editVersion = version;
        this.editCauses = causes;
        markDirty();
    }

    /**
     * Starts the settling window: for {@code changeSettlingTicks} from now, writes to this cube are taken for its
     * population settling (springs, falling sand, mod fluids) and not journaled. Called when the cube is populated,
     * when its own population has placed the springs and sand that go on writing, and again when it is first fully
     * populated, when its neighbors' population has done the same.
     */
    public void beginSettling() {
        if (this.world.isRemote) {
            return;
        }
        this.settlingUntil = this.world.getTotalWorldTime() + CubicChunksConfig.changeSettlingTicks;
        if (this.world instanceof ICubicWorldInternal.Server) { // always, but for test fixture worlds
            ((ICubicWorldInternal.Server) this.world).getSettlingQueue().add(this, this.settlingUntil);
        }
    }

    /**
     * The end of a settling window this cube was queued for: takes its baseline if the window has really ended, the
     * cube is fully populated and still loaded, and it has none yet. A cube whose surface is not tracked yet is asked
     * again later. Server thread.
     */
    public void onSettlingDeadline(long now) {
        if (this.baseline != null || !this.isCubeLoaded || !this.isFullyPopulated || this.settlingUntil > now) {
            return;
        }
        if (!this.isSurfaceTracked) {
            ((ICubicWorldInternal.Server) this.world).getSettlingQueue().add(this, now + 20);
            return;
        }
        CubeBaselines.capture(this);
    }

    /** The baseline, or null when the cube has none. Do not modify. */
    @Nullable
    public int[] getBaseline() {
        return this.baseline;
    }

    /** Sets the baseline when settling ends; the cube is saved with it. */
    public void setBaseline(int[] baseline) {
        if (baseline.length != SurfaceReduction.COLUMNS) {
            throw new IllegalArgumentException("A baseline has " + SurfaceReduction.COLUMNS + " columns, not " + baseline.length);
        }
        this.baseline = baseline;
        markDirty();
    }

    /** Sets the baseline as loaded from disk, without marking the cube for saving. */
    public void loadBaseline(int[] baseline) {
        this.baseline = baseline;
    }

    @Override
    public long getEditVersion() {
        return this.editVersion;
    }

    /** The causes of this cube's latest change, empty when it has none. */
    public ResourceLocation[] getEditCauses() {
        return this.editCauses;
    }

    /** Sets the latest change as saved. For loading only. */
    public void setEditState(long version, ResourceLocation[] causes) {
        this.editVersion = version;
        this.editCauses = causes;
    }

    /**
     * Retrieve a list of tickets currently holding this cube loaded
     *
     * @return the list of tickets
     */
    public TicketList getTickets() {
        return tickets;
    }

    public void markForRenderUpdate() {
        this.world.markBlockRangeForRenderUpdate(
                cubeToMinBlock(this.coords.getX()), cubeToMinBlock(this.coords.getY()), cubeToMinBlock(this.coords.getZ()),
                cubeToMaxBlock(this.coords.getX()), cubeToMaxBlock(this.coords.getY()), cubeToMaxBlock(this.coords.getZ())
        );
    }

    public ICubeLightTrackingInfo getCubeLightData() {
        return this.cubeLightData;
    }

    /**
     * Mark this cube as a client side cube. Less work is done in this case, as we expect to receive updates from the
     * server
     */
    public void setClientCube() {
        this.isPopulated = true;
        this.isFullyPopulated = true;
        this.isInitialLightingDone = true;
        this.isSurfaceTracked = true;
    }

    @Override
    public boolean isPopulated() {
        return isPopulated;
    }

    /**
     * Mark this cube as populated. This means that this cube was passed as argument to
     * {@link ICubeGenerator#populate(ICube)}. Check there for more information regarding
     * population.
     *
     * @param populated whether this cube was populated
     */
    public void setPopulated(boolean populated) {
        this.isPopulated = populated;
        markDirty();
    }

    @Override
    public boolean isFullyPopulated() {
        return this.isFullyPopulated;
    }

    /**
     * Mark this cube as fully populated. This means that any cube potentially writing to this cube was passed as an
     * argument to {@link ICubeGenerator#populate(ICube)}. Check there for more
     * information regarding population
     *
     * @param populated whether this cube was fully populated
     */
    public void setFullyPopulated(boolean populated) {
        this.isFullyPopulated = populated;
        markDirty();
    }

    /**
     * Sets internal isSurfaceTracked value. Intended to be used only for deserialization.
     *
     * @param value true if surface is already tracked
     */
    public void setSurfaceTracked(boolean value) {
        this.isSurfaceTracked = value;
    }

    @Override
    public boolean isSurfaceTracked() {
        return this.isSurfaceTracked;
    }

    @Override
    public boolean isInitialLightingDone() {
        return isInitialLightingDone;
    }

    /**
     * Notify this cube that it's initial diffuse skylight has been calculated
     *
     * @param initialLightingDone true if initial lighting is done
     */
    public void setInitialLightingDone(boolean initialLightingDone) {
        this.isInitialLightingDone = initialLightingDone;
        markDirty();
    }

    public void setCubeLoaded() {
        this.isCubeLoaded = true;
    }

    @Override
    public boolean isCubeLoaded() {
        return this.isCubeLoaded;
    }

    @Override
    public boolean hasLightUpdates() {
        return ((ICubicWorldInternal) world).getLightingManager().hasPendingLightUpdates(this);
    }


    @Override
    @Nullable
    public CapabilityDispatcher getCapabilities() {
        return this.capabilities;
    }

    @Override
    public EnumSet<ForcedLoadReason> getForceLoadStatus() {
        EnumSet<ForcedLoadReason> forcedLoadReasons = EnumSet.noneOf(ForcedLoadReason.class);
        if (this.tickets.canUnload()) {
            return forcedLoadReasons;
        }
        if (this.tickets.anyMatch(t -> t instanceof SpawnCubes)) {
            forcedLoadReasons.add(ForcedLoadReason.SPAWN_AREA);
        }
        if (this.tickets.anyMatch(t -> t instanceof CubeWatcher)) {
            forcedLoadReasons.add(ForcedLoadReason.PLAYER);
        }
        if (this.tickets.anyMatch(t -> t instanceof ICubicTicketInternal)) {
            forcedLoadReasons.add(ForcedLoadReason.MOD_TICKET);
        }
        if (this.tickets.anyMatch(t ->
                !(t instanceof SpawnCubes) && !(t instanceof CubeWatcher) && !(t instanceof ICubicTicketInternal))) {
            forcedLoadReasons.add(ForcedLoadReason.OTHER);
        }
        return forcedLoadReasons;
    }

    @Override
    public boolean hasCapability(Capability<?> capability, @Nullable EnumFacing facing) {
        return this.capabilities != null && this.capabilities.hasCapability(capability, facing);
    }

    @Override
    @Nullable
    public <T> T getCapability(Capability<T> capability, @Nullable EnumFacing facing) {
        return this.capabilities == null ? null : this.capabilities.getCapability(capability, facing);
    }

    public interface ICubeLightTrackingInfo {
        boolean needsSaving(ICube cube);
        void markSaved(ICube cube);
    }
}
