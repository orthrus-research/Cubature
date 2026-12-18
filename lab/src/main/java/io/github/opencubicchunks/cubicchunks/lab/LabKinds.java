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
package io.github.opencubicchunks.cubicchunks.lab;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import io.github.opencubicchunks.cubicchunks.api.world.ICubeProviderServer;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorldServer;
import io.github.opencubicchunks.cubicchunks.api.world.kind.Kind;
import io.github.opencubicchunks.cubicchunks.api.world.kind.KindBlock;
import io.github.opencubicchunks.cubicchunks.api.world.kind.KindItemBlock;
import io.github.opencubicchunks.cubicchunks.api.world.kind.KindTable;
import io.github.opencubicchunks.cubicchunks.api.world.kind.Kinds;
import io.github.opencubicchunks.cubicchunks.api.world.word.BlockWords;
import io.github.opencubicchunks.cubicchunks.api.world.word.IWordBlock;
import io.github.opencubicchunks.cubicchunks.api.world.word.WordField;
import io.github.opencubicchunks.cubicchunks.api.world.word.WordSnapshot;
import io.github.opencubicchunks.cubicchunks.core.server.WordResend;
import io.netty.buffer.ByteBuf;
import net.minecraft.block.Block;
import net.minecraft.block.BlockDirectional;
import net.minecraft.block.BlockPistonBase;
import net.minecraft.block.SoundType;
import net.minecraft.block.material.MapColor;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.entity.item.EntityFallingBlock;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.EnumActionResult;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.NonNullList;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.ChunkCache;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.GameType;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.BlockSnapshot;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.event.world.BlockEvent;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraftforge.fml.relauncher.Side;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The kinds proof: one carrier block with 10,000 kinds, its item, and {@code cubiclabkinds}, whose steps a tour runs
 * on a dedicated server with one remote client (lab/tours/kinds-place.json, then kinds-verify.json on the same world
 * after the server has stopped and started again). The same steps run in single player, on the client's own
 * integrated server, from a plan ({@link LabSingle}).
 *
 * <p>The kinds differ by their number, so that a kind read wrongly shows: by the number's remainder of 8 a kind is
 * plain (1), breaks at once (2), gives off light 15 (3), is hard and blast-proof (4), has no collision (5), is half
 * high (6), drops two of itself (7) or gives off light 7 (0). Every kind has a color of its own.
 *
 * <p>Each step works on a platform of its own, 32 blocks from the next, and prints {@code CUBICLAB_KINDS} lines:
 * {@code <step> PASS} or {@code FAIL} with what it read, and the client's own report of the same positions as
 * {@code CUBICLAB_KINDS client}. A step runs over some ticks; the tour holds the player at the step's platform
 * meanwhile and takes its view afterwards.
 */
public final class LabKinds extends CommandBase {

    static final Logger LOG = LogManager.getLogger("cubiclab");
    static final int COUNT = 10000;
    static final LabKind NONE = new LabKind("cubiclab:none", 0);
    static final Kinds KINDS = new Kinds("cubiclab:kind_carrier", WordField.holding(0, COUNT), 1, 1, NONE);
    static final AxisAlignedBB HALF = new AxisAlignedBB(0, 0, 0, 1, 0.5, 1);
    static Carrier carrier;
    static Loose loose;
    static Pair pair;
    static SimpleNetworkWrapper channel;

    /** Platforms: the floor's top is at y 200, a platform's middle at x 64 + 32 * rig and z 64. */
    static final int Y = 200, Z = 64, RIGS = 10;
    private static final List<Object[]> due = new ArrayList<>();
    private static long tick;
    /** The position whose break the wire step has the server refuse, or null. */
    private static BlockPos refuseBreak;
    /** The position where a step has the server refuse a placement, or null. */
    private static BlockPos refusePlace;
    /** Break events and placement events the server has posted, of one block and of several. */
    private static int breakEvents, placeEvents, multiEvents;
    /** Word snapshots those placement events carried, and the word the latest of them held. */
    private static int wordSnapshots, lastSnapshotWord;
    /** While the burst step runs: Cubature's resend counts at the end of each server tick. */
    private static List<int[]> trace;
    /** What the client's trace of the burst said: the most positions it asked for in one tick, or -1. */
    private static int clientMost = -1;
    /** The same trace's most positions asked for in any 20 ticks of the client, or -1. */
    private static int clientMostInTwenty = -1;
    /** The kinds the pair item places: plain ones. */
    static final int PAIR_LOWER = 17, PAIR_UPPER = 25;

    /** A lab kind: its number decides what it is. */
    static final class LabKind extends Kind {
        final int number;
        final int color;
        final int dropped;

        LabKind(String name, int number) {
            super(name);
            this.number = number;
            int h = number * 0x9E3779B9;
            this.color = number == 0 ? 0xFF00FF : 0x404040 | (h >>> 8 & 0xBFBFBF);
            this.dropped = number == 0 ? 0 : number % 8 == 7 ? 2 : 1;
            sound(SoundType.STONE);
            if (number == 0) {
                hardness(0.5F);
                return;
            }
            switch (number % 8) {
                case 2: hardness(0); sound(SoundType.WOOD); break;
                case 3: light(15); sound(SoundType.GLASS); break;
                case 4: hardness(50); resistance(1200); sound(SoundType.METAL); break;
                case 5: collision(null); sound(SoundType.CLOTH); break;
                case 6: collision(HALF); bounds(HALF); break;
                case 0: light(7); break;
                default: break;
            }
        }

        @Override
        public void drops(NonNullList<ItemStack> into, KindBlock carrier, IBlockAccess world, BlockPos pos, int fortune) {
            if (dropped > 0) {
                into.add(carrier.stack(this, dropped));
            }
        }
    }

    /** The carrier. Ground needs no tool, so a bare hand harvests it; the material is the carrier's, not a kind's. */
    static final class Carrier extends KindBlock {
        Carrier() {
            super(Material.GROUND, MapColor.STONE, KINDS);
            setRegistryName("cubiclab", "kind_carrier");
            setTranslationKey("cubiclab.kind_carrier");
            setCreativeTab(CreativeTabs.BUILDING_BLOCKS);
        }
    }

    /** A block that keeps a word and can be pushed: what a piston does to a word, shown on something it moves. */
    static final class Loose extends Block implements IWordBlock {
        Loose() {
            super(Material.ROCK);
            setRegistryName("cubiclab", "loose_word");
            setTranslationKey("cubiclab.loose_word");
            setHardness(1.5F);
            setResistance(10);
        }

        @Override public int wordBits() {
            return 14;
        }
    }

    /**
     * An item that sets two blocks at one use, which Forge announces as a {@code MultiPlaceEvent}: a kind on the
     * face clicked and, above it, by the item's damage: another kind (0), glass (1), or another kind set over
     * whatever is there (2, as 0: the difference is what the step has put there before). With damage 3 it sets one
     * kind on the face clicked and nothing else: over a carrier that is a change of kind alone.
     */
    static final class Pair extends Item {
        Pair() {
            setRegistryName("cubiclab", "kind_pair");
            setTranslationKey("cubiclab.kind_pair");
            setHasSubtypes(true);
            setMaxDamage(0);
        }

        @Override public EnumActionResult onItemUse(EntityPlayer player, World world, BlockPos pos, EnumHand hand,
                EnumFacing facing, float hitX, float hitY, float hitZ) {
            ItemStack stack = player.getHeldItem(hand);
            BlockPos lower = pos.offset(facing), upper = lower.up();
            if (stack.getMetadata() == 3) {
                carrier.place(world, lower, carrier.getDefaultState(), kind(PAIR_UPPER), 3);
                stack.shrink(1);
                return EnumActionResult.SUCCESS;
            }
            carrier.place(world, lower, carrier.getDefaultState(), kind(PAIR_LOWER), 3);
            if (stack.getMetadata() == 1) {
                world.setBlockState(upper, Blocks.GLASS.getDefaultState(), 3);
            } else {
                carrier.place(world, upper, carrier.getDefaultState(), kind(PAIR_UPPER), 3);
            }
            stack.shrink(1);
            return EnumActionResult.SUCCESS;
        }
    }

    static LabKind kind(int number) {
        return (LabKind) KINDS.named(name(number));
    }

    static String name(int number) {
        return String.format("cubiclab:k%05d", number);
    }

    /** At startup: the kinds, the blocks' registration, the proof's own channel and its tick. */
    static void initialize() {
        for (int number = 1; number <= COUNT; number++) {
            KINDS.add(new LabKind(name(number), number));
        }
        KINDS.seal();
        channel = NetworkRegistry.INSTANCE.newSimpleChannel("cubiclab_kinds");
        channel.registerMessage(ToClient.Handler.class, ToClient.class, 0, Side.CLIENT);
        channel.registerMessage(ToServer.Handler.class, ToServer.class, 1, Side.SERVER);
        MinecraftForge.EVENT_BUS.register(new LabKinds());
        if (FMLCommonHandler.instance().getSide().isClient()) {
            LabKindsClient.initialize();
            LabSingle.initialize();
        }
    }

    @SubscribeEvent public void blocks(RegistryEvent.Register<Block> event) {
        carrier = new Carrier();
        loose = new Loose();
        event.getRegistry().registerAll(carrier, loose);
    }

    @SubscribeEvent public void items(RegistryEvent.Register<Item> event) {
        event.getRegistry().register(new KindItemBlock(carrier) {
            /** Sixty-four of the ten thousand: a creative tab is no place for the rest. */
            @Override public void getSubItems(CreativeTabs tab, NonNullList<ItemStack> items) {
                if (isInCreativeTab(tab)) {
                    for (int number = 1; number <= 64; number++) {
                        items.add(LabKinds.carrier.stack(LabKinds.kind(number), 1));
                    }
                }
            }
        }.setRegistryName(carrier.getRegistryName()));
        pair = new Pair();
        event.getRegistry().register(pair);
    }

    @SubscribeEvent public void serverTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        tick++;
        List<Object[]> now = new ArrayList<>();
        synchronized (due) {
            for (Iterator<Object[]> i = due.iterator(); i.hasNext();) {
                Object[] entry = i.next();
                if ((Long) entry[0] <= tick) {
                    now.add(entry);
                    i.remove();
                }
            }
        }
        for (Object[] entry : now) {
            try {
                ((Runnable) entry[2]).run();
            } catch (RuntimeException | Error failure) {
                LOG.error("CUBICLAB_KINDS {} FAIL threw {}", entry[1], failure, failure);
            }
        }
        List<int[]> sampled = trace;
        if (sampled != null) {
            sampled.add(WordResend.counts());
        }
    }

    @SubscribeEvent public void breaking(BlockEvent.BreakEvent event) {
        breakEvents++;
        if (event.getPos().equals(refuseBreak)) {
            event.setCanceled(true);
            LOG.info("CUBICLAB_KINDS wire NOTE the server refused the break at {}", event.getPos());
        }
    }

    @SubscribeEvent public void placing(BlockEvent.PlaceEvent event) {
        boolean several = event instanceof BlockEvent.MultiPlaceEvent;
        List<BlockSnapshot> snapshots = several ? ((BlockEvent.MultiPlaceEvent) event).getReplacedBlockSnapshots()
                : Collections.singletonList(event.getBlockSnapshot());
        if (several) {
            multiEvents++;
        } else {
            placeEvents++;
        }
        for (BlockSnapshot one : snapshots) {
            if (one instanceof WordSnapshot) {
                wordSnapshots++;
                lastSnapshotWord = ((WordSnapshot) one).getWord();
            }
        }
        if (!event.getPos().equals(refusePlace)) {
            return;
        }
        event.setCanceled(true);
        StringBuilder held = new StringBuilder();
        for (BlockSnapshot one : snapshots) {
            held.append(' ').append(Proof.readIn(event.getWorld(), one.getPos())).append(" (was ")
                    .append(one.getReplacedBlock().getBlock().getRegistryName());
            if (one instanceof WordSnapshot) {
                held.append(" with word ").append(((WordSnapshot) one).getWord());
            }
            held.append(')');
        }
        if (several) {
            LOG.info("CUBICLAB_KINDS multi NOTE the server refused a placement of several blocks (MultiPlaceEvent):{}", held);
        } else {
            LOG.info("CUBICLAB_KINDS place NOTE the server refused a placement of one block (PlaceEvent):{}", held);
        }
    }

    /** What Cubature's resend has done since the server started. */
    static String resends() {
        int[] counts = WordResend.counts();
        return "server resends: afterRefusedBreak=" + counts[0] + " afterRefusedPlacement=" + counts[1] + " asksReceived="
                + counts[2] + " positionsAnswered=" + counts[3] + " positionsUnanswered=" + counts[4];
    }

    /** Runs something a number of ticks from now, on the server thread. */
    private static void after(int ticks, String step, Runnable run) {
        synchronized (due) {
            due.add(new Object[] {tick + ticks, step, run});
        }
    }

    /** Whether a step still has something to run. */
    static boolean pending() {
        synchronized (due) {
            return !due.isEmpty();
        }
    }

    private static void say(String step, boolean ok, String detail) {
        LOG.info("CUBICLAB_KINDS {} {} {}", step, ok ? "PASS" : "FAIL", detail);
    }

    private static void note(String step, String detail) {
        LOG.info("CUBICLAB_KINDS {} NOTE {}", step, detail);
    }

    static int x(int rig) {
        return 64 + 32 * rig;
    }

    static BlockPos at(int rig, int dx, int dy, int dz) {
        return new BlockPos(x(rig) + dx, Y + dy, Z + dz);
    }

    @Override public String getName() {
        return "cubiclabkinds";
    }

    @Override public String getUsage(ICommandSender sender) {
        return "cubiclabkinds wall | light | props | rejoin | break | movers | wire | dig | spawn | multi | rekind | burst";
    }

    @Override public int getRequiredPermissionLevel() {
        return 2;
    }

    @Override public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        WorldServer world = server.getWorld(0);
        if (!((ICubicWorldServer) world).isCubicWorld()) {
            throw new CommandException("Not a cubic world");
        }
        if (args.length != 1) {
            throw new CommandException(getUsage(sender));
        }
        Proof proof = new Proof(server, world);
        switch (args[0]) {
            case "wall": proof.wall(); break;
            case "light": proof.light(); break;
            case "props": proof.props(); break;
            case "rejoin": proof.rejoin(); break;
            case "break": proof.breaking(); break;
            case "movers": proof.movers(); break;
            case "wire": proof.wire(); break;
            case "dig": proof.dig(); break;
            case "spawn": proof.spawn(); break;
            case "multi": proof.multi(); break;
            case "rekind": proof.rekind(); break;
            case "burst": proof.burst(); break;
            default: throw new CommandException(getUsage(sender));
        }
    }

    /** What a kind should answer, as the steps print it for a position and compare. */
    static String answers(LabKind kind) {
        return "light=" + kind.light() + " hardness=" + kind.hardness() + " resistance=" + kind.resistance()
                + " sound=" + sound(kind.sound()) + " collision=" + box(kind.collision()) + " bounds=" + box(kind.bounds())
                + " drops=" + kind.dropped;
    }

    static String sound(SoundType sound) {
        return sound == SoundType.STONE ? "stone" : sound == SoundType.WOOD ? "wood" : sound == SoundType.GLASS ? "glass"
                : sound == SoundType.METAL ? "metal" : sound == SoundType.CLOTH ? "cloth" : sound == SoundType.GROUND
                ? "ground" : String.valueOf(sound);
    }

    static String box(AxisAlignedBB box) {
        return box == null ? "none" : box.maxY == 1 ? "full" : "half";
    }

    /** The wall's kinds: sixteen wide and four high, the first 32 kinds and the last 32. */
    static int wallKind(int column, int row) {
        int i = row * 16 + column;
        return i < 32 ? i + 1 : COUNT - 63 + i;
    }

    /** One command's work. */
    private static final class Proof {
        final MinecraftServer server;
        final WorldServer world;

        Proof(MinecraftServer server, WorldServer world) {
            this.server = server;
            this.world = world;
        }

        EntityPlayerMP player() {
            List<EntityPlayerMP> players = server.getPlayerList().getPlayers();
            return players.isEmpty() ? null : players.get(0);
        }

        /** Loads the cubes of a rig's platform. */
        void load(int rig) {
            ICubeProviderServer cubes = ((ICubicWorldServer) world).getCubeCache();
            for (int cx = x(rig) - 8 >> 4; cx <= x(rig) + 8 >> 4; cx++) {
                for (int cz = Z - 12 >> 4; cz <= Z + 6 >> 4; cz++) {
                    for (int cy = Y - 1 >> 4; cy <= Y + 8 >> 4; cy++) {
                        cubes.getCube(cx, cy, cz, ICubeProviderServer.Requirement.POPULATE);
                    }
                }
            }
        }

        /** The platform of a rig, its cubes loaded first; stone, 17 by 19, with the air above it cleared. */
        void platform(int rig) {
            load(rig);
            for (int dx = -8; dx <= 8; dx++) {
                for (int dz = -12; dz <= 6; dz++) {
                    world.setBlockState(at(rig, dx, -1, dz), Blocks.STONE.getDefaultState(), 2);
                    for (int dy = 0; dy <= 8; dy++) {
                        if (!world.isAirBlock(at(rig, dx, dy, dz))) {
                            world.setBlockState(at(rig, dx, dy, dz), Blocks.AIR.getDefaultState(), 2);
                        }
                    }
                }
            }
        }

        /** Stands the player on a rig's platform, facing its blocks, as the tour's view of the rig does. */
        void stand(int rig, double dz) {
            stand(rig, dz, 0);
        }

        void stand(int rig, double dz, float yaw) {
            EntityPlayerMP player = player();
            if (player != null) {
                player.connection.setPlayerLocation(x(rig) + 0.5, Y, Z + dz, yaw, 15);
            }
        }

        boolean place(BlockPos pos, int number) {
            return carrier.place(world, pos, carrier.getDefaultState(), kind(number), 3);
        }

        /** Whether a position is the carrier with the kind of a number, by the word and by the kind read back. */
        boolean holds(BlockPos pos, int number) {
            return world.getBlockState(pos).getBlock() == carrier
                    && KINDS.field().get(BlockWords.get(world, pos)) == kind(number).slot()
                    && carrier.kind(world, pos) == kind(number);
        }

        String read(BlockPos pos) {
            return readIn(world, pos);
        }

        static String readIn(World world, BlockPos pos) {
            IBlockState state = world.getBlockState(pos);
            return pos.getX() + "," + pos.getY() + "," + pos.getZ() + "=" + state.getBlock().getRegistryName() + "/word"
                    + BlockWords.get(world, pos) + (state.getBlock() == carrier ? "/" + carrier.kind(world, pos).name() : "");
        }

        /** Sends the client something to do. */
        void tell(EntityPlayerMP player, String op, String tag, List<BlockPos> positions, Consumer<JsonObject> more) {
            JsonObject request = new JsonObject();
            request.addProperty("op", op);
            request.addProperty("tag", tag);
            request.add("positions", array(positions));
            more.accept(request);
            channel.sendTo(new ToClient(request.toString()), player);
        }

        /** The table, the files that hold it and how the player is connected. */
        void table(String step) {
            KindTable table = KINDS.table();
            File folder = new File(world.getSaveHandler().getWorldDirectory(), "cubature/kinds");
            File main = new File(folder, "cubiclab_kind_carrier.kinds");
            File backup = new File(folder, "cubiclab_kind_carrier.kinds.bak");
            EntityPlayerMP player = player();
            boolean ok = table.size() >= COUNT && table.name(KindTable.NONE) == null && main.isFile() && backup.isFile()
                    && main.length() == backup.length() && kind(1).slot() >= 1 && KINDS.ofSlot(0) == NONE;
            say(step, ok, "table epoch=" + table.epoch() + " slots=" + table.size() + " digest=" + table.digest()
                    + " shippedDigest=" + KINDS.shipped().digest() + " fieldBits=" + KINDS.field().bits() + " maxSlots="
                    + KINDS.maxSlots() + " slotOf(k00001)=" + kind(1).slot() + " slotOf(k10000)=" + kind(COUNT).slot()
                    + " slot0=" + KINDS.ofSlot(0).name() + " file=" + main.length() + "B backup=" + backup.length() + "B"
                    + " item=" + carrier.item().getRegistryName() + " subtypes=" + carrier.item().getHasSubtypes()
                    + " maxDamage=" + carrier.item().getMaxDamage());
            if (player != null) {
                // A dedicated server's player must have come over the network; an integrated server's is the
                // same game's, on a local channel.
                say(step, player.connection.netManager.isLocalChannel() != server.isDedicatedServer(),
                        "connection localChannel=" + player.connection.netManager.isLocalChannel() + " channel="
                        + player.connection.netManager.channel().getClass().getSimpleName() + " dedicated="
                        + server.isDedicatedServer() + " remote=" + player.connection.netManager.getRemoteAddress());
            } else {
                say(step, false, "no player is connected");
            }
        }

        void askClient(String tag, List<BlockPos> positions, List<BlockPos> lights) {
            EntityPlayerMP player = player();
            if (player == null) {
                say(tag, false, "no player to ask");
                return;
            }
            JsonObject request = new JsonObject();
            request.addProperty("op", "report");
            request.addProperty("tag", tag);
            request.add("positions", array(positions));
            request.add("lights", array(lights));
            JsonArray expected = new JsonArray();
            for (BlockPos pos : positions) {
                expected.add(BlockWords.get(world, pos));
            }
            request.add("serverWords", expected);
            JsonArray lit = new JsonArray();
            for (BlockPos pos : lights) {
                lit.add(world.getLightFor(EnumSkyBlock.BLOCK, pos));
            }
            request.add("serverLights", lit);
            channel.sendTo(new ToClient(request.toString()), player);
        }

        /** Has the client count how many of many positions hold the server's word, instead of listing them all. */
        void tally(String tag, List<BlockPos> positions) {
            EntityPlayerMP player = player();
            if (player == null) {
                say(tag, false, "no player to ask");
                return;
            }
            JsonArray expected = new JsonArray();
            for (BlockPos pos : positions) {
                expected.add(BlockWords.get(world, pos));
            }
            tell(player, "tally", tag, positions, request -> request.add("serverWords", expected));
        }

        static JsonArray array(List<BlockPos> positions) {
            JsonArray out = new JsonArray();
            for (BlockPos pos : positions) {
                JsonArray one = new JsonArray();
                one.add(pos.getX());
                one.add(pos.getY());
                one.add(pos.getZ());
                out.add(one);
            }
            return out;
        }

        List<BlockPos> wallPositions() {
            List<BlockPos> out = new ArrayList<>();
            for (int row = 0; row < 4; row++) {
                for (int column = 0; column < 16; column++) {
                    out.add(at(0, column - 8, row, 2));
                }
            }
            return out;
        }

        // ---- the first run: place

        void wall() {
            for (int rig = 0; rig < RIGS; rig++) {
                platform(rig);
            }
            stand(0, -7.5);
            table("wall");
            int placed = 0, held = 0;
            for (int row = 0; row < 4; row++) {
                for (int column = 0; column < 16; column++) {
                    BlockPos pos = at(0, column - 8, row, 2);
                    if (place(pos, wallKind(column, row))) {
                        placed++;
                    }
                    if (holds(pos, wallKind(column, row))) {
                        held++;
                    }
                }
            }
            say("wall", placed == 64 && held == 64, "placed=" + placed + " readBack=" + held + " of 64 kinds, from "
                    + read(at(0, -8, 0, 2)) + " to " + read(at(0, 7, 3, 2)));
            after(60, "wall", () -> askClient("wall", wallPositions(), new ArrayList<>()));
        }

        void light() {
            load(1);
            stand(1, -2.5);
            BlockPos pos = at(1, 0, 1, 1), beside = pos.east(), dark = at(1, 4, 1, 1);
            // Under a roof, so that the sky's light does not hide what the kind gives off.
            for (int dx = -6; dx <= 6; dx++) {
                for (int dz = -2; dz <= 4; dz++) {
                    world.setBlockState(at(1, dx, 4, dz), Blocks.STONE.getDefaultState(), 2);
                }
            }
            place(pos, 1);
            place(dark, 1);
            after(20, "light", () -> {
                int unlit = world.getLightFor(EnumSkyBlock.BLOCK, beside);
                boolean changed = place(pos, 3); // the same state: the word alone changes
                after(20, "light", () -> {
                    int lit = world.getLightFor(EnumSkyBlock.BLOCK, beside);
                    place(pos, 1);
                    after(20, "light", () -> {
                        int again = world.getLightFor(EnumSkyBlock.BLOCK, beside);
                        place(pos, 3);
                        after(20, "light", () -> {
                            int left = world.getLightFor(EnumSkyBlock.BLOCK, beside);
                            say("light", changed && unlit == 0 && lit == 14 && again == 0 && left == 14 && holds(pos, 3),
                                    "blockLightBeside kind1=" + unlit + " rekindTo3=" + lit + " rekindTo1=" + again
                                            + " rekindTo3=" + left + " (a change of word alone each time) getLightValue="
                                            + world.getBlockState(pos).getLightValue(world, pos) + " " + read(pos));
                            List<BlockPos> lights = new ArrayList<>();
                            lights.add(beside);
                            lights.add(dark.east());
                            List<BlockPos> positions = new ArrayList<>();
                            positions.add(pos);
                            positions.add(dark);
                            after(20, "light", () -> askClient("light", positions, lights));
                        });
                    });
                });
            });
        }

        /** The property rig: kinds 9 to 16, one of each remainder, in a row. */
        List<BlockPos> propPositions() {
            List<BlockPos> out = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                out.add(at(2, i - 4, 0, 1));
            }
            return out;
        }

        void props() {
            load(2);
            load(3);
            stand(2, -2.5);
            List<BlockPos> positions = propPositions();
            for (int i = 0; i < 8; i++) {
                place(positions.get(i), 9 + i);
            }
            // The break rig's blocks, for the run after the restart: a kind that breaks at once and one that drops two.
            place(at(3, 0, 0, 1), 10);
            place(at(3, 2, 0, 1), 15);
            checkProps("props");
            after(60, "props", () -> askClient("props", positions, new ArrayList<>()));
        }

        void checkProps(String step) {
            List<BlockPos> positions = propPositions();
            int right = 0;
            StringBuilder wrong = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                BlockPos pos = positions.get(i);
                LabKind expected = kind(9 + i);
                IBlockState state = world.getBlockState(pos);
                NonNullList<ItemStack> drops = NonNullList.create();
                state.getBlock().getDrops(drops, world, pos, state, 0);
                ItemStack pick = state.getBlock().getPickBlock(state, new RayTraceResult(new Vec3d(pos), EnumFacing.UP, pos),
                        world, pos, player());
                int dropCount = drops.isEmpty() ? 0 : drops.get(0).getCount();
                boolean dropRight = dropCount == expected.dropped && (drops.isEmpty()
                        || drops.get(0).getItem() == carrier.item() && drops.get(0).getMetadata() == expected.slot());
                String got = "light=" + state.getLightValue(world, pos) + " hardness=" + state.getBlockHardness(world, pos)
                        + " resistance=" + state.getBlock().getExplosionResistance(world, pos, null, null) + " sound="
                        + sound(state.getBlock().getSoundType(state, world, pos, null)) + " collision="
                        + box(state.getCollisionBoundingBox(world, pos)) + " bounds=" + box(state.getBoundingBox(world, pos))
                        + " drops=" + dropCount;
                boolean ok = holds(pos, 9 + i) && got.equals(answers(expected)) && dropRight
                        && pick.getItem() == carrier.item() && pick.getMetadata() == expected.slot();
                if (ok) {
                    right++;
                } else {
                    wrong.append(" [").append(read(pos)).append(" got ").append(got).append(" pick=").append(pick)
                            .append(" want ").append(answers(expected)).append(']');
                }
                note(step, expected.name() + " slot=" + expected.slot() + " " + got + " pick=" + pick.getMetadata());
            }
            say(step, right == 8, "kinds answering by position as their kind should: " + right + " of 8" + wrong);
            // The game's region cache, which path finding reads blocks through: the same answers by position.
            ChunkCache cache = new ChunkCache(world, positions.get(0).add(-1, -1, -1), positions.get(7).add(1, 1, 1), 0);
            int cached = 0;
            for (int i = 0; i < 8; i++) {
                BlockPos pos = positions.get(i);
                LabKind expected = kind(9 + i);
                IBlockState state = cache.getBlockState(pos);
                if (carrier.kind(cache, pos) == expected && state.getLightValue(cache, pos) == expected.light()
                        && box(state.getCollisionBoundingBox(cache, pos)).equals(box(expected.collision()))
                        && state.getBlock().isPassable(cache, pos) == (expected.collision() == null)) {
                    cached++;
                }
            }
            say(step, cached == 8, "the same kinds read through the game's region cache (ChunkCache), as path finding "
                    + "reads them: kind, light, collision and passability right at " + cached + " of 8");
        }

        // ---- the second run, after the server has stopped and started

        void rejoin() {
            for (int rig = 0; rig < RIGS; rig++) {
                load(rig);
            }
            stand(0, -7.5);
            table("rejoin");
            int held = 0;
            for (int row = 0; row < 4; row++) {
                for (int column = 0; column < 16; column++) {
                    if (holds(at(0, column - 8, row, 2), wallKind(column, row))) {
                        held++;
                    }
                }
            }
            say("rejoin", held == 64, "wall kinds as placed before the restart: " + held + " of 64, from "
                    + read(at(0, -8, 0, 2)) + " to " + read(at(0, 7, 3, 2)));
            BlockPos lamp = at(1, 0, 1, 1);
            say("rejoin", holds(lamp, 3) && world.getLightFor(EnumSkyBlock.BLOCK, lamp.east()) == 14,
                    "the light kind after the restart: " + read(lamp) + " blockLightBeside="
                            + world.getLightFor(EnumSkyBlock.BLOCK, lamp.east()));
            checkProps("rejoin");
            say("rejoin", holds(at(3, 0, 0, 1), 10) && holds(at(3, 2, 0, 1), 15), "the break rig after the restart: "
                    + read(at(3, 0, 0, 1)) + " " + read(at(3, 2, 0, 1)));
            List<BlockPos> lights = new ArrayList<>();
            lights.add(lamp.east());
            List<BlockPos> positions = wallPositions();
            positions.add(lamp);
            positions.addAll(propPositions());
            after(100, "rejoin", () -> askClient("rejoin", positions, lights));
        }

        void breaking() {
            load(3);
            EntityPlayerMP player = player();
            BlockPos instant = at(3, 0, 0, 1), twice = at(3, 2, 0, 1);
            LabKind first = kind(10), second = kind(15);
            if (player == null || !holds(instant, 10) || !holds(twice, 15)) {
                say("break", false, "the rig is not as placed: " + read(instant) + " " + read(twice));
                return;
            }
            GameType before = player.interactionManager.getGameType();
            after(30, "break", () -> {
                stand(3, -1.5);
                player.setGameType(GameType.SURVIVAL);
                player.inventory.clear();
                player.inventoryContainer.detectAndSendChanges();
            });
            // The client breaks the first as a player's click does; the server only watches.
            after(50, "break", () -> {
                JsonObject request = new JsonObject();
                request.addProperty("op", "break");
                request.addProperty("tag", "break");
                List<BlockPos> one = new ArrayList<>();
                one.add(instant);
                request.add("positions", array(one));
                channel.sendTo(new ToClient(request.toString()), player);
            });
            after(70, "break", () -> {
                boolean gone = world.isAirBlock(instant);
                List<EntityItem> items = world.getEntitiesWithinAABB(EntityItem.class, new AxisAlignedBB(instant).grow(3));
                String lying = items.isEmpty() ? "nothing" : items.get(0).getItem().toString() + " damage "
                        + items.get(0).getItem().getMetadata();
                note("break", "after the client's click: blockGone=" + gone + " removedWord=" + BlockWords.removed(world, instant)
                        + " lying=" + lying);
                player.connection.setPlayerLocation(instant.getX() + 0.5, Y, instant.getZ() + 0.5, 0, 15);
            });
            after(100, "break", () -> {
                ItemStack got = player.inventory.getStackInSlot(0);
                say("break", world.isAirBlock(instant) && got.getItem() == carrier.item() && got.getMetadata() == first.slot()
                        && got.getCount() == 1 && ((KindItemBlock) got.getItem()).kind(got) == first,
                        "the client broke " + first.name() + " (hardness 0, at once) and picked up " + got + " damage="
                                + got.getMetadata() + " kind=" + (got.getItem() == carrier.item()
                                ? ((KindItemBlock) got.getItem()).kind(got).name() : "?") + " wantSlot=" + first.slot());
                // The second is harvested as the server does it when a player's digging ends.
                player.connection.setPlayerLocation(twice.getX() + 0.5, Y, twice.getZ() - 0.5, 0, 15);
                boolean harvested = player.interactionManager.tryHarvestBlock(twice);
                note("break", "tryHarvestBlock(" + second.name() + ")=" + harvested + " removedWord="
                        + BlockWords.removed(world, twice));
            });
            after(120, "break", () -> player.connection.setPlayerLocation(twice.getX() + 0.5, Y, twice.getZ() + 0.5, 0, 15));
            after(150, "break", () -> {
                ItemStack got = player.inventory.getStackInSlot(1);
                say("break", world.isAirBlock(twice) && got.getItem() == carrier.item() && got.getMetadata() == second.slot()
                        && got.getCount() == 2, "the server harvested " + second.name() + " (drops two) and the player "
                        + "picked up " + got + " damage=" + got.getMetadata() + " wantSlot=" + second.slot());
                askClient("break", new ArrayList<>(), new ArrayList<>());
            });
            // The item places its kind: the client uses the two it picked up on the platform, as a right click does.
            BlockPos base = at(3, -2, -1, 1), target = base.up();
            after(160, "place", () -> stand(3, -1.5));
            after(175, "place", () -> {
                JsonObject request = new JsonObject();
                request.addProperty("op", "use");
                request.addProperty("tag", "place");
                request.addProperty("slot", 1);
                List<BlockPos> one = new ArrayList<>();
                one.add(base);
                request.add("positions", array(one));
                channel.sendTo(new ToClient(request.toString()), player);
            });
            after(200, "place", () -> {
                ItemStack left = player.inventory.getStackInSlot(1);
                say("place", holds(target, 15) && left.getItem() == carrier.item() && left.getCount() == 1
                        && left.getMetadata() == second.slot(), "the client used the item of " + second.name()
                        + " on the platform: " + read(target) + "; left in the hand " + left + " damage=" + left.getMetadata());
                List<BlockPos> one = new ArrayList<>();
                one.add(target);
                askClient("place", one, new ArrayList<>());
            });
            after(215, "place", () -> {
                player.setGameType(before);
                stand(3, -1.5);
            });
        }

        void movers() {
            load(4);
            stand(4, -4.5);
            IBlockState south = Blocks.PISTON.getDefaultState().withProperty(BlockDirectional.FACING, EnumFacing.SOUTH);
            // 1. A piston against a kind, and against a block with a word that may be pushed.
            BlockPos pushed = at(4, -6, 0, 1), loosePos = at(4, -4, 0, 1);
            place(pushed, 1);
            BlockWords.setWithState(world, loosePos, loose.getDefaultState(), 1234, 3);
            world.setBlockState(pushed.north(), south, 3);
            world.setBlockState(loosePos.north(), south, 3);
            world.setBlockState(pushed.north(2), Blocks.REDSTONE_BLOCK.getDefaultState(), 3);
            world.setBlockState(loosePos.north(2), Blocks.REDSTONE_BLOCK.getDefaultState(), 3);
            // 2. Sand let fall on a kind, and into a kind that has no collision.
            BlockPos under = at(4, -2, 0, 1), through = at(4, 0, 0, 1);
            place(under, 1);
            place(through, 13);
            world.setBlockState(under.up(5), Blocks.SAND.getDefaultState(), 3);
            world.setBlockState(through.up(5), Blocks.SAND.getDefaultState(), 3);
            // 3. A foreign setBlockState: over a kind, of the bare carrier, and of the carrier's state over a kind.
            BlockPos replaced = at(4, 2, 0, 1), bare = at(4, 3, 0, 1), same = at(4, 4, 0, 1);
            place(replaced, 9);
            place(same, 9);
            world.setBlockState(replaced, Blocks.GOLD_BLOCK.getDefaultState(), 3);
            world.setBlockState(bare, carrier.getDefaultState(), 3);
            boolean sameChanged = world.setBlockState(same, carrier.getDefaultState(), 3);
            IBlockState bareState = world.getBlockState(bare);
            NonNullList<ItemStack> bareDrops = NonNullList.create();
            carrier.getDrops(bareDrops, world, bare, bareState, 0);
            say("movers", world.getBlockState(replaced).getBlock() == Blocks.GOLD_BLOCK && BlockWords.get(world, replaced) == 0,
                    "foreign setBlockState over a kind: " + read(replaced) + " removedWord=" + BlockWords.removed(world, replaced));
            say("movers", bareState.getBlock() == carrier && carrier.kind(world, bare) == NONE && bareDrops.isEmpty()
                    && carrier.getPickBlock(bareState, null, world, bare, player()).isEmpty(),
                    "foreign setBlockState of the bare carrier: " + read(bare) + " hardness="
                            + bareState.getBlockHardness(world, bare) + " light=" + bareState.getLightValue(world, bare)
                            + " drops=" + bareDrops.size() + " pick=" + carrier.getPickBlock(bareState, null, world, bare, player()));
            say("movers", !sameChanged && holds(same, 9), "foreign setBlockState of the carrier's state over a kind: changed="
                    + sameChanged + " " + read(same));
            // 4. Copies that take the state and leave the word: a command's clone and set, and a restored snapshot.
            BlockPos source = at(4, 6, 0, 1), cloned = at(4, 6, 0, 3), set = at(4, 7, 0, 3), snapshot = at(4, 7, 0, 1);
            place(source, 9);
            place(snapshot, 9);
            server.getCommandManager().executeCommand(server, "clone " + xyz(source) + " " + xyz(source) + " " + xyz(cloned));
            server.getCommandManager().executeCommand(server, "setblock " + xyz(set) + " cubiclab:kind_carrier");
            world.captureBlockSnapshots = true;
            world.setBlockState(snapshot, Blocks.GLASS.getDefaultState(), 3);
            world.captureBlockSnapshots = false;
            List<BlockSnapshot> snapshots = new ArrayList<>(world.capturedBlockSnapshots);
            world.capturedBlockSnapshots.clear();
            world.restoringBlockSnapshots = true;
            for (BlockSnapshot one : snapshots) {
                one.restore(true, false);
            }
            world.restoringBlockSnapshots = false;
            note("movers", "copies without the word: /clone of " + read(source) + " gave " + read(cloned) + "; /setblock gave "
                    + read(set) + "; a block snapshot restored over a replaced kind gave " + read(snapshot));
            say("movers", holds(source, 9) && world.getBlockState(cloned).getBlock() == carrier
                    && carrier.kind(world, cloned) == NONE && carrier.kind(world, set) == NONE
                    && world.getBlockState(snapshot).getBlock() == carrier && carrier.kind(world, snapshot) == NONE,
                    "every copy made without the word reads as the no-kind, and its source keeps its kind");
            // 5. A falling block entity made of the carrier itself.
            BlockPos landing = at(4, 5, 0, 3);
            EntityFallingBlock falling = new EntityFallingBlock(world, landing.getX() + 0.5, landing.getY() + 3,
                    landing.getZ() + 0.5, carrier.getDefaultState());
            falling.fallTime = 1;
            world.spawnEntity(falling);
            // 6. World.destroyBlock drops while the block is in place.
            BlockPos destroyed = at(4, 2, 0, 3);
            place(destroyed, 15);
            world.destroyBlock(destroyed, true);
            List<EntityItem> dropped = world.getEntitiesWithinAABB(EntityItem.class, new AxisAlignedBB(destroyed).grow(1));
            ItemStack drop = dropped.isEmpty() ? ItemStack.EMPTY : dropped.get(0).getItem();
            say("movers", drop.getItem() == carrier.item() && drop.getMetadata() == kind(15).slot() && drop.getCount() == 2,
                    "World.destroyBlock of " + kind(15).name() + " dropped " + drop + " damage=" + drop.getMetadata());
            for (EntityItem item : dropped) {
                item.setDead();
            }
            // 7. A blast between a plain kind and a blast-proof one.
            BlockPos plain = at(4, 5, 2, -10), hard = at(4, 7, 2, -10);
            world.setBlockState(plain.down(), Blocks.OBSIDIAN.getDefaultState(), 3);
            world.setBlockState(hard.down(), Blocks.OBSIDIAN.getDefaultState(), 3);
            place(plain, 9);
            place(hard, 12);
            after(40, "movers", () -> {
                world.createExplosion(null, plain.getX() + 1.5, plain.getY() + 0.5, plain.getZ() + 0.5, 3.0F, true);
                say("movers", world.isAirBlock(plain) && holds(hard, 12), "a blast beside " + kind(9).name() + " (resistance "
                        + kind(9).resistance() + ") and " + kind(12).name() + " (resistance " + kind(12).resistance() + "): "
                        + read(plain) + " " + read(hard));
            });
            after(60, "movers", () -> {
                IBlockState piston = world.getBlockState(pushed.north());
                say("movers", holds(pushed, 1) && world.isAirBlock(pushed.south())
                        && piston.getBlock() == Blocks.PISTON && !piston.getValue(BlockPistonBase.EXTENDED),
                        "a powered piston against a kind does not move it: " + read(pushed) + " beyond=" + read(pushed.south())
                                + " pistonExtended=" + (piston.getBlock() == Blocks.PISTON && piston.getValue(BlockPistonBase.EXTENDED)));
                boolean moved = world.getBlockState(loosePos.south()).getBlock() == loose;
                say("movers", moved && BlockWords.get(world, loosePos.south()) == 0, "a piston moves a pushable block and "
                        + "drops its word (set to 1234 before the push): " + read(loosePos.south()) + " from " + read(loosePos));
                List<EntityItem> sand = world.getEntitiesWithinAABB(EntityItem.class, new AxisAlignedBB(through).grow(2));
                say("movers", holds(under, 1) && world.getBlockState(under.up()).getBlock() == Blocks.SAND,
                        "sand fell on a kind and lies on it: " + read(under) + " above=" + read(under.up()));
                say("movers", holds(through, 13), "sand fell into a kind without collision and did not replace it: "
                        + read(through) + " above=" + read(through.up()) + " sandItemsLying=" + sand.size());
                say("movers", world.getBlockState(landing).getBlock() == carrier && carrier.kind(world, landing) == NONE,
                        "a falling block entity of the carrier landed as the no-kind: " + read(landing));
                List<BlockPos> positions = new ArrayList<>();
                positions.add(pushed);
                positions.add(under);
                positions.add(through);
                positions.add(bare);
                positions.add(same);
                positions.add(source);
                positions.add(cloned);
                positions.add(landing);
                positions.add(hard);
                askClient("movers", positions, new ArrayList<>());
            });
        }

        static String xyz(BlockPos pos) {
            return pos.getX() + " " + pos.getY() + " " + pos.getZ();
        }

        /**
         * What the game's own block change does to a kind on the client, where Forge announces the refusal. A break
         * the server refuses: the game answers the breaker with the state alone, and Cubature sends the position
         * again with its word. The client's own asks are off meanwhile, so what mends it is the server's resend.
         * Then a placement the server refuses, with the asks on again.
         */
        void wire() {
            load(5);
            EntityPlayerMP player = player();
            BlockPos pos = at(5, 0, 0, 1), base = at(5, -2, -1, 1), target = base.up();
            if (player == null) {
                say("wire", false, "no player is connected");
                return;
            }
            GameType before = player.interactionManager.getGameType();
            place(pos, 10);
            List<BlockPos> one = new ArrayList<>();
            one.add(pos);
            int[] start = WordResend.counts();
            after(30, "wire", () -> {
                stand(5, -1.5);
                player.setGameType(GameType.SURVIVAL);
                player.inventory.clear();
                player.inventory.setInventorySlotContents(0, carrier.stack(kind(15), 1));
                player.inventoryContainer.detectAndSendChanges();
            });
            after(45, "wire", () -> askClient("wire-before", one, new ArrayList<>()));
            after(50, "wire", () -> tell(player, "asks", "wire-asks-off", one, request -> request.addProperty("on", false)));
            after(60, "wire", () -> {
                refuseBreak = pos;
                tell(player, "break", "wire", one, request -> { });
            });
            after(85, "wire", () -> {
                refuseBreak = null;
                int[] now = WordResend.counts();
                say("wire", holds(pos, 10), "the server kept the kind through the refused break: " + read(pos));
                say("wire", now[0] == start[0] + 1 && now[2] == start[2], "Cubature sent the position again after the "
                        + "refused break, and the client did not ask: " + resends());
                askClient("wire-refused", one, new ArrayList<>());
            });
            after(95, "wire", () -> tell(player, "asks", "wire-asks-on", one, request -> request.addProperty("on", true)));
            // A placement the server refuses: the client has guessed a kind onto the platform, with its word.
            after(100, "wire", () -> {
                refusePlace = target;
                List<BlockPos> under = new ArrayList<>();
                under.add(base);
                tell(player, "use", "wire-place", under, request -> request.addProperty("slot", 0));
            });
            after(125, "wire", () -> {
                refusePlace = null;
                int[] now = WordResend.counts();
                ItemStack held = player.inventory.getStackInSlot(0);
                say("wire", world.isAirBlock(target) && BlockWords.get(world, target) == 0 && held.getCount() == 1
                        && now[1] == start[1] + 1, "the server refused the placement and put the air back: " + read(target)
                        + "; in the hand " + held + " damage=" + held.getMetadata() + "; " + resends());
                List<BlockPos> both = new ArrayList<>();
                both.add(target);
                both.add(pos);
                askClient("wire-place", both, new ArrayList<>());
            });
            after(135, "wire", () -> player.setGameType(before));
        }

        /**
         * A dig the client ends before the server has counted it done, which nothing announces. The client starts
         * digging a kind, takes the block away on its side and sends the stop after {@code lead} ticks, long before
         * the dig is due. The server, not done, answers with the game's own block change, the state alone, and goes
         * on digging. The client must hold the kind again while the server still does, by asking for its word; and
         * when the server finishes the block must go, as the kind's item.
         */
        void dig() {
            load(6);
            EntityPlayerMP player = player();
            BlockPos pos = at(6, 0, 0, 1);
            int lead = 8;
            if (player == null) {
                say("dig", false, "no player is connected");
                return;
            }
            GameType before = player.interactionManager.getGameType();
            place(pos, 9);
            LabKind dug = kind(9);
            List<BlockPos> one = new ArrayList<>();
            one.add(pos);
            int[] start = WordResend.counts();
            after(30, "dig", () -> {
                stand(6, -1.5);
                player.setGameType(GameType.SURVIVAL);
                player.inventory.clear();
                player.inventoryContainer.detectAndSendChanges();
            });
            after(50, "dig", () -> askClient("dig-before", one, new ArrayList<>()));
            after(60, "dig", () -> {
                float perTick = world.getBlockState(pos).getPlayerRelativeBlockHardness(player, world, pos);
                note("dig", "the dig of " + dug.name() + " (hardness " + dug.hardness() + ", bare hand) advances " + perTick
                        + " a tick on the server: done after " + (int) Math.ceil(1 / perTick) + " ticks, taken at the stop "
                        + "from " + (int) Math.ceil(0.7f / perTick) + "; the client stops after " + lead);
                tell(player, "dig", "dig", one, request -> request.addProperty("ticks", lead));
            });
            // The stop has come and been answered; the server is still digging.
            after(85, "dig", () -> {
                int[] now = WordResend.counts();
                say("dig", holds(pos, 9), "the server has not finished the dig and holds the kind: " + read(pos));
                say("dig", now[0] == start[0] && now[1] == start[1] && now[2] > start[2] && now[3] > start[3],
                        "no refusal was announced; the client asked and was answered: " + resends());
                askClient("dig-asked", one, new ArrayList<>());
            });
            after(150, "dig", () -> {
                List<EntityItem> items = world.getEntitiesWithinAABB(EntityItem.class, new AxisAlignedBB(pos).grow(3));
                ItemStack lying = items.isEmpty() ? ItemStack.EMPTY : items.get(0).getItem();
                say("dig", world.isAirBlock(pos) && items.size() == 1 && lying.getItem() == carrier.item()
                        && lying.getMetadata() == dug.slot() && lying.getCount() == 1, "the server finished the dig: "
                        + read(pos) + ", lying " + lying + " damage=" + lying.getMetadata() + " wantSlot=" + dug.slot());
                askClient("dig-done", one, new ArrayList<>());
            });
            after(160, "dig", () -> player.setGameType(before));
        }

        /**
         * A dig at a position under spawn protection, which a dedicated server refuses without any event: it does
         * not start the dig and answers the breaker with the game's own block change. Nothing tells Cubature, so
         * the client's own ask must bring the kind back. The player is an operator in the lab and protection lets
         * operators through, so for the step another name holds the operator list and the player is taken off it,
         * and the world's spawn point is moved to the rig; both are put back at the end.
         *
         * <p>Then an item's use under the same protection that changes a carrier's kind and no state. The server
         * refuses it without running the item, and the block changes it answers with carry the state the client
         * holds already, so only the client's ask for its own guess takes the guess back. It is done twice: with
         * the asks off, to show the client keeps its guess without them, and with the asks on.
         */
        void spawn() {
            if (!server.isDedicatedServer()) {
                note("spawn", "not run: only a dedicated server protects the spawn (MinecraftServer.isBlockProtected "
                        + "answers false, and the integrated server does not replace it)");
                return;
            }
            load(7);
            EntityPlayerMP player = player();
            BlockPos pos = at(7, 0, 0, 1);
            if (player == null) {
                say("spawn", false, "no player is connected");
                return;
            }
            GameType before = player.interactionManager.getGameType();
            BlockPos spawnBefore = world.getSpawnPoint();
            GameProfile warden = new GameProfile(UUID.nameUUIDFromBytes("cubiclab:warden".getBytes(StandardCharsets.UTF_8)),
                    "LabWarden");
            BlockPos unasked = at(7, -2, 0, 1), guessed = at(7, 2, 0, 1);
            place(pos, 10);
            place(unasked, 9);
            place(guessed, 9);
            List<BlockPos> one = new ArrayList<>();
            one.add(pos);
            List<BlockPos> guesses = new ArrayList<>();
            guesses.add(unasked);
            guesses.add(guessed);
            int[] start = WordResend.counts();
            int breaksBefore = breakEvents;
            int[] rekindStart = new int[5];
            int placesBefore = placeEvents + multiEvents;
            after(30, "spawn", () -> {
                stand(7, -1.5);
                player.setGameType(GameType.SURVIVAL);
                player.inventory.clear();
                player.inventory.setInventorySlotContents(0, new ItemStack(pair, 2, 3));
                player.sendContainerToPlayer(player.inventoryContainer);
                server.getPlayerList().addOp(warden);
                server.getPlayerList().removeOp(player.getGameProfile());
                world.setSpawnPoint(at(7, 0, 0, 0));
                say("spawn", server.isBlockProtected(world, pos, player), "the position is under spawn protection for the "
                        + "player: spawn point " + world.getSpawnPoint() + ", protection " + server.getSpawnProtectionSize()
                        + " blocks, the player an operator: " + server.getPlayerList().canSendCommands(player.getGameProfile()));
            });
            after(45, "spawn", () -> {
                askClient("spawn-before", one, new ArrayList<>());
                askClient("spawn-rekind-before", guesses, new ArrayList<>());
            });
            after(60, "spawn", () -> tell(player, "break", "spawn", one, request -> { }));
            after(85, "spawn", () -> {
                int[] now = WordResend.counts();
                say("spawn", holds(pos, 10), "the server kept the kind at the protected position: " + read(pos));
                say("spawn", breakEvents == breaksBefore && now[0] == start[0] && now[1] == start[1] && now[2] == start[2] + 1
                        && now[3] == start[3] + 1, "no break event was posted and nothing was sent again unasked (break events "
                        + (breakEvents - breaksBefore) + "); the client asked once and was answered: " + resends());
                askClient("spawn-refused", one, new ArrayList<>());
            });
            // A change of kind alone under protection, first with the client's asks off.
            after(90, "spawn", () -> tell(player, "asks", "spawn-asks-off", one, request -> request.addProperty("on", false)));
            after(95, "spawn", () -> use(player, "spawn-rekind-unasked", unasked.down(), 0));
            after(115, "spawn", () -> {
                say("spawn", holds(unasked, 9) && placeEvents + multiEvents == placesBefore, "the server refused a change of "
                        + "kind alone under spawn protection and posted no placement event: " + read(unasked));
                List<BlockPos> first = new ArrayList<>();
                first.add(unasked);
                askClient("spawn-rekind-unasked", first, new ArrayList<>());
            });
            // The server's own block change takes that guess back; then the same use with the asks on.
            after(120, "spawn", () -> {
                tell(player, "asks", "spawn-asks-on", one, request -> request.addProperty("on", true));
                IBlockState state = world.getBlockState(unasked);
                world.notifyBlockUpdate(unasked, state, state, 2);
            });
            after(125, "spawn", () -> {
                System.arraycopy(WordResend.counts(), 0, rekindStart, 0, 5);
                use(player, "spawn-rekind", guessed.down(), 0);
            });
            after(150, "spawn", () -> {
                int[] now = WordResend.counts();
                say("spawn", holds(guessed, 9) && placeEvents + multiEvents == placesBefore && now[1] == rekindStart[1]
                        && now[2] == rekindStart[2] + 1 && now[3] == rekindStart[3] + 1, "the server refused the same use "
                        + "again without an event (" + read(guessed) + "); the client asked once for its guess and was "
                        + "answered: " + resends());
                askClient("spawn-rekind", guesses, new ArrayList<>());
            });
            // Put back whatever happened above: this runs even when an earlier part threw.
            after(165, "spawn", () -> {
                player.inventory.clear();
                player.sendContainerToPlayer(player.inventoryContainer);
                world.setSpawnPoint(spawnBefore);
                server.getPlayerList().addOp(player.getGameProfile());
                server.getPlayerList().removeOp(warden);
                player.setGameType(before);
                say("spawn", world.getSpawnPoint().equals(spawnBefore) && !server.isBlockProtected(world, pos, player)
                        && server.getPlayerList().canSendCommands(player.getGameProfile())
                        && !server.getPlayerList().canSendCommands(warden), "the spawn point and the operators are as "
                        + "before: spawn point " + world.getSpawnPoint() + ", the player an operator again");
            });
        }

        /**
         * A placement of several blocks, which Forge announces as one {@code MultiPlaceEvent}: the lab's pair item
         * sets two blocks at one use. Refused, both go back to air and the hand keeps the item; let through, both
         * kinds stand. Then the known limit, by the game's own path: a refused placement that had put glass over a
         * kind brings the carrier back without its word. Last, a refused placement whose item had set a kind over
         * a kind: a change of word alone, which Forge sees by the word snapshot, so the kind that was there is put
         * back.
         */
        void multi() {
            load(8);
            EntityPlayerMP player = player();
            if (player == null) {
                say("multi", false, "no player is connected");
                return;
            }
            BlockPos base = at(8, -3, -1, 1), lower = base.up(), upper = lower.up();
            BlockPos glassBase = at(8, 0, -1, 1), glassLower = glassBase.up(), glassOver = glassLower.up();
            BlockPos kindBase = at(8, 3, -1, 1), kindLower = kindBase.up(), kindOver = kindLower.up();
            GameType before = player.interactionManager.getGameType();
            place(glassOver, 9);
            place(kindOver, 9);
            List<BlockPos> two = new ArrayList<>();
            two.add(lower);
            two.add(upper);
            int[] start = WordResend.counts();
            int multiBefore = multiEvents, singleBefore = placeEvents, wordsBefore = wordSnapshots;
            after(30, "multi", () -> {
                stand(8, -1.5);
                player.setGameType(GameType.SURVIVAL);
                player.inventory.clear();
                player.inventory.setInventorySlotContents(0, new ItemStack(pair, 2, 0));
                player.inventory.setInventorySlotContents(1, new ItemStack(pair, 1, 1));
                player.inventory.setInventorySlotContents(2, new ItemStack(pair, 1, 2));
                player.inventoryContainer.detectAndSendChanges();
            });
            // 1. Two kinds onto air, refused.
            after(50, "multi", () -> {
                refusePlace = lower;
                use(player, "multi-refused", base, 0);
            });
            after(75, "multi", () -> {
                refusePlace = null;
                int[] now = WordResend.counts();
                ItemStack held = player.inventory.getStackInSlot(0);
                say("multi", world.isAirBlock(lower) && world.isAirBlock(upper) && BlockWords.get(world, lower) == 0
                        && BlockWords.get(world, upper) == 0 && held.getCount() == 2 && multiEvents == multiBefore + 1
                        && now[1] == start[1] + 2, "the server refused a placement of two kinds and put the air back: "
                        + read(lower) + " " + read(upper) + "; in the hand " + held + "; MultiPlaceEvents "
                        + (multiEvents - multiBefore) + "; " + resends());
                askClient("multi-refused", two, new ArrayList<>());
            });
            // 2. The same, let through.
            after(85, "multi", () -> use(player, "multi-placed", base, 0));
            after(110, "multi", () -> {
                ItemStack held = player.inventory.getStackInSlot(0);
                say("multi", holds(lower, PAIR_LOWER) && holds(upper, PAIR_UPPER) && held.getCount() == 1
                        && multiEvents == multiBefore + 2, "a placement of two kinds went through a MultiPlaceEvent: "
                        + read(lower) + " " + read(upper) + "; in the hand " + held + "; MultiPlaceEvents "
                        + (multiEvents - multiBefore));
                askClient("multi-placed", two, new ArrayList<>());
            });
            // 3. The known limit: glass over a kind, refused. The snapshot brings the carrier back without its word.
            after(120, "multi", () -> {
                refusePlace = glassLower;
                use(player, "multi-over-glass", glassBase, 1);
            });
            after(145, "multi", () -> {
                refusePlace = null;
                note("multi", "the known limit: a refused placement had put glass over " + kind(9).name()
                        + "; the restored snapshot gave " + read(glassOver) + " (below it " + read(glassLower) + ")");
                say("multi", world.getBlockState(glassOver).getBlock() == carrier && carrier.kind(world, glassOver) == NONE
                        && world.isAirBlock(glassLower), "the kind a refused placement had replaced is lost and reads as "
                        + "the no-kind, as docs/KINDS.md says: " + read(glassOver));
                List<BlockPos> positions = new ArrayList<>();
                positions.add(glassLower);
                positions.add(glassOver);
                askClient("multi-over-glass", positions, new ArrayList<>());
            });
            // 4. A kind over a kind, refused: the upper block's state does not change, and its word snapshot puts
            // the kind back.
            after(155, "multi", () -> {
                refusePlace = kindLower;
                use(player, "multi-over-kind", kindBase, 2);
            });
            after(180, "multi", () -> {
                refusePlace = null;
                ItemStack held = player.inventory.getStackInSlot(2);
                say("multi", holds(kindOver, 9) && world.isAirBlock(kindLower) && held.getCount() == 1
                        && multiEvents == multiBefore + 4 && placeEvents == singleBefore && wordSnapshots == wordsBefore + 1
                        && lastSnapshotWord == KINDS.with(0, kind(9)), "a refused placement had set " + kind(PAIR_UPPER).name()
                        + " over " + kind(9).name() + ", a change of word alone, and the kind that was there is back: "
                        + read(kindOver) + " (below it " + read(kindLower) + "); in the hand " + held + "; events of several "
                        + "blocks " + (multiEvents - multiBefore - 3) + ", of one block " + (placeEvents - singleBefore)
                        + "; word snapshots in them " + (wordSnapshots - wordsBefore) + ", the last holding word "
                        + lastSnapshotWord);
                List<BlockPos> positions = new ArrayList<>();
                positions.add(kindLower);
                positions.add(kindOver);
                askClient("multi-over-kind", positions, new ArrayList<>());
            });
            after(190, "multi", () -> player.setGameType(before));
        }

        /**
         * An item's use that changes a carrier's kind and no state, on the rig of the multi step, at its near end.
         * Alone, it is a placement of one block: refused, the kind that was there is back on both sides and the
         * hand keeps the item; let through, the new kind stands. Refused over a kind that gives off light, the
         * light is back too. With another block set in the same use it is a placement of several blocks, here let
         * through.
         */
        void rekind() {
            load(8);
            EntityPlayerMP player = player();
            if (player == null) {
                say("rekind", false, "no player is connected");
                return;
            }
            // At the near end of the platform: a tour's view is taken only more than 8 blocks from the one before.
            BlockPos oneBase = at(8, -6, -1, -8), one = oneBase.up();
            BlockPos litBase = at(8, 6, -1, -8), lit = litBase.up();
            BlockPos overBase = at(8, -5, -1, -10), overLower = overBase.up(), overUpper = overLower.up();
            GameType before = player.interactionManager.getGameType();
            place(one, 9);
            place(lit, 11);
            place(overUpper, 9);
            List<BlockPos> first = new ArrayList<>(), glowing = new ArrayList<>(), beside = new ArrayList<>();
            first.add(one);
            glowing.add(lit);
            beside.add(lit.up());
            int[] start = WordResend.counts();
            int multiBefore = multiEvents, singleBefore = placeEvents, wordsBefore = wordSnapshots;
            int[] lightBefore = new int[1];
            after(30, "rekind", () -> {
                stand(8, -11.5);
                player.setGameType(GameType.SURVIVAL);
                player.inventory.clear();
                player.inventory.setInventorySlotContents(0, new ItemStack(pair, 3, 3));
                player.inventory.setInventorySlotContents(1, new ItemStack(pair, 1, 2));
                player.sendContainerToPlayer(player.inventoryContainer);
            });
            after(45, "rekind", () -> {
                lightBefore[0] = world.getLightFor(EnumSkyBlock.BLOCK, lit.up());
                List<BlockPos> all = new ArrayList<>();
                all.add(one);
                all.add(lit);
                all.add(overUpper);
                askClient("rekind-before", all, beside);
            });
            // 1. A change of kind alone, refused.
            after(55, "rekind", () -> {
                refusePlace = one;
                use(player, "rekind-refused", oneBase, 0);
            });
            after(80, "rekind", () -> {
                refusePlace = null;
                int[] now = WordResend.counts();
                ItemStack held = player.inventory.getStackInSlot(0);
                say("rekind", holds(one, 9) && held.getCount() == 3 && placeEvents == singleBefore + 1
                        && multiEvents == multiBefore && wordSnapshots == wordsBefore + 1
                        && lastSnapshotWord == KINDS.with(0, kind(9)) && now[1] == start[1] + 1, "the server refused a change "
                        + "of kind alone and the kind that was there is back: " + read(one) + "; in the hand " + held
                        + "; events of one block " + (placeEvents - singleBefore) + ", of several "
                        + (multiEvents - multiBefore) + "; word snapshots in them " + (wordSnapshots - wordsBefore)
                        + ", the last holding word " + lastSnapshotWord + "; " + resends());
                askClient("rekind-refused", first, new ArrayList<>());
            });
            // 2. The same, let through.
            after(90, "rekind", () -> use(player, "rekind-placed", oneBase, 0));
            after(115, "rekind", () -> {
                ItemStack held = player.inventory.getStackInSlot(0);
                say("rekind", holds(one, PAIR_UPPER) && held.getCount() == 2 && placeEvents == singleBefore + 2
                        && wordSnapshots == wordsBefore + 2, "a change of kind alone went through a placement event of one "
                        + "block: " + read(one) + "; in the hand " + held + "; events of one block "
                        + (placeEvents - singleBefore) + "; word snapshots in them " + (wordSnapshots - wordsBefore));
                askClient("rekind-placed", first, new ArrayList<>());
            });
            // 3. Refused over a kind that gives off light: the light comes back with the kind.
            after(125, "rekind", () -> {
                refusePlace = lit;
                use(player, "rekind-lit-refused", litBase, 0);
            });
            after(150, "rekind", () -> {
                refusePlace = null;
                int light = world.getLightFor(EnumSkyBlock.BLOCK, lit.up());
                say("rekind", holds(lit, 11) && lightBefore[0] == 14 && light == lightBefore[0], "a refused change of kind "
                        + "over a kind that gives off light put the kind and its light back: " + read(lit)
                        + ", block light beside it " + light + ", before the use " + lightBefore[0]);
                askClient("rekind-lit-refused", glowing, beside);
            });
            // 4. A kind set below and the kind above changed in one use, let through.
            after(160, "rekind", () -> use(player, "rekind-over-kind", overBase, 1));
            after(185, "rekind", () -> {
                say("rekind", holds(overLower, PAIR_LOWER) && holds(overUpper, PAIR_UPPER)
                        && multiEvents == multiBefore + 1, "a kind set under a kind whose kind the same use changed went "
                        + "through a placement event of several blocks: " + read(overLower) + " " + read(overUpper)
                        + "; events of several blocks " + (multiEvents - multiBefore));
                List<BlockPos> positions = new ArrayList<>();
                positions.add(overLower);
                positions.add(overUpper);
                askClient("rekind-over-kind", positions, new ArrayList<>());
            });
            after(195, "rekind", () -> player.setGameType(before));
        }

        /** Has the client use the item of a hotbar slot on the top of a block. */
        void use(EntityPlayerMP player, String tag, BlockPos on, int slot) {
            List<BlockPos> under = new ArrayList<>();
            under.add(on);
            tell(player, "use", tag, under, request -> request.addProperty("slot", slot));
        }

        /** The burst's blocks: 640 of them, ten messages of asks at the most a message carries. */
        List<BlockPos> burstPositions() {
            List<BlockPos> out = new ArrayList<>();
            for (int dy = 0; dy < 4; dy++) {
                for (int dz = -9; dz <= 0; dz++) {
                    for (int dx = -8; dx <= 7; dx++) {
                        out.add(at(9, dx, dy, dz));
                    }
                }
            }
            return out;
        }

        /**
         * The limits of the client's asks. The client writes 640 kinds again without their words in one tick, as
         * the game's own packets would, so every one of them is to be asked for. The asks must stay within what the
         * server answers (256 positions in 20 ticks a player), a message must carry no more than 64, and every kind
         * must be back on the client at the end.
         */
        void burst() {
            load(9);
            EntityPlayerMP player = player();
            if (player == null) {
                say("burst", false, "no player is connected");
                return;
            }
            List<BlockPos> positions = burstPositions();
            int placed = 0;
            for (int i = 0; i < positions.size(); i++) {
                if (place(positions.get(i), 1 + 8 * (i % 100))) {
                    placed++;
                }
            }
            int count = placed;
            int[][] start = new int[1][];
            after(20, "burst", () -> {
                stand(9, 3.5, 180);
                tally("burst-before", positions);
            });
            after(40, "burst", () -> {
                start[0] = WordResend.counts();
                clientMost = -1;
                clientMostInTwenty = -1;
                trace = new ArrayList<>();
                trace.add(start[0]);
                note("burst", "placed " + count + " kinds of " + positions.size() + "; the client now writes them again "
                        + "without their words, in one tick");
                tell(player, "burst", "burst", positions, request -> request.addProperty("ticks", 120));
            });
            after(175, "burst", () -> {
                List<int[]> sampled = trace;
                trace = null;
                int[] now = WordResend.counts();
                // The server's windows, as its budget counts them: a window opens at the first ask 20 ticks or more
                // after the last one opened.
                int most = 0, inWindow = 0, opened = -20, first = -1, last = -1;
                StringBuilder ticks = new StringBuilder();
                for (int t = 1; t < sampled.size(); t++) {
                    int asks = sampled.get(t)[2] - sampled.get(t - 1)[2];
                    int answered = sampled.get(t)[3] - sampled.get(t - 1)[3];
                    int declined = sampled.get(t)[4] - sampled.get(t - 1)[4];
                    if (asks == 0) {
                        continue;
                    }
                    if (t - opened >= 20) {
                        opened = t;
                        inWindow = 0;
                    }
                    inWindow += answered;
                    most = Math.max(most, inWindow);
                    first = first < 0 ? t : first;
                    last = answered > 0 ? t : last;
                    ticks.append(' ').append(t).append(':').append(asks).append('/').append(answered).append('/').append(declined);
                }
                int asked = now[2] - start[0][2], answered = now[3] - start[0][3], declined = now[4] - start[0][4];
                note("burst", "the server's ticks with asks, from the burst on, as tick:messages/answered/unanswered:" + ticks);
                say("burst", most <= 256, "the server answered no more than 256 positions in any of its windows of 20 "
                        + "ticks: at most " + most);
                say("burst", declined == 0 && answered == positions.size(), "the client's asks stayed within what the "
                        + "server answers: " + asked + " messages, " + answered + " positions answered, " + declined
                        + " unanswered, of " + positions.size() + " lost; first ask at tick " + first + ", last answer at "
                        + "tick " + last);
                say("burst", clientMost >= 0 && clientMost <= 64, "the client asked for no more than 64 positions in a "
                        + "tick: at most " + clientMost);
                say("burst", clientMostInTwenty >= 0 && clientMostInTwenty <= 256, "the client asked for no more than 256 "
                        + "positions in any 20 of its ticks: at most " + clientMostInTwenty);
                tally("burst-mended", positions);
            });
        }
    }

    /** The client's answer to a request, printed and compared with what the server sent with the request. */
    static void received(EntityPlayerMP player, String text) {
        JsonObject report = new JsonParser().parse(text).getAsJsonObject();
        String tag = report.get("tag").getAsString();
        LOG.info("CUBICLAB_KINDS client {} {}", tag, text);
        if (tag.equals("dig-stop")) {
            // The client's own end of the dig: it has taken the block away, and the game has not answered yet.
            say("dig", report.get("removed").getAsBoolean() && "minecraft:air".equals(report.get("blockAfter").getAsString())
                    && report.get("wordAfter").getAsInt() == 0, "the client ended its dig after "
                    + report.get("ticks") + " ticks and took the block away on its side: block "
                    + report.get("blockAfter").getAsString() + ", word " + report.get("wordAfter"));
        }
        if (tag.equals("burst-start")) {
            say("burst", report.get("wordless").getAsInt() == report.get("of").getAsInt(), "the client wrote "
                    + report.get("of") + " kinds again without their words: word-less at " + report.get("wordless"));
        }
        if (tag.equals("burst-trace")) {
            JsonArray sent = report.getAsJsonArray("sentPerTick");
            int most = 0, mostInTwenty = 0;
            for (int t = 0; t < sent.size(); t++) {
                most = Math.max(most, sent.get(t).getAsInt());
                int inTwenty = 0;
                for (int u = t; u < sent.size() && u < t + 20; u++) {
                    inTwenty += sent.get(u).getAsInt();
                }
                mostInTwenty = Math.max(mostInTwenty, inTwenty);
            }
            clientMost = most;
            clientMostInTwenty = mostInTwenty;
            note("burst", "the positions the client asked for, tick by tick from the burst on: "
                    + report.get("sentPerTick") + "; its counts now (noted, asked, answered, dropped, asked again, "
                    + "given up): " + report.get("wordAsks"));
        }
        if (report.has("tally")) {
            int total = report.get("total").getAsInt(), same = report.get("same").getAsInt();
            int snapshotSame = report.get("snapshotSame").getAsInt();
            say(tag, same == total && snapshotSame == total, "client words equal to the server's: world " + same + " of "
                    + total + ", snapshot " + snapshotSame + " of " + total + "; word-less on the client: "
                    + report.get("wordless"));
            return;
        }
        if (!report.has("words") || !report.has("serverWords")) {
            return;
        }
        if (tag.equals("spawn-rekind-unasked")) {
            // With its asks off the client must still hold its guess: this is what the ask is there to take back.
            int client = report.getAsJsonArray("words").get(0).getAsInt();
            int held = report.getAsJsonArray("serverWords").get(0).getAsInt();
            say("spawn", client == KINDS.with(0, kind(PAIR_UPPER)) && held == KINDS.with(0, kind(9)), "with its asks off the "
                    + "client kept its guess, which the server never held: client word " + client + " ("
                    + KINDS.ofWord(client).name() + "), server word " + held + " (" + KINDS.ofWord(held).name() + ")");
            return;
        }
        JsonArray words = report.getAsJsonArray("words"), server = report.getAsJsonArray("serverWords");
        JsonArray snapshot = report.getAsJsonArray("snapshotWords"), picks = report.getAsJsonArray("picks");
        JsonArray kinds = report.getAsJsonArray("kinds"), asked = report.getAsJsonArray("colorAsked");
        int same = 0, snapshotSame = 0, picksRight = 0, carriers = 0, coloredByKind = 0, coloredWithout = 0;
        for (int i = 0; i < words.size(); i++) {
            int word = server.get(i).getAsInt();
            if (words.get(i).getAsInt() == word) {
                same++;
            }
            if (snapshot.get(i).getAsInt() == word) {
                snapshotSame++;
            }
            if (kinds.get(i).getAsInt() > 0) {
                carriers++;
                if (picks.get(i).getAsInt() == KINDS.field().get(word)) {
                    picksRight++;
                }
                if ((asked.get(i).getAsInt() & 2) != 0) {
                    coloredByKind++;
                }
                if ((asked.get(i).getAsInt() & 1) != 0) {
                    coloredWithout++;
                }
            }
        }
        String counted = "client words equal to the server's: world " + same + " of " + words.size() + ", snapshot "
                + snapshotSame + " of " + words.size() + "; pick block gives the kind's item at " + picksRight + " of "
                + carriers + " kinds";
        say(tag, same == words.size() && snapshotSame == words.size() && picksRight == carriers, counted);
        if (report.has("wordAsks")) {
            JsonArray asks = report.getAsJsonArray("wordAsks");
            note(tag, "the client's asks for words so far: noted=" + asks.get(0) + " asked=" + asks.get(1) + " answered="
                    + asks.get(2) + " dropped=" + asks.get(3) + " askedAgain=" + asks.get(4) + " givenUp=" + asks.get(5)
                    + "; " + resends());
        }
        note(tag, "the client's renderer asked the carrier's color at " + carriers + " kinds: with the kind read at "
                + coloredByKind + ", with no kind read at " + coloredWithout + "; by block access "
                + report.get("colorCallsNoKindThenKind") + " (calls that read no kind, calls that read one)");
        JsonArray lights = report.getAsJsonArray("lights"), serverLights = report.getAsJsonArray("serverLights");
        if (lights.size() > 0 && serverLights != null) {
            say(tag, lights.equals(serverLights), "client block light " + lights + " against the server's " + serverLights);
        }
        JsonObject table = report.getAsJsonObject("table");
        say(tag, table.get("digest").getAsString().equals(KINDS.table().digest()), "the client's table (its own, as shipped: "
                + "nothing sends it the server's): epoch " + table.get("epoch") + ", " + table.get("slots") + " slots, digest "
                + table.get("digest").getAsString() + " against the server's " + KINDS.table().digest()
                + "; remote=" + !report.get("localChannel").getAsBoolean() + " quadrature=" + report.get("quadrature"));
        note(tag, "first sight of the wall's cubes on the client: " + report.get("firstSight"));
    }

    public static final class ToClient implements IMessage {
        String json;

        public ToClient() {
        }

        ToClient(String json) {
            this.json = json;
        }

        @Override public void fromBytes(ByteBuf buf) {
            json = buf.readCharSequence(buf.readInt(), StandardCharsets.UTF_8).toString();
        }

        @Override public void toBytes(ByteBuf buf) {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            buf.writeInt(bytes.length);
            buf.writeBytes(bytes);
        }

        public static final class Handler implements IMessageHandler<ToClient, IMessage> {
            @Override public IMessage onMessage(ToClient message, MessageContext context) {
                LabKindsClient.request(message.json);
                return null;
            }
        }
    }

    public static final class ToServer implements IMessage {
        String json;

        public ToServer() {
        }

        ToServer(String json) {
            this.json = json;
        }

        @Override public void fromBytes(ByteBuf buf) {
            json = buf.readCharSequence(buf.readInt(), StandardCharsets.UTF_8).toString();
        }

        @Override public void toBytes(ByteBuf buf) {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            buf.writeInt(bytes.length);
            buf.writeBytes(bytes);
        }

        public static final class Handler implements IMessageHandler<ToServer, IMessage> {
            @Override public IMessage onMessage(ToServer message, MessageContext context) {
                EntityPlayerMP player = context.getServerHandler().player;
                player.getServerWorld().addScheduledTask(() -> received(player, message.json));
                return null;
            }
        }
    }
}
