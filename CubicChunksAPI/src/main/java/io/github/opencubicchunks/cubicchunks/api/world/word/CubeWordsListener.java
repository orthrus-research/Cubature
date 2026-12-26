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

import io.github.opencubicchunks.cubicchunks.api.world.ICube;

/**
 * Told, on the server, of a block's positions that hold words as cubes load and unload
 * ({@link BlockWords#listen}). For a block that keeps state in words without a tile entity, so that it can be found
 * without reading every position of every cube.
 *
 * <p>A position whose word is 0 is not found: a block that must be found keeps a word other than 0. Every cube is read
 * once however many blocks listen, and each listener is told only of its own block, after the whole cube was read: a
 * listener may change words and blocks, its own or others', and a later listener in the same cube is still told what
 * the cube held when it was read. Nothing is promised about the order of positions or of listeners.
 */
public interface CubeWordsListener {

    /**
     * A cube that holds words at positions of the block has loaded, with its tile entities, just before
     * {@link io.github.opencubicchunks.cubicchunks.api.world.CubeEvent.Load} is posted.
     */
    void loaded(ICube cube, FoundWords found);

    /**
     * Such a cube is unloading, just before {@link io.github.opencubicchunks.cubicchunks.api.world.CubeEvent.Unload}
     * is posted; its words are still in place and are saved as they are.
     */
    default void unloading(ICube cube, FoundWords found) {
    }
}
