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
package io.github.opencubicchunks.cubicchunks.core.world.cube;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.world.ICube;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorld;
import io.github.opencubicchunks.cubicchunks.api.world.word.BlockWords;
import io.github.opencubicchunks.cubicchunks.api.world.word.IWordBlock;
import io.github.opencubicchunks.cubicchunks.core.world.ICubicChunkCache;
import io.github.opencubicchunks.cubicchunks.core.world.WorldSavedCubicChunksData;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

/** Cubature's side of {@link BlockWords}: words live in loaded cubes. */
@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
public final class BlockWordsBackend implements BlockWords.Backend {

    public static final BlockWordsBackend INSTANCE = new BlockWordsBackend();

    private BlockWordsBackend() {
    }

    @Nullable
    private static Cube loadedCube(@Nullable IBlockAccess access, BlockPos pos) {
        if (!(access instanceof World) || !(access instanceof ICubicWorld) || !((ICubicWorld) access).isCubicWorld()) {
            return null;
        }
        ICube cube = ((ICubicWorld) access).getCubeCache().getLoadedCube(CubePos.fromBlockCoords(pos));
        return cube instanceof Cube && !(cube instanceof BlankCube) ? (Cube) cube : null;
    }

    /** A word as the block at the position takes it: its bits only, sanitized, for an {@link IWordBlock}. */
    static int accepted(IBlockState state, int word) {
        Block block = state.getBlock();
        if (block instanceof IWordBlock) {
            IWordBlock owner = (IWordBlock) block;
            return owner.sanitize(word & BlockWords.mask(owner.wordBits()));
        }
        return word;
    }

    @Override
    public int get(IBlockAccess access, BlockPos pos) {
        if (access instanceof ICubicChunkCache) {
            // The game's region cache, which its renderer and its path finding read blocks through: it holds the
            // world's own cubes or columns, so it answers as the world would for what it covers.
            return ((ICubicChunkCache) access).getWord(pos);
        }
        Cube cube = loadedCube(access, pos);
        return cube == null ? 0 : cube.getWord(pos);
    }

    @Override
    public boolean set(World world, BlockPos pos, int word, int flags) {
        Cube cube = loadedCube(world, pos);
        if (cube == null) {
            return false;
        }
        IBlockState state = cube.getBlockState(pos);
        int accepted = accepted(state, word);
        int before = cube.setWord(WordArray.index(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15), accepted);
        if (before == accepted) {
            return false;
        }
        if (world.isRemote) {
            WordAsks.guessed(world, pos, before); // a client's own change of word: the server is asked what it holds
        }
        wordChanged(world, cube, pos, state, flags);
        return true;
    }

    /** A word alone changed: saved, journaled, and with flag 2 sent to clients; on a client, remeshed. */
    static void wordChanged(World world, Cube cube, BlockPos pos, IBlockState state, int flags) {
        cube.markDirty();
        cube.onBlockWritten(pos); // the change bus; does nothing on a client
        if (world.isRemote || (flags & 2) != 0) {
            // Server: the cube's watcher sends the position. Client: the cube source bumps the cube's versions.
            world.notifyBlockUpdate(pos, state, state, flags | 2);
        }
    }

    @Override
    public boolean setWithState(World world, BlockPos pos, IBlockState state, int word, int flags) {
        Cube cube = loadedCube(world, pos);
        if (cube == null) {
            return false;
        }
        if (cube.getBlockState(pos) == state) {
            return set(world, pos, word, flags);
        }
        cube.offerAtomicWord(pos, accepted(state, word));
        try {
            return world.setBlockState(pos, state, flags);
        } finally {
            cube.clearAtomicWord();
        }
    }

    @Override
    public int removed(World world, BlockPos pos) {
        Cube cube = loadedCube(world, pos);
        return cube == null ? 0 : cube.removedWord(pos, world.getTotalWorldTime());
    }

    @Override
    public int worldFormat(World world) {
        if (!(world instanceof ICubicWorld) || !((ICubicWorld) world).isCubicWorld()) {
            return 0;
        }
        if (world.isRemote) {
            return BlockWords.FORMAT; // a client joins only a server of its own version
        }
        WorldSavedCubicChunksData data = (WorldSavedCubicChunksData) world.getPerWorldStorage()
                .getOrLoadData(WorldSavedCubicChunksData.class, "cubicChunksData");
        return data == null ? 0 : data.cubatureFormat;
    }
}
