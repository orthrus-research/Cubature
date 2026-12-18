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

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.zip.Deflater;

import gnu.trove.list.array.TShortArrayList;
import io.github.opencubicchunks.cubicchunks.api.world.ICubeProviderServer;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorldServer;
import io.github.opencubicchunks.cubicchunks.api.world.word.BlockWords;
import io.github.opencubicchunks.cubicchunks.api.world.word.IWordBlock;
import io.github.opencubicchunks.cubicchunks.core.network.PacketCubeBlockChange;
import io.github.opencubicchunks.cubicchunks.core.network.PacketCubes;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import io.github.opencubicchunks.cubicchunks.core.world.cube.WordArray;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.properties.PropertyBool;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.network.PacketBuffer;
import net.minecraft.network.play.server.SPacketUpdateTileEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.registry.GameRegistry;

/**
 * {@code cubiclabpipes}: a fluid pipe held in a tile entity against one held in a block word.
 * <p>
 * The tile side stands in for GTCEuR's {@code TileEntityFluidPipe} at {@code d0bc3c73b}: it saves the same keys with
 * the same value forms ({@code PipeBlock}, {@code PipeType}, {@code Connections}, {@code BlockedConnections},
 * {@code FrameMaterial}, {@code Covers}, {@code PipeMaterial}), and its update tag carries the same initial sync bytes
 * under {@code d}. Its tile id has the same length as {@code gregtech:fluid_pipe}. It has no cover holder and no
 * graph node, so its heap is a lower bound for the real tile. The run's stored fluid (R-148, not built in GTCEuR yet)
 * is an assumed {@code Fluid} list of one channel, kept by the first pipe of each run.
 * <p>
 * The word side keeps material index, connections, blocked faces and paint in the word (23 of 32 bits) and keeps no
 * tile, except one per run for the same assumed {@code Fluid} list. The fluid-word side moves the material into the
 * block and keeps, beside connections and blocked faces, a fluid id and a 4-bit level in the word, with no tile at all;
 * its level is a pipe's share for display, not the run's count of quanta.
 * <p>
 * {@code bench} builds runs of 16 pipes along x in 64 cubes at each density, the three sides interleaved, and prints one
 * {@code CUBICLAB_PIPES} line per density and side.
 */
public final class LabPipes extends CommandBase {

    static final PropertyBool HEAD = PropertyBool.create("head");
    static Block tilePipe, wordPipe;

    /** Cubes x and z from 40 to 43, y from 8 to 11: air, far from the spawn. */
    private static final int MIN = 40, MAX = 43, MIN_Y = 8, MAX_Y = 11;
    private static final int[] DENSITIES = {1, 16, 64, 256, 1024, 4096};
    private static final int ROUNDS = 3;
    /** Steel's index in a table of the 26 fluid-pipe materials; any nonzero index costs the same. */
    private static final int MATERIAL_INDEX = 7, MATERIAL_ID = 324;
    private static final int WEST = 1 << 4, EAST = 1 << 5;
    /**
     * tile: a tile a pipe; word: state in the word, a tile a run for the stored fluid; fluidword: material in the
     * block, connections, blocked faces, paint, a fluid id (11 bits, one of 8 fluids a run) and a level (4 bits, a
     * pipe's share of its run) in the word, and no tile.
     */
    private static final String[] SIDES = {"tile", "word", "fluidword"};

    public static final class Registration {
        @SubscribeEvent public void blocks(RegistryEvent.Register<Block> event) {
            tilePipe = new PipeBlock(false).setRegistryName("cubiclab", "pipe_tile");
            wordPipe = new WordPipeBlock().setRegistryName("cubiclab", "pipe_word");
            event.getRegistry().registerAll(tilePipe, wordPipe);
            GameRegistry.registerTileEntity(PipeTile.class, new ResourceLocation("cubiclab", "fluid_pipe"));
            GameRegistry.registerTileEntity(RunTile.class, new ResourceLocation("cubiclab", "pipe_run"));
        }
    }

    static class PipeBlock extends Block {
        private final boolean word;
        PipeBlock(boolean word) {
            super(Material.IRON);
            this.word = word;
            setLightOpacity(0);
            setDefaultState(blockState.getBaseState().withProperty(HEAD, false));
        }
        @Override protected BlockStateContainer createBlockState() { return new BlockStateContainer(this, HEAD); }
        @Override public int getMetaFromState(IBlockState state) { return state.getValue(HEAD) ? 1 : 0; }
        @SuppressWarnings("deprecation") @Override public IBlockState getStateFromMeta(int meta) {
            return getDefaultState().withProperty(HEAD, (meta & 1) != 0);
        }
        @SuppressWarnings("deprecation") @Override public boolean isOpaqueCube(IBlockState state) { return false; }
        @SuppressWarnings("deprecation") @Override public boolean isFullCube(IBlockState state) { return false; }
        @Override public boolean hasTileEntity(IBlockState state) { return !word || state.getValue(HEAD); }
        @Override public TileEntity createTileEntity(World world, IBlockState state) { return word ? new RunTile() : new PipeTile(); }
    }

    static final class WordPipeBlock extends PipeBlock implements IWordBlock {
        WordPipeBlock() { super(true); }
        @Override public int wordBits() { return 32; }
    }

    /** The assumed stored fluid of a run: one channel, a whole count of quanta. */
    static NBTTagList fluidTag(int amount) {
        NBTTagList channels = new NBTTagList();
        NBTTagCompound channel = new NBTTagCompound();
        channel.setString("FluidName", "water");
        channel.setInteger("Amount", amount);
        channels.appendTag(channel);
        return channels;
    }

    public static final class PipeTile extends TileEntity {
        int connections, blocked, paint = -1, type = 2, fluid = -1;
        String material = "steel";

        @Override public NBTTagCompound writeToNBT(NBTTagCompound compound) {
            super.writeToNBT(compound);
            compound.setString("PipeBlock", "gregtech:fluid_pipe_normal");
            compound.setInteger("PipeType", type);
            compound.setInteger("Connections", connections);
            compound.setInteger("BlockedConnections", blocked);
            if (paint != -1) compound.setInteger("InsulationColor", paint);
            compound.setString("FrameMaterial", "");
            compound.setTag("Covers", new NBTTagList());
            compound.setString("PipeMaterial", material);
            if (fluid >= 0) compound.setTag("Fluid", fluidTag(fluid));
            return compound;
        }

        @Override public void readFromNBT(NBTTagCompound compound) {
            super.readFromNBT(compound);
            compound.getString("PipeBlock");
            type = compound.getInteger("PipeType");
            connections = compound.getInteger("Connections");
            blocked = compound.getInteger("BlockedConnections");
            paint = compound.hasKey("InsulationColor") ? compound.getInteger("InsulationColor") : -1;
            compound.getString("FrameMaterial");
            compound.getTagList("Covers", 10);
            material = compound.getString("PipeMaterial");
            fluid = compound.hasKey("Fluid") ? compound.getTagList("Fluid", 10).getCompoundTagAt(0).getInteger("Amount") : -1;
        }

        byte[] initialSync() {
            PacketBuffer buf = new PacketBuffer(Unpooled.buffer());
            buf.writeVarInt(MATERIAL_ID);
            buf.writeVarInt(type);
            buf.writeVarInt(connections);
            buf.writeVarInt(blocked);
            buf.writeInt(paint);
            buf.writeVarInt(-1);
            buf.writeVarInt(-1);
            buf.writeByte(0);
            return Arrays.copyOf(buf.array(), buf.writerIndex());
        }

        @Override public NBTTagCompound getUpdateTag() {
            NBTTagCompound tag = super.getUpdateTag();
            tag.setByteArray("d", initialSync());
            return tag;
        }

        /** The bytes GTCEuR's writeCustomData copies and queues at the change; the packet is built at send. */
        byte[] queueBlocked() {
            PacketBuffer data = new PacketBuffer(Unpooled.buffer());
            data.writeVarInt(blocked);
            return Arrays.copyOfRange(data.array(), 0, data.writerIndex());
        }

        /** What GTCEuR's writeCustomData queues for a change of blocked faces, then sends in one update packet. */
        SPacketUpdateTileEntity blockedUpdate() {
            PacketBuffer data = new PacketBuffer(Unpooled.buffer());
            data.writeVarInt(blocked);
            byte[] payload = Arrays.copyOf(data.array(), data.writerIndex());
            PacketBuffer list = new PacketBuffer(Unpooled.buffer());
            list.writeVarInt(1);
            list.writeVarInt(72); // a discriminator below 128 takes one byte, as GTCEuR's do
            list.writeVarInt(payload.length);
            list.writeBytes(payload);
            NBTTagCompound tag = new NBTTagCompound();
            tag.setByteArray("d", Arrays.copyOf(list.array(), list.writerIndex()));
            return new SPacketUpdateTileEntity(getPos(), 0, tag);
        }
    }

    public static final class RunTile extends TileEntity {
        int fluid;
        @Override public NBTTagCompound writeToNBT(NBTTagCompound compound) {
            super.writeToNBT(compound);
            compound.setTag("Fluid", fluidTag(fluid));
            return compound;
        }
        @Override public void readFromNBT(NBTTagCompound compound) {
            super.readFromNBT(compound);
            fluid = compound.getTagList("Fluid", 10).getCompoundTagAt(0).getInteger("Amount");
        }
    }

    static int word(int connections, int blocked) {
        return connections | blocked << 6 | MATERIAL_INDEX << 17;
    }

    static int fluidWord(int connections, int fluid, int level) {
        return connections | fluid << 17 | (level & 15) << 28;
    }

    @Override public String getName() { return "cubiclabpipes"; }
    @Override public String getUsage(ICommandSender sender) { return "cubiclabpipes bench"; }
    @Override public int getRequiredPermissionLevel() { return 2; }

    private static void say(ICommandSender sender, String line) {
        sender.sendMessage(new TextComponentString("CUBICLAB_PIPES " + line));
    }

    @Override public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        if (args.length != 1 || !args[0].equals("bench")) throw new CommandException(getUsage(sender));
        WorldServer world = server.getWorld(0);
        ICubeProviderServer provider = ((ICubicWorldServer) world).getCubeCache();
        List<Cube> cubes = new ArrayList<>();
        for (int cx = MIN; cx <= MAX; cx++) for (int cy = MIN_Y; cy <= MAX_Y; cy++) for (int cz = MIN; cz <= MAX; cz++) {
            cubes.add((Cube) provider.getCube(cx, cy, cz, ICubeProviderServer.Requirement.POPULATE));
        }
        try {
            Method write = Class.forName("io.github.opencubicchunks.cubicchunks.core.server.chunkio.IONbtWriter")
                    .getDeclaredMethod("write", Cube.class);
            write.setAccessible(true);
            // Warm-up: build and clear both sides once, so block storage exists and the code is compiled.
            for (int side = 0; side < SIDES.length; side++) { build(world, cubes, 4096, side); clear(world, cubes, 4096); }
            for (int density : DENSITIES) {
                long[][][] results = new long[SIDES.length][ROUNDS][];
                for (int round = 0; round < ROUNDS; round++) {
                    for (int side = 0; side < SIDES.length; side++) {
                        results[side][round] = measure(world, cubes, density, side, write);
                    }
                }
                for (int side = 0; side < SIDES.length; side++) {
                    long[] median = new long[results[side][0].length];
                    for (int i = 0; i < median.length; i++) {
                        long[] values = new long[ROUNDS];
                        for (int round = 0; round < ROUNDS; round++) values[round] = results[side][round][i];
                        Arrays.sort(values);
                        median[i] = values[ROUNDS / 2];
                    }
                    say(sender, "density=" + density + " side=" + SIDES[side]
                            + " heapPerCube=" + median[0] + " saveRaw=" + median[1] + " saveGzip=" + median[2]
                            + " packetRaw=" + median[3] + " packetDeflated=" + median[4] + " loadNsPerCube=" + median[5]
                            + " readNsPerPipe=" + median[6] + " changeNsPerPipe=" + median[7]
                            + " changeBytes1=" + median[8] + " changeBytes16=" + median[9] + " changeBytes63=" + median[10]
                            + " tilesPerCube=" + median[11] + " wordBytesPerCube=" + median[12]
                            + " fillNsPerRun=" + median[13] + " fillBytesPerRun=" + median[14]
                            + " wordBytesAfterFills=" + median[15] + " wordBytesCompacted=" + median[16]);
                }
            }
        } catch (ReflectiveOperationException | IOException e) {
            throw new CommandException("cubiclabpipes failed: " + e);
        }
    }

    /** One pipe position per entry, in local coordinates: runs of up to 16 along x, one run per (y, z) row. */
    private static int[] layout(int density) {
        int runLength = Math.min(density, 16), runs = Math.max(1, density / 16);
        int[] local = new int[runs * runLength];
        int n = 0;
        for (int r = 0; r < runs; r++) for (int x = 0; x < runLength; x++) local[n++] = WordArray.index(x, r >> 4, r & 15);
        return local;
    }

    private static BlockPos at(Cube cube, int local) {
        return new BlockPos(cube.getX() << 4 | local & 15, cube.getY() << 4 | local >> 8, cube.getZ() << 4 | local >> 4 & 15);
    }

    private static void build(WorldServer world, List<Cube> cubes, int density, int side) {
        int[] local = layout(density);
        int runLength = Math.min(density, 16);
        for (Cube cube : cubes) {
            for (int local1 : local) {
                int x = local1 & 15;
                boolean head = x == 0;
                int connections = (x > 0 ? WEST : 0) | (x < runLength - 1 ? EAST : 0);
                BlockPos pos = at(cube, local1);
                int run = local1 >> 4;
                world.setBlockState(pos, (side != 0 ? wordPipe : tilePipe).getDefaultState()
                        .withProperty(HEAD, head && side != 2), 2);
                if (side == 2) {
                    cube.setWord(local1, fluidWord(connections, 1 + run % 8, x + run));
                } else if (side == 1) {
                    cube.setWord(local1, word(connections, 0));
                    if (head) ((RunTile) world.getTileEntity(pos)).fluid = 1000 * runLength;
                } else {
                    PipeTile tile = (PipeTile) world.getTileEntity(pos);
                    tile.connections = connections;
                    if (head) tile.fluid = 1000 * runLength;
                }
            }
        }
    }

    private static void clear(WorldServer world, List<Cube> cubes, int density) {
        IBlockState air = Blocks.AIR.getDefaultState();
        for (Cube cube : cubes) for (int local : layout(density)) world.setBlockState(at(cube, local), air, 2);
    }

    private static long heapUsed() {
        for (int i = 0; i < 3; i++) System.gc();
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    private static int deflated(byte[] bytes) {
        Deflater deflater = new Deflater();
        deflater.setInput(bytes);
        deflater.finish();
        byte[] out = new byte[bytes.length + 64];
        int n = 0;
        while (!deflater.finished()) n += deflater.deflate(out);
        deflater.end();
        return n;
    }

    private static long[] measure(WorldServer world, List<Cube> cubes, int density, int side, Method write)
            throws ReflectiveOperationException, IOException {
        int[] local = layout(density);
        boolean words = side != 0;
        long before = heapUsed();
        build(world, cubes, density, side);
        long after = heapUsed();
        long heapPerCube = (after - before) / cubes.size();

        long saveRaw = 0, saveGzip = 0, packetRaw = 0, packetDeflated = 0, tiles = 0, wordBytes = 0;
        List<NBTTagCompound> saved = new ArrayList<>();
        for (Cube cube : cubes) {
            NBTTagCompound nbt = (NBTTagCompound) write.invoke(null, cube);
            saved.add(nbt);
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            CompressedStreamTools.write(nbt, new DataOutputStream(raw));
            saveRaw += raw.size();
            ByteArrayOutputStream gzip = new ByteArrayOutputStream();
            CompressedStreamTools.writeCompressed(nbt, gzip);
            saveGzip += gzip.size();
            PacketCubes packet = new PacketCubes(Collections.singletonList(cube), true);
            ByteBuf buf = Unpooled.buffer();
            packet.toBytes(buf);
            byte[] bytes = new byte[buf.readableBytes()];
            buf.readBytes(bytes);
            packetRaw += bytes.length;
            packetDeflated += deflated(bytes);
            tiles += cube.getTileEntityMap().size();
            wordBytes += cube.getWords() == null ? 0 : cube.getWords().footprint();
        }

        // Load: the part of reading a cube that differs, tiles made from their tags and the word array.
        long loadStart = System.nanoTime();
        long sink = 0;
        for (NBTTagCompound nbt : saved) {
            NBTTagCompound level = nbt.getCompoundTag("Level");
            NBTTagList tags = level.getTagList("TileEntities", 10);
            for (int i = 0; i < tags.tagCount(); i++) {
                TileEntity tile = TileEntity.create(world, tags.getCompoundTagAt(i));
                if (tile != null) sink += tile.getPos().getX();
            }
            if (level.hasKey("Words")) sink += WordArray.fromNbt(level.getCompoundTag("Words")).footprint();
        }
        long loadNs = (System.nanoTime() - loadStart) / cubes.size();

        // Read: the connections of every pipe, through the tile or the word.
        long readBest = Long.MAX_VALUE;
        for (int rep = 0; rep < 5; rep++) {
            long t0 = System.nanoTime();
            for (Cube cube : cubes) for (int l : local) {
                BlockPos pos = at(cube, l);
                sink += words ? BlockWords.get(world, pos) & 63 : ((PipeTile) world.getTileEntity(pos)).connections;
            }
            readBest = Math.min(readBest, System.nanoTime() - t0);
        }
        long readNs = readBest / ((long) cubes.size() * local.length);

        // Change: block one face of every pipe, as GTCEuR does it for a tile and as a word set does it.
        long t0 = System.nanoTime();
        for (Cube cube : cubes) for (int l : local) {
            BlockPos pos = at(cube, l);
            if (words) {
                BlockWords.set(world, pos, BlockWords.get(world, pos) ^ 1 << 6, 2);
            } else {
                PipeTile tile = (PipeTile) world.getTileEntity(pos);
                tile.blocked ^= 1;
                sink += tile.queueBlocked().length;
                tile.markDirty();
                IBlockState state = world.getBlockState(pos);
                world.notifyBlockUpdate(pos, state, state, 0);
            }
        }
        long changeNs = (System.nanoTime() - t0) / ((long) cubes.size() * local.length);

        // Bytes a player receives for k changed pipes in one cube, below the clumping threshold of 64.
        long[] changeBytes = new long[3];
        int[] ks = {1, 16, 63};
        Cube first = cubes.get(0);
        for (int i = 0; i < ks.length; i++) {
            int k = Math.min(ks[i], local.length);
            TShortArrayList addresses = new TShortArrayList();
            for (int j = 0; j < k; j++) addresses.add((short) local[j]);
            ByteBuf buf = Unpooled.buffer();
            new PacketCubeBlockChange(first, addresses).toBytes(buf);
            long bytes = buf.readableBytes();
            if (!words) {
                for (int j = 0; j < k; j++) {
                    ByteBuf tileBuf = Unpooled.buffer();
                    ((PipeTile) world.getTileEntity(at(first, local[j]))).blockedUpdate().writePacketData(new PacketBuffer(tileBuf));
                    bytes += tileBuf.readableBytes() + 1;
                }
            }
            changeBytes[i] = k == ks[i] ? bytes : -1;
        }

        // Fill: the first run of each cube takes more fluid, 16 times. A run's count changes in its tile, unsent;
        // with the level in the word every pipe of the run is set, and a player is sent the run's block changes.
        int runLength = Math.min(density, 16);
        long fillStart = System.nanoTime();
        for (int fill = 1; fill <= 16; fill++) {
            for (Cube cube : cubes) {
                BlockPos head = at(cube, local[0]);
                if (side == 0) {
                    PipeTile tile = (PipeTile) world.getTileEntity(head);
                    tile.fluid += 1000;
                    tile.markDirty();
                } else if (side == 1) {
                    RunTile tile = (RunTile) world.getTileEntity(head);
                    tile.fluid += 1000;
                    tile.markDirty();
                } else {
                    for (int j = 0; j < runLength; j++) {
                        BlockPos pos = at(cube, local[j]);
                        int w = BlockWords.get(world, pos);
                        BlockWords.set(world, pos, (w & 0x0FFFFFFF) | ((w >>> 28) + fill & 15) << 28, 2);
                    }
                }
            }
        }
        long fillNs = (System.nanoTime() - fillStart) / (16L * cubes.size());
        long fillBytes = 0;
        if (side == 2) {
            TShortArrayList run = new TShortArrayList();
            for (int j = 0; j < runLength; j++) run.add((short) local[j]);
            ByteBuf buf = Unpooled.buffer();
            new PacketCubeBlockChange(first, run).toBytes(buf);
            fillBytes = buf.readableBytes();
        }
        long afterFills = 0, compacted = 0;
        for (Cube cube : cubes) {
            WordArray w = cube.getWords();
            if (w != null) { afterFills += w.footprint(); compacted += w.compacted().footprint(); }
        }

        clear(world, cubes, density);
        if (sink == 42) System.out.print("");
        return new long[] {heapPerCube, saveRaw / cubes.size(), saveGzip / cubes.size(), packetRaw / cubes.size(),
                packetDeflated / cubes.size(), loadNs, readNs, changeNs, changeBytes[0], changeBytes[1], changeBytes[2],
                tiles / cubes.size(), wordBytes / cubes.size(), fillNs, fillBytes, afterFills / cubes.size(),
                compacted / cubes.size()};
    }
}
