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
package io.github.opencubicchunks.cubicchunks.lab.ids;

import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorld;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.item.crafting.ShapelessRecipes;
import net.minecraft.util.NonNullList;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.AttachCapabilitiesEvent;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;
import net.minecraftforge.fml.common.event.FMLServerStartingEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.PlayerEvent;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraftforge.fml.relauncher.Side;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.function.Consumer;

/**
 * The lab's id filler: registers filler blocks and items until the probe content after them lands above the loader's
 * own caps (block id 4,095, item id 31,999) and above the signed short a stack's id travels as (32,767). It does
 * nothing unless {@code -Dcubiclab.ids.blocks} or {@code -Dcubiclab.ids.items} names a count, or {@code top}: as many
 * as bring the last probe to the cap itself, whatever other mods registered first. So one lab JAR serves a
 * run with the filler and a run without. Every line it logs starts with {@code CUBICLAB_IDS}.
 *
 * <p>The probes report on themselves: {@link LabIdsBlocks} log what reaches them on each side, the
 * {@code cubiclabids} command ({@link LabIdsCommand}) sets up and reads back what a proof needs on the server, and
 * asks the client ({@link LabIdsAsk}) to read back or to act on its side.
 */
@Mod(modid = LabIds.MODID, name = "CubicChunks Lab id filler", version = "0.1.0", dependencies = "required-after:cubicchunks")
public final class LabIds {
    public static final String MODID = "cubiclabids";
    static final Logger LOGGER = LogManager.getLogger("CubicLabIds");
    /** How many filler blocks and items to register before the probes; zero of both leaves the mod idle. */
    static final boolean BLOCKS_TO_TOP = "top".equals(System.getProperty("cubiclab.ids.blocks"));
    static final boolean ITEMS_TO_TOP = "top".equals(System.getProperty("cubiclab.ids.items"));
    static final int FILLER_BLOCKS = BLOCKS_TO_TOP ? 0 : Integer.getInteger("cubiclab.ids.blocks", 0);
    static final int FILLER_ITEMS = ITEMS_TO_TOP ? 0 : Integer.getInteger("cubiclab.ids.items", 0);
    static final boolean ACTIVE = FILLER_BLOCKS > 0 || FILLER_ITEMS > 0 || BLOCKS_TO_TOP || ITEMS_TO_TOP;
    /** The raised caps: the last block id and the last item id a full registry gives. */
    static final int TOP_BLOCK = 65535, TOP_ITEM = 65534;
    /** Registers the probe after the falling block, so that a full registry ends on the probe's sixteen states. */
    static final boolean PROBE_LAST = Boolean.getBoolean("cubiclab.ids.probeLast");
    static final ResourceLocation RECIPE = new ResourceLocation(MODID, "probe_recipe");

    static SimpleNetworkWrapper channel;
    /** What the client does when the server asks; set by the client's half, null on a server. */
    static Consumer<String> client;

    /** A block of 16 states, and a block that falls, both registered after the fillers. */
    static Block probeBlock;
    static Block fallingBlock;
    /** An item, an item whose stacks pass 127, and the item a recipe makes of the first, all after the fillers. */
    static Item probeItem;
    static Item bigItem;
    static Item outItem;
    /** The dimension the next player to leave is saved as being in, or null (LabIdsCommand's strand). */
    static volatile Integer strandIn;
    /** How many server worlds have fired the capabilities event. */
    static volatile int capabilityEvents;

    static void say(String line) {
        LOGGER.info("CUBICLAB_IDS side={} {}", FMLCommonHandler.instance().getSide().name().toLowerCase(java.util.Locale.ROOT), line);
    }

    @Mod.EventHandler public void preInit(FMLPreInitializationEvent event) {
        if (!ACTIVE) return;
        MinecraftForge.EVENT_BUS.register(this);
        MinecraftForge.EVENT_BUS.register(LabIdsCommand.JOBS);
        channel = NetworkRegistry.INSTANCE.newSimpleChannel(MODID);
        channel.registerMessage(LabIdsAsk.Handler.class, LabIdsAsk.class, 0, Side.CLIENT);
        // A client knows a dimension from its start, as it would with the mod that makes it; the server's is
        // registered by command once it runs (LabIdsDimension).
        String known = System.getProperty("cubiclab.ids.clientDimension");
        if (known != null && event.getSide().isClient()) {
            for (String id : known.split(",")) LabIdsDimension.register(Integer.parseInt(id.trim()));
        }
        // A dimension a mod registers as the game loads: it is among the registered ones when a server starts.
        Integer atStart = Integer.getInteger("cubiclab.ids.startDimension");
        if (atStart != null) {
            say("dimension tag=start id=" + atStart + " registered=" + LabIdsDimension.register(atStart));
        }
        // A cubic world type with a generator of its own, for a server whose level-type names it.
        if (Boolean.getBoolean("cubiclab.ids.worldType")) {
            say("worldtype name=" + new LabIdsWorldType().getName());
        }
    }

    /**
     * A dimension registered while the server's first world opens, after Cubature has looked at that world and at
     * the dimensions registered by then: the game opens it later in the same start.
     */
    @SubscribeEvent(priority = EventPriority.LOWEST) public void firstWorld(AttachCapabilitiesEvent<World> event) {
        if (event.getObject().isRemote) return;
        capabilityEvents++;
        Integer late = Integer.getInteger("cubiclab.ids.lateDimension");
        if (late == null || event.getObject().provider.getDimension() != 0) return;
        say("dimension tag=late id=" + late + " registered=" + LabIdsDimension.register(late));
    }

    /**
     * A world made while the server starts, as the overworld loads, that never fires the capabilities event
     * ({@code -Dcubiclab.ids.quietDimension}).
     */
    @SubscribeEvent public void overworldLoaded(WorldEvent.Load event) {
        Integer quiet = Integer.getInteger("cubiclab.ids.quietDimension");
        World world = event.getWorld();
        if (quiet == null || world.isRemote || world.provider.getDimension() != 0 || world.getMinecraftServer() == null) return;
        int before = capabilityEvents;
        say("dimension tag=quiet id=" + quiet + " making=true");
        WorldServer made = LabIdsDimension.makeQuietly(world.getMinecraftServer(), quiet);
        say("dimension tag=quiet id=" + quiet + " open=" + (DimensionManager.getWorld(quiet) == made) + " cubic="
                + ((ICubicWorld) made).isCubicWorld() + " capabilityEvents=" + (capabilityEvents - before));
    }

    /**
     * A dimension registered at the server's starting event, as many mods register theirs: the server has loaded
     * its worlds by then, so nothing opens it in this start.
     */
    @Mod.EventHandler public void serverStarting(FMLServerStartingEvent event) {
        if (!ACTIVE) return;
        event.registerServerCommand(new LabIdsCommand());
        Integer starting = Integer.getInteger("cubiclab.ids.startingDimension");
        if (starting != null) {
            say("dimension tag=starting id=" + starting + " registered=" + LabIdsDimension.register(starting));
        }
    }

    /** What each world the server holds is, once the server has started and before its first tick. */
    @Mod.EventHandler public void serverStarted(FMLServerStartedEvent event) {
        if (!ACTIVE) return;
        for (WorldServer world : DimensionManager.getWorlds()) {
            say("world tag=started id=" + world.provider.getDimension() + " cubic=" + ((ICubicWorld) world).isCubicWorld()
                    + " type=" + world.getWorldType().getName());
        }
    }

    /** Where each player is as the game says they logged in, changed dimension or respawned, and what that world is. */
    @SubscribeEvent public void loggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        playerEvent("login", event.player);
    }

    @SubscribeEvent public void changedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        playerEvent("changed", event.player);
    }

    @SubscribeEvent public void respawned(PlayerEvent.PlayerRespawnEvent event) {
        playerEvent("respawn", event.player);
    }

    private static void playerEvent(String kind, EntityPlayer player) {
        if (player.world.isRemote) return;
        say("player-event kind=" + kind + " name=" + player.getName() + " dim=" + player.dimension + " worldDim="
                + player.world.provider.getDimension() + " cubic=" + ((ICubicWorld) player.world).isCubicWorld()
                + " alive=" + player.isEntityAlive());
    }

    /**
     * A save that says the player is in another dimension: the dimension is written into the player as they leave,
     * just before the game saves them, so that their next login is in it. No travel is asked for.
     */
    @SubscribeEvent public void loggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        Integer strand = strandIn;
        if (strand == null || event.player.world.isRemote) return;
        strandIn = null;
        int was = event.player.dimension;
        event.player.dimension = strand;
        say("stranded name=" + event.player.getName() + " was=" + was + " saved=" + strand);
    }

    @SubscribeEvent public void blocks(RegistryEvent.Register<Block> event) {
        Block last = null;
        // To the top: fillers until the two probes after them take the last two ids.
        for (int i = 0; BLOCKS_TO_TOP ? last == null || Block.getIdFromBlock(last) < TOP_BLOCK - 2 : i < FILLER_BLOCKS; i++) {
            last = new Block(Material.ROCK).setRegistryName(new ResourceLocation(MODID, "b" + i));
            event.getRegistry().register(last);
        }
        probeBlock = new LabIdsBlocks.Probe().setRegistryName(new ResourceLocation(MODID, "probe"));
        fallingBlock = new LabIdsBlocks.Falling().setRegistryName(new ResourceLocation(MODID, "falling"));
        if (PROBE_LAST) {
            event.getRegistry().registerAll(fallingBlock, probeBlock);
        } else {
            event.getRegistry().registerAll(probeBlock, fallingBlock);
        }
        say("blocks fillers=" + (BLOCKS_TO_TOP ? "top" : String.valueOf(FILLER_BLOCKS)) + " lastFillerId=" + (last == null ? -1 : Block.getIdFromBlock(last))
                + " probeId=" + Block.getIdFromBlock(probeBlock) + " fallingId=" + Block.getIdFromBlock(fallingBlock));
    }

    @SubscribeEvent public void items(RegistryEvent.Register<Item> event) {
        Item last = null;
        // To the top: fillers until the three probe items after them take the last three ids.
        for (int i = 0; ITEMS_TO_TOP ? last == null || Item.getIdFromItem(last) < TOP_ITEM - 3 : i < FILLER_ITEMS; i++) {
            last = new Item().setRegistryName(new ResourceLocation(MODID, "i" + i));
            event.getRegistry().register(last);
        }
        probeItem = new Item().setRegistryName(new ResourceLocation(MODID, "probe_item"));
        bigItem = new Item().setMaxStackSize(1000).setRegistryName(new ResourceLocation(MODID, "probe_big"));
        outItem = new Item().setRegistryName(new ResourceLocation(MODID, "probe_out"));
        event.getRegistry().registerAll(probeItem, bigItem, outItem);
        say("items fillers=" + (ITEMS_TO_TOP ? "top" : String.valueOf(FILLER_ITEMS)) + " lastFillerId=" + (last == null ? -1 : Item.getIdFromItem(last))
                + " probeId=" + Item.getIdFromItem(probeItem) + " bigId=" + Item.getIdFromItem(bigItem)
                + " outId=" + Item.getIdFromItem(outItem));
    }

    /**
     * One probe item makes one output item: a recipe for the recipe book to place by item id. The ingredient names
     * the stack itself: an ingredient made from the item alone is any of its creative-tab stacks, and it has none.
     */
    @SubscribeEvent public void recipes(RegistryEvent.Register<IRecipe> event) {
        event.getRegistry().register(new ShapelessRecipes(MODID, new ItemStack(outItem),
                NonNullList.from(Ingredient.EMPTY, Ingredient.fromStacks(new ItemStack(probeItem)))).setRegistryName(RECIPE));
    }
}
