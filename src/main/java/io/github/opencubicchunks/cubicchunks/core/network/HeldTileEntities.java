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
package io.github.opencubicchunks.cubicchunks.core.network;

import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.block.state.IBlockState;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

/**
 * The tile entities that cubes hold before a cube packet replaces their blocks, each with the state it stood on. A
 * cube sent again whole is decoded into the cube the client already has, so a tile entity whose block was replaced
 * must leave the world, or the next lookup would hand it the tag of the one that took its place.
 */
@MethodsReturnNonnullByDefault
@ParametersAreNonnullByDefault
final class HeldTileEntities {

    private final List<Held> held = new ArrayList<>();

    /** Notes the tile entities of these cubes; a null cube, one without a column, has none. */
    HeldTileEntities(List<Cube> cubes) {
        for (Cube cube : cubes) {
            if (cube == null) {
                continue;
            }
            for (Map.Entry<BlockPos, TileEntity> entry : cube.getTileEntityMap().entrySet()) {
                held.add(new Held(cube, entry.getKey(), entry.getValue(), cube.getBlockState(entry.getKey())));
            }
        }
    }

    /**
     * Once the new blocks are in: removes each tile entity that asks to be refreshed for the change at its position,
     * or whose new block has none, from the world as a single block change does. The others stay the same objects and
     * forget the block they cached. As in the game's own chunk packet, every tile entity is asked before any goes.
     */
    void settle(World world) {
        List<Held> stale = new ArrayList<>();
        for (Held h : held) {
            IBlockState now = h.cube.getBlockState(h.pos);
            if (!now.getBlock().hasTileEntity(now) || h.tile.shouldRefresh(world, h.pos, h.state, now)) {
                stale.add(h);
            } else {
                h.tile.updateContainingBlockInfo();
            }
        }
        for (Held h : stale) {
            if (h.tile.isInvalid()) {
                // The world's removal looks the position up, which drops an invalid one from the cube alone: the lists
                // would keep it. That lookup leaves a valid one another removal has put here.
                world.loadedTileEntityList.remove(h.tile);
                world.tickableTileEntities.remove(h.tile);
                world.getTileEntity(h.pos);
            } else if (current(h) == h.tile) {
                world.removeTileEntity(h.pos);
            }
        }
    }

    @Nullable
    private static TileEntity current(Held h) {
        return h.cube.getTileEntityMap().get(h.pos);
    }

    private record Held(Cube cube, BlockPos pos, TileEntity tile, IBlockState state) {
    }
}
