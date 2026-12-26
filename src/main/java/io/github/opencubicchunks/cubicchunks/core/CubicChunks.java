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

import static io.github.opencubicchunks.cubicchunks.core.util.ReflectionUtil.cast;

import io.github.opencubicchunks.cubicchunks.api.change.ChangeApi;
import io.github.opencubicchunks.cubicchunks.core.world.change.WorldChangeBus;
import io.github.opencubicchunks.cubicchunks.api.world.storage.ICubicStorage;
import io.github.opencubicchunks.cubicchunks.api.world.storage.StorageFormatProviderBase;
import io.github.opencubicchunks.cubicchunks.api.worldgen.VanillaCompatibilityGeneratorProviderBase;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.ICubicWorldSettings;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.core.common.IIntegratedServer;
import io.github.opencubicchunks.cubicchunks.core.client.ClientEventHandler;
import io.github.opencubicchunks.cubicchunks.core.client.RendererRequirement;
import io.github.opencubicchunks.cubicchunks.core.network.PacketDispatcher;
import io.github.opencubicchunks.cubicchunks.core.network.ProtocolVersions;
import io.github.opencubicchunks.cubicchunks.core.server.TickDiagnostics;
import io.github.opencubicchunks.cubicchunks.core.server.WordResend;
import io.github.opencubicchunks.cubicchunks.core.server.delivery.ServerDeliveryMode;
import io.github.opencubicchunks.cubicchunks.core.server.delivery.GeneratorBuildPool;
import io.github.opencubicchunks.cubicchunks.core.server.chunkio.RegionsCubeStorage;
import io.github.opencubicchunks.cubicchunks.core.world.WorldSavedCubicChunksData;
import io.github.opencubicchunks.cubicchunks.core.util.SideUtils;
import io.github.opencubicchunks.cubicchunks.core.world.type.VanillaCubicWorldType;
import io.github.opencubicchunks.cubicchunks.core.worldgen.WorldgenHangWatchdog;
import io.github.opencubicchunks.cubicchunks.core.worldgen.generator.vanilla.VanillaCompatibilityGenerator;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.world.World;
import net.minecraft.world.gen.IChunkGenerator;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.ICrashCallable;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.Mod.EventHandler;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.event.FMLServerAboutToStartEvent;
import net.minecraftforge.fml.common.event.FMLServerStartingEvent;
import net.minecraftforge.fml.common.event.FMLServerStoppedEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.network.NetworkCheckHandler;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.internal.NetworkModHolder;
import net.minecraftforge.fml.common.versioning.VersionRange;
import net.minecraftforge.fml.relauncher.Side;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
@Mod(modid = CubicChunks.MODID, useMetadata = true)
@Mod.EventBusSubscriber
public class CubicChunks {
    public static final int MAX_RENDER_DISTANCE = 64;
    // Versions newer than current are only checked on the other side: see ProtocolVersions, which holds the floor.
    public static final VersionRange SUPPORTED_SERVER_VERSIONS = ProtocolVersions.accepted();
    public static final VersionRange SUPPORTED_CLIENT_VERSIONS = ProtocolVersions.accepted();

    public static final int MIN_SUPPORTED_BLOCK_Y = Integer.MIN_VALUE + 4096;
    public static final int MAX_SUPPORTED_BLOCK_Y = Integer.MAX_VALUE - 4095;

    public static final boolean DEBUG_ENABLED = System.getProperty("cubicchunks.debug", "false").equalsIgnoreCase("true");
    public static final String MODID = "cubicchunks";

    @Nonnull
    public static Logger LOGGER = LogManager.getLogger("EarlyCubicChunks");//use some logger even before it's set. useful for unit tests

    private static final String MOD_VERSION;

    static {
        String implementationVersion = CubicChunks.class.getPackage().getImplementationVersion();
        if (implementationVersion == null) {
            LOGGER.error("No implementation version! If this is dev environment, this is normal");
            implementationVersion = "9999.9999.9999.9";
        }
        MOD_VERSION = implementationVersion;
    }
    @EventHandler
    public void preInit(FMLPreInitializationEvent e) {
        LOGGER = e.getModLog();
        ChangeApi.install(WorldChangeBus.INSTANCE);
        io.github.opencubicchunks.cubicchunks.api.world.word.BlockWords.install(
                io.github.opencubicchunks.cubicchunks.core.world.cube.BlockWordsBackend.INSTANCE);
        // The client draws cubic worlds only through a renderer that takes over the game's chunk system: without
        // Quadrature, loading stops here unless -Dcubature.clientWithoutRenderer=true, under which the game's renderer
        // draws only heights 0 to 255 of a cubic world.
        SideUtils.runForClient(() -> RendererRequirement::check);

        FMLCommonHandler.instance().registerCrashCallable(new ICrashCallable() {
            @Override public String getLabel() {
                return "CubicChunks WorldGen Hang Watchdog samples";
            }

            @Override public String call() throws Exception {
                String message = WorldgenHangWatchdog.getCrashInfo();
                if (message == null) {
                    return "(no data)";
                }
                return message;
            }
        });
        VanillaCubicWorldType.create();
        LOGGER.debug("Registered world types");

        // we have to redo the check for network compatibility because it depends on config
        // and config is done after forge does the check
        NetworkModHolder holder = NetworkRegistry.INSTANCE.registry().get(Loader.instance().activeModContainer());
        holder.testVanillaAcceptance();
    }

    @EventHandler
    public void init(FMLInitializationEvent event) {
        MinecraftForge.EVENT_BUS.register(new CommonEventHandler());
        MinecraftForge.EVENT_BUS.register(new WordResend());
        MinecraftForge.EVENT_BUS.register(io.github.opencubicchunks.cubicchunks.core.server.DimensionGuard.INSTANCE);
        SideUtils.runForClient(() -> () -> MinecraftForge.EVENT_BUS.register(new ClientEventHandler()));
        SideUtils.runForClient(() -> () -> {
            io.github.opencubicchunks.cubicchunks.core.client.source.ClientCubeSource source =
                    io.github.opencubicchunks.cubicchunks.core.client.source.ClientCubeSource.INSTANCE;
            io.github.opencubicchunks.cubicchunks.api.client.CubeSource.install(source);
            MinecraftForge.EVENT_BUS.register(source);
            if (io.github.opencubicchunks.cubicchunks.core.client.source.CubeSourceCheck.ENABLED) {
                io.github.opencubicchunks.cubicchunks.core.client.source.CubeSourceCheck check =
                        new io.github.opencubicchunks.cubicchunks.core.client.source.CubeSourceCheck();
                MinecraftForge.EVENT_BUS.register(check);
                source.setListener(check);
            }
        });
        PacketDispatcher.registerPackets();
    }

    @EventHandler
    public void serverStarting(FMLServerStartingEvent evt) {
        CubicChunksConfig.registerCommands(evt);
        LOGGER.info("Effective server cube view distances: horizontal={} vertical={}",
                evt.getServer().getPlayerList().getViewDistance(),
                ((io.github.opencubicchunks.cubicchunks.core.server.ICubicPlayerList)evt.getServer().getPlayerList()).getVerticalViewDistance());
    }

    /**
     * Every registered dimension has opened. Mods register dimensions as late as the server's starting event, so
     * the registered dimensions are gone over once more: with one that would not be cubic the server stops here,
     * before its first tick. Otherwise what opens from here on opens under a running server.
     */
    @EventHandler
    public void onServerStarted(net.minecraftforge.fml.common.event.FMLServerStartedEvent event) {
        if (!io.github.opencubicchunks.cubicchunks.core.server.DimensionGuard.INSTANCE.serverStarted(
                net.minecraftforge.fml.common.FMLCommonHandler.instance().getMinecraftServerInstance())) {
            io.github.opencubicchunks.cubicchunks.core.world.BlockStateLimit.serverStarted();
        }
    }

    @EventHandler
    public void onServerAboutToStart(FMLServerAboutToStartEvent event) {
        TickDiagnostics.reset();
        // Before any world opens: what decides which dimensions are cubic is held as it is until the server stops.
        CubicChunksConfig.serverAboutToStart();
        io.github.opencubicchunks.cubicchunks.core.server.ServerRefusal.serverAboutToStart();
        io.github.opencubicchunks.cubicchunks.core.world.BlockStateLimit.serverStopped();
        io.github.opencubicchunks.cubicchunks.core.server.DimensionGuard.INSTANCE.reset();
        io.github.opencubicchunks.cubicchunks.core.world.BlockStateLimit.check();
        io.github.opencubicchunks.cubicchunks.core.worldgen.SharedTerrainPreviews.serverStarting();
        // Before any pool is made: every pool of this server is sized from the one budget.
        io.github.opencubicchunks.cubicchunks.core.server.delivery.ServerWorkBudget.serverStarting(
                event.getServer().isDedicatedServer() ? 0
                        : io.github.opencubicchunks.cubicchunks.core.server.delivery.ServerWorkBudget.clientThreads(
                                CubicChunksConfig.clientPreviewThreads, CubicChunksConfig.clientBuildThreads));
        GeneratorBuildPool.serverStarting(event.getServer());
        // Before any world is built: every dimension of this server shares the mode.
        ServerDeliveryMode.resolve();
        io.github.opencubicchunks.cubicchunks.core.world.farview.FarViewServer.INSTANCE.serverStarting(event.getServer());
        SideUtils.runForSide(
                () -> () -> {
                    IIntegratedServer integratedServer = cast(event.getServer());
                    ICubicWorldSettings settings = cast(integratedServer.getWorldSettings());
                    if (settings.isCubic()) {
                        event.getServer().setBuildLimit(CubicChunks.MAX_SUPPORTED_BLOCK_Y);
                    }
                },
                () -> () -> {
                    // no-op, done by mixin
                }
        );
    }

    /** Before the server saves and closes its worlds: a client sharing a generator stops sampling it. */
    @EventHandler
    public void onServerStopping(net.minecraftforge.fml.common.event.FMLServerStoppingEvent event) {
        // The server has ticked its last: the ticks since the last tick-cost line get a line of their own.
        TickDiagnostics.logLastWindow();
        // Before the stop saves the worlds: one whose save this build does not open leaves without being saved.
        io.github.opencubicchunks.cubicchunks.core.server.DimensionGuard.INSTANCE.serverStopping(
                net.minecraftforge.fml.common.FMLCommonHandler.instance().getMinecraftServerInstance());
        io.github.opencubicchunks.cubicchunks.core.worldgen.SharedTerrainPreviews.withdrawAll();
        for (net.minecraft.world.WorldServer world : net.minecraftforge.common.DimensionManager.getWorlds()) {
            if (world.getChunkProvider() instanceof io.github.opencubicchunks.cubicchunks.core.server.CubeProviderServer) {
                ((io.github.opencubicchunks.cubicchunks.core.server.CubeProviderServer) world.getChunkProvider())
                        .markBlockEntityCubesForTheLastSave();
            }
        }
        if (io.github.opencubicchunks.cubicchunks.core.lighting.LightChecksum.DUMP != null) {
            for (net.minecraft.world.WorldServer world : net.minecraftforge.common.DimensionManager.getWorlds()) {
                if (world.getChunkProvider() instanceof io.github.opencubicchunks.cubicchunks.core.server.CubeProviderServer) {
                    io.github.opencubicchunks.cubicchunks.core.lighting.LightChecksum.dump("server",
                            world.provider.getDimension(),
                            ((io.github.opencubicchunks.cubicchunks.core.server.CubeProviderServer) world.getChunkProvider())
                                    .loadedCubes());
                    if (world.getPlayerChunkMap() instanceof io.github.opencubicchunks.cubicchunks.core.server.PlayerCubeMap) {
                        io.github.opencubicchunks.cubicchunks.core.server.PlayerCubeMap map =
                                (io.github.opencubicchunks.cubicchunks.core.server.PlayerCubeMap) world.getPlayerChunkMap();
                        io.github.opencubicchunks.cubicchunks.core.lighting.LightChecksum.dumpLightAfterSend(
                                world.provider.getDimension(), map.lightAfterSend(), map.lightDeliveryTotals());
                    }
                }
            }
        }
    }

    @EventHandler
    public void onServerStopped(FMLServerStoppedEvent event) {
        io.github.opencubicchunks.cubicchunks.core.world.kind.KindWorlds.close();
        io.github.opencubicchunks.cubicchunks.core.world.BlockStateLimit.serverStopped();
        io.github.opencubicchunks.cubicchunks.core.server.DimensionGuard.INSTANCE.reset();
        CubicChunksConfig.serverStopped();
        try {
            io.github.opencubicchunks.cubicchunks.core.world.farview.FarViewServer.INSTANCE.serverStopped();
            try {
                GeneratorBuildPool.serverStopped();
            } finally {
                // The generation workers stop even when a generator fails to give the build pool back.
                io.github.opencubicchunks.cubicchunks.core.server.delivery.ConcurrentGeneration.serverStopped();
            }
        } finally {
            TickDiagnostics.reset();
            ServerDeliveryMode.clear();
        }
    }

    @SubscribeEvent
    public static void registerRegistries(RegistryEvent.NewRegistry evt) {
        VanillaCompatibilityGeneratorProviderBase.init();
        StorageFormatProviderBase.init();
    }

    @SubscribeEvent
    public static void registerVanillaCompatibilityGeneratorProvider(RegistryEvent.Register<VanillaCompatibilityGeneratorProviderBase> event) {
        event.getRegistry().register(new VanillaCompatibilityGeneratorProviderBase() {

            @Override
            public VanillaCompatibilityGenerator provideGenerator(IChunkGenerator vanillaChunkGenerator, World world) {
                return new VanillaCompatibilityGenerator(vanillaChunkGenerator, world);
            }
        }.setRegistryName(VanillaCompatibilityGeneratorProviderBase.DEFAULT)
                .setUnlocalizedName("cubicchunks.gui.worldmenu.cc_default"));
    }

    @SubscribeEvent
    public static void registerStorageFormatProviders(RegistryEvent.Register<StorageFormatProviderBase> event) {
        // The RegionLib layout's two names stay registered because the worlds saved in it keep them in the registry ids
        // saved with them; without them Forge would stop each such world to ask about a missing entry before Cubature
        // could say why it refuses the world. Neither opens anything: the start check refuses such a world first, and
        // these providers refuse too, so nothing reads, writes or converts the old layout.
        event.getRegistry().register(refusedRegionLibLayout().setRegistryName(StorageFormatProviderBase.DEFAULT)
                .setUnlocalizedName("cubicchunks.gui.storagefmt.cubature"));
        event.getRegistry().register(refusedRegionLibLayout().setRegistryName(StorageFormatProviderBase.LEGACY_ANVIL3D)
                .setUnlocalizedName("cubicchunks.gui.storagefmt.anvil3d"));
        // Cubature's region storage, the storage of every new world.
        event.getRegistry().register(new StorageFormatProviderBase() {
            @Override
            public ICubicStorage provideStorage(World world, Path path) throws IOException {
                return new RegionsCubeStorage(path);
            }
        }.setRegistryName(RegionsCubeStorage.FORMAT).setUnlocalizedName("cubicchunks.gui.storagefmt.regions"));
    }

    private static StorageFormatProviderBase refusedRegionLibLayout() {
        return new StorageFormatProviderBase() {
            @Override
            public ICubicStorage provideStorage(World world, Path path) throws IOException {
                throw new IOException(WorldSavedCubicChunksData.regionLibRefusal(getRegistryName()) + " (" + path + ")");
            }
        };
    }

    @NetworkCheckHandler
    public static boolean checkCanConnectWithMods(Map<String, String> modVersions, Side remoteSide) {
        String remoteFullVersion = modVersions.get(MODID);
        if (remoteFullVersion == null) {
            if (remoteSide.isClient()) {
                return false; // a client without Cubature cannot join
            }
            return true; // allow connecting to server without CC
        }
        // The two calls log a version that no build writes; the decision itself is ProtocolVersions'.
        if (checkVersionFormat(MOD_VERSION, remoteSide.isClient() ? Side.SERVER : Side.CLIENT)) {
            checkVersionFormat(remoteFullVersion, remoteSide);
        }
        return ProtocolVersions.accepts(MOD_VERSION, remoteFullVersion, remoteSide.isClient());
    }

    // returns true if version format is known. Side can be null if not logging connection attempt
    private static boolean checkVersionFormat(String version, @Nullable Side remoteSide) {
        int mcVersionSplit = version.indexOf('-');
        if (mcVersionSplit < 0) {
            LOGGER.warn("Connection attempt with unexpected " + remoteSide + " version string: " + version + ". Cannot split into MC "
                    + "version and mod version. Assuming dev environment or special/unknown version, connection will be allowed.");
            return false;
        }

        String modVersion = version.substring(mcVersionSplit + 1);

        if (modVersion.isEmpty()) {
            LOGGER.warn("Connection attempt with unexpected " + remoteSide + " version string: " + version + ". Mod version part not "
                    + "found. Assuming dev environment or special/unknown version,, connection will be allowed");
            return false;
        }

        final String versionRegex = "\\d+\\." + "\\d+\\." + "\\d+\\." + "\\d+" + "(-.+)?";//"MAJORMOD.MAJORAPI.MINOR.PATCH(-final/rcX/betaX)"

        if (!modVersion.matches(versionRegex)) {
            LOGGER.warn("Connection attempt with unexpected " + remoteSide + " version string: " + version + ". Mod version part (" +
                    modVersion + ") does not match expected format ('MAJORMOD.MAJORAPI.MINOR.PATCH(-optionalText)'). Assuming dev " +
                    "environment or special/unknown version, connection will be allowed");
            return false;
        }
        return true;
    }

    // essentially a copy of FMLLog.bigWarning, with more lines of stacktrace
    public static void bigWarning(String format, Object... data)
    {
        StackTraceElement[] trace = Thread.currentThread().getStackTrace();
        LOGGER.log(Level.WARN, "****************************************");
        LOGGER.log(Level.WARN, "* "+format, data);
        for (int i = 2; i < 10 && i < trace.length; i++)
        {
            LOGGER.log(Level.WARN, "*  at {}{}", trace[i].toString(), i == 9 ? "..." : "");
        }
        LOGGER.log(Level.WARN, "****************************************");
    }
}
