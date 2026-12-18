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
import io.github.opencubicchunks.cubicchunks.api.world.word.IWordBlock;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * A client's asks for words it may have lost. A state written on a client cube resets the position's word, as on
 * the server. When Cubature's own block change wrote it, the word follows in the same message; when a set with a
 * word wrote it, the word came with it. Any other write (the game's own block change packet, which carries a state
 * alone, or the client's own guess at what a click does) leaves a block that reads its word with word zero, whatever
 * the server holds. Such a position is noted here, and at the end of the client's tick the server is asked for
 * every noted position that holds an {@link IWordBlock} with no word. It answers with a block change of its own.
 *
 * <p>A word alone written on a client by the client itself is a guess too: an item's use that changes a word and
 * no state. The server may refuse the use without telling anyone (spawn protection, a cancelled click), and the
 * game's own block change then carries the state the client already holds, so nothing would take the guess back.
 * Such a position is noted as a guess and asked for whatever its word is. A guess that no answer comes for (the
 * asks are given up, or too many positions wait already) is set back to the word the position held before it. A
 * guess ends without that when the server sends the position, or its cube whole, or the cube is unloaded.
 *
 * <p>Client thread only. It names no client class: {@link Cube} calls it, and a cube is loaded on a server too.
 */
public final class WordAsks {

    private static final WordAskQueue<BlockPos> QUEUE = new WordAskQueue<>();
    private static WeakReference<World> world = new WeakReference<>(null);
    private static long tick;
    private static boolean own;
    private static volatile boolean asking = true;

    private WordAsks() {
    }

    /** A state is being written on a client cube, with no word given for it. */
    static void written(World clientWorld, BlockPos pos) {
        if (own || !asking) {
            return;
        }
        if (world.get() != clientWorld) {
            QUEUE.clear();
            world = new WeakReference<>(clientWorld);
        }
        QUEUE.note(pos.toImmutable(), tick);
    }

    /**
     * A word alone has been written on a client cube, and not by Cubature's own block change: a guess.
     *
     * @param before the word the position held until then
     */
    static void guessed(World clientWorld, BlockPos pos, int before) {
        if (own || !asking) {
            return;
        }
        if (world.get() != clientWorld) {
            QUEUE.clear();
            world = new WeakReference<>(clientWorld);
        }
        QUEUE.noteGuess(pos.toImmutable(), tick, before);
    }

    /** A state is being written on a client cube with its word: a guess at the word that was there ends. */
    static void replaced(World clientWorld, BlockPos pos) {
        if (world.get() == clientWorld) {
            QUEUE.forgetGuess(pos);
        }
    }

    /**
     * A client cube has taken all its words from the server, or is unloaded: the guesses at words in it end. What
     * was guessed is no longer there, so the word from before a guess must not be written over what the server sent.
     */
    static void cubeReplaced(World clientWorld, CubePos cube) {
        if (world.get() == clientWorld) {
            QUEUE.forgetGuesses(pos -> cube.equals(CubePos.fromBlockCoords(pos)));
        }
    }

    /** Whether Cubature's own block change is being applied: its writes are followed by their words. */
    public static void own(boolean applying) {
        own = applying;
    }

    /** The server's word for a position has been applied. */
    public static void settled(BlockPos pos) {
        QUEUE.settle(pos);
    }

    /** The positions to ask the server about now; called once at the end of each client tick of a cubic world. */
    public static List<BlockPos> due(World clientWorld) {
        if (world.get() != clientWorld) {
            QUEUE.clear();
            world = new WeakReference<>(clientWorld);
        }
        tick++;
        if (QUEUE.waiting() == 0 && QUEUE.asked() == 0) {
            return Collections.emptyList();
        }
        List<BlockPos> asks = QUEUE.take(tick, pos -> wanted(clientWorld, pos, QUEUE.guessed(pos)));
        for (Map.Entry<BlockPos, Integer> lapsed : QUEUE.lapsed().entrySet()) {
            takeBack(clientWorld, lapsed.getKey(), lapsed.getValue());
        }
        return asks;
    }

    /** Undoes a guess the server sent no word for: the position holds the word from before the guess again. */
    private static void takeBack(World clientWorld, BlockPos pos, int before) {
        if (!(clientWorld instanceof ICubicWorld) || !((ICubicWorld) clientWorld).isCubicWorld()) {
            return;
        }
        ICube cube = ((ICubicWorld) clientWorld).getCubeCache().getLoadedCube(CubePos.fromBlockCoords(pos));
        if (cube instanceof Cube && !(cube instanceof BlankCube) && cube.getBlockState(pos).getBlock() instanceof IWordBlock) {
            ((Cube) cube).takeWord(pos, before);
        }
    }

    /** Whether a position holds a block that reads its word and has none, or one whose word is a guess. */
    private static boolean wanted(World clientWorld, BlockPos pos, boolean guess) {
        if (!(clientWorld instanceof ICubicWorld) || !((ICubicWorld) clientWorld).isCubicWorld()) {
            return false;
        }
        ICube cube = ((ICubicWorld) clientWorld).getCubeCache().getLoadedCube(CubePos.fromBlockCoords(pos));
        if (!(cube instanceof Cube) || cube instanceof BlankCube) {
            return false;
        }
        return cube.getBlockState(pos).getBlock() instanceof IWordBlock && (guess || ((Cube) cube).getWord(pos) == 0);
    }

    /** Turns the asks off or on again. For a test that needs to see what the server sends unasked. */
    public static void asking(boolean on) {
        asking = on;
    }

    /**
     * Counts since the game started: noted, asked of the server, answered while asked, dropped for want of room,
     * asked again after no answer, given up.
     */
    public static int[] counts() {
        return QUEUE.counts();
    }
}
