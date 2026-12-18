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
package io.github.opencubicchunks.cubicchunks.api.world.word;

import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.common.util.BlockSnapshot;

import java.util.List;

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

/**
 * A block snapshot that also holds the position's word, and puts it back when it is restored.
 *
 * <p>While a player uses an item, Forge keeps a snapshot of every position whose state the use changes. From those
 * it posts the placement event, and when a listener cancels that event it restores them. A change of word alone sets
 * no state, so Forge keeps nothing for it: no event names the position, and a cancelled use leaves the new word.
 * {@link #capture} adds this snapshot to Forge's own list for such a change, so the position is in the event and a
 * cancelled use puts the old word back. {@link BlockWords#setCaptured} does both in one call.
 *
 * <p>A listener that gets one in a placement event reads the word that was there with {@link #getWord}; the state
 * that was there is the one that is there, since the state did not change.
 */
@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
public class WordSnapshot extends BlockSnapshot {

    private static final long serialVersionUID = 1L;

    private final int word;

    /**
     * @param state the state at the position, which stays
     * @param word the word at the position before the change
     * @param flags the flags of the change, as for {@link BlockWords#set}
     */
    public WordSnapshot(World world, BlockPos pos, IBlockState state, int word, int flags) {
        // A change of word alone tells no neighbor and no observer, and Forge acts on these flags once the use is
        // let through: without 1 it tells no neighbor, with 16 no observer.
        super(world, pos, state, (flags & ~1) | 16);
        this.word = word;
    }

    /** The word the position held before the change. */
    public int getWord() {
        return this.word;
    }

    /**
     * Keeps a snapshot of a position whose word alone is about to change, where Forge is keeping snapshots: on a
     * server, during an item's use, and not while snapshots are being restored. Nothing is kept for a position that
     * has a snapshot already: the earliest one holds what the use found, and restoring it undoes the later changes
     * too.
     *
     * <p>Call it before the change. If the change then does not happen, take the snapshot off again with
     * {@link #release}, or Forge announces a placement where nothing was placed.
     *
     * @return the snapshot kept, or null when none was
     */
    @Nullable
    public static WordSnapshot capture(World world, BlockPos pos, int flags) {
        if (!capturing(world, pos)) {
            return null;
        }
        WordSnapshot snapshot = new WordSnapshot(world, pos.toImmutable(), world.getBlockState(pos), BlockWords.get(world, pos),
                flags);
        world.capturedBlockSnapshots.add(snapshot);
        return snapshot;
    }

    /** Whether Forge is keeping snapshots in a world and has none of a position yet. */
    static boolean capturing(World world, BlockPos pos) {
        if (world.isRemote || !world.captureBlockSnapshots || world.restoringBlockSnapshots) {
            return false;
        }
        List<BlockSnapshot> kept = world.capturedBlockSnapshots;
        for (int i = 0; i < kept.size(); i++) {
            if (kept.get(i).getPos().equals(pos)) {
                return false;
            }
        }
        return true;
    }

    /** Takes a snapshot that {@link #capture} kept off Forge's list again: its change did not happen. */
    public static void release(World world, WordSnapshot snapshot) {
        List<BlockSnapshot> kept = world.capturedBlockSnapshots;
        for (int i = kept.size() - 1; i >= 0; i--) {
            if (kept.get(i) == snapshot) {
                kept.remove(i);
                return;
            }
        }
    }

    /**
     * Puts the state back as any snapshot does, and then the word. With the state still in place only the word is
     * written. Where another block stands and {@code force} is false nothing is touched. The word goes to clients
     * whatever the flags of the change were, since a client may have guessed the change. A block whose light or
     * opacity by position differs for the two words is relit.
     */
    @Override
    public boolean restore(boolean force, boolean notifyNeighbors) {
        if (!super.restore(force, notifyNeighbors)) {
            return false;
        }
        World world = getWorld();
        BlockPos pos = getPos();
        IBlockState state = world.getBlockState(pos);
        int light = state.getLightValue(world, pos);
        int opacity = state.getLightOpacity(world, pos);
        BlockWords.set(world, pos, this.word, 2);
        if (BlockWords.get(world, pos) != this.word) {
            // The block no longer takes the old word as it was: zero is every block's safest word.
            BlockWords.set(world, pos, 0, 2);
        }
        if (state.getLightValue(world, pos) != light || state.getLightOpacity(world, pos) != opacity) {
            world.checkLight(pos);
        }
        return true;
    }
}
