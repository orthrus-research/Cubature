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
import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig;
import net.minecraft.block.Block;
import net.minecraft.block.BlockDirectional;
import net.minecraft.block.state.IBlockState;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.monster.EntityEnderman;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.CraftingManager;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.network.play.server.SPacketPlayerAbilities;
import net.minecraft.network.play.server.SPacketRespawn;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.management.PlayerList;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * {@code cubiclabids <tag> <action> ...}: what a proof of the raised id caps sets up and reads back on the server.
 * Every line an action logs carries its tag, and where the client has something to read back or to do, the action
 * asks it with the same tag. Blocks are set through the world, as a player's or a mod's are.
 *
 * <pre>
 * where                         the player's position and cube, and the probes' ids
 * fill A|B cx cy cz             fills a cube a few blocks a tick: A 300 filler blocks and then the probe's 16
 *                               states, B the probe's states first
 * clear cx cy cz                sets every block of a cube to air, a few a tick
 * cube cx cy cz                 reads a cube back, on both sides
 * set x y z block meta          sets one block
 * state x y z                   reads one block back, on both sides
 * event x y z id param          queues a block event at a block
 * break x y z                   destroys a block, with the break event its particles and sound come from
 * piston x y z                  a piston at the position facing east, the probe before it, and power behind it
 * fall x y z                    the falling probe at the position, over five blocks of air and a floor
 * enderman x y z meta           an enderman that holds the probe; without arguments, reads the lab's endermen back
 * give slot item count          puts a stack in a slot of the player's own container
 * inventory                     reads the player's container back, on both sides
 * unlock recipe                 gives the player a recipe for the recipe book
 * ask action ...                asks the client to act: creative slot item count, click slot, recipe name,
 *                               shot name x y z count (a screenshot, with the states it holds along x from there),
 *                               respawn (the death screen's button)
 * row x y z                     the probe's 16 states in a row along x, then the falling block on a stone
 * pose x y z yaw pitch          puts the player there, flying, looking that way
 * dimension id                  registers a dimension while the server runs
 * open id [chunk]               opens a dimension as a mod might, with nobody travelling there; chunk loads one
 *                               of its chunks as well
 * travel id                     moves the player to a dimension as a portal would, without building one
 * loaded id                     whether a dimension is registered and open
 * transfer id [quiet]           moves the player with the player list's own move, which asks no travel event;
 *                               quiet moves them by hand, with no changed-dimension event either
 * die id                        moves the player there the same way and kills them in the same tick
 * strand id                     the next player to leave is saved as being in that dimension
 * quiet id                      makes a dimension's world without the capabilities event, and posts its load
 * settings id                   the three settings that decide which dimensions are cubic, as the configuration's
 *                               fields hold them, whether Cubature excludes the dimension, and two other options
 * poke                          writes those three fields and one other option, as another mod could, without a sync
 * </pre>
 *
 * <p>The actions from {@code dimension} to {@code loaded} but {@code travel}, and the last two, need no player.
 */
final class LabIdsCommand extends CommandBase {
    static final Jobs JOBS = new Jobs();
    /** Fewer than the 64 changes a tick at which a cube is sent whole, so the client takes them a block at a time. */
    private static final int BLOCKS_A_TICK = 16;
    private static final int FILLERS_PLACED = 300;
    /** The actions that read or change the server and no player. */
    private static final java.util.Set<String> NO_PLAYER = new java.util.HashSet<>(Arrays.asList(
            "dimension", "open", "loaded", "quiet", "strand", "settings", "poke"));

    @Override public String getName() {
        return "cubiclabids";
    }

    @Override public String getUsage(ICommandSender sender) {
        return "cubiclabids <tag> where|fill|clear|cube|set|state|event|break|piston|fall|enderman|give|inventory|unlock|ask|row|pose"
                + "|dimension|open|travel|loaded|transfer|die|strand|quiet|settings|poke ...";
    }

    @Override public int getRequiredPermissionLevel() {
        return 2;
    }

    private static void say(String topic, String tag, String rest) {
        LabIds.say(topic + " tag=" + tag + " " + rest);
    }

    private static BlockPos pos(String[] a, int at) throws CommandException {
        return new BlockPos(parseInt(a[at]), parseInt(a[at + 1]), parseInt(a[at + 2]));
    }

    private static void ask(EntityPlayerMP player, String tag, String action) {
        LabIds.channel.sendTo(new LabIdsAsk(tag + " " + action), player);
    }

    @Override public void execute(MinecraftServer server, ICommandSender sender, String[] a) throws CommandException {
        if (a.length < 2) throw new WrongUsageException(getUsage(sender));
        String tag = a[0];
        List<EntityPlayerMP> players = server.getPlayerList().getPlayers();
        if (players.isEmpty() && !NO_PLAYER.contains(a[1])) throw new CommandException("No player is on the server");
        EntityPlayerMP player = players.isEmpty() ? null : players.get(0);
        WorldServer world = player == null ? null : player.getServerWorld();
        switch (a[1]) {
            case "settings": {
                int id = parseInt(a[2]);
                String[] excluded = CubicChunksConfig.excludedDimensions;
                say("settings", tag, "forceLoadCubicChunks=" + CubicChunksConfig.forceLoadCubicChunks + " forceDimensionExcludes="
                        + CubicChunksConfig.forceDimensionExcludes + " excludedDimensions="
                        + (excluded.length == 0 ? "none" : String.join("|", excluded)) + " dimension=" + id + " excluded="
                        + CubicChunksConfig.isDimensionExcluded(id) + " changeSettlingTicks=" + CubicChunksConfig.changeSettlingTicks
                        + " autosaveSnapshotsPerTick=" + CubicChunksConfig.autosaveSnapshotsPerTick);
                break;
            }
            case "poke": {
                CubicChunksConfig.forceLoadCubicChunks = CubicChunksConfig.ForceCCMode.NONE;
                CubicChunksConfig.forceDimensionExcludes = !CubicChunksConfig.forceDimensionExcludes;
                CubicChunksConfig.excludedDimensions = new String[] {"5"};
                CubicChunksConfig.changeSettlingTicks = 321;
                say("poke", tag, "done=true");
                break;
            }
            case "where": {
                BlockPos at = player.getPosition();
                say("where", tag, "dim=" + player.dimension + " pos=" + LabIdsReport.at(at) + " cube=" + (at.getX() >> 4) + "," + (at.getY() >> 4) + ","
                        + (at.getZ() >> 4) + " gamemode=" + player.interactionManager.getGameType().getName()
                        + " difficulty=" + world.getDifficulty().getId() + " cubic=" + ((ICubicWorld) world).isCubicWorld()
                        + " probe=" + Block.getIdFromBlock(LabIds.probeBlock) + " falling=" + Block.getIdFromBlock(LabIds.fallingBlock)
                        + " item=" + Item.getIdFromItem(LabIds.probeItem) + " big=" + Item.getIdFromItem(LabIds.bigItem)
                        + " out=" + Item.getIdFromItem(LabIds.outItem));
                break;
            }
            case "fill": {
                boolean probeFirst = a[2].equals("B");
                int cx = parseInt(a[3]), cy = parseInt(a[4]), cz = parseInt(a[5]);
                BlockPos origin = new BlockPos(cx << 4, cy << 4, cz << 4);
                List<Object[]> fillers = new ArrayList<>(), probes = new ArrayList<>();
                for (int i = 0; i < FILLERS_PLACED; i++) {
                    Block filler = Block.REGISTRY.getObject(new ResourceLocation(LabIds.MODID, "b" + i));
                    fillers.add(new Object[] {origin.add(i & 15, i >> 8, i >> 4 & 15), filler.getDefaultState()});
                }
                for (int meta = 0; meta < 16; meta++) {
                    probes.add(new Object[] {origin.add(meta, 6, 0), LabIds.probeBlock.getStateFromMeta(meta)});
                }
                List<Object[]> all = new ArrayList<>(probeFirst ? probes : fillers);
                all.addAll(probeFirst ? fillers : probes);
                boolean hadSection = ((ICubicWorld) world).getCubeFromCubeCoords(cx, cy, cz).getStorage() != null;
                JOBS.add(world, all, () -> say("filled", tag, "which=" + a[2] + " placed=" + all.size() + " hadSection="
                        + hadSection + " " + LabIdsReport.cube(world, cx, cy, cz)));
                break;
            }
            case "clear": {
                int cx = parseInt(a[2]), cy = parseInt(a[3]), cz = parseInt(a[4]);
                List<Object[]> all = new ArrayList<>();
                for (BlockPos at : BlockPos.getAllInBox(cx << 4, cy << 4, cz << 4, (cx << 4) + 15, (cy << 4) + 15, (cz << 4) + 15)) {
                    if (world.getBlockState(at).getBlock() != Blocks.AIR) all.add(new Object[] {at, Blocks.AIR.getDefaultState()});
                }
                JOBS.add(world, all, () -> say("cleared", tag, "set=" + all.size() + " " + LabIdsReport.cube(world, cx, cy, cz)));
                break;
            }
            case "cube": {
                say("cube", tag, LabIdsReport.cube(world, parseInt(a[2]), parseInt(a[3]), parseInt(a[4])));
                ask(player, tag, String.join(" ", Arrays.copyOfRange(a, 1, 5)));
                break;
            }
            case "set": {
                BlockPos at = pos(a, 2);
                IBlockState state = getBlockByText(sender, a[5]).getStateFromMeta(parseInt(a[6]));
                boolean set = world.setBlockState(at, state, 3);
                say("set", tag, "pos=" + LabIdsReport.at(at) + " state=" + LabIdsReport.desc(state) + " done=" + set);
                break;
            }
            case "state": {
                BlockPos at = pos(a, 2);
                say("state", tag, "pos=" + LabIdsReport.at(at) + " is=" + LabIdsReport.desc(world.getBlockState(at)));
                ask(player, tag, String.join(" ", Arrays.copyOfRange(a, 1, 5)));
                break;
            }
            case "event": {
                BlockPos at = pos(a, 2);
                world.addBlockEvent(at, world.getBlockState(at).getBlock(), parseInt(a[5]), parseInt(a[6]));
                say("event-queued", tag, "pos=" + LabIdsReport.at(at) + " block=" + LabIdsReport.desc(world.getBlockState(at)));
                break;
            }
            case "break": {
                BlockPos at = pos(a, 2);
                IBlockState was = world.getBlockState(at);
                say("broken", tag, "pos=" + LabIdsReport.at(at) + " was=" + LabIdsReport.desc(was) + " stateId=" + Block.getStateId(was)
                        + " done=" + world.destroyBlock(at, false));
                break;
            }
            case "piston": {
                BlockPos at = pos(a, 2);
                world.setBlockState(at, Blocks.PISTON.getDefaultState().withProperty(BlockDirectional.FACING, EnumFacing.EAST), 3);
                world.setBlockState(at.east(), LabIds.probeBlock.getStateFromMeta(9), 3);
                world.setBlockState(at.west(), Blocks.REDSTONE_BLOCK.getDefaultState(), 3);
                say("piston", tag, "pos=" + LabIdsReport.at(at) + " pushes=" + LabIdsReport.desc(world.getBlockState(at.east())));
                break;
            }
            case "fall": {
                BlockPos at = pos(a, 2);
                world.setBlockState(at.down(6), Blocks.STONE.getDefaultState(), 3);
                world.setBlockState(at, LabIds.fallingBlock.getDefaultState(), 3);
                say("fall", tag, "pos=" + LabIdsReport.at(at) + " lands=" + LabIdsReport.at(at.down(5)) + " stateId="
                        + Block.getStateId(LabIds.fallingBlock.getDefaultState()));
                break;
            }
            case "enderman": {
                if (a.length > 2) {
                    BlockPos at = pos(a, 2);
                    EntityEnderman enderman = new EntityEnderman(world);
                    enderman.setLocationAndAngles(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
                    enderman.setNoAI(true);
                    enderman.enablePersistence();
                    enderman.setSilent(true);
                    enderman.setEntityInvulnerable(true);
                    enderman.setCustomNameTag(LabIdsReport.ENDERMAN);
                    enderman.setHeldBlockState(LabIds.probeBlock.getStateFromMeta(parseInt(a[5])));
                    say("enderman-spawned", tag, "pos=" + LabIdsReport.at(at) + " done=" + world.spawnEntity(enderman));
                } else {
                    LabIdsReport.endermen(world, line -> say("enderman", tag, line));
                    ask(player, tag, "enderman");
                }
                break;
            }
            case "give": {
                ItemStack stack = new ItemStack(getItemByText(sender, a[3]), parseInt(a[4]));
                player.inventoryContainer.getSlot(parseInt(a[2])).putStack(stack);
                player.inventoryContainer.detectAndSendChanges();
                say("given", tag, "slot=" + a[2] + " " + LabIdsReport.stack(stack));
                break;
            }
            case "inventory": {
                LabIdsReport.inventory(player, line -> say("inventory", tag, line));
                ask(player, tag, "inventory");
                break;
            }
            case "unlock": {
                IRecipe recipe = CraftingManager.getRecipe(new ResourceLocation(a[2]));
                if (recipe == null) throw new CommandException("No recipe " + a[2]);
                player.unlockRecipes(Collections.singletonList(recipe));
                say("unlocked", tag, "recipe=" + a[2] + " known=" + player.getRecipeBook().isUnlocked(recipe));
                break;
            }
            case "row": {
                BlockPos at = pos(a, 2);
                List<Object[]> all = new ArrayList<>();
                for (int meta = 0; meta < 16; meta++) {
                    all.add(new Object[] {at.add(meta, 0, 0), LabIds.probeBlock.getStateFromMeta(meta)});
                }
                all.add(new Object[] {at.add(17, -1, 0), Blocks.STONE.getDefaultState()});
                all.add(new Object[] {at.add(17, 0, 0), LabIds.fallingBlock.getDefaultState()});
                JOBS.add(world, all, () -> say("row", tag, "at=" + LabIdsReport.at(at) + " placed=" + all.size() + " "
                        + LabIdsReport.cube(world, at.getX() >> 4, at.getY() >> 4, at.getZ() >> 4)));
                break;
            }
            case "pose": {
                player.capabilities.allowFlying = true;
                player.capabilities.isFlying = true;
                player.sendPlayerAbilities();
                player.connection.setPlayerLocation(parseDouble(a[2]), parseDouble(a[3]), parseDouble(a[4]),
                        (float) parseDouble(a[5]), (float) parseDouble(a[6]));
                say("pose", tag, "at=" + a[2] + "," + a[3] + "," + a[4] + " yaw=" + a[5] + " pitch=" + a[6]);
                break;
            }
            case "dimension": {
                int id = parseInt(a[2]);
                boolean registered = LabIdsDimension.register(id);
                say("dimension", tag, "id=" + id + " registeredNow=" + registered + " open=" + (DimensionManager.getWorld(id) != null));
                break;
            }
            case "open": {
                int id = parseInt(a[2]);
                boolean was = DimensionManager.getWorld(id) != null;
                WorldServer opened = server.getWorld(id);
                // A chunk a mod loads there with no player near: the game keeps it, and so keeps the dimension open.
                if (opened != null && a.length > 3 && a[3].equals("chunk")) opened.getChunk(0, 0);
                say("opened", tag, "id=" + id + " wasOpen=" + was + " open=" + (opened != null) + " cubic="
                        + (opened != null && ((ICubicWorld) opened).isCubicWorld()) + " worlds=" + DimensionManager.getWorlds().length
                        + " overworld=" + (DimensionManager.getWorld(0) != null) + " chunks="
                        + (opened == null ? 0 : opened.getChunkProvider().getLoadedChunkCount()));
                break;
            }
            case "travel": {
                int id = parseInt(a[2]);
                int from = player.dimension;
                double x = player.posX, z = player.posZ;
                // The player's own way through a portal, which asks Forge's travel event, with no portal to build.
                player.changeDimension(id, (target, entity, yaw) -> entity.setLocationAndAngles(x, 200, z, yaw, 0));
                WorldServer target = DimensionManager.getWorld(id);
                say("travel", tag, "asked=" + id + " from=" + from + " now=" + player.dimension + " targetOpen=" + (target != null)
                        + " targetCubic=" + (target != null && ((ICubicWorld) target).isCubicWorld()) + " worlds="
                        + DimensionManager.getWorlds().length);
                break;
            }
            case "loaded": {
                int id = parseInt(a[2]);
                say("loaded", tag, "id=" + id + " registered=" + DimensionManager.isDimensionRegistered(id) + " open="
                        + (DimensionManager.getWorld(id) != null) + " worlds=" + DimensionManager.getWorlds().length);
                break;
            }
            case "transfer": {
                int id = parseInt(a[2]);
                boolean quiet = a.length > 3 && a[3].equals("quiet");
                int from = player.dimension;
                double x = player.posX, z = player.posZ;
                if (quiet) {
                    moveQuietly(server, player, id, x, z);
                } else {
                    // The player list's own move, as a mod's teleport uses it: no travel event is asked.
                    server.getPlayerList().transferPlayerToDimension(player, id,
                            (target, entity, yaw) -> entity.setLocationAndAngles(x, 200, z, yaw, 0));
                }
                say("transfer", tag, "asked=" + id + " quiet=" + quiet + " from=" + from + " now=" + player.dimension + " cubic="
                        + ((ICubicWorld) player.world).isCubicWorld());
                break;
            }
            case "die": {
                int id = parseInt(a[2]);
                double x = player.posX, z = player.posZ;
                server.getPlayerList().transferPlayerToDimension(player, id,
                        (target, entity, yaw) -> entity.setLocationAndAngles(x, 200, z, yaw, 0));
                player.onKillCommand();
                say("die", tag, "asked=" + id + " now=" + player.dimension + " cubic=" + ((ICubicWorld) player.world).isCubicWorld()
                        + " alive=" + player.isEntityAlive() + " health=" + player.getHealth());
                break;
            }
            case "quiet": {
                int id = parseInt(a[2]);
                int before = LabIds.capabilityEvents;
                WorldServer made = LabIdsDimension.makeQuietly(server, id);
                say("quiet", tag, "id=" + id + " open=" + (DimensionManager.getWorld(id) == made) + " cubic="
                        + ((ICubicWorld) made).isCubicWorld() + " capabilityEvents=" + (LabIds.capabilityEvents - before));
                break;
            }
            case "strand": {
                LabIds.strandIn = parseInt(a[2]);
                say("strand", tag, "id=" + a[2]);
                break;
            }
            case "ask": {
                ask(player, tag, String.join(" ", Arrays.copyOfRange(a, 2, a.length)));
                say("asked", tag, "action=" + a[2]);
                break;
            }
            default:
                throw new WrongUsageException(getUsage(sender));
        }
    }

    /**
     * Moves the player to a dimension by hand, step for step as the player list does it, and fires neither the
     * travel event nor the changed-dimension event: what a mod with a teleport of its own does.
     */
    private static void moveQuietly(MinecraftServer server, EntityPlayerMP player, int id, double x, double z) {
        PlayerList list = server.getPlayerList();
        WorldServer from = player.getServerWorld(), to = server.getWorld(id);
        player.dimension = id;
        player.connection.sendPacket(new SPacketRespawn(id, to.getDifficulty(), to.getWorldInfo().getTerrainType(),
                player.interactionManager.getGameType()));
        list.updatePermissionLevel(player);
        from.removeEntityDangerously(player);
        player.isDead = false;
        player.setLocationAndAngles(x, 200, z, player.rotationYaw, 0);
        to.spawnEntity(player);
        to.updateEntityWithOptionalForce(player, false);
        player.setWorld(to);
        list.preparePlayer(player, from);
        player.connection.setPlayerLocation(player.posX, player.posY, player.posZ, player.rotationYaw, player.rotationPitch);
        player.interactionManager.setWorld(to);
        player.connection.sendPacket(new SPacketPlayerAbilities(player.capabilities));
        list.updateTimeAndWeatherForPlayer(player, to);
        list.syncPlayerInventory(player);
    }

    /** Blocks to set a few a tick, in order, each list followed by what it logs when done. */
    static final class Jobs {
        private final ArrayDeque<Object[]> queue = new ArrayDeque<>();

        void add(WorldServer world, List<Object[]> blocks, Runnable done) {
            for (Object[] block : blocks) this.queue.add(new Object[] {world, block[0], block[1]});
            this.queue.add(new Object[] {done});
        }

        @SubscribeEvent public void tick(TickEvent.ServerTickEvent event) {
            if (event.phase != TickEvent.Phase.END) return;
            for (int set = 0; set < BLOCKS_A_TICK && !this.queue.isEmpty(); set++) {
                Object[] next = this.queue.poll();
                if (next.length == 1) {
                    ((Runnable) next[0]).run();
                    return;
                }
                ((WorldServer) next[0]).setBlockState((BlockPos) next[1], (IBlockState) next[2], 3);
            }
        }
    }
}
