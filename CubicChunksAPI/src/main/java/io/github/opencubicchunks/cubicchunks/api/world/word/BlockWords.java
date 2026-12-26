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

import io.github.opencubicchunks.cubicchunks.api.client.ICubeSnapshot;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;

import java.util.IdentityHashMap;
import java.util.Map;

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

/**
 * The block word: a 32-bit value per block of a cubic world, owned by the block at that position and kept beside its
 * state. Cubes keep words palette-compressed, save them with their blocks and send them to clients with their blocks.
 *
 * <p>Zero is every block's word unless something sets another, and it must read as the safest value for the block that
 * owns it: a block moved, copied or rebuilt by code that does not know words reads zero there. Any change of the state
 * at a position sets its word back to zero, unless {@link #setWithState} gives the new word with the new state.
 *
 * <p>Cubature itself reads no word for light, opacity or collision. A block may answer by its word wherever the game
 * asks it by position: with kinds ({@link io.github.opencubicchunks.cubicchunks.api.world.kind.KindBlock}) the light a
 * block gives off and its collision come from its word. Opacity is asked of the state alone, so it stays the block's
 * whatever the word. A change of word alone does not relight: a block whose light depends on its word calls
 * {@code World.checkLight} when it changes the word.
 *
 * <p>Outside a cubic world, and before Cubature has started, every word reads zero and nothing can be set.
 */
@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
public final class BlockWords {

    /** The Cubature save format that holds words. A world saved by an earlier format is refused at load. */
    public static final int FORMAT = 2;

    /** What Cubature supplies; installed once, when it starts. */
    public interface Backend {
        int get(IBlockAccess access, BlockPos pos);

        boolean set(World world, BlockPos pos, int word, int flags);

        boolean setWithState(World world, BlockPos pos, IBlockState state, int word, int flags);

        int removed(World world, BlockPos pos);

        int worldFormat(World world);
    }

    @Nullable private static volatile Backend backend;
    /** Copied on every change, so that a cube reads it without a lock. */
    private static volatile Map<Block, CubeWordsListener> listeners = new IdentityHashMap<>();

    private BlockWords() {
    }

    /** Cubature's own start installs its backend. Anything else calling this is refused. */
    public static void install(Backend installed) {
        if (backend != null) {
            throw new IllegalStateException("Block words already have a backend");
        }
        backend = installed;
    }

    /**
     * The word at a position: 0 for any access that is not cubic, for a cube that is not loaded, and for a block that
     * never had a word. Snapshots answer from their own copy, on any thread; anything else on its own thread only.
     */
    public static int get(IBlockAccess access, BlockPos pos) {
        if (access instanceof ICubeSnapshot) {
            return ((ICubeSnapshot) access).getWord(pos);
        }
        Backend b = backend;
        return b == null ? 0 : b.get(access, pos);
    }

    /**
     * Sets the word at a position and leaves its state as it is. With flag 2, as for {@link World#setBlockState}, the
     * change is sent to clients. A block that is an {@link IWordBlock} keeps only its {@link IWordBlock#wordBits} and
     * has the result {@linkplain IWordBlock#sanitize sanitized}.
     *
     * <p>This call is never a placement. It gives Forge no snapshot, so a change made during an item's use is in no
     * placement event, and a use that is cancelled leaves the word as this call set it. A block whose refused use
     * must be undone opts in, change by change, with {@link #setCaptured}.
     *
     * @return whether the word changed; false outside a cubic world or for a cube that is not loaded
     */
    public static boolean set(World world, BlockPos pos, int word, int flags) {
        Backend b = backend;
        return b != null && b.set(world, pos, word, flags);
    }

    /**
     * As {@link #set}, for a change of word alone that an item's use makes and that a refused use must undo. While
     * Forge keeps block snapshots of the use, the position gets one that holds its word ({@link WordSnapshot}): the
     * placement event Forge posts for the use names the position, and a cancelled use puts the old word back. Outside
     * an item's use, and on a client, it is {@link #set} and nothing more.
     *
     * <p>Capture is each block's own choice, made by calling this in place of {@link #set}; Cubature captures for no
     * block by itself. Kinds make the choice in {@code KindBlock.place}. A block that opts in:
     * <ul>
     * <li>calls this on the server, from the code its item's use runs, for each change of word alone that a refused
     * use must undo, and keeps {@link #set} for every other change;</li>
     * <li>has that use report success, since Forge posts the placement event, and restores on its cancelling, only
     * for a use that does;</li>
     * <li>takes its {@code onBlockAdded} being called for the position once more when the use is let through, as
     * for any position Forge has a snapshot of;</li>
     * <li>takes a use that changes one state and one word being announced as a placement of several blocks;</li>
     * <li>is an {@link IWordBlock}, so that a client that guessed the change asks the server for the word: a use the
     * server refuses before the item runs reaches no event, and is taken back on the client by that ask alone.</li>
     * </ul>
     *
     * @return whether the word changed
     */
    public static boolean setCaptured(World world, BlockPos pos, int word, int flags) {
        WordSnapshot snapshot = WordSnapshot.capture(world, pos, flags);
        boolean changed = set(world, pos, word, flags);
        if (!changed && snapshot != null) {
            WordSnapshot.release(world, snapshot);
        }
        return changed;
    }

    /**
     * Sets a state and its word as one change: the block's own {@code onBlockAdded}, its neighbors and the clients see
     * the new word with the new state, never zero in between. With the state already in place it sets the word alone.
     *
     * @return whether the state or the word changed
     */
    public static boolean setWithState(World world, BlockPos pos, IBlockState state, int word, int flags) {
        Backend b = backend;
        return b != null && b.setWithState(world, pos, state, word, flags);
    }

    /**
     * The word that the latest state change at a position cleared during this world tick, or 0. A block reads its
     * word here after it has been removed and before its drops are made, as in {@code harvestBlock} and
     * {@code getDrops}, which the game calls after the block is gone.
     */
    public static int removed(World world, BlockPos pos) {
        Backend b = backend;
        return b == null ? 0 : b.removed(world, pos);
    }

    /** The world's Cubature save format: {@link #FORMAT} for a cubic world that keeps words, 0 for any other. */
    public static int worldFormat(World world) {
        Backend b = backend;
        return b == null ? 0 : b.worldFormat(world);
    }

    /**
     * Has a block told, on the server, of its positions that hold words as cubes load and unload. One listener per
     * block, registered once, best at startup; a second for the same block is refused.
     */
    public static synchronized void listen(Block block, CubeWordsListener listener) {
        if (listeners.containsKey(block)) {
            throw new IllegalStateException("Block " + block.getRegistryName() + " already has a words listener");
        }
        Map<Block, CubeWordsListener> next = new IdentityHashMap<>(listeners);
        next.put(block, listener);
        listeners = next;
    }

    /** The listener a block registered, or null. For Cubature, as it reads a cube. */
    @Nullable
    public static CubeWordsListener listenerFor(Block block) {
        return listeners.get(block);
    }

    /** Whether any block listens; while none does, cubes are not read for them. */
    public static boolean hasListeners() {
        return !listeners.isEmpty();
    }

    /** The mask of a word's low {@code bits} bits; 32 or more keeps every bit. */
    public static int mask(int bits) {
        return bits >= 32 ? -1 : bits <= 0 ? 0 : (1 << bits) - 1;
    }
}
