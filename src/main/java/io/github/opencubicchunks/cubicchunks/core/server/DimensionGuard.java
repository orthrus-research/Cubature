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
package io.github.opencubicchunks.cubicchunks.core.server;

import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorld;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorldType;
import io.github.opencubicchunks.cubicchunks.core.CubicChunks;
import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig;
import io.github.opencubicchunks.cubicchunks.core.ExclusionSettings;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.ICubicWorldSettings;
import io.github.opencubicchunks.cubicchunks.core.world.BlockStateLimit;
import io.github.opencubicchunks.cubicchunks.core.world.WorldSavedCubicChunksData;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.ITeleporter;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.StartupQuery;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.PlayerEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nullable;

/**
 * Keeps worlds that are not cubic shut once a block id passes the game's cap, wherever the rules of
 * {@link BlockStateLimit} have to be asked: the pass over every registered dimension as the server starts and again
 * once it has started, a world that opens without the event Cubature takes a world over at, and what a running
 * server does about a dimension that is not cubic.
 *
 * <p>A running server is not stopped for such a dimension, and nothing here keeps it from opening or a mod from
 * moving a player into it. What is done is done after the fact: operators are warned of a dimension registered
 * while the server runs that would not be cubic, a player found in a dimension that is not cubic is moved to the
 * overworld, and such a dimension is unloaded once nobody is in it.
 *
 * <p>A running server does the same about a dimension whose save this build does not open
 * ({@link WorldSavedCubicChunksData#refusal}), whatever the block ids are: it opens as the game's own, travel into
 * it is refused, a player found in it is moved out, and it is unloaded once it is empty. Its saving is turned off
 * as well ({@code WorldServer.disableLevelSaving}), and it leaves the server before a stop saves the worlds, so
 * that no file in its folder is changed. The game's region reader still makes an empty region file (a header of
 * 8,192 zero bytes, with no chunk) for each region a chunk is asked from, the game's {@code save-all} command
 * saves a world whatever its saving is set to, and so does a stop that does not pass the stopping event (a crash,
 * or the game's shutdown hook).
 */
public final class DimensionGuard {

    public static final DimensionGuard INSTANCE = new DimensionGuard();

    /** How often, in ticks, a running server looks for new dimensions, for players to move and worlds to unload. */
    private static final int SWEEP_TICKS = 20;
    /** How far up a player moved to the overworld's spawn is raised out of blocks. */
    private static final int RAISE_LIMIT = 256;

    /** Puts a player at the world's spawn point, as the game puts one who joins for the first time. */
    private static final ITeleporter TO_SPAWN = (world, entity, yaw) -> {
        BlockPos spawn = world.provider.getRandomizedSpawnPoint();
        entity.setLocationAndAngles(spawn.getX() + 0.5, spawn.getY(), spawn.getZ() + 0.5, yaw, 0);
        for (int raised = 0; raised < RAISE_LIMIT
                && !world.getCollisionBoxes(entity, entity.getEntityBoundingBox()).isEmpty(); raised++) {
            entity.setPosition(entity.posX, entity.posY + 1, entity.posZ);
        }
    };

    /** The worlds the capabilities event showed Cubature as they were made. */
    private final Set<World> seen = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    /** The dimensions that opened under the running server and were not cubic. */
    private final Set<Integer> notCubic = ConcurrentHashMap.newKeySet();
    /** The dimensions that opened under the running server with a save this build does not open, each with why. */
    private final Map<Integer, String> unreadable = new ConcurrentHashMap<>();
    /** The dimensions registered when the server started, and those looked at since. */
    private final Set<Integer> known = new HashSet<>();
    /** The dimensions that are not cubic and were open with nobody in them at the last sweep. */
    private Set<Integer> emptyAtLastSweep = new HashSet<>();
    /** The players an event named, each with what brought them where they are, looked at on the next tick. */
    private final Map<EntityPlayerMP, String> arrivals = new LinkedHashMap<>();
    /** The highest block id of the running server, or -1 while none runs or none passes the game's cap. */
    private volatile int highestId = -1;
    private int ticks;

    private DimensionGuard() {
    }

    /** No server runs: the next one starts anew. */
    public void reset() {
        this.highestId = -1;
        this.ticks = 0;
        this.notCubic.clear();
        this.unreadable.clear();
        synchronized (this) {
            this.known.clear();
            this.emptyAtLastSweep = new HashSet<>();
            this.arrivals.clear();
        }
    }

    /** A world went through the capabilities event, where Cubature decides what it is. */
    public void seen(World world) {
        this.seen.add(world);
    }

    /**
     * A dimension opened under a running server and is not cubic: it stays open as the game's own, the log is told
     * each time and the operators the first time, and travel into it is refused from here on without opening it
     * again. What it opens as is settled until the server stops: the settings that decide it are held from the
     * server's start, and its saved state now says it is not cubic.
     */
    public void openedNotCubic(@Nullable MinecraftServer server, int dimension, int highestBlockId, String highestBlock) {
        String text = BlockStateLimit.openedWhileRunning(dimension, highestBlockId, highestBlock);
        CubicChunks.LOGGER.error(text);
        if (this.notCubic.add(dimension) && server != null) {
            tellOperators(server, "Cubature: " + text);
        }
    }

    /**
     * A dimension opened under a running server with a save this build does not open: the same, whatever the
     * block ids are. Its saving is turned off, so that no chunk and no saved state is written to it and it is
     * refused again whenever it opens.
     *
     * @param refusal why it is not opened as a cubic world, from {@link WorldSavedCubicChunksData#refusal}
     */
    public void openedUnreadable(WorldServer world, String refusal) {
        int dimension = world.provider.getDimension();
        world.disableLevelSaving = true;
        String text = WorldSavedCubicChunksData.openedWhileRunning(dimension, refusal);
        CubicChunks.LOGGER.error(text);
        MinecraftServer server = world.getMinecraftServer();
        if (this.unreadable.put(dimension, refusal) == null && server != null) {
            tellOperators(server, "Cubature: " + text);
        }
    }

    /**
     * The server is about to stop, and its stop saves every world it holds, turning their saving back on first. A
     * world with a save this build does not open that is still open is closed here instead, as the game closes
     * one it unloads, but for the save.
     */
    public void serverStopping(@Nullable MinecraftServer server) {
        for (WorldServer world : DimensionManager.getWorlds()) {
            int dimension = world.provider.getDimension();
            if (!this.unreadable.containsKey(dimension)) {
                continue;
            }
            CubicChunks.LOGGER.info("Dimension {} holds a save this build does not open: closed without saving it", dimension);
            try {
                MinecraftForge.EVENT_BUS.post(new WorldEvent.Unload(world));
                world.flush();
            } finally {
                DimensionManager.setWorld(dimension, null, server);
            }
        }
    }

    /**
     * Why nothing may travel into a dimension, as the traveller is told, or null when travel is free. A dimension
     * that is not open is opened to ask what it is, as the game would open it for the traveller, unless it opened
     * under this running server before and was shut then.
     */
    @Nullable
    public String travelRefusal(MinecraftServer server, int dimension) {
        if (this.unreadable.containsKey(dimension)) {
            return WorldSavedCubicChunksData.travelRefusal(dimension);
        }
        Block highest = BlockStateLimit.highestBlock();
        int highestBlockId = highest == null ? -1 : Block.getIdFromBlock(highest);
        boolean pastTheCap = BlockStateLimit.passesTheGamesCap(highestBlockId);
        if (pastTheCap && this.notCubic.contains(dimension) && DimensionManager.getWorld(dimension) == null) {
            return BlockStateLimit.travelRefusal(dimension, highestBlockId);
        }
        WorldServer target = server.getWorld(dimension);
        if (this.unreadable.containsKey(dimension)) {
            return WorldSavedCubicChunksData.travelRefusal(dimension);
        }
        if (pastTheCap && target != null && !((ICubicWorld) target).isCubicWorld()) {
            return BlockStateLimit.travelRefusal(dimension, highestBlockId);
        }
        return null;
    }

    /** Whether Cubature keeps an open world shut: nothing travels into it, and nobody stays in it. */
    private boolean shut(World world) {
        return this.unreadable.containsKey(world.provider.getDimension())
                || (this.highestId >= 0 && !((ICubicWorld) world).isCubicWorld());
    }

    /**
     * The start's one pass over every registered dimension, at the first world a starting server opens: why the
     * server cannot start with the blocks there are, or null when it can. The block ids are the save's by now, and
     * nothing has been written.
     *
     * @param opening its world, the first to open
     * @param saved   that world's saved Cubature data, or null
     */
    @Nullable
    public static String startRefusal(WorldServer opening, @Nullable WorldSavedCubicChunksData saved) {
        Block highest = BlockStateLimit.highestBlock();
        if (highest == null || !BlockStateLimit.passesTheGamesCap(Block.getIdFromBlock(highest))) {
            return null;
        }
        return BlockStateLimit.startRefusal(survey(opening, saved, false), Block.getIdFromBlock(highest),
                String.valueOf(highest.getRegistryName()));
    }

    /**
     * Why the server cannot start with the cubes its saves hold, or null when it can: the overworld's record names a
     * cube format newer than this build reads or a storage format it does not know
     * ({@link WorldSavedCubicChunksData#cubeRefusal}). Every cube provider takes both from that record, and each
     * cubic world would be stopped there as it opens, after the overworld's record is written; this asks first,
     * before anything is written. It refuses only where a cube provider will be made: when the first world, or any
     * other registered dimension by its folder and the configuration, will be cubic. A new world's record is made
     * with this build's cube format and a storage format the configuration has checked, so it is never refused.
     *
     * @param opening        the world that is opening, the first of the start
     * @param saved          its saved Cubature data, or null
     * @param openingIsCubic whether it will be made cubic
     */
    @Nullable
    public static String startCubeRefusal(WorldServer opening, @Nullable WorldSavedCubicChunksData saved, boolean openingIsCubic) {
        if (saved == null || opening.provider.getDimension() != 0) {
            return null; // the cube providers read the overworld's record, and only the overworld's is at hand
        }
        String refusal = saved.cubeRefusal();
        if (refusal == null || openingIsCubic) {
            return refusal;
        }
        Integer[] dimensions = DimensionManager.getStaticDimensionIDs();
        ExclusionSettings settings = CubicChunksConfig.exclusions();
        for (int dimension : dimensions) {
            if (dimension == 0) {
                continue;
            }
            try {
                WorldSavedCubicChunksData its = WorldSavedCubicChunksData.read(folderOf(opening, dimension));
                if (BlockStateLimit.opensCubic(false, opening.getWorldType() instanceof ICubicWorldType,
                        its == null ? null : its.isCubicChunks, ((ICubicWorldSettings) opening.getWorldInfo()).isCubic(),
                        settings.excludes(dimension), settings.forceDimensionExcludes,
                        settings.forceLoadCubicChunks == CubicChunksConfig.ForceCCMode.LOAD_NOT_EXCLUDED,
                        settings.forceLoadCubicChunks == CubicChunksConfig.ForceCCMode.ALWAYS)) {
                    return refusal;
                }
            } catch (RuntimeException | IOException unread) {
                CubicChunks.LOGGER.warn("Dimension {}: its save could not be looked at before it opens, so whether "
                        + "its cubes can be read is known only when it opens", dimension, unread);
            }
        }
        return null;
    }

    /**
     * The same pass for the saves: why the server cannot start with the saves its registered dimensions hold
     * ({@link WorldSavedCubicChunksData#refusal}), or null when it can. The first world has passed that check for
     * itself by now; this looks at every other registered dimension's folder, whatever the block ids are, and
     * nothing has been written.
     *
     * <p>It refuses only what the check of a dimension as it opens would refuse. Whether a dimension will be cubic
     * is taken without its world type's generator, which only its world knows, so one that is cubic by that alone
     * is left to that check, as is one whose folder or saved state cannot be read here.
     *
     * @param opening the world that is opening, the first of the start
     */
    @Nullable
    public static String startSaveRefusal(WorldServer opening) {
        Integer[] dimensions = DimensionManager.getStaticDimensionIDs();
        Arrays.sort(dimensions);
        ExclusionSettings settings = CubicChunksConfig.exclusions();
        java.util.SortedMap<Integer, String> refused = new java.util.TreeMap<>();
        for (int dimension : dimensions) {
            if (dimension == opening.provider.getDimension()) {
                continue;
            }
            try {
                Path folder = folderOf(opening, dimension);
                WorldSavedCubicChunksData saved = WorldSavedCubicChunksData.read(folder);
                boolean cubic = BlockStateLimit.opensCubic(false, opening.getWorldType() instanceof ICubicWorldType,
                        saved == null ? null : saved.isCubicChunks, ((ICubicWorldSettings) opening.getWorldInfo()).isCubic(),
                        settings.excludes(dimension), settings.forceDimensionExcludes,
                        settings.forceLoadCubicChunks == CubicChunksConfig.ForceCCMode.LOAD_NOT_EXCLUDED,
                        settings.forceLoadCubicChunks == CubicChunksConfig.ForceCCMode.ALWAYS);
                String refusal = WorldSavedCubicChunksData.refusal(saved, cubic,
                        saved == null && WorldSavedCubicChunksData.hasTerrain(folder));
                if (refusal != null) {
                    refused.put(dimension, refusal);
                }
            } catch (RuntimeException | IOException unread) {
                CubicChunks.LOGGER.warn("Dimension {}: its save could not be looked at before it opens, so whether "
                        + "this build opens it is known only when it opens", dimension, unread);
            }
        }
        return refused.isEmpty() ? null : WorldSavedCubicChunksData.startRefusal(refused);
    }

    /** A registered dimension's folder in the save of a world of the same server; its provider names it. */
    private static Path folderOf(WorldServer reference, int dimension) {
        Path root = reference.getSaveHandler().getWorldDirectory().toPath();
        String subfolder = DimensionManager.createProviderFor(dimension).getSaveFolder();
        return subfolder == null ? root : root.resolve(subfolder);
    }

    /**
     * The same pass once the server has started, for the dimensions registered since the first: mods register
     * theirs as late as the server's starting event, after the worlds are loaded. The server is told to stop before
     * its first tick, and stopping saves the worlds it holds.
     *
     * @return whether the server was told to stop
     */
    public boolean serverStarted(@Nullable MinecraftServer server) {
        synchronized (this) {
            this.known.clear();
            this.known.addAll(Arrays.asList(DimensionManager.getStaticDimensionIDs()));
        }
        Block highest = BlockStateLimit.highestBlock();
        if (highest == null || !BlockStateLimit.passesTheGamesCap(Block.getIdFromBlock(highest))) {
            return false;
        }
        WorldServer overworld = DimensionManager.getWorld(0);
        if (server == null || overworld == null) {
            return false;
        }
        String refusal = BlockStateLimit.stopAfterStart(survey(overworld, savedOf(overworld), true),
                Block.getIdFromBlock(highest), String.valueOf(highest.getRegistryName()));
        if (refusal == null) {
            this.highestId = Block.getIdFromBlock(highest);
            return false;
        }
        CubicChunks.LOGGER.fatal("Stopping the server: {}", refusal);
        try {
            // Tells the server to stop and, in single player, the client to leave its wait for the server.
            ServerRefusal.stop(refusal);
        } catch (StartupQuery.AbortedException asked) {
            // The stop is asked for. Thrown on from here it would be reported as this mod's crash.
        }
        return true;
    }

    @Nullable
    private static WorldSavedCubicChunksData savedOf(WorldServer world) {
        return (WorldSavedCubicChunksData) world.getPerWorldStorage()
                .getOrLoadData(WorldSavedCubicChunksData.class, "cubicChunksData");
    }

    /**
     * The registered dimensions that will not be cubic, each named with why.
     *
     * @param reference     a world of the server whose saved state is at hand: the one opening, or the overworld
     * @param saved         that world's saved Cubature data, or null
     * @param openAsTheyAre whether a dimension that is open is judged by what it is; false while the first world is
     *                      still opening, when none has been made cubic yet
     */
    private static List<String> survey(WorldServer reference, @Nullable WorldSavedCubicChunksData saved, boolean openAsTheyAre) {
        Integer[] dimensions = DimensionManager.getStaticDimensionIDs();
        Arrays.sort(dimensions);
        List<String> named = new ArrayList<>();
        for (int dimension : dimensions) {
            WorldServer open = openAsTheyAre ? DimensionManager.getWorld(dimension) : null;
            if (open != null && ((ICubicWorld) open).isCubicWorld()) {
                continue;
            }
            String why = why(reference, saved, dimension);
            if (why == null && open != null) {
                why = BlockStateLimit.OPENED_NOT_CUBIC;
            }
            if (why != null) {
                named.add(BlockStateLimit.named(dimension, why));
            }
        }
        return named;
    }

    /**
     * Why a registered dimension will not be cubic, as far as can be told without opening it, or null.
     *
     * <p>A dimension's saved state is read from its folder, which its provider names; a provider is made for that
     * without a world, as the game makes one. Where that fails, or the file cannot be read, the dimension is left to
     * the check as it opens.
     */
    @Nullable
    private static String why(WorldServer reference, @Nullable WorldSavedCubicChunksData saved, int dimension) {
        boolean savedKnown = true;
        Boolean savedCubic = null;
        try {
            WorldSavedCubicChunksData its = saved;
            if (dimension != reference.provider.getDimension()) {
                its = WorldSavedCubicChunksData.read(folderOf(reference, dimension));
            }
            savedCubic = its == null ? null : its.isCubicChunks;
        } catch (RuntimeException | IOException unread) {
            savedKnown = false;
            CubicChunks.LOGGER.warn("Dimension {}: its saved state could not be read before it opens, so "
                    + "whether it is cubic is known only when it opens", dimension, unread);
        }
        ExclusionSettings settings = CubicChunksConfig.exclusions();
        return BlockStateLimit.whyNotCubic(settings.excludes(dimension), savedKnown, savedCubic,
                reference.getWorldType() instanceof ICubicWorldType,
                ((ICubicWorldSettings) reference.getWorldInfo()).isCubic(), settings.forceDimensionExcludes,
                settings.forceLoadCubicChunks == CubicChunksConfig.ForceCCMode.LOAD_NOT_EXCLUDED,
                settings.forceLoadCubicChunks == CubicChunksConfig.ForceCCMode.ALWAYS);
    }

    /**
     * A world that was made without the capabilities event never became cubic, and Cubature has not looked at it:
     * the check a world gets as it opens is made here instead.
     */
    @SubscribeEvent
    public void onWorldLoad(WorldEvent.Load event) {
        World loaded = event.getWorld();
        if (loaded.isRemote || !(loaded instanceof WorldServer) || !this.seen.add(loaded)) {
            return;
        }
        WorldServer world = (WorldServer) loaded;
        Block highest = BlockStateLimit.highestBlock();
        if (highest == null || ((ICubicWorld) world).isCubicWorld()) {
            return;
        }
        int highestBlockId = Block.getIdFromBlock(highest);
        String name = String.valueOf(highest.getRegistryName());
        int dimension = world.provider.getDimension();
        switch (BlockStateLimit.onOpen(false, highestBlockId, BlockStateLimit.serverRunning())) {
            case REFUSE_START:
                String refusal = BlockStateLimit.unseenRefusal(dimension, highestBlockId, name);
                CubicChunks.LOGGER.fatal("Refusing to open dimension {}: {}", dimension, refusal);
                // Out of the server's worlds, so that the stop does not save it; the others are sound.
                DimensionManager.setWorld(dimension, null, world.getMinecraftServer());
                ServerRefusal.stop(refusal);
                break;
            case CLOSE_TO_TRAVEL:
                openedNotCubic(world.getMinecraftServer(), dimension, highestBlockId, name);
                break;
            default:
                break;
        }
    }

    @SubscribeEvent
    public void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        arrived(event.player, "at login");
    }

    @SubscribeEvent
    public void onPlayerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        arrived(event.player, "after a change of dimension");
    }

    @SubscribeEvent
    public void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        arrived(event.player, "after a respawn");
    }

    /** The game is still in the middle of putting the player where they are: they are looked at on the next tick. */
    private void arrived(EntityPlayer player, String how) {
        if (!(player instanceof EntityPlayerMP) || !shut(player.world)) {
            return;
        }
        synchronized (this) {
            this.arrivals.put((EntityPlayerMP) player, how);
        }
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        int highest = this.highestId;
        if (event.phase != TickEvent.Phase.END || (highest < 0 && this.unreadable.isEmpty())
                || !BlockStateLimit.serverRunning()) {
            return;
        }
        MinecraftServer server = FMLCommonHandler.instance().getMinecraftServerInstance();
        if (server == null) {
            return;
        }
        Map<EntityPlayerMP, String> arrived;
        synchronized (this) {
            arrived = this.arrivals.isEmpty() ? Collections.emptyMap() : new LinkedHashMap<>(this.arrivals);
            this.arrivals.clear();
        }
        arrived.forEach((player, how) -> moveOut(server, player, how, highest));
        if (++this.ticks % SWEEP_TICKS != 0) {
            return;
        }
        if (highest >= 0) {
            warnOfNewDimensions(server, highest);
        }
        // A mod that moves a player with the player list's own methods fires no event: such a player is found here.
        for (EntityPlayerMP player : new ArrayList<>(server.getPlayerList().getPlayers())) {
            moveOut(server, player, "found there", highest);
        }
        unloadEmpty();
    }

    /**
     * Moves a player who is in a dimension Cubature keeps shut to the overworld's spawn point. The move that brought
     * them there was not stopped: this is after the fact.
     */
    private void moveOut(MinecraftServer server, EntityPlayerMP player, String how, int highest) {
        if (player.connection == null || !server.getPlayerList().getPlayers().contains(player) || !player.isEntityAlive()) {
            return; // gone, replaced by a respawn, or dead: a respawn brings them back here
        }
        WorldServer from = player.getServerWorld();
        int dimension = from.provider.getDimension();
        if (!shut(from) || dimension == 0) {
            return;
        }
        WorldServer overworld = server.getWorld(0);
        if (overworld == null || shut(overworld)) {
            return; // nowhere to move them; a server with such an overworld did not start
        }
        player.changeDimension(0, TO_SPAWN);
        if (player.dimension != 0) {
            // Something cancelled the travel. The player list's own move asks nobody.
            server.getPlayerList().transferPlayerToDimension(player, 0, TO_SPAWN);
        }
        boolean unread = this.unreadable.containsKey(dimension);
        CubicChunks.LOGGER.warn("Moved {} out of dimension {}, which {} ({}), to the overworld", player.getName(),
                dimension, unread ? "holds a save this build does not open" : "is not cubic", how);
        player.sendMessage(new TextComponentString(unread ? WorldSavedCubicChunksData.movedOut(dimension)
                : BlockStateLimit.movedOut(dimension, highest)));
    }

    /** Warns the log and the operators of each dimension registered since the last look that would not be cubic. */
    private void warnOfNewDimensions(MinecraftServer server, int highest) {
        List<Integer> registered = Arrays.asList(DimensionManager.getStaticDimensionIDs());
        List<Integer> added = new ArrayList<>();
        synchronized (this) {
            this.known.retainAll(registered);
            for (Integer dimension : registered) {
                if (this.known.add(dimension)) {
                    added.add(dimension);
                }
            }
        }
        WorldServer overworld = DimensionManager.getWorld(0);
        if (added.isEmpty() || overworld == null) {
            return;
        }
        Collections.sort(added);
        WorldSavedCubicChunksData saved = savedOf(overworld);
        for (int dimension : added) {
            if (DimensionManager.getWorld(dimension) != null) {
                continue; // open already: its opening said what it is
            }
            String why = why(overworld, saved, dimension);
            if (why != null) {
                String text = BlockStateLimit.registeredWhileRunning(dimension, why, highest);
                CubicChunks.LOGGER.warn(text);
                tellOperators(server, text);
            }
        }
    }

    /**
     * Asks the game to unload each world Cubature keeps shut that has had nobody in it since the last sweep. Left to
     * itself the game unloads an empty dimension only once it holds no chunk, and a chunk a mod loaded there may
     * stay. The game does not unload a dimension that keeps its spawn loaded or has chunks a mod holds loaded.
     */
    private void unloadEmpty() {
        Set<Integer> empty = new HashSet<>();
        for (WorldServer world : DimensionManager.getWorlds()) {
            if (this.unreadable.containsKey(world.provider.getDimension())) {
                world.disableLevelSaving = true; // the game's save-on command turns it back on for every world
            }
            if (!shut(world) || !world.playerEntities.isEmpty()) {
                continue;
            }
            int dimension = world.provider.getDimension();
            empty.add(dimension);
            if (this.emptyAtLastSweep.contains(dimension) && !DimensionManager.isWorldQueuedToUnload(dimension)) {
                DimensionManager.unloadWorld(dimension);
                if (DimensionManager.isWorldQueuedToUnload(dimension)) {
                    CubicChunks.LOGGER.info("Dimension {} {} and nobody is in it: asked the game to unload it", dimension,
                            this.unreadable.containsKey(dimension) ? "holds a save this build does not open" : "is not cubic");
                }
            }
        }
        this.emptyAtLastSweep = empty;
    }

    private static void tellOperators(MinecraftServer server, String text) {
        for (EntityPlayerMP player : server.getPlayerList().getPlayers()) {
            if (server.getPlayerList().canSendCommands(player.getGameProfile())) {
                player.sendMessage(new TextComponentString(text));
            }
        }
    }
}
