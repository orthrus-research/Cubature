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
package io.github.opencubicchunks.cubicchunks.api.world;

import mcp.MethodsReturnNonnullByDefault;

import java.util.function.Consumer;

import javax.annotation.ParametersAreNonnullByDefault;

/**
 * A claim on cubes of one server world, made with {@link ICubicWorldServer#newCubeHold(boolean)}.
 * <p>
 * A hold keeps each cube it holds loaded. A running hold also keeps it running: its block entities update, its
 * entities move, and its scheduled and random ticks happen, as they do near a player. A cube that is loaded but
 * neither within a player's simulation distance nor held by a running hold keeps all of its data and does not
 * run; see {@link ICubicWorldServer#isCubeRunning(int, int, int)}.
 * <p>
 * A hold lives in memory only. It ends with its world, and a restart starts with none, so a mod that must keep a
 * cube across a restart keeps what it needs to hold it again, or uses a Forge chunk loading ticket.
 * <p>
 * All methods are for the server thread only. A hold of a world that has unloaded refuses every call.
 */
@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
public interface ICubeHold {

    /** Whether this hold keeps its cubes running, or only loaded. Fixed when the hold is made. */
    boolean runs();

    /**
     * Holds the cube, loading it now if it is not loaded.
     *
     * @param upTo how far to go for a cube that is not loaded: {@link ICubeProviderServer.Requirement#GET_CACHED}
     *     holds only a cube already loaded, {@link ICubeProviderServer.Requirement#LOAD} reads it from disk and never
     *     generates it, and the requirements after that may generate it
     * @param ticks how long to hold it, in ticks from now; 0 or less holds it until it is released. Holding a cube
     *     this hold already holds sets its lease anew.
     * @return true if the cube is held when this returns
     */
    boolean hold(int cubeX, int cubeY, int cubeZ, ICubeProviderServer.Requirement upTo, int ticks);

    /**
     * Holds the cube as {@link #hold} does, but a cube that is not loaded is loaded off the server thread. {@code done}
     * is told on the server thread whether the cube is held, immediately if it is already loaded. A release of the
     * cube before the load finishes cancels the hold, and {@code done} is then told false.
     */
    void holdAsync(int cubeX, int cubeY, int cubeZ, ICubeProviderServer.Requirement upTo, int ticks, Consumer<Boolean> done);

    /** Lets the cube go, or cancels a hold of it that is still loading. @return false if this hold had no claim on it */
    boolean release(int cubeX, int cubeY, int cubeZ);

    /** Lets go of every cube this hold holds, and cancels the holds that are still loading. */
    void releaseAll();

    /** Whether this hold holds the cube now; a cube still loading is not held yet. */
    boolean holds(int cubeX, int cubeY, int cubeZ);

    /** How many cubes this hold holds now. */
    int size();
}
