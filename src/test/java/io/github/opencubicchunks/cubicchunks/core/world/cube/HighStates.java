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

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Bootstrap;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * States for unit tests: the game's own, and states given numbers the game's blocks never reach, as blocks with ids
 * above 4,095 have them ({@code id << 4 | meta}, up to 1,048,575 for block id 65,535).
 */
public final class HighStates {
    /**
     * The state numbers given to {@link #HIGH}, in its order: block ids 4,096, 4,456, 40,000 and 65,535. The very
     * highest number, 1,048,575, is left without a state: other tests read it as a number no state has.
     */
    public static final int[] HIGH_NUMBERS = {4096 << 4, 4456 << 4 | 7, 40000 << 4 | 3, 65535 << 4 | 14};
    /** Every state of the game's own blocks that a save can name. */
    public static final List<IBlockState> GAME;
    /** States numbered past 16 bits. */
    public static final List<IBlockState> HIGH;

    static {
        Bootstrap.register();
        List<IBlockState> game = new ArrayList<>();
        for (Block block : Block.REGISTRY) {
            for (IBlockState state : block.getBlockState().getValidStates()) {
                if (Block.BLOCK_STATE_IDS.getByValue(Block.BLOCK_STATE_IDS.get(state)) == state) {
                    game.add(state);
                }
            }
        }
        List<IBlockState> high = new ArrayList<>();
        for (int number : HIGH_NUMBERS) {
            IBlockState state = new Block(Material.ROCK).getDefaultState();
            Block.BLOCK_STATE_IDS.put(state, number);
            high.add(state);
        }
        GAME = Collections.unmodifiableList(game);
        HIGH = Collections.unmodifiableList(high);
    }

    private HighStates() {
    }

    /**
     * A section's worth of states by {@code y << 8 | z << 4 | x}: air, then {@code distinct} of the game's states,
     * each over a run of blocks, with the high states set among them.
     */
    public static IBlockState[] blocks(int distinct, boolean withHigh) {
        IBlockState[] blocks = new IBlockState[4096];
        IBlockState air = Block.BLOCK_STATE_IDS.getByValue(0);
        for (int i = 0; i < 4096; i++) {
            blocks[i] = i < 64 ? air : GAME.get(1 + (i * distinct >> 12));
        }
        if (withHigh) {
            for (int i = 0; i < HIGH.size(); i++) {
                blocks[100 + i * 997] = HIGH.get(i);
            }
        }
        return blocks;
    }
}
