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
package io.github.opencubicchunks.cubicchunks.core;

import com.google.common.collect.ImmutableList;
import io.github.opencubicchunks.cubicchunks.api.util.IntRange;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorld;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorldServer;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorldType;
import io.github.opencubicchunks.cubicchunks.api.worldgen.ClientPreviewOffer;
import io.github.opencubicchunks.cubicchunks.api.worldgen.IClientTerrainPreviewOffer;
import io.github.opencubicchunks.cubicchunks.api.worldgen.ICubeGenerator;
import io.github.opencubicchunks.cubicchunks.api.worldgen.WorldBuildPool;
import io.github.opencubicchunks.cubicchunks.api.worldgen.WorldDerivedDataDirectory;
import io.github.opencubicchunks.cubicchunks.core.server.delivery.GeneratorBuildPool;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.ICubicWorldInternal;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.ICubicWorldSettings;
import io.github.opencubicchunks.cubicchunks.core.network.PacketClientPreview;
import io.github.opencubicchunks.cubicchunks.core.network.PacketCubicWorldData;
import io.github.opencubicchunks.cubicchunks.core.network.PacketDispatcher;
import io.github.opencubicchunks.cubicchunks.core.server.DimensionGuard;
import io.github.opencubicchunks.cubicchunks.core.server.SpawnCubes;
import io.github.opencubicchunks.cubicchunks.core.server.PlayerCubeMap;
import io.github.opencubicchunks.cubicchunks.core.server.chunkio.ICubeIO;
import io.github.opencubicchunks.cubicchunks.core.world.BlockStateLimit;
import io.github.opencubicchunks.cubicchunks.core.world.ICubeProviderInternal;
import io.github.opencubicchunks.cubicchunks.core.world.WorldSavedCubicChunksData;
import io.github.opencubicchunks.cubicchunks.core.world.farview.FarViewServer;
import io.github.opencubicchunks.cubicchunks.core.world.provider.ICubicWorldProvider;
import io.github.opencubicchunks.cubicchunks.core.worldgen.SharedTerrainPreviews;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldServerMulti;
import net.minecraft.world.WorldType;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraft.world.storage.ISaveHandler;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.event.AttachCapabilitiesEvent;
import net.minecraftforge.event.entity.EntityJoinWorldEvent;
import net.minecraftforge.event.entity.EntityTravelToDimensionEvent;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.PlayerEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.relauncher.Side;

import java.io.File;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import javax.annotation.ParametersAreNonnullByDefault;

@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
public class CommonEventHandler {
    /** How often, in ticks, an entity that keeps asking is told that its travel is refused. */
    private static final int TRAVEL_REFUSAL_TICKS = 100;
    /** The tick of its own life at which each entity was last told so. */
    private final Map<Entity, Integer> travelRefusedAt = new WeakHashMap<>();

    @SubscribeEvent
    public void onDerivedDataDirectoryRequest(WorldDerivedDataDirectory.Request event) {
        World world = event.getWorld();
        try {
            ISaveHandler saveHandler = world.getSaveHandler();
            if (saveHandler == null) return;
            File saveDirectory = saveHandler.getWorldDirectory();
            if (saveDirectory != null)
                event.offer(DerivedDataDirectory.resolve(saveDirectory.toPath()));
        } catch (InvalidPathException | SecurityException unavailable) {
            event.offer(null);
        }
    }

    @SubscribeEvent
    public void onBuildPoolRequest(WorldBuildPool.Request event) {
        event.offer(GeneratorBuildPool.request(event.getWorld()));
    }

    @SubscribeEvent
    public void onBuildPoolAbandoned(WorldBuildPool.Abandoned event) {
        GeneratorBuildPool.abandon(event.getWorld());
    }

    @SubscribeEvent // this event is fired early enough to replace world with cubic chunks without any issues
    public void onWorldAttachCapabilities(AttachCapabilitiesEvent<World> evt) {
        if (evt.getObject().isRemote || !(evt.getObject() instanceof WorldServer)) {
            return; // we will send packet to the client when it joins, client shouldn't change world types as it wants
        }
        WorldServer world = (WorldServer) evt.getObject();
        try {
            initializeCubicWorld(world);
        } catch (RuntimeException | Error failure) {
            try { GeneratorBuildPool.close(world); }
            catch (RuntimeException | Error cleanup) { if (cleanup != failure) failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private void initializeCubicWorld(WorldServer world) {
        // From here on Cubature has looked at this world: one that never comes here is checked as it loads.
        DimensionGuard.INSTANCE.seen(world);
        WorldSavedCubicChunksData savedData =
                (WorldSavedCubicChunksData) world.getPerWorldStorage().getOrLoadData(WorldSavedCubicChunksData.class, "cubicChunksData");
        boolean ccWorldType = world.getWorldType() instanceof ICubicWorldType;
        boolean ccGenerator = ccWorldType && ((ICubicWorldType) world.getWorldType()).hasCubicGeneratorForWorld(world);
        // The settings the server has held since its start: what a dimension opens as does not change while it runs.
        ExclusionSettings settings = CubicChunksConfig.exclusions();
        boolean excludeCC = settings.excludes(world.provider.getDimension());
        // ERROR := CC_GEN AND NOT(CC_TYPE);
        boolean impossible = ccGenerator && !ccWorldType;
        if (impossible) {
            throw new Error("Trying to use cubic chunks generator without cubic chunks world type.");
        }
        // IS_CC := CC_GEN OR CC_TYPE AND NOT(EXCLUDED) OR SAVED_CC AND NOT(EXCLUDED) OR SAVED_CC AND NOT(F_EX)
        //          OR CC_NEW AND NOT(EXCLUDED), and the two forced modes: the one rule, in BlockStateLimit.opensCubic.
        boolean isCC = BlockStateLimit.opensCubic(ccGenerator, ccWorldType,
                savedData == null ? null : savedData.isCubicChunks, ((ICubicWorldSettings) world.getWorldInfo()).isCubic(),
                excludeCC, settings.forceDimensionExcludes,
                settings.forceLoadCubicChunks == CubicChunksConfig.ForceCCMode.LOAD_NOT_EXCLUDED,
                settings.forceLoadCubicChunks == CubicChunksConfig.ForceCCMode.ALWAYS);

        // Before anything is written: a world this build cannot read is refused with its files as they were.
        java.nio.file.Path folder = world.getSaveHandler().getWorldDirectory().toPath();
        if (world.provider.getSaveFolder() != null) {
            folder = folder.resolve(world.provider.getSaveFolder());
        }
        String refusal = WorldSavedCubicChunksData.refusal(savedData, isCC,
                savedData == null && WorldSavedCubicChunksData.hasTerrain(folder));
        if (refusal != null && BlockStateLimit.serverRunning()) {
            // A running server goes on, with its other worlds and what they have not saved. The dimension opens as
            // the game's own with its saving off, nothing of Cubature's is written, and DimensionGuard keeps everything out.
            DimensionGuard.INSTANCE.openedUnreadable(world, refusal);
            GeneratorBuildPool.close(world);
            return;
        }
        if (refusal != null && DimensionManager.getIDs().length > 1) {
            // Not the first world of the start, which is alone in the server as it opens.
            refusal = WorldSavedCubicChunksData.ofALaterDimension(world.provider.getDimension(), refusal);
        }
        // A dimension refused for itself, by its save or for the blocks there are: the dimensions that opened
        // before it are sound. The first world of a start has none before it.
        boolean othersAreSound = refusal != null;
        boolean ofTheStart = false;
        if (refusal == null && BlockStateLimit.startPassDue()) {
            // The first world of a start: every registered dimension is looked at, before anything is written.
            // The cubes the overworld's record names first, then each dimension's save, whatever the block ids
            // are, and then whether it will be cubic.
            refusal = DimensionGuard.startCubeRefusal(world, savedData, isCC && !shouldSkipWorld(world));
            if (refusal == null) {
                refusal = DimensionGuard.startSaveRefusal(world);
            }
            if (refusal == null) {
                refusal = DimensionGuard.startRefusal(world, savedData);
            }
            ofTheStart = refusal != null;
        }
        if (refusal == null) {
            // A world that will not run cubic, by its settings or because its classes are not ones Cubature
            // takes over, is the game's own, and cannot hold a block id above the game's own cap. A starting
            // server opens every registered dimension, so the start is refused. A running server goes on, with
            // its other worlds and what they have not saved: the dimension opens as the game's own, and
            // onTravelToDimension keeps everything out of it.
            Block highest = BlockStateLimit.highestBlock();
            if (highest != null) {
                int highestId = Block.getIdFromBlock(highest);
                String name = String.valueOf(highest.getRegistryName());
                int dimension = world.provider.getDimension();
                switch (BlockStateLimit.onOpen(isCC && !shouldSkipWorld(world), highestId, BlockStateLimit.serverRunning())) {
                    case REFUSE_START:
                        refusal = BlockStateLimit.refusal(false, dimension, highestId, name);
                        othersAreSound = true;
                        break;
                    case CLOSE_TO_TRAVEL:
                        DimensionGuard.INSTANCE.openedNotCubic(world.getMinecraftServer(), dimension, highestId, name);
                        break;
                    default:
                        break;
                }
            }
        }
        if (refusal == null && world.provider.getDimension() == 0) {
            // The overworld opens first: every carrier's kinds are numbered by this world before any cube is read.
            // Last of the checks, since it may write the world's kind tables: a start refused above writes nothing.
            refusal = io.github.opencubicchunks.cubicchunks.core.world.kind.KindWorlds.open(
                    world.getSaveHandler().getWorldDirectory().toPath());
        }
        if (refusal != null) {
            if (ofTheStart) {
                CubicChunks.LOGGER.fatal("Refusing to start: {}", refusal);
            } else {
                CubicChunks.LOGGER.fatal("Refusing to open dimension {}: {}", world.provider.getDimension(), refusal);
            }
            // The abort stops the server, and stopping saves every world the server holds, level.dat included,
            // clearing disableLevelSaving first; so the worlds leave the server's list and a refused start saves
            // nothing. Where only this dimension is at fault, only it leaves the list: the overworld opened before
            // it and has begun its spawn area, and is saved whole, level.dat and seed included, and not in part.
            for (Integer dimension : DimensionManager.getIDs()) {
                if (!othersAreSound || dimension == world.provider.getDimension()) {
                    DimensionManager.setWorld(dimension, null, world.getMinecraftServer());
                }
            }
            io.github.opencubicchunks.cubicchunks.core.server.ServerRefusal.stop(refusal);
        }

        if (savedData == null) {
            int minY = CubicChunksConfig.defaultMinHeight;
            int maxY = CubicChunksConfig.defaultMaxHeight;
            if (world.provider.getDimension() != 0) {
                WorldSavedCubicChunksData overworld = (WorldSavedCubicChunksData) DimensionManager
                        .getWorld(0).getPerWorldStorage().getOrLoadData(WorldSavedCubicChunksData.class, "cubicChunksData");
                if (overworld != null) {
                    minY = overworld.minHeight;
                    maxY = overworld.maxHeight;
                }
            }
            savedData = new WorldSavedCubicChunksData("cubicChunksData", isCC, minY, maxY);
        }
        savedData.markDirty();
        world.getPerWorldStorage().setData("cubicChunksData", savedData);
        world.getPerWorldStorage().saveAllData();

        if (!isCC) {
            GeneratorBuildPool.close(world);
            return;
        }

        if (shouldSkipWorld(world)) {
            CubicChunks.LOGGER.info("Skipping world " + world + " with type " + world.getWorldType() + " due to potential "
                    + "compatibility issues");
            GeneratorBuildPool.close(world);
            return;
        }
        CubicChunks.LOGGER.info("Initializing world " + world + " with type " + world.getWorldType());

        IntRange generationRange = new IntRange(0, ((ICubicWorldProvider) world.provider).getOriginalActualHeight());
        WorldType type = world.getWorldType();
        if (type instanceof ICubicWorldType && ((ICubicWorldType) type).hasCubicGeneratorForWorld(world)) {
            generationRange = ((ICubicWorldType) type).calculateGenerationHeightRange(world);
        }

        int minHeight = savedData.minHeight;
        int maxHeight = savedData.maxHeight;
        ((ICubicWorldInternal.Server) world).initCubicWorldServer(new IntRange(minHeight, maxHeight), generationRange);
    }

    /**
     * Keeps everything out of a dimension Cubature keeps shut: one that is not cubic once a block id passes the
     * game's cap, since such a world keeps block ids only up to that cap, and one whose save this build does not
     * open. The game opens the dimension to move the entity there; this opens it first, to ask what it is, and
     * cancels the move when it is shut. A dimension that opened under this running server and was shut is not
     * opened again to be asked.
     */
    @SubscribeEvent
    public void onTravelToDimension(EntityTravelToDimensionEvent event) {
        Entity entity = event.getEntity();
        if (entity.world.isRemote || entity.getServer() == null) {
            return;
        }
        int dimension = event.getDimension();
        if (!DimensionManager.isDimensionRegistered(dimension)) {
            return; // the game answers for a dimension there is not
        }
        String refusal = DimensionGuard.INSTANCE.travelRefusal(entity.getServer(), dimension);
        if (refusal == null) {
            return;
        }
        event.setCanceled(true);
        // An end portal asks again every tick an entity stands in it: say it once in a while.
        Integer told = travelRefusedAt.get(entity);
        if (told != null && entity.ticksExisted - told < TRAVEL_REFUSAL_TICKS && entity.ticksExisted >= told) {
            return;
        }
        travelRefusedAt.put(entity, entity.ticksExisted);
        CubicChunks.LOGGER.warn("Refused {} travel into dimension {}: {}", entity.getName(), dimension, refusal);
        if (entity instanceof EntityPlayerMP) {
            entity.sendMessage(new TextComponentString(refusal));
        }
    }

    @SubscribeEvent
    public void onWorldServerTick(TickEvent.WorldTickEvent evt) {
        WorldServer world = (WorldServer) evt.world;
        //Forge (at least version 11.14.3.1521) doesn't call this event for client world.
        if (evt.phase == TickEvent.Phase.END && ((ICubicWorld) world).isCubicWorld() && evt.side == Side.SERVER) {
            ((ICubicWorldInternal) world).tickCubicWorld();
        }
    }

    @SubscribeEvent
    public void onPlayerJoinWorld(EntityJoinWorldEvent evt) {
        if (evt.getEntity() instanceof EntityPlayerMP && ((ICubicWorld) evt.getWorld()).isCubicWorld()) {
            PacketDispatcher.sendTo(new PacketCubicWorldData((WorldServer) evt.getWorld()), (EntityPlayerMP) evt.getEntity());
            offerClientPreview((WorldServer) evt.getWorld(), (EntityPlayerMP) evt.getEntity());
            FarViewServer.INSTANCE.joined((WorldServer) evt.getWorld(), (EntityPlayerMP) evt.getEntity());
        }
    }

    @SubscribeEvent
    public void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent evt) {
        if (evt.player instanceof EntityPlayerMP) {
            FarViewServer.INSTANCE.left((EntityPlayerMP) evt.player);
        }
    }

    /** The far view's index is saved with its world (docs/CHANGE-BUS.md, milestone 3). */
    @SubscribeEvent
    public void onWorldSave(WorldEvent.Save event) {
        if (!event.getWorld().isRemote) {
            FarViewServer.INSTANCE.worldSaved(event.getWorld());
        }
    }

    /**
     * Sends what the player's client needs to build the world's terrain preview itself, when the
     * generator offers it (docs/CUBE-SOURCE.md, section 8). A server that keeps its seed to itself
     * sends only that fact.
     */
    private static void offerClientPreview(WorldServer world, EntityPlayerMP player) {
        if (!(world instanceof ICubicWorldServer)) {
            return;
        }
        ICubeGenerator generator = ((ICubicWorldServer) world).getCubeGenerator();
        if (!(generator instanceof IClientTerrainPreviewOffer)) {
            return;
        }
        ClientPreviewOffer offer = ((IClientTerrainPreviewOffer) generator).clientPreviewOffer();
        if (offer != null) {
            PacketDispatcher.sendTo(new PacketClientPreview(world.provider.getDimension(),
                    CubicChunksConfig.sendSeedForClientPreview ? offer : null), player);
        }
    }

    /** Before anything else closes: the client stops sampling a generator this world is about to close. */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onWorldUnloadFirst(WorldEvent.Unload event) {
        if (!event.getWorld().isRemote) {
            SharedTerrainPreviews.withdraw(event.getWorld());
        }
    }

    @SuppressWarnings("unchecked")
    private final List<Class<?>> allowedServerWorldClasses = ImmutableList.copyOf(new Class[]{
            WorldServer.class,
            WorldServerMulti.class
    });

    @SuppressWarnings("unchecked")
    private final List<Class<? extends IChunkProvider>> allowedServerChunkProviderClasses = ImmutableList.copyOf(new Class[]{
            ChunkProviderServer.class
    });

    private boolean shouldSkipWorld(World world) {
        return !allowedServerWorldClasses.contains(world.getClass())
                || !allowedServerChunkProviderClasses.contains(world.getChunkProvider().getClass());
    }

    @SubscribeEvent
    public void onWorldUnload(WorldEvent.Unload event) {
        if (event.getWorld().isRemote) return;
        try {
            ICubicWorld world = (ICubicWorld) event.getWorld();
            if (!world.isCubicWorld()) return;
            ((ICubicWorldInternal.Server) world).closeCubeHolds();
            FarViewServer.INSTANCE.worldUnloaded(event.getWorld());

            try {
                if (event.getWorld() instanceof WorldServer server && server.getPlayerChunkMap() instanceof PlayerCubeMap map)
                    map.arrivals().close();
            } finally {
                try {
                    if (world.getCubeCache() instanceof io.github.opencubicchunks.cubicchunks.core.server.CubeProviderServer) {
                        ((io.github.opencubicchunks.cubicchunks.core.server.CubeProviderServer) world.getCubeCache()).closeConcurrentGeneration();
                    }
                } finally {
                    ICubeIO io = ((ICubeProviderInternal.Server) world.getCubeCache()).getCubeIO();
                    try {
                        io.close();
                    } catch (IOException e) {
                        CubicChunks.LOGGER.catching(e);
                    }
                }
            }
        } finally {
            GeneratorBuildPool.close(event.getWorld());
        }
    }
}
