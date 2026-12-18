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

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.worldgen.ICubeGenerator;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.math.ChunkPos;
import net.minecraftforge.common.ForgeChunkManager;

import javax.annotation.ParametersAreNonnullByDefault;

@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
public interface ICubicWorldServer extends ICubicWorld {
    ICubeProviderServer getCubeCache();

    ICubeGenerator getCubeGenerator();

    /**
     * Unloads or schedules unloading of no longer needed chunks from the world.
     * Use of this should generally be avoided, as this is done automatically.
     *
     * There are generally only a few valid uses of this method:
     *  * Generating a lot of new chunks (for example pregenerating terrain)
     *  * On user command
     *
     * Note: there are known bugs caused by this method in some situations,
     * that cause a chunk that contains a player to be unloaded when the player is moving
     * at very high speed. This is very unlikely to happen and has never been reported
     * outside of artificially created test setup with special player movement code.
     * This issue is probably not fixable. Automatic chunk unloading is not affected.
     */
    void unloadOldCubes();

    /**
     * CubicChunks equivalent of {@link ForgeChunkManager#forceChunk(ForgeChunkManager.Ticket, ChunkPos)}.
     *
     * Can accept tickets from different worlds.
     *
     * @param ticket ForgeChunkManager ticket
     * @param chunk position of the cube to force load
     */
    void forceChunk(ForgeChunkManager.Ticket ticket, CubePos chunk);

    /**
     * CubicChunks equivalent of {@link ForgeChunkManager#reorderChunk(ForgeChunkManager.Ticket, ChunkPos)}
     *
     * Can accept tickets from different worlds.
     *
     * @param ticket ForgeChunkManager ticket
     * @param chunk position of the cube to reorder
     */
    void reorderChunk(ForgeChunkManager.Ticket ticket, CubePos chunk);

    /**
     * CubicChunks equivalent of {@link ForgeChunkManager#unforceChunk(ForgeChunkManager.Ticket, ChunkPos)}
     *
     * Can accept tickets from different worlds.
     *
     * @param ticket ForgeChunkManager ticket
     * @param chunk position of the cube to unforce
     */
    void unforceChunk(ForgeChunkManager.Ticket ticket, CubePos chunk);

    /**
     * Adds a listener to this world's random-tick pass, from the server thread. Listeners are called
     * in the order they were added. Adding one already present is an error.
     */
    void addRandomTickListener(ICubicRandomTickListener listener);

    /** Removes a listener added to this world, from the server thread; false if it was not present. */
    boolean removeRandomTickListener(ICubicRandomTickListener listener);

    /**
     * Whether the cube lies in the view of any player of this world. True from the moment a player's view takes
     * the cube in, which is before the cube is loaded or sent, until the last such player's view leaves it. A cube
     * that is loaded for another reason (a ticket, the spawn area, a neighbour's generation) is not watched.
     *
     * A mod that queues data for the clients of a block asks this to know whether anybody will ever take it: a
     * column can be watched while most of its cubes are not.
     */
    boolean isCubeWatched(int cubeX, int cubeY, int cubeZ);

    /**
     * Whether the cube has been sent to the player and is still in the player's view: the cubic counterpart of
     * {@code PlayerChunkMap.isPlayerWatchingChunk}. A change to a block or a tile entity in such a cube reaches
     * that player, and a request the player's client makes about a position in it is about something the client
     * was shown.
     */
    boolean isPlayerWatchingCube(EntityPlayerMP player, int cubeX, int cubeY, int cubeZ);

    /**
     * The vertical view distance of this world's players, in cubes: how far above and below a player the cubes
     * are that the player watches.
     */
    int getVerticalViewDistance();

    /**
     * Whether the cube runs: its block entities update, its entities move, and its scheduled and random ticks
     * happen. A cube runs while it lies within the simulation distance of a player who is not a spectator, while a
     * running {@link ICubeHold} or a Forge chunk loading ticket holds it, and while Forge keeps its column. Any other
     * loaded cube keeps all of its data and waits: its scheduled ticks happen once it runs again. A cube that is not
     * loaded does not run.
     */
    boolean isCubeRunning(int cubeX, int cubeY, int cubeZ);

    /**
     * Makes a hold on cubes of this world. A hold made with {@code running} keeps the cubes it holds running; one
     * made without keeps them loaded only.
     */
    ICubeHold newCubeHold(boolean running);
}
