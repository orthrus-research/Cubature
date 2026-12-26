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
package io.github.opencubicchunks.cubicchunks.core;

import com.google.common.collect.BoundType;
import com.google.common.collect.Range;
import com.google.common.collect.TreeRangeSet;
import io.github.opencubicchunks.cubicchunks.api.worldgen.VanillaCompatibilityGeneratorProviderBase;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.client.resources.I18n;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.text.TextComponentTranslation;
import net.minecraftforge.common.config.Config;
import net.minecraftforge.common.config.ConfigManager;
import net.minecraftforge.fml.client.event.ConfigChangedEvent;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLServerStartingEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.server.command.CommandTreeBase;
import net.minecraftforge.server.permission.DefaultPermissionLevel;
import net.minecraftforge.server.permission.PermissionAPI;

import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
@Mod.EventBusSubscriber(modid = CubicChunks.MODID)
@Config(modid = CubicChunks.MODID, category = "general")
public class CubicChunksConfig {

    @Config.RangeInt(min = 0, max = 72000)
    @Config.Comment("Server: ticks after a cube is populated, and again after it is first fully populated, during which "
            + "its block changes are taken for population settling (springs, falling sand, mod fluids) and not journaled "
            + "on the change bus as edits.")
    public static int changeSettlingTicks = 200;

    @Config.Comment("Server: journal block changes from random ticks, ice and snow (grass spread, leaf decay, crop growth, "
            + "snow layers) on the change bus with the cause cubicchunks:natural. Off, they make no journal entries.")
    public static boolean changeCountNaturalTicks = false;

    @Config.Comment("Server: answer clients' far-view requests with the index of edited far tiles and their patches, so a "
            + "client's distant terrain shows what players built (docs/CHANGE-BUS.md, milestone 3). Off, clients show "
            + "generation from afar.")
    public static boolean farView = true;

    @Config.RangeInt(min = 0, max = 1 << 24)
    @Config.Comment("Server: how far from a player, in blocks, the far view answers: the half-width of the square its index "
            + "answers cover and of the tiles whose patches it sends.")
    public static int farViewRadius = 32768;

    @Config.RangeInt(min = 1, max = 4096)
    @Config.Comment("Maximum cube+column coordinates processed per periodic autosave tick, per dimension. Explicit saves remain complete.")
    public static int autosaveSnapshotsPerTick = 32;

    @Config.RangeInt(min = 1, max = 50)
    @Config.Comment("Soft owner-thread autosave budget in milliseconds. A single snapshot can exceed this budget.")
    public static int autosaveTimeMillis = 2;

    @Config.RangeInt(min = 1)
    @Config.Comment("Pause routine autosave snapshots at this pending cube+column count. Explicit saves and unloads retain their data.")
    public static int autosavePendingThreshold = 1024;

    @Config.RangeInt(min = -1, max = 256)
    @Config.RequiresWorldRestart
    @Config.Comment("Server: the worker threads all of Cubature's pools are sized from, shared by every dimension. -1: the "
            + "processors less the server thread, the collector's concurrent threads and, in single player, the "
            + "client's threads, at least 1.")
    public static int serverWorkerThreads = -1;

    @Config.RangeInt(min = -1, max = 32)
    @Config.RequiresWorldRestart
    @Config.Comment("Worker threads that generate cubes and prepare columns off the server thread, for generators that declare "
            + "supportsConcurrentCubeGeneration (pure and thread-safe), shared by every dimension. -1: half of "
            + "serverWorkerThreads, at least 1; 0: off.")
    public static int concurrentGenerationThreads = -1;

    @Config.RangeInt(min = -1, max = 32)
    @Config.RequiresWorldRestart
    @Config.Comment("Target threads of the build pool every dimension shares, which a generator may use for its own "
            + "parallel work (ICubeGenerator.useBuildPool; Riven builds regional plans on it) instead of the JVM's common "
            + "pool. A thread blocked on a join is replaced up to twice this count; past that, blocked work waits. "
            + "-1: a quarter of serverWorkerThreads, at least 1; 0: no pool, so that work runs on the calling thread.")
    public static int generatorBuildThreads = -1;

    @Config.Comment("Server: send a joining client the world seed with the rest of what it needs to build the "
            + "generator's terrain preview itself, so the server does no preview work for it. Off: the seed stays on "
            + "the server, clients are told only that it is withheld, and they build no preview.")
    public static boolean sendSeedForClientPreview = true;

    @Config.RangeInt(min = -1, max = 16)
    @Config.RequiresMcRestart
    @Config.Comment("Client: threads of the pool on which renderers sample the terrain preview, in place of threads "
            + "of their own. They run below normal priority and exist only while a world's preview is attached. "
            + "-1: a quarter of the processors, 1 to 4.")
    public static int clientPreviewThreads = -1;

    @Config.RangeInt(min = -1, max = 16)
    @Config.RequiresMcRestart
    @Config.Comment("Client: threads of the pool on which renderers build from cube snapshots, such as meshes, in "
            + "place of threads of their own. They share one budget with the preview pool, set by the same governor, "
            + "run below normal priority and exist only while a world is attached. -1: a quarter of the processors, "
            + "1 to 4.")
    public static int clientBuildThreads = -1;

    @Config.RangeInt(min = 0, max = 72000)
    @Config.Comment("Client: ticks a cube's copy for snapshots is kept after a snapshot last asked for it. A copy is "
            + "shared by the snapshots of a neighborhood while the cube is unchanged, and takes about 20 KiB for a cube "
            + "with blocks; after this many ticks unasked it is let go, and copied again when next needed. 0 keeps every "
            + "copy until its cube changes or leaves.")
    public static int clientKeptCopyTicks = 200;

    @Config.Comment("Server: when the light of a cube a player already has changes and no block changed with it, send "
            + "the cube's light again, at most once every 10 ticks a cube, so the client's light follows the server's. "
            + "Off, the client keeps the light it was first sent until a block of the cube changes.")
    public static boolean deliverLightChanges = true;

    @Config.Comment("Server: with deliverLightChanges, send only the light of the blocks that changed (3 bytes a "
            + "block) instead of the cube's whole light (4,109 bytes) when that is smaller. About a fifth of the bytes, "
            + "but the whole light also corrects sky light the client darkened on its own, so off by default.")
    public static boolean deliverOnlyChangedLight = false;

    @Config.RangeInt(min = 5, max = 200)
    @Config.RequiresMcRestart
    @Config.Comment("Client: the frame time, in milliseconds, that the client preview pool keeps to. While its jobs "
            + "run and more than one frame in twenty is longer than this, or the integrated server's ticks run "
            + "long, it halves how many jobs run at once, never below one; it adds one back at a time while frames "
            + "stay under four fifths of it. 25 keeps 40 frames a second.")
    public static int clientPreviewFrameBudgetMs = 25;

    @Config.RangeInt(min = 0, max = 65536)
    @Config.Comment("Blocks around each player within which a generator's regional plans (ICubeGenerator.prepareRegion) "
            + "are prepared ahead of demand on the build pool, nearest by time to reach first. Regions within the native "
            + "view run up to the pool's size; those beyond yield to CPU contention. 0: no regional preparation.")
    public static int regionalPreparationReachBlocks = 8192;

    @Config.RangeInt(min = 16, max = 65536)
    @Config.RequiresWorldRestart
    @Config.Comment("Maximum cubes, and separately columns, in flight or finished but not yet installed.")
    public static int concurrentGenerationQueue = 1024;

    @Config.RangeInt(min = 1, max = 50)
    @Config.Comment("Server-thread milliseconds per tick for installing generated columns and cubes while concurrent "
            + "generation is active; maxCubeGenerationTimeMillis applies otherwise.")
    public static int concurrentGenerationTickMillis = 20;

    @Config.RequiresWorldRestart
    @Config.Comment("Cube delivery mode, read when the server starts and shared by all its dimensions. MAINTENANCE (the "
            + "default): incremental unload inspection every tick, paced to finish within chunkGCInterval, and autosave "
            + "discovery spread over ticks. SAVE: also "
            + "continuous autosave discovery, so explicit flushes find a small backlog. PREFETCH: also prepares "
            + "cubes ahead of moving players. SETTLE: also saves a changed cube in the background once it has settled "
            + "(settleSaveQuietTicks, settleSaveMaxDelayTicks), rather than as soon as autosave finds it, so a cube "
            + "that keeps changing, or holds entities, is saved once a while rather than on every pass. A cube that "
            + "changes shortly before it unloads is still saved as it unloads. BASELINE, which swept every loaded "
            + "cube in one tick, is retired and read as MAINTENANCE.")
    public static DeliveryMode deliveryMode = DeliveryMode.MAINTENANCE;

    @Config.RangeInt(min = 0, max = 72000)
    @Config.Comment("deliveryMode SETTLE: ticks a changed cube must go without a change (its blocks, light or own "
            + "state) before the background save writes it. A cube with only entities to save waits "
            + "settleSaveMaxDelayTicks since its last save instead. Unrelated to changeSettlingTicks.")
    public static int settleSaveQuietTicks = 40;

    @Config.RangeInt(min = 1, max = 72000)
    @Config.Comment("deliveryMode SETTLE: a cube that keeps changing is still saved once this many ticks have passed "
            + "since its first change after its last save, and a cube with entities once this many have passed since "
            + "its last save. The periodic save and unloading save as in every mode, so this never widens what a crash "
            + "can lose beyond the periodic save's.")
    public static int settleSaveMaxDelayTicks = 600;

    @Config.RangeInt(min = 64, max = 65536)
    @Config.RequiresWorldRestart
    @Config.Comment("cubature:regions storage: one storage round takes whole regions until it holds this many cubes, and "
            + "as many columns, and commits every region file it touches once, with their durability forces run "
            + "together. A gather window's saves are one round; a flush writes rounds of this size.")
    public static int storageRoundEntries = 4096;

    @Config.RangeInt(min = 1, max = 1024)
    @Config.RequiresWorldRestart
    @Config.Comment("cubature:regions storage: the most serialized NBT, in MiB, one storage round holds. A round stops "
            + "taking entries at this size and leaves the rest for the next round, so a round's memory stays bounded "
            + "when cubes are large. At typical cube sizes a full round of storageRoundEntries cubes stays under it.")
    public static int storageRoundMegabytes = 32;

    @Config.RangeInt(min = 0, max = 5000)
    @Config.RequiresWorldRestart
    @Config.Comment("Milliseconds the storage writer gathers saved columns and cubes before a round writes them, so "
            + "each batch's two durability forces per region cover more entries; saves made during a round wait for "
            + "the next. 0 writes at once. Explicit flushes and shutdown never wait. Keep a window's saves well under "
            + "autosavePendingThreshold. Up to this many milliseconds of saves, plus the round being written, are held "
            + "only in memory: a clean shutdown writes them, but a crash or killed process loses them.")
    public static int storageGatherMillis = 250;

    @Config.RequiresWorldRestart
    @Config.Comment("cubature:regions storage: the codec new records are written with, ZSTD (the default) or DEFLATE, in "
            + "any case; any other value is read as ZSTD, with a warning in the log. ZSTD writes codec 2: zstd frames "
            + "against the shipped dictionaries from OrthLib's pure-Java encoder, each decoded and compared before it is "
            + "committed. A small record stays codec 1 when that takes less space, and a record whose frame would not "
            + "be smaller is written as codec 1 or stored; both are counted and logged when the storage closes. A frame "
            + "that fails its check, or an encoder error, is a fallback: the record is written as codec 1 or stored, "
            + "and the first fallback is logged as a warning. DEFLATE writes codec 1, deflate against the same "
            + "dictionaries. Either way every record already saved stays readable, and a record changes codec only "
            + "when it is next saved.")
    public static String storageCodec = StorageCodec.ZSTD.name();

    @Config.RangeInt(min = 0, max = 1000000)
    @Config.Comment("Chunk garbage collector update interval. Lower value will increase CPU usage, but can reduce memory usage.")
    @Config.LangKey("cubicchunks.config.chunk_gc_interval")
    public static int chunkGCInterval = 20 * 10;

    @Config.RangeInt(min = 1, max = 65536)
    @Config.Comment("Maximum entries inspected per autosave discovery tick.")
    public static int maintenanceInspectionsPerTick = 256;

    @Config.RangeInt(min = 1, max = 4096)
    @Config.Comment("Maximum successful routine cube/column unloads per tick under incremental maintenance "
            + "(deliveryMode MAINTENANCE and later). The time budget paces unloading; this only bounds a tick.")
    public static int maintenanceUnloadsPerTick = 4096;

    @Config.RangeInt(min = 1, max = 50)
    @Config.Comment("Soft incremental GC budget in milliseconds. A tick goes past it, up to four times it, while the "
            + "GC pass is behind the pace that ends it within chunkGCInterval; one unload may exceed either.")
    public static int maintenanceTimeMillis = 1;

    @Config.Comment("Eliminates a few data copies in compatibility generator. May break some mods." +
            " Disable if you experience issues in modded dimensions or world types")
    @Config.LangKey("cubicchunks.config.optimized_compatibility_generator")
    public static boolean optimizedCompatibilityGenerator = true;


    @Config.LangKey("cubicchunks.config.force_cc")
    @Config.Comment("Determines when a cubic chunks world should be created for non-cubic-chunks world types.\n"
        + "NONE - only when cubic chunks world type\n"
        + "NEW_WORLD - only for newly created worlds\n"
        + "LOAD_NOT_EXCLUDED - load all worlds as cubic chunks, except excluded dimensions\n"
        + "ALWAYS - load everything as cubic chunks. Overrides forceDimensionExcludes")
    @Config.RequiresWorldRestart
    public static ForceCCMode forceLoadCubicChunks = ForceCCMode.NONE;

    @Config.RangeInt(min = 1, max = 1048576)
    @Config.LangKey("cubicchunks.config.cubegen_per_tick")
    @Config.Comment("The maximum number of cubic chunks to generate per tick.")
    public static int maxGeneratedCubesPerTick = 49 * 16;

    @Config.RangeInt(min = 1, max = 10000)
    @Config.LangKey("cubicchunks.config.max_cube_generation_time_millis")
    @Config.Comment("Maximum amount of time spent on generating chunks per dimension.")
    public static int maxCubeGenerationTimeMillis = 50;

    @Config.LangKey("cubicchunks.config.use_vanilla_world_generators")
    @Config.Comment("Enabling this option will force cubic chunks to use world generators designed for two dimensional chunks, which are often used "
            + "for custom ore generators added by mods. To do so cubic chunks will pregenerate cubes in a range of height from 0 to 255. This is "
            + "very likely to break a lot of mods, cause the game to hang, and make the world generation depend on the order in which things are "
            + "generated. Use at your own risk.")
    public static boolean useVanillaChunkWorldGenerators = false;

    @Config.RangeInt(min = 2, max = 64)
    @Config.LangKey("cubicchunks.config.vert_view_distance")
    @Config.Comment("Similar to Minecraft's view distance, only for vertical chunks. Automatically adjusted by vertical view distance slider on the"
            + " client. Does not affect rendering, only what chunks are sent to client.")
    public static int verticalCubeLoadDistance = 8;

    @Config.RangeInt(min = 1, max = 64)
    @Config.Comment("Server: how far from a player who is not a spectator, in cubes, cubes run: their block entities update, "
            + "their entities move, and their scheduled and random ticks happen. A loaded cube farther away keeps all of its "
            + "data and waits, unless a mod holds it to run. Cubes beyond the view distance are not loaded for players, so "
            + "a larger value than the view distance acts as the view distance.")
    public static int simulationDistance = 8;

    @Config.RangeInt(min = 1, max = 65536)
    @Config.Comment("Server: when cubes start running (a player arrives, or a mod holds them to run), how many of the "
            + "scheduled ticks that waited in them are given back for each tick. The rest follow on the next ticks, so "
            + "many cubes starting at once do not run all their waiting ticks in one tick.")
    public static int wakingScheduledTicksPerTick = 4096;

    @Config.LangKey("cubicchunks.config.dimension_blacklist")
    @Config.Comment("The specified dimension ID ranges won't be created as cubic chunks world for new worlds, and worlds created before this option"
            + " has been added, unless forceDimensionExcludes is set to true. IDs can be specified either as range in format min:max, or as single "
            + "numbers. None is excluded by default, so the End is cubic too.\n"
            + "Example:\n"
            + "    S:excludedDimensions <\n"
            + "        1\n"
            + "        10:100\n"
            + "        101:200\n"
            + "        -5\n"
            + "     >\n"
            + "The ranges specified can overlap, and the bounds can be specified in reversed order.")
    @Config.RequiresWorldRestart
    public static String[] excludedDimensions = {};

    @Config.LangKey("cubicchunks.config.force_dimension_blacklist")
    @Config.Comment("If this is set to true, cubic chunks will respect excluded dimensions even for already existing worlds. If this results in a "
            + "existing dimension switching between cubic chunks and vanilla, the contents of that dimension won't be converted.")
    @Config.RequiresWorldRestart
    public static boolean forceDimensionExcludes = false;

    @Config.RangeInt(min = 0, max = 65536)
    @Config.LangKey("cubicchunks.config.relight_checks_per_tick_per_column")
    @Config.Comment("In an attempt to fix lighting glitches over time, cubic chunks will keep updating light in specified amount of blocks per "
            + "column (chunk) per tick. This option shouldn't be necessary but may be useful for old worlds where lighting is broken or when "
            + "lighting bugs are encountered.")
    public static int relightChecksPerTickPerColumn = 0;

    @Config.LangKey("cubicchunks.config.do_client_light_fixes")
    @Config.Comment("By default cubic chunks will attempt to go over all the blocks over time to fix lighting only on server. Enable this to also "
            + "fix lighting on the clientside.")
    public static boolean doClientLightFixes = false;

    @Config.RangeInt(min = CubicChunks.MIN_SUPPORTED_BLOCK_Y, max = CubicChunks.MAX_SUPPORTED_BLOCK_Y)
    @Config.LangKey("cubicchunks.config.biome_temperature_center_y")
    @Config.Comment("Heights below this value will have normal, unmodified biome temperature")
    public static int biomeTemperatureCenterY = 64;

    @Config.RangeDouble(min = -1, max = 1)
    @Config.LangKey("cubicchunks.config.biome_temperature_y_factor")
    @Config.Comment("How much should biome temperature increase with height (negative values decrease temperature)")
    public static float biomeTemperatureHeightFactor = -0.05F / 30.0F;

    @Config.RangeInt(min = CubicChunks.MIN_SUPPORTED_BLOCK_Y, max = CubicChunks.MAX_SUPPORTED_BLOCK_Y)
    @Config.LangKey("cubicchunks.config.biome_temperature_scale_max_y")
    @Config.Comment("Above this height, biome temperature will no longer change")
    public static int biomeTemperatureScaleMaxY = 256;

    @Config.LangKey("cubicchunks.config.compatibility_generator_type")
    @Config.Comment("Vanilla compatibility generator type, which will convert vanilla world type generators output in cubic")
    public static String compatibilityGeneratorType = "cubicchunks:default";

    @Config.RangeInt(min = 0, max = 256)
    @Config.LangKey("cubicchunks.config.spawn_generate_distance_horizontal")
    @Config.Comment("Horizontal distance for initially generated spawn area")
    public static int spawnGenerateDistanceXZ = 12;

    @Config.RangeInt(min = 0, max = 256)
    @Config.LangKey("cubicchunks.config.spawn_generate_distance_vertical")
    @Config.Comment("Vertical distance for initially generated spawn area")
    public static int spawnGenerateDistanceY = 8;

    @Config.RangeInt(min = 0, max = 256)
    @Config.LangKey("cubicchunks.config.spawn_forceload_distance_horizontal")
    @Config.Comment("Horizontal distance for spawn chunks kept loaded in memory")
    public static int spawnLoadDistanceXZ = 8;

    @Config.RangeInt(min = 0, max = 256)
    @Config.LangKey("cubicchunks.config.spawn_forceload_distance_vertical")
    @Config.Comment("Vertical distance for spawn chunks kept loaded in memory")
    public static int spawnLoadDistanceY = 8;

    @Config.LangKey("cubicchunks.config.default_min_height")
    @Config.Comment("World min height. Values that are not an integer multiple of 16 may cause unintended behavior")
    @Config.RangeInt(min = CubicChunks.MIN_SUPPORTED_BLOCK_Y, max = 0)
    public static int defaultMinHeight = -(1 << 30);

    @Config.LangKey("cubicchunks.config.default_max_height")
    @Config.Comment("World max height. Values that are not an integer multiple of 16 may cause unintended behavior")
    @Config.RangeInt(min = 16, max = CubicChunks.MAX_SUPPORTED_BLOCK_Y)
    public static int defaultMaxHeight = 1 << 30;

    @Config.RangeInt(min = 1, max = 3600000)
    @Config.LangKey("cubicchunks.config.worldgen_watchdog_time_limit")
    @Config.Comment("Time (milliseconds) in vanilla compatibility generation before logging one diagnostic report. "
            + "The watchdog does not stop or interrupt world generation.")
    public static int worldgenWatchdogTimeLimit = 10000;

    @Config.RangeInt(min = 1, max = 1048576)
    @Config.LangKey("cubicchunks.config.cubes_to_send_per_tick")
    @Config.Comment("Max amount of cubes sent to client per tick to players")
    public static int cubesToSendPerTick = 81 * 8 + 1;

    @Config.Comment("Experimental full-cube publication time budget in milliseconds per world tick. 0 disables it. "
            + "Checked between complete packets; one indivisible packet and required lighting can overrun.")
    @Config.RangeInt(min = 0)
    public static int maxCubeSendTimeMillis = 0;

    @Config.Comment("Experimental uncompressed cube-message body bytes per world tick, including TE NBT. 0 disables it. "
            + "Checked between complete packets; one oversized packet still makes progress.")
    @Config.RangeInt(min = 0)
    public static int maxCubeSendBytesPerTick = 0;

    @Config.Comment("Experimental target bytes for batching complete cubes in a message. 0 disables the byte target. "
            + "TE-containing cubes are sent individually; required lighting or one cube can exceed this target.")
    @Config.RangeInt(min = 0)
    public static int maxCubePacketBytes = 0;

    @Config.Comment("Maximum complete cubes per packet. The byte target can end a packet earlier. "
            + "1024 preserves the existing ceiling; smaller values are experimental.")
    @Config.RangeInt(min = 1, max = 1024)
    public static int maxCubePacketCubes = 1024;

    @Config.LangKey("cubicchunks.config.ignore_corrupted_chunks")
    @Config.Comment("Ignores and regenerates corrupted chunks instead of crashing the server")
    public static boolean ignoreCorruptedChunks = false;

    @Config.LangKey("cubicchunks.config.disable_lighting")
    @Config.Comment("Disables all light propagation")
    public static boolean disableLighting = false;

    @Config.RangeInt(min = 0, max = 1048576)
    public static int defaultMaxCubesPerChunkloadingTicket = 25 * 16;
    public static Map<String, Integer> modMaxCubesPerChunkloadingTicket = new HashMap<>();

    static {
        modMaxCubesPerChunkloadingTicket.put("cubicchunks", defaultMaxCubesPerChunkloadingTicket);
    }
    @Config.Ignore
    private static TreeRangeSet<Integer> excludedDimensionsRanges = null;

    /**
     * Brings the fields and the configuration file together. The three settings a running server holds
     * ({@link ExclusionSettings}) are put back as it holds them, before the loader compares fields and file and
     * after, whatever changed them.
     */
    public static void sync() {
        keepHeldExclusions();
        ConfigManager.sync(CubicChunks.MODID, Config.Type.INSTANCE);
        keepHeldExclusions();
        initDimensionRanges();
        validateConfigValues();
        ConfigManager.sync(CubicChunks.MODID, Config.Type.INSTANCE);
        keepHeldExclusions();
    }

    /** A server starts: until it has stopped it holds the three settings that decide which dimensions are cubic. */
    public static void serverAboutToStart() {
        ExclusionSettings.release();
        initDimensionRanges();
        ExclusionSettings.hold(exclusions());
    }

    /** No server runs: the next one holds what the configuration says when it starts. */
    public static void serverStopped() {
        ExclusionSettings.release();
    }

    /**
     * The settings that decide which dimensions are cubic: a running server's own, held since its start, and
     * otherwise the configuration's as they are now.
     */
    public static ExclusionSettings exclusions() {
        ExclusionSettings held = ExclusionSettings.held();
        if (held != null) {
            return held;
        }
        if (excludedDimensionsRanges == null) {
            initDimensionRanges();
        }
        return new ExclusionSettings(forceLoadCubicChunks, forceDimensionExcludes, excludedDimensions, excludedDimensionsRanges);
    }

    private static void keepHeldExclusions() {
        ExclusionSettings held = ExclusionSettings.held();
        if (held == null || held.are(forceLoadCubicChunks, forceDimensionExcludes, excludedDimensions)) {
            return;
        }
        CubicChunks.LOGGER.warn("CubicChunksConfig: {} are fixed while the server runs and stay as it started with them: {}",
                String.join(", ", ExclusionSettings.NAMES), held);
        forceLoadCubicChunks = held.forceLoadCubicChunks;
        forceDimensionExcludes = held.forceDimensionExcludes;
        excludedDimensions = held.excludedDimensions();
    }

    private static void validateConfigValues() {
        try {
            clampToDeclaredRanges(null, CubicChunksConfig.class.getFields(), "");
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        if (!VanillaCompatibilityGeneratorProviderBase.REGISTRY.containsKey(new ResourceLocation(compatibilityGeneratorType))) {
            CubicChunks.LOGGER.error("CubicChunksConfig: Compatibility generator type {} doesn't exist, resetting config to default", compatibilityGeneratorType);
            compatibilityGeneratorType = VanillaCompatibilityGeneratorProviderBase.DEFAULT.toString();
        }
        if (deliveryMode == DeliveryMode.BASELINE) {
            CubicChunks.LOGGER.warn("CubicChunksConfig: deliveryMode BASELINE is retired; reading it as MAINTENANCE");
            deliveryMode = DeliveryMode.MAINTENANCE;
        }
        StorageCodec codec = StorageCodec.parse(storageCodec);
        if (codec == null) {
            CubicChunks.LOGGER.warn("CubicChunksConfig: storageCodec {} is neither ZSTD nor DEFLATE; reading it as ZSTD",
                    storageCodec);
            storageCodec = StorageCodec.ZSTD.name();
        } else if (!codec.name().equals(storageCodec)) {
            storageCodec = codec.name();
        }
        if ((defaultMinHeight & 0xF) != 0) {
            CubicChunks.LOGGER.error("CubicChunksConfig: defaultMinHeight not a multiple of 16, got {}, setting to {}", defaultMinHeight, defaultMinHeight & ~0xF);
            defaultMinHeight &= ~0xF;
        }
        if ((defaultMaxHeight & 0xF) != 0) {
            CubicChunks.LOGGER.error("CubicChunksConfig: defaultMaxHeight not a multiple of 16, got {}, setting to {}", defaultMaxHeight, defaultMaxHeight & ~0xF);
            defaultMaxHeight &= ~0xF;
        }
    }

    /**
     * Brings every number outside its declared range to the nearest bound, as Forge's ranged getters do, walking the
     * same options as the set command.
     */
    private static void clampToDeclaredRanges(@Nullable Object object, Field[] fields, String prefix) throws ReflectiveOperationException {
        for (Field field : fields) {
            if (field.getAnnotationsByType(Config.Ignore.class).length != 0) {
                continue;
            }
            Class<?> type = field.getType();
            Config.RangeInt ints = field.getAnnotation(Config.RangeInt.class);
            Config.RangeDouble doubles = field.getAnnotation(Config.RangeDouble.class);
            if (ints != null && type == int.class) {
                int value = field.getInt(object);
                int clamped = Math.max(ints.min(), Math.min(ints.max(), value));
                if (clamped != value) {
                    CubicChunks.LOGGER.error("CubicChunksConfig: {} is {}, outside [{}, {}], setting to {}", prefix + field.getName(), value,
                            ints.min(), ints.max(), clamped);
                    field.setInt(object, clamped);
                }
            } else if (doubles != null && (type == double.class || type == float.class)) {
                double value = field.getDouble(object);
                double clamped = Math.max(doubles.min(), Math.min(doubles.max(), value));
                if (clamped != value) {
                    CubicChunks.LOGGER.error("CubicChunksConfig: {} is {}, outside [{}, {}], setting to {}", prefix + field.getName(), value,
                            doubles.min(), doubles.max(), clamped);
                    if (type == float.class) {
                        field.setFloat(object, (float) clamped);
                    } else {
                        field.setDouble(object, clamped);
                    }
                }
            } else if (!type.isPrimitive() && type != String.class && !type.isEnum() && !type.isArray()
                    && !Map.class.isAssignableFrom(type) && !List.class.isAssignableFrom(type)) {
                clampToDeclaredRanges(field.get(object), type.getFields(), prefix + field.getName() + ".");
            }
        }
    }

    private static void initDimensionRanges() {
        if (excludedDimensionsRanges == null) {
            excludedDimensionsRanges = TreeRangeSet.create();
        }
        excludedDimensionsRanges.clear();

        final Predicate<String> NUMBER_PATTERN = Pattern.compile("^-?\\d+$").asPredicate();
        final Predicate<String> NUMBER_RANGE_PATTERN = Pattern.compile("^-?\\d+:-?\\d+$").asPredicate();

        for (String str : excludedDimensions) {
            try {
                parseRange(NUMBER_PATTERN, NUMBER_RANGE_PATTERN, str);
            } catch (NumberFormatException ex) {
                CubicChunks.LOGGER.error("Error parsing excluded dimension ranges: " + str + " is not a valid range, ignoring");
            }
        }
        Set<Range<Integer>> ranges = excludedDimensionsRanges.asRanges();
        excludedDimensions = new String[ranges.size()];
        int i = 0;
        for (Range<Integer> range : ranges) {
            int min = range.lowerBoundType() == BoundType.CLOSED ? range.lowerEndpoint() : range.lowerEndpoint() + 1;
            int max = range.upperBoundType() == BoundType.CLOSED ? range.upperEndpoint() : range.upperEndpoint() - 1;
            excludedDimensions[i] = min == max ? String.valueOf(min) : (min + ":" + max);
            i++;
        }
    }

    private static void parseRange(Predicate<String> NUMBER_PATTERN, Predicate<String> NUMBER_RANGE_PATTERN, String str) {
        // add ranges as open where possible to allow merging
        if (NUMBER_PATTERN.test(str)) {
            int value = Integer.parseInt(str);
            if (value == Integer.MIN_VALUE || value == Integer.MAX_VALUE) {
                excludedDimensionsRanges.add(Range.singleton(value));
            } else {
                excludedDimensionsRanges.add(Range.open(value - 1, value + 1));
            }
        } else if (NUMBER_RANGE_PATTERN.test(str)) {
            String[] parts = str.split(":");
            int lower = Integer.parseInt(parts[0]);
            int upper = Integer.parseInt(parts[1]);
            if (lower == upper) {
                if (lower == Integer.MIN_VALUE || lower == Integer.MAX_VALUE) {
                    excludedDimensionsRanges.add(Range.singleton(lower));
                } else {
                    excludedDimensionsRanges.add(Range.open(lower - 1, lower + 2));
                }
            } else {
                if (lower == Integer.MIN_VALUE && upper == Integer.MAX_VALUE) {
                    excludedDimensionsRanges.add(Range.closed(lower, upper));
                } else if (lower == Integer.MIN_VALUE) {
                    excludedDimensionsRanges.add(Range.closedOpen(lower, upper + 1));
                } else if (upper == Integer.MAX_VALUE) {
                    excludedDimensionsRanges.add(Range.openClosed(lower - 1, upper));
                } else {
                    excludedDimensionsRanges.add(Range.open(lower - 1, upper + 1));
                }
            }
        } else {
            CubicChunks.LOGGER.error("Error parsing excluded dimension ranges: " + str + " is not a valid range, ignoring");
        }
    }

    @SubscribeEvent
    public static void onConfigChanged(ConfigChangedEvent.OnConfigChangedEvent event) {
        if (event.getModID().equals(CubicChunks.MODID)) {
            sync();
        }
    }

    public static void registerCommands(FMLServerStartingEvent evt) {
        PermissionAPI.registerNode("cubicchunks.command.set_config", DefaultPermissionLevel.OP, "Allows changing cubic chunks config options");
        PermissionAPI.registerNode("cubicchunks.command.reload_config", DefaultPermissionLevel.OP, "Allows reloading cubic chunks config");
        evt.registerServerCommand(new BaseCubicChunksCommand());
    }

    public static void setVerticalViewDistance(int value) {
        verticalCubeLoadDistance = value;
        sync();
    }

    public static void disableCubicChunks() {
        forceLoadCubicChunks = ForceCCMode.NONE;
        sync();
    }

    public static void setGenerator(ResourceLocation generatorTypeIn) {
        if(forceLoadCubicChunks == ForceCCMode.NONE)
            forceLoadCubicChunks = ForceCCMode.NEW_WORLD;
        compatibilityGeneratorType = generatorTypeIn.toString();
        sync();
    }

    /** Whether a dimension is excluded from cubic worlds: by a running server's settings, held since its start. */
    public static boolean isDimensionExcluded(int dimension) {
        return exclusions().excludes(dimension);
    }

    /** The codec the cubature:regions storage writes new records with ({@link #storageCodec}). */
    public enum StorageCodec {
        /** Codec 2: zstd against the store's dictionary, falling back to codec 1 or 0 per record. */
        ZSTD,
        /** Codec 1: deflate against the store's dictionary, or 0 when that does not make a record smaller. */
        DEFLATE;

        /** The codec a {@link #storageCodec} value names, in any case, or null when it names none. */
        @Nullable
        public static StorageCodec parse(@Nullable String value) {
            if (value == null) {
                return null;
            }
            String name = value.trim().toUpperCase(Locale.ROOT);
            for (StorageCodec codec : values()) {
                if (codec.name().equals(name)) {
                    return codec;
                }
            }
            return null;
        }
    }

    /** The codec {@link #storageCodec} names; ZSTD for a value that names none, which {@link #sync} warns about. */
    public static StorageCodec storageCodec() {
        StorageCodec codec = StorageCodec.parse(storageCodec);
        return codec != null ? codec : StorageCodec.ZSTD;
    }

    /** Ordered stages: each adds to the one before it. */
    public enum DeliveryMode {
        /** Retired: only a config file written before it was retired names it, and it is read as {@link #MAINTENANCE}. */
        @Deprecated BASELINE,
        MAINTENANCE,
        SAVE,
        PREFETCH,
        SETTLE;

        /** This mode as a server runs it: the retired {@link #BASELINE} runs as {@link #MAINTENANCE}. */
        public DeliveryMode effective() { return this == BASELINE ? MAINTENANCE : this; }

        /** Autosave discovery restarts as soon as it finishes. */
        public boolean continuousSave() { return compareTo(SAVE) >= 0; }

        /** Cubes ahead of moving players are prepared. */
        public boolean prefetch() { return compareTo(PREFETCH) >= 0; }

        /**
         * Continuous autosave saves a changed cube once it has settled, and at most once a while, rather than as soon
         * as it finds it: see {@link CubicChunksConfig#settleSaveQuietTicks}.
         */
        public boolean settleSave() { return this == SETTLE; }
    }

    public enum ForceCCMode {
        NONE,
        NEW_WORLD,
        LOAD_NOT_EXCLUDED,
        ALWAYS
    }

    static class BaseCubicChunksCommand extends CommandTreeBase {

        public BaseCubicChunksCommand() {
            addSubcommand(new ConfigCommand());
        }

        @Override public String getName() {
            return "cubicchunks";
        }

        @Override public String getUsage(ICommandSender sender) {
            return "cubicchunks.command.usage.cubicchunks";
        }

    }
    static class ConfigCommand extends CommandTreeBase {

        public ConfigCommand() {
            addSubcommand(new ReloadConfig());
            addSubcommand(new SetConfigBase());
        }

        @Override public String getName() {
            return "config";
        }

        @Override public String getUsage(ICommandSender sender) {
            return "cubicchunks.command.usage.config";
        }
    }

    static class SetConfigBase extends CommandTreeBase {

        public SetConfigBase() {
            Field[] fields = CubicChunksConfig.class.getFields();
            try {
                registerConfigCommandsFor(null, fields, "");
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        private void registerConfigCommandsFor(@Nullable Object object, Field[] fields, String prefix) throws ReflectiveOperationException {
            for (Field field : fields) {
                if (field.getAnnotationsByType(Config.Ignore.class).length != 0) {
                    continue;
                }
                boolean requiresWorldRestart = field.getAnnotationsByType(Config.RequiresWorldRestart.class).length != 0;
                String name = prefix + field.getName();
                Class<?> type = field.getType();
                boolean isSimpleType = type.isPrimitive() || type == String.class;
                boolean isCollection = type.isArray() || Map.class.isAssignableFrom(type) || List.class.isAssignableFrom(type);
                boolean isEnum = type.isEnum();
                if (!isSimpleType && !isCollection && !isEnum) {
                    registerConfigCommandsFor(field.get(object), type.getFields(), name + ".");
                    continue;
                }
                addSubcommand(new SetConfig(name, object, field, requiresWorldRestart));
            }
        }

        @Override public String getName() {
            return "set";
        }

        @Override public String getUsage(ICommandSender sender) {
            return "cubicchunks.command.usage.config.set";
        }

        @Override
        public boolean checkPermission(MinecraftServer server, ICommandSender sender) {
            if (sender instanceof EntityPlayer) {
                return PermissionAPI.hasPermission((EntityPlayer) sender, "cubicchunks.command.set_config");
            } else {
                return super.checkPermission(server, sender);
            }
        }
    }
    static class SetConfig extends CommandBase {

        private static final Set<String> TRUE_STRINGS = new HashSet<>(Arrays.asList("true", "1", "yes", "on", "enable", "enabled"));
        private static final Set<String> FALSE_STRINGS = new HashSet<>(Arrays.asList("false", "0", "no", "off", "disable", "disabled"));

        private final String name;
        private final Object object;
        private final Field field;
        private final boolean requiresWorldRestart;

        public SetConfig(String name, @Nullable Object object, Field field, boolean requiresWorldRestart) {
            this.name = name;
            this.object = object;
            this.field = field;
            this.requiresWorldRestart = requiresWorldRestart;
        }

        @Override public String getName() {
            return name;
        }

        @SuppressWarnings("deprecation")
        @Override public String getUsage(ICommandSender sender) {
            if (FMLCommonHandler.instance().getSide() == Side.CLIENT) {
                return I18n.format("cubicchunks.command.usage.config.set_option", name);
            } else {
                //we have to use this on the dedicated server, as the client I18n class isn't available there...
                // unfortunately this could result in a client being sent a string in a language other than their configured locale, but i don't
                // see any alternative other than adding separate translation keys for every single config option
                return net.minecraft.util.text.translation.I18n.translateToLocalFormatted("cubicchunks.command.usage.config.set_option", name);
            }
        }

        @Override
        public boolean checkPermission(MinecraftServer server, ICommandSender sender) {
            if (sender instanceof EntityPlayer) {
                return PermissionAPI.hasPermission((EntityPlayer) sender, "cubicchunks.command.set_config");
            } else {
                return super.checkPermission(server, sender);
            }
        }

        @Override public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
            ExclusionSettings held = ExclusionSettings.held();
            if (held != null && ExclusionSettings.NAMES.contains(name)) {
                // What a dimension opens as does not change under a running server.
                throw new CommandException("cubicchunks.command.config.set.fixed", name, held.valueOf(name));
            }
            Object newValue = parseConfigValue(args);
            try {
                field.set(object, newValue);
                CubicChunksConfig.sync();
                sender.sendMessage(new TextComponentTranslation("cubicchunks.command.config.set.done", name, stringify(field.get(object))));
                if (requiresWorldRestart) {
                    sender.sendMessage(new TextComponentTranslation("cubicchunks.command.config.set.requires_restart", name));
                }
            } catch (ReflectiveOperationException e) {
                throw new CommandException("cubicchunks.command.config.set.failed", name);
            }
        }

        /** The value as the command reports it; reflection hands back primitives boxed. */
        private String stringify(@Nullable Object o) {
            if (o instanceof int[]) {
                return Arrays.toString((int[]) o);
            }
            if (o instanceof Object[]) {
                return Arrays.deepToString((Object[]) o);
            }
            return String.valueOf(o);
        }

        /** Parses and checks the arguments for this option, before anything is set. */
        private Object parseConfigValue(String[] args) throws CommandException {
            Class<?> type = field.getType();
            if (type == String.class) {
                return String.join(" ", args);
            }
            if (type.isPrimitive() || type.isEnum()) {
                if (args.length != 1) {
                    throw new WrongUsageException("cubicchunks.command.usage.config.set.primitive", name, type.getSimpleName());
                }
                Config.RangeInt ints = field.getAnnotation(Config.RangeInt.class);
                if (type == int.class && ints != null) {
                    return parseInt(args[0], ints.min(), ints.max());
                }
                Config.RangeDouble doubles = field.getAnnotation(Config.RangeDouble.class);
                if ((type == double.class || type == float.class) && doubles != null) {
                    double value = parseDouble(args[0], doubles.min(), doubles.max());
                    return type == float.class ? (Object) (float) value : value;
                }
                Object o = tryParseSimpleType(type, args[0]);
                if (o != null) {
                    return o;
                }
            }
            if (type == int[].class) {
                int[] value = new int[args.length];
                for (int i = 0; i < args.length; i++) {
                    value[i] = parseInt(args[i]);
                }
                return value;
            }
            if (type == String[].class) {
                return args;
            }
            if (type == Map.class) {
                Type genericType = field.getGenericType();
                if (!(genericType instanceof ParameterizedType)) {
                    throw new IllegalStateException("Field " + field.getDeclaringClass() + "." + field.getName() + " appears to be a raw type Map!");
                }
                Type[] actualTypeArguments = ((ParameterizedType) genericType).getActualTypeArguments();
                Type key = actualTypeArguments[0];
                if (!(key instanceof Class)) {
                    throw new IllegalStateException("Field " + field.getDeclaringClass() + "." + field.getName() +
                            " key generic type is not a class!");
                }
                Type value = actualTypeArguments[1];
                if (!(value instanceof Class)) {
                    throw new IllegalStateException("Field " + field.getDeclaringClass() + "." + field.getName() +
                            " key generic type is not a class!");
                }
                Map<Object, Object> map = new HashMap<>();
                for (String arg : args) {
                    String[] split = arg.split("=");
                    if (split.length != 2) {
                        throw new CommandException("commands.generic.parameter.invalid", arg);
                    }
                    Object k = tryParseSimpleType((Class<?>) key, split[0]);
                    Object v = tryParseSimpleType((Class<?>) value, split[1]);
                    map.put(k, v);
                }
                return map;
            }
            throw new IllegalStateException("Unsupported field type " + field);
        }

        @SuppressWarnings({"rawtypes", "unchecked"}) @Nullable
        private Object tryParseSimpleType(Class<?> type, String value) throws CommandException {
            if (type == String.class) {
                return value;
            }
            if (type == int.class || type == Integer.class) {
                return parseInt(value);
            }
            if (type == boolean.class || type == Boolean.class) {
                return parseBool(value);
            }
            if (type == float.class || type == Float.class) {
                return (float) parseDouble(value);
            }
            if (type == double.class || type == Double.class) {
                return parseDouble(value);
            }
            if (type.isEnum()) {
                try {
                    return Enum.valueOf((Class) type, value);
                } catch (IllegalArgumentException e) {
                    throw new CommandException("commands.generic.parameter.invalid", value);
                }
            }
            return null;
        }

        private boolean parseBool(String value) throws CommandException {
            value = value.toLowerCase(Locale.ROOT);
            if (TRUE_STRINGS.contains(value)) {
                return true;
            }
            if (FALSE_STRINGS.contains(value)) {
                return false;
            }
            throw new CommandException("commands.generic.boolean.invalid", value);
        }
    }

    static class ReloadConfig extends CommandBase {

        @Override
        public String getName() {
            return "reload";
        }

        @Override
        public String getUsage(ICommandSender sender) {
            return "cubicchunks.command.usage.config.reload";
        }

        @Override
        public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
            CubicChunksConfig.sync();
            sender.sendMessage(new TextComponentTranslation("cubicchunks.command.config.reload.done"));
            ExclusionSettings held = ExclusionSettings.held();
            if (held != null) {
                sender.sendMessage(new TextComponentTranslation("cubicchunks.command.config.reload.fixed", held.toString()));
            }
        }

        @Override
        public boolean checkPermission(MinecraftServer server, ICommandSender sender) {
            if (sender instanceof EntityPlayer) {
                return PermissionAPI.hasPermission((EntityPlayer) sender, "cubicchunks.command.reload_config");
            } else {
                return super.checkPermission(server, sender);
            }
        }
    }
}
