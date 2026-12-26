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

import io.github.opencubicchunks.cubicchunks.api.world.ICube;
import io.github.opencubicchunks.cubicchunks.api.world.ICubeProviderServer;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorldServer;
import io.github.opencubicchunks.cubicchunks.api.world.word.BlockWords;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import net.minecraft.block.state.IBlockState;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.init.Blocks;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.world.WorldServer;

/**
 * {@code cubiclabwords}: block words in a running world, for checks a test cannot reach.
 * <ul>
 * <li>{@code fill <seed>} gives every cube of a fixed box of cubes words of a width picked from its position, 0 to 32
 * bits, and marks it for saving.</li>
 * <li>{@code verify <seed>} loads the same box and compares every word with what {@code fill} gave.</li>
 * <li>{@code rules} checks, through the game's own {@code setBlockState}, that a state change resets a word, that an
 * unchanged state keeps it, that an atomic set keeps its word and that a removed word is kept for the tick.</li>
 * <li>{@code bench} times {@code setBlockState} and word reads in one cube, rounds with and without words
 * interleaved.</li>
 * <li>{@code listen place <seed>} puts emerald blocks with words, and stone with words beside them, in a box of cubes
 * far from the spawn, so that they unload once nothing holds them. {@code listen verify <seed>} loads the box again
 * and checks what the emerald listener was told. The listener, registered at startup, prints a
 * {@code CUBICLAB_LISTEN} line for every cube it is told of; as a cube unloads it marks each word it is given
 * through {@code BlockWords.set}, so a reload shows whether that change was saved.</li>
 * </ul>
 * Each prints one {@code CUBICLAB_WORDS} line.
 */
final class LabWords extends CommandBase {

    /** The box: cubes x and z from -2 to 1, y from 2 to 5, around the spawn. */
    private static final int MIN = -2, MAX = 1, MIN_Y = 2, MAX_Y = 5;
    private static final int[] WIDTHS = {0, 1, 2, 4, 8, 16, 32};

    @Override public String getName() { return "cubiclabwords"; }
    @Override public String getUsage(ICommandSender sender) {
        return "cubiclabwords fill <seed> | verify <seed> | rules | bench | listen place|verify <seed>";
    }

    // The listener check: a box of 2 x 2 x 2 cubes at cube x and z 40, y 2, out of the spawn's reach.
    private static final int L_X = 40, L_Y = 2, L_Z = 40;
    /** The bit an unloading listener adds to a word it is given. */
    static final int UNLOADED = 0x40000000;
    private static final org.apache.logging.log4j.Logger LISTEN_LOG = org.apache.logging.log4j.LogManager.getLogger("cubiclab");
    /** Per cube of the box since the server started: loads told, positions told at the last load, and get mismatches. */
    private static final java.util.Map<Long, int[]> told = new java.util.concurrent.ConcurrentHashMap<>();

    /** Emerald positions of a cube of the box, as local indexes: 1 + 5 a cube, by its place in the box. */
    static int[] emeralds(long seed, int cx, int cy, int cz) {
        int n = 1 + 5 * ((cx - L_X) * 4 + (cy - L_Y) * 2 + (cz - L_Z));
        java.util.LinkedHashSet<Integer> at = new java.util.LinkedHashSet<>();
        for (long k = 0; at.size() < n; k++) at.add((int) Math.floorMod(mix(seed ^ cx * 31L ^ cy * 1009L ^ cz * 7919L ^ k * 0x9E37L), 4096L));
        return at.stream().mapToInt(Integer::intValue).toArray();
    }

    /** The word placed at an emerald or a stone of the box: never 0, never with {@link #UNLOADED}. */
    static int listenWord(long seed, BlockPos pos) {
        return (int) (mix(seed * 0x2545F4914F6CDD1DL ^ pos.toLong()) & 0x3FFFFFFF) | 1;
    }

    private static long key(int cx, int cy, int cz) {
        return ((long) cx & 0xFFFFF) << 40 | ((long) cy & 0xFFFFF) << 20 | (long) cz & 0xFFFFF;
    }

    /** Registers the emerald listener; at startup. */
    static void listen() {
        BlockWords.listen(Blocks.EMERALD_BLOCK, new io.github.opencubicchunks.cubicchunks.api.world.word.CubeWordsListener() {
            @Override public void loaded(ICube cube, io.github.opencubicchunks.cubicchunks.api.world.word.FoundWords found) {
                int mismatch = 0, notEmerald = 0;
                for (int i = 0; i < found.size(); i++) {
                    if (BlockWords.get(cube.getWorld(), found.pos(i)) != found.word(i)) mismatch++;
                    if (found.state(i).getBlock() != Blocks.EMERALD_BLOCK) notEmerald++;
                }
                int[] t = told.computeIfAbsent(key(cube.getX(), cube.getY(), cube.getZ()), k -> new int[3]);
                t[0]++;
                t[1] = found.size();
                t[2] += mismatch;
                LISTEN_LOG.info("CUBICLAB_LISTEN loaded cube={},{},{} found={} getMismatch={} notEmerald={} loadedFlag={}",
                        cube.getX(), cube.getY(), cube.getZ(), found.size(), mismatch, notEmerald, cube.isCubeLoaded());
            }

            @Override public void unloading(ICube cube, io.github.opencubicchunks.cubicchunks.api.world.word.FoundWords found) {
                int changed = 0, refused = 0;
                for (int i = 0; i < found.size(); i++) {
                    int marked = found.word(i) | UNLOADED;
                    if (found.word(i) == marked) continue;
                    if (BlockWords.set(cube.getWorld(), found.pos(i), marked, 0)) changed++;
                    else refused++;
                }
                LISTEN_LOG.info("CUBICLAB_LISTEN unloading cube={},{},{} found={} markedNow={} setRefused={}",
                        cube.getX(), cube.getY(), cube.getZ(), found.size(), changed, refused);
            }
        });
    }
    @Override public int getRequiredPermissionLevel() { return 2; }

    static int word(long seed, int cx, int cy, int cz, int i) {
        int bits = WIDTHS[Math.floorMod(cx * 7 + cy * 3 + cz, WIDTHS.length)];
        int distinct = bits == 0 ? 1 : bits == 32 ? 4096 : bits == 16 ? 1000 : 1 << bits;
        long h = seed ^ (cx * 0x9E3779B97F4A7C15L) ^ (cy * 0xC2B2AE3D27D4EB4FL) ^ (cz * 0x165667B19E3779F9L);
        int slot = bits == 32 ? i : (int) Math.floorMod(mix(h + i), (long) distinct);
        return slot == 0 && bits != 0 ? 0 : (int) mix(h * 31 + slot) | 1;
    }

    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static void say(ICommandSender sender, String line) {
        sender.sendMessage(new TextComponentString("CUBICLAB_WORDS " + line));
    }

    @Override public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        WorldServer world = server.getWorld(0);
        if (!((ICubicWorldServer) world).isCubicWorld()) throw new CommandException("Not a cubic world");
        ICubeProviderServer cubes = ((ICubicWorldServer) world).getCubeCache();
        String op = args.length > 0 ? args[0] : "";
        switch (op) {
            case "fill":
            case "verify": {
                if (args.length != 2) throw new CommandException(getUsage(sender));
                long seed = Long.parseLong(args[1]);
                long wrong = 0, wrongZero = 0, cubeCount = 0, wordCubes = 0;
                StringBuilder samples = new StringBuilder();
                for (int cx = MIN; cx <= MAX; cx++) for (int cy = MIN_Y; cy <= MAX_Y; cy++) for (int cz = MIN; cz <= MAX; cz++) {
                    ICube cube = cubes.getCube(cx, cy, cz, op.equals("fill") ? ICubeProviderServer.Requirement.POPULATE
                            : ICubeProviderServer.Requirement.LOAD);
                    if (cube == null) { wrong += 4096; continue; }
                    cubeCount++;
                    Cube c = (Cube) cube;
                    boolean any = false;
                    for (int i = 0; i < 4096; i++) {
                        int expected = word(seed, cx, cy, cz, i);
                        any |= expected != 0;
                        if (op.equals("fill")) c.setWord(i, expected);
                        else if (c.getWord(i) != expected) {
                            wrong++;
                            if (c.getWord(i) == 0) wrongZero++;
                            if (wrong <= 5) {
                                BlockPos at = new BlockPos(cx << 4 | i & 15, cy << 4 | i >> 8, cz << 4 | i >> 4 & 15);
                                samples.append(' ').append(at.getX()).append(',').append(at.getY()).append(',')
                                        .append(at.getZ()).append('=').append(world.getBlockState(at));
                            }
                        }
                    }
                    if (any) wordCubes++;
                    if (op.equals("fill")) c.markDirty();
                }
                say(sender, op + " seed=" + seed + " cubes=" + cubeCount + " cubesWithWords=" + wordCubes + " wrong=" + wrong
                        + (op.equals("verify") ? " wrongZero=" + wrongZero + (samples.length() > 0 ? " at" + samples : "") : ""));
                return;
            }
            case "rules": {
                BlockPos pos = new BlockPos(5, 40, 5);
                cubes.getCube(0, 2, 0, ICubeProviderServer.Requirement.POPULATE);
                world.setBlockState(pos, Blocks.STONE.getDefaultState(), 2);
                BlockWords.set(world, pos, 11, 2);
                int kept = BlockWords.get(world, pos);
                world.setBlockState(pos, Blocks.STONE.getDefaultState(), 2); // the same state: not a change
                int afterSame = BlockWords.get(world, pos);
                world.setBlockState(pos, Blocks.IRON_ORE.getDefaultState(), 2);
                int afterChange = BlockWords.get(world, pos);
                int removed = BlockWords.removed(world, pos);
                BlockWords.setWithState(world, pos, Blocks.GOLD_ORE.getDefaultState(), 23, 2);
                int atomic = BlockWords.get(world, pos);
                world.destroyBlock(pos, false);
                int afterBreak = BlockWords.get(world, pos);
                int removedByBreak = BlockWords.removed(world, pos);
                boolean ok = kept == 11 && afterSame == 11 && afterChange == 0 && removed == 11 && atomic == 23
                        && afterBreak == 0 && removedByBreak == 23 && BlockWords.worldFormat(world) == BlockWords.FORMAT;
                say(sender, "rules " + (ok ? "PASS" : "FAIL") + " set=" + kept + " sameState=" + afterSame + " changed=" + afterChange
                        + " removed=" + removed + " atomic=" + atomic + " broken=" + afterBreak + " removedByBreak=" + removedByBreak
                        + " worldFormat=" + BlockWords.worldFormat(world));
                return;
            }
            case "bench": {
                // One cube of solid rock well under the surface, so no state change moves light; rounds with and
                // without words interleave, so both see the same cube, caches and JIT state.
                Cube cube = (Cube) cubes.getCube(3, -4, 3, ICubeProviderServer.Requirement.POPULATE);
                long[][] result = bench(world, cube);
                say(sender, "bench setBlockState ns/op (median of 15 rounds of 4096, stone<->cobblestone): noWords="
                        + result[0][0] + " withWords32b=" + result[1][0] + "; BlockWords.get ns/op: noWords=" + result[0][1]
                        + " withWords32b=" + result[1][1]);
                return;
            }
            case "listen": {
                if (args.length != 3) throw new CommandException(getUsage(sender));
                long seed = Long.parseLong(args[2]);
                boolean place = args[1].equals("place");
                long emeraldCount = 0, stoneWords = 0, exact = 0, marked = 0, wrong = 0, loadsOff = 0, foundOff = 0, mismatches = 0;
                for (int cx = L_X; cx < L_X + 2; cx++) for (int cy = L_Y; cy < L_Y + 2; cy++) for (int cz = L_Z; cz < L_Z + 2; cz++) {
                    Cube c = (Cube) cubes.getCube(cx, cy, cz, place ? ICubeProviderServer.Requirement.POPULATE
                            : ICubeProviderServer.Requirement.LOAD);
                    if (c == null) { wrong++; continue; }
                    int[] at = emeralds(seed, cx, cy, cz);
                    for (int i : at) {
                        BlockPos pos = new BlockPos(cx << 4 | i & 15, cy << 4 | i >> 8, cz << 4 | i >> 4 & 15);
                        int expected = listenWord(seed, pos);
                        if (place) {
                            BlockWords.setWithState(world, pos, Blocks.EMERALD_BLOCK.getDefaultState(), expected, 2);
                        } else {
                            int w = BlockWords.get(world, pos);
                            if (world.getBlockState(pos).getBlock() != Blocks.EMERALD_BLOCK) wrong++;
                            else if (w == expected) exact++;
                            else if (w == (expected | UNLOADED)) marked++;
                            else wrong++;
                        }
                        emeraldCount++;
                    }
                    // a stone with a word in each cube, which the emerald listener must not be told of
                    BlockPos stone = new BlockPos(cx << 4 | 7, cy << 4 | 7, cz << 4 | 7);
                    if (place) {
                        if (world.getBlockState(stone).getBlock() != Blocks.EMERALD_BLOCK) {
                            BlockWords.setWithState(world, stone, Blocks.STONE.getDefaultState(), listenWord(seed, stone), 2);
                            stoneWords++;
                        }
                    } else if (BlockWords.get(world, stone) == listenWord(seed, stone)) {
                        stoneWords++;
                    }
                    if (place) c.markDirty();
                    else {
                        int[] t = told.get(key(cx, cy, cz));
                        if (t == null || t[0] != 1) loadsOff++;
                        if (t == null || t[1] != at.length) foundOff++;
                        if (t != null) mismatches += t[2];
                    }
                }
                say(sender, "listen " + args[1] + " seed=" + seed + " emeralds=" + emeraldCount + " stoneWords=" + stoneWords
                        + (place ? " wrong=" + wrong : " exact=" + exact + " marked=" + marked + " wrong=" + wrong
                        + " cubesNotLoadedOnce=" + loadsOff + " cubesFoundOff=" + foundOff + " getMismatch=" + mismatches));
                return;
            }
            default:
                throw new CommandException(getUsage(sender));
        }
    }

    /** Median ns per setBlockState over 4096 positions, and per word read: [without words, with words]. */
    private static long[][] bench(WorldServer world, Cube cube) {
        int baseX = cube.getX() << 4, baseY = cube.getY() << 4, baseZ = cube.getZ() << 4;
        IBlockState[] states = {Blocks.STONE.getDefaultState(), Blocks.COBBLESTONE.getDefaultState()};
        int rounds = 15;
        long[][] sets = new long[2][rounds], reads = new long[2][rounds];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        long sink = 0;
        int flip = 0;
        for (int round = -4; round < rounds; round++) {
            for (int words = 0; words < 2; words++) {
                for (int i = 0; i < 4096; i++) cube.setWord(i, words == 0 ? 0 : i * 0x9E3779B9 | 1);
                long start = System.nanoTime();
                for (int i = 0; i < 4096; i++) {
                    pos.setPos(baseX + (i & 15), baseY + (i >> 8), baseZ + (i >> 4 & 15));
                    world.setBlockState(pos, states[flip], 2 | 16);
                }
                long setNanos = System.nanoTime() - start;
                flip ^= 1;
                for (int i = 0; i < 4096; i++) cube.setWord(i, words == 0 ? 0 : i * 0x9E3779B9 | 1);
                start = System.nanoTime();
                for (int i = 0; i < 4096; i++) {
                    pos.setPos(baseX + (i & 15), baseY + (i >> 8), baseZ + (i >> 4 & 15));
                    sink += BlockWords.get(world, pos);
                }
                long readNanos = System.nanoTime() - start;
                if (round >= 0) { sets[words][round] = setNanos / 4096; reads[words][round] = readNanos / 4096; }
            }
        }
        for (int w = 0; w < 2; w++) { java.util.Arrays.sort(sets[w]); java.util.Arrays.sort(reads[w]); }
        if (sink == 42) System.out.print("");
        return new long[][] {{sets[0][rounds / 2], reads[0][rounds / 2]}, {sets[1][rounds / 2], reads[1][rounds / 2]}};
    }
}
