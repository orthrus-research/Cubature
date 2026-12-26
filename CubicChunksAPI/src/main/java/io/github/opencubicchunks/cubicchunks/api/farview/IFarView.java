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
package io.github.opencubicchunks.cubicchunks.api.farview;

import javax.annotation.Nullable;

/**
 * The far view on a client: the server's index of edited far tiles and the patches it sends of them
 * (docs/CHANGE-BUS.md, milestone 3). A renderer of distant terrain draws the terrain preview and lays these patches
 * over it, so what players built shows from afar. Single player and a dedicated server answer through the same
 * messages. Every method is called on the client thread.
 *
 * <p>The renderer states the square its distant terrain reaches with {@link #interest}; the server answers with the
 * edit versions of the level-0 tiles in it, and once a second tells of tiles in it whose versions moved. For a tile
 * whose {@link #editVersion} is newer than the patch it holds, the renderer asks with {@link #request}, in its own
 * order and at its own pace, and takes what arrives from {@link #poll}.
 */
public interface IFarView {

    /** Whether the server of the attached world answers far-view requests. */
    boolean offered();

    /** A number that moves whenever an edit version this view knows moves. */
    long stamp();

    /**
     * The highest edit version of the edited cubes under a tile of a level ({@link FarTiles}), as last told by the
     * server; 0 when none is known.
     */
    long editVersion(int level, int tileX, int tileZ);

    /**
     * States the square of blocks the renderer draws: centered on (centerX, centerZ), {@code radius} blocks to each
     * side. It is sent to the server when it first changes and then whenever its center has moved by an eighth of its
     * radius or its radius has changed; the server answers with the index of the square, clipped to its own reach.
     */
    void interest(int centerX, int centerZ, int radius);

    /** Asks for a tile's patch. Requests are sent at the end of the client tick, at most 64 to a message. */
    void request(int level, int tileX, int tileZ);

    /** The next patch that arrived, or null. Patches of a world the client has left never come back. */
    @Nullable
    FarPatch poll();
}
