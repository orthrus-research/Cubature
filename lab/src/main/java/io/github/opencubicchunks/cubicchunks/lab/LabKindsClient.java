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
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.opencubicchunks.cubicchunks.api.client.CubeSource;
import io.github.opencubicchunks.cubicchunks.api.client.ICubeSnapshot;
import io.github.opencubicchunks.cubicchunks.api.client.ICubeSource;
import io.github.opencubicchunks.cubicchunks.api.world.kind.Kind;
import io.github.opencubicchunks.cubicchunks.api.world.kind.KindItemBlock;
import io.github.opencubicchunks.cubicchunks.api.world.kind.KindTable;
import io.github.opencubicchunks.cubicchunks.api.world.word.BlockWords;
import io.github.opencubicchunks.cubicchunks.core.world.cube.WordAsks;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.ModelBakery;
import net.minecraft.client.renderer.block.model.ModelResourceLocation;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.network.play.client.CPacketPlayerDigging;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.IBlockAccess;
import net.minecraftforge.client.event.ColorHandlerEvent;
import net.minecraftforge.client.event.ModelRegistryEvent;
import net.minecraftforge.client.model.ModelLoader;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * The client's half of the kinds proof ({@link LabKinds}): the carrier's model and its color, which is asked by
 * position and so is where a renderer shows whether it reads a block's word, and the client's own report of what it
 * holds, which it sends to the server when a step asks.
 *
 * <p>The color handler counts what it is asked: by the class of the block access it was given, how often the word
 * there was zero and how often it named a kind, and for each position which of the two it has seen. The client also
 * watches the two cubes of the wall and notes, in the tick it first finds each loaded, how many of the wall's words
 * the cube already holds.
 */
public final class LabKindsClient {

    /** By the class of the block access a color was asked through: calls that read no kind, and calls that read one. */
    private static final Map<String, AtomicIntegerArray> calls = new ConcurrentHashMap<>();
    /** By position: 1 when a color was asked there and no kind was read, 2 when a kind was read, 3 for both. */
    private static final Map<Long, Integer> asked = new ConcurrentHashMap<>();
    private static final List<Sight> sights = new ArrayList<>();
    private static long ticks;
    /** A dig under way: where, the ticks left before the client ends it, the ticks asked for, and its tag. */
    private static BlockPos digging;
    private static int digLeft;
    private static int digTicks;
    private static String digTag;
    /** After a burst: the positions Cubature asked for in each tick since, the ticks left to count, and the tag. */
    private static JsonArray sentPerTick;
    private static int traceLeft;
    private static int sentBefore;
    private static String traceTag;

    /** One cube of the wall: when the client first held it, and what it held then. */
    private static final class Sight {
        final int x, y, z;
        final List<BlockPos> wall = new ArrayList<>();
        long tick = -1, version;
        int words;

        Sight(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }

    private LabKindsClient() {
    }

    static void initialize() {
        MinecraftForge.EVENT_BUS.register(new LabKindsClient());
        Map<Long, Sight> byCube = new HashMap<>();
        for (int row = 0; row < 4; row++) {
            for (int column = 0; column < 16; column++) {
                BlockPos pos = LabKinds.at(0, column - 8, row, 2);
                Sight sight = byCube.computeIfAbsent(new BlockPos(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4).toLong(),
                        key -> new Sight(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4));
                sight.wall.add(pos);
            }
        }
        sights.addAll(byCube.values());
    }

    @SubscribeEvent public void models(ModelRegistryEvent event) {
        Item item = LabKinds.carrier.item();
        ModelResourceLocation model = new ModelResourceLocation("cubiclab:kind_carrier", "inventory");
        // One model for every damage value: the color tells the kinds apart.
        ModelLoader.setCustomMeshDefinition(item, stack -> model);
        ModelBakery.registerItemVariants(item, model);
        ModelLoader.setCustomMeshDefinition(LabKinds.pair, stack -> model);
    }

    @SubscribeEvent public void blockColors(ColorHandlerEvent.Block event) {
        event.getBlockColors().registerBlockColorHandler(LabKindsClient::color, LabKinds.carrier);
    }

    @SubscribeEvent public void itemColors(ColorHandlerEvent.Item event) {
        event.getItemColors().registerItemColorHandler((stack, tint) ->
                ((LabKinds.LabKind) ((KindItemBlock) stack.getItem()).kind(stack)).color, LabKinds.carrier.item());
    }

    /** The carrier's color, by position: its kind's, read from the word as the block access it is given answers it. */
    private static int color(IBlockState state, IBlockAccess access, BlockPos pos, int tint) {
        if (access == null || pos == null) {
            return LabKinds.NONE.color;
        }
        Kind kind = LabKinds.KINDS.ofWord(BlockWords.get(access, pos));
        calls.computeIfAbsent(access.getClass().getName(), name -> new AtomicIntegerArray(2))
                .incrementAndGet(kind.isNone() ? 0 : 1);
        asked.merge(pos.toLong(), kind.isNone() ? 1 : 2, (a, b) -> a | b);
        return ((LabKinds.LabKind) kind).color;
    }

    @SubscribeEvent public void tick(TickEvent.ClientTickEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        if (digging != null && mc.world != null && mc.player != null && mc.getConnection() != null && --digLeft <= 0) {
            endDig(mc);
        }
        if (sentPerTick != null && mc.world != null && mc.getConnection() != null) {
            int sent = WordAsks.counts()[1];
            sentPerTick.add(sent - sentBefore);
            sentBefore = sent;
            if (--traceLeft <= 0) {
                JsonObject report = new JsonObject();
                report.addProperty("tag", traceTag + "-trace");
                report.add("sentPerTick", sentPerTick);
                report.add("wordAsks", wordAsks());
                sentPerTick = null;
                System.out.println("CUBICLAB_KINDS_CLIENT " + report);
                LabKinds.channel.sendToServer(new LabKinds.ToServer(report.toString()));
            }
        }
        ICubeSource source = CubeSource.get();
        if (mc.world == null || source == null || !source.attached()) {
            for (Sight sight : sights) {
                sight.tick = -1;
            }
            return;
        }
        ticks++;
        for (Sight sight : sights) {
            if (sight.tick < 0 && source.isLoaded(sight.x, sight.y, sight.z)) {
                sight.tick = ticks;
                sight.version = source.blockVersion(sight.x, sight.y, sight.z);
                sight.words = wallWords(source, sight);
                System.out.println("CUBICLAB_KINDS_CLIENT firstSight cube=" + sight.x + "," + sight.y + "," + sight.z
                        + " tick=" + ticks + " blockVersion=" + sight.version + " wallWordsHeld=" + sight.words + " of "
                        + sight.wall.size());
            }
        }
    }

    /** How many of the wall's positions in a cube hold a word, as a snapshot of the cube answers. */
    private static int wallWords(ICubeSource source, Sight sight) {
        ICubeSnapshot snapshot = source.snapshotCenter(sight.x, sight.y, sight.z);
        int held = 0;
        for (BlockPos pos : sight.wall) {
            if (snapshot.getWord(pos) != 0) {
                held++;
            }
        }
        return held;
    }

    /**
     * Ends a dig as the game's client does when its own count is full: it takes the block away on its side and
     * tells the server it has stopped. Here the count is cut short, so the server has not finished.
     */
    private static void endDig(Minecraft mc) {
        BlockPos pos = digging;
        digging = null;
        JsonObject report = new JsonObject();
        report.addProperty("tag", digTag + "-stop");
        report.addProperty("ticks", digTicks);
        report.addProperty("removed", mc.playerController.onPlayerDestroyBlock(pos));
        mc.getConnection().sendPacket(new CPacketPlayerDigging(CPacketPlayerDigging.Action.STOP_DESTROY_BLOCK, pos,
                EnumFacing.UP));
        report.addProperty("blockAfter", String.valueOf(mc.world.getBlockState(pos).getBlock().getRegistryName()));
        report.addProperty("wordAfter", BlockWords.get(mc.world, pos));
        report.add("wordAsks", wordAsks());
        System.out.println("CUBICLAB_KINDS_CLIENT " + report);
        LabKinds.channel.sendToServer(new LabKinds.ToServer(report.toString()));
    }

    /** Cubature's counts of the client's asks for words: noted, asked, answered, dropped, and any it adds after. */
    private static JsonArray wordAsks() {
        JsonArray out = new JsonArray();
        for (int count : WordAsks.counts()) {
            out.add(count);
        }
        return out;
    }

    /** A request from the server, from the network thread. */
    static void request(String json) {
        Minecraft.getMinecraft().addScheduledTask(() -> handle(json));
    }

    private static List<BlockPos> positions(JsonObject request, String name) {
        List<BlockPos> out = new ArrayList<>();
        if (request.has(name)) {
            for (JsonElement one : request.getAsJsonArray(name)) {
                JsonArray xyz = one.getAsJsonArray();
                out.add(new BlockPos(xyz.get(0).getAsInt(), xyz.get(1).getAsInt(), xyz.get(2).getAsInt()));
            }
        }
        return out;
    }

    private static void handle(String json) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null || mc.player == null) {
            return;
        }
        JsonObject request = new JsonParser().parse(json).getAsJsonObject();
        String tag = request.get("tag").getAsString();
        List<BlockPos> positions = positions(request, "positions");
        JsonObject report = new JsonObject();
        if ("break".equals(request.get("op").getAsString())) {
            // As a player's click does it: the client decides by the hardness it reads, and predicts the break.
            BlockPos pos = positions.get(0);
            IBlockState state = mc.world.getBlockState(pos);
            report.addProperty("tag", tag + "-click");
            report.addProperty("gameType", String.valueOf(mc.playerController.getCurrentGameType()));
            report.addProperty("wordBefore", BlockWords.get(mc.world, pos));
            report.addProperty("hardnessBefore", state.getBlockHardness(mc.world, pos));
            report.addProperty("clicked", mc.playerController.clickBlock(pos, EnumFacing.UP));
            report.addProperty("blockAfter", String.valueOf(mc.world.getBlockState(pos).getBlock().getRegistryName()));
        } else if ("asks".equals(request.get("op").getAsString())) {
            // Cubature's asks for lost words, off or on: off shows what the server sends unasked.
            WordAsks.asking(request.get("on").getAsBoolean());
            report.addProperty("tag", tag);
            report.addProperty("asking", request.get("on").getAsBoolean());
        } else if ("dig".equals(request.get("op").getAsString())) {
            // The start of a dig, as a held click sends it; the end comes some ticks on, in the client's tick.
            BlockPos pos = positions.get(0);
            IBlockState state = mc.world.getBlockState(pos);
            digging = pos;
            digTicks = digLeft = request.get("ticks").getAsInt();
            digTag = tag;
            mc.getConnection().sendPacket(new CPacketPlayerDigging(CPacketPlayerDigging.Action.START_DESTROY_BLOCK, pos,
                    EnumFacing.UP));
            report.addProperty("tag", tag + "-start");
            report.addProperty("gameType", String.valueOf(mc.playerController.getCurrentGameType()));
            report.addProperty("wordBefore", BlockWords.get(mc.world, pos));
            report.addProperty("perTick", state.getPlayerRelativeBlockHardness(mc.player, mc.world, pos));
        } else if ("burst".equals(request.get("op").getAsString())) {
            // Many word blocks written again without their words in one tick, as the game's own packets write a
            // block the client holds differently: the block goes and comes back by its state alone.
            int wordless = 0;
            for (BlockPos pos : positions) {
                IBlockState state = mc.world.getBlockState(pos);
                mc.world.setBlockState(pos, Blocks.AIR.getDefaultState(), 3);
                mc.world.setBlockState(pos, state, 3);
                if (mc.world.getBlockState(pos) == state && BlockWords.get(mc.world, pos) == 0) {
                    wordless++;
                }
            }
            sentPerTick = new JsonArray();
            traceLeft = request.get("ticks").getAsInt();
            sentBefore = WordAsks.counts()[1];
            traceTag = tag;
            report.addProperty("tag", tag + "-start");
            report.addProperty("wordless", wordless);
            report.addProperty("of", positions.size());
        } else if ("tally".equals(request.get("op").getAsString())) {
            // How many of many positions hold the server's word: counts, where a list would be too long to send.
            ICubeSource source = CubeSource.get();
            JsonArray expected = request.getAsJsonArray("serverWords");
            Map<Long, ICubeSnapshot> snapshots = new HashMap<>();
            int same = 0, snapshotSame = 0, wordless = 0;
            for (int i = 0; i < positions.size(); i++) {
                BlockPos pos = positions.get(i);
                int word = BlockWords.get(mc.world, pos), wanted = expected.get(i).getAsInt();
                int cx = pos.getX() >> 4, cy = pos.getY() >> 4, cz = pos.getZ() >> 4;
                ICubeSnapshot snapshot = source != null && source.isLoaded(cx, cy, cz)
                        ? snapshots.computeIfAbsent(new BlockPos(cx, cy, cz).toLong(), key -> source.snapshotCenter(cx, cy, cz))
                        : null;
                same += word == wanted ? 1 : 0;
                snapshotSame += snapshot != null && snapshot.getWord(pos) == wanted ? 1 : 0;
                wordless += word == 0 ? 1 : 0;
            }
            report.addProperty("tag", tag);
            report.addProperty("tally", true);
            report.addProperty("total", positions.size());
            report.addProperty("same", same);
            report.addProperty("snapshotSame", snapshotSame);
            report.addProperty("wordless", wordless);
        } else if ("use".equals(request.get("op").getAsString())) {
            // As a player's right click does it: the held item is used on the top of a block.
            BlockPos pos = positions.get(0);
            mc.player.inventory.currentItem = request.get("slot").getAsInt();
            ItemStack held = mc.player.getHeldItemMainhand();
            report.addProperty("tag", tag + "-use");
            report.addProperty("held", held + " damage " + held.getMetadata());
            report.addProperty("result", String.valueOf(mc.playerController.processRightClickBlock(mc.player, mc.world, pos,
                    EnumFacing.UP, new Vec3d(pos.getX() + 0.5, pos.getY() + 1, pos.getZ() + 0.5), EnumHand.MAIN_HAND)));
            report.addProperty("blockAfter", String.valueOf(mc.world.getBlockState(pos.up()).getBlock().getRegistryName()));
            report.addProperty("wordAfter", BlockWords.get(mc.world, pos.up()));
        } else {
            report(mc, request, tag, positions, report);
        }
        report.add("wordAsks", wordAsks());
        System.out.println("CUBICLAB_KINDS_CLIENT " + report);
        LabKinds.channel.sendToServer(new LabKinds.ToServer(report.toString()));
    }

    private static void report(Minecraft mc, JsonObject request, String tag, List<BlockPos> positions, JsonObject report) {
        ICubeSource source = CubeSource.get();
        report.addProperty("tag", tag);
        report.addProperty("localChannel", mc.getConnection().getNetworkManager().isLocalChannel());
        report.addProperty("integratedServer", mc.isIntegratedServerRunning());
        report.addProperty("quadrature", Loader.isModLoaded("quadrature"));
        KindTable table = LabKinds.KINDS.table();
        JsonObject tableReport = new JsonObject();
        tableReport.addProperty("epoch", table.epoch());
        tableReport.addProperty("slots", table.size());
        tableReport.addProperty("digest", table.digest());
        report.add("table", tableReport);
        JsonArray words = new JsonArray(), snapshotWords = new JsonArray(), kinds = new JsonArray(), light = new JsonArray();
        JsonArray picks = new JsonArray(), colorAsked = new JsonArray(), collisions = new JsonArray();
        Map<Long, ICubeSnapshot> snapshots = new HashMap<>();
        for (BlockPos pos : positions) {
            IBlockState state = mc.world.getBlockState(pos);
            boolean isCarrier = state.getBlock() == LabKinds.carrier;
            words.add(BlockWords.get(mc.world, pos));
            int cx = pos.getX() >> 4, cy = pos.getY() >> 4, cz = pos.getZ() >> 4;
            ICubeSnapshot snapshot = source != null && source.isLoaded(cx, cy, cz)
                    ? snapshots.computeIfAbsent(new BlockPos(cx, cy, cz).toLong(), key -> source.snapshotCenter(cx, cy, cz))
                    : null;
            snapshotWords.add(snapshot == null ? -1 : snapshot.getWord(pos));
            kinds.add(isCarrier ? ((LabKinds.LabKind) LabKinds.carrier.kind(mc.world, pos)).number : -1);
            light.add(state.getLightValue(mc.world, pos));
            ItemStack pick = isCarrier ? state.getBlock().getPickBlock(state,
                    new RayTraceResult(new Vec3d(pos), EnumFacing.UP, pos), mc.world, pos, mc.player) : ItemStack.EMPTY;
            picks.add(pick.isEmpty() ? -1 : pick.getMetadata());
            Integer seen = asked.get(pos.toLong());
            colorAsked.add(seen == null ? 0 : seen);
            AxisAlignedBB box = state.getCollisionBoundingBox(mc.world, pos);
            collisions.add(box == null ? 0 : box.maxY < 1 ? 1 : 2);
        }
        report.add("words", words);
        report.add("snapshotWords", snapshotWords);
        if (request.has("serverWords")) {
            report.add("serverWords", request.get("serverWords"));
        }
        report.add("kinds", kinds);
        report.add("lightValues", light);
        report.add("picks", picks);
        report.add("colorAsked", colorAsked);
        report.add("collisions", collisions);
        JsonArray lights = new JsonArray();
        for (BlockPos pos : positions(request, "lights")) {
            lights.add(mc.world.getLightFor(EnumSkyBlock.BLOCK, pos));
        }
        report.add("lights", lights);
        if (request.has("serverLights")) {
            report.add("serverLights", request.get("serverLights"));
        }
        JsonObject colorCalls = new JsonObject();
        for (Map.Entry<String, AtomicIntegerArray> entry : calls.entrySet()) {
            JsonArray counts = new JsonArray();
            counts.add(entry.getValue().get(0));
            counts.add(entry.getValue().get(1));
            String name = entry.getKey();
            colorCalls.add(name.substring(name.lastIndexOf('.') + 1), counts);
        }
        report.add("colorCallsNoKindThenKind", colorCalls);
        JsonArray seen = new JsonArray();
        for (Sight sight : sights) {
            JsonObject one = new JsonObject();
            one.addProperty("cube", sight.x + "," + sight.y + "," + sight.z);
            one.addProperty("tick", sight.tick);
            one.addProperty("blockVersionThen", sight.version);
            one.addProperty("wallWordsThen", sight.words);
            if (source != null && source.isLoaded(sight.x, sight.y, sight.z)) {
                one.addProperty("blockVersionNow", source.blockVersion(sight.x, sight.y, sight.z));
                one.addProperty("wallWordsNow", wallWords(source, sight));
            }
            one.addProperty("wallSize", sight.wall.size());
            seen.add(one);
        }
        report.add("firstSight", seen);
        JsonArray inventory = new JsonArray();
        for (int slot = 0; slot < mc.player.inventory.getSizeInventory(); slot++) {
            ItemStack stack = mc.player.inventory.getStackInSlot(slot);
            if (!stack.isEmpty()) {
                inventory.add(slot + ":" + stack.getItem().getRegistryName() + "/" + stack.getMetadata() + "x"
                        + stack.getCount() + (stack.getItem() instanceof KindItemBlock
                        ? "=" + ((KindItemBlock) stack.getItem()).kind(stack).name() : ""));
            }
        }
        report.add("inventory", inventory);
    }
}
