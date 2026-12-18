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
package io.github.opencubicchunks.cubicchunks.core.asm.mixin;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.util.IntRange;
import io.github.opencubicchunks.cubicchunks.api.util.NotCubicChunksWorldException;
import io.github.opencubicchunks.cubicchunks.api.util.XYZMap;
import io.github.opencubicchunks.cubicchunks.api.util.XZMap;
import io.github.opencubicchunks.cubicchunks.api.world.IColumn;
import io.github.opencubicchunks.cubicchunks.api.world.ICube;
import io.github.opencubicchunks.cubicchunks.api.world.ICubeProvider;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorld;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorldServer;
import io.github.opencubicchunks.cubicchunks.core.world.change.ChangeJournal;
import io.github.opencubicchunks.cubicchunks.core.world.change.SettlingQueue;
import io.github.opencubicchunks.cubicchunks.core.client.CubeProviderClient;
import io.github.opencubicchunks.cubicchunks.core.lighting.ILightingManager;
import io.github.opencubicchunks.cubicchunks.core.server.CubeProviderServer;
import io.github.opencubicchunks.cubicchunks.core.server.SpawnCubes;
import io.github.opencubicchunks.cubicchunks.core.util.world.CubeSplitTickList;
import io.github.opencubicchunks.cubicchunks.core.util.world.CubeSplitTickSet;
import io.github.opencubicchunks.cubicchunks.core.world.ICubeProviderInternal;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.NextTickListEntry;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import java.util.Collection;

import javax.annotation.ParametersAreNonnullByDefault;

/**
 * Internal ICubicWorld additions.
 */
@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
public interface ICubicWorldInternal extends ICubicWorld {
    /**
     * Updates the world
     */
    void tickCubicWorld();


    /**
     * Returns the {@link ICubeProvider} for this world, or throws {@link NotCubicChunksWorldException}
     * if this is not a CubicChunks world.
     */
    @Override
    ICubeProviderInternal getCubeCache();

    /**
     * Returns the {@link ILightingManager} for this world, or throws {@link NotCubicChunksWorldException}
     * if this is not a CubicChunks world.
     *
     * @return lighting manager instance for this world
     */
    ILightingManager getLightingManager();

    @Override
    Cube getCubeFromCubeCoords(int cubeX, int cubeY, int cubeZ);

    @Override
    Cube getCubeFromBlockCoords(BlockPos pos);

    interface Server extends ICubicWorldInternal, ICubicWorldServer {

        /**
         * Initializes the world to be a CubicChunks world. Must be done before any players are online and before any chunks
         * are loaded. Cannot be used more than once.
         *
         * @param heightRange     world height range
         * @param generationRange expected height range for world generation. Maximum Y should be above 0.
         */
        void initCubicWorldServer(IntRange heightRange, IntRange generationRange);

        @Override
        CubeProviderServer getCubeCache();

        void removeForcedCube(ICube cube);

        void addForcedCube(ICube cube);

        XYZMap<ICube> getForcedCubes();

        /** The scheduled ticks of a loaded cube that is not running, which wait for it to run; empty if none. */
        Collection<NextTickListEntry> getWaitingTicks(CubePos cube);

        /** Whether the cube has scheduled ticks, waiting or not. */
        boolean hasScheduledTicks(CubePos cube);

        /** The cube unloaded and was saved with its scheduled ticks: they leave the world, waiting or not. */
        void onCubeUnloaded(Cube cube);

        /** The cube starts running: its waiting scheduled ticks go back to the world's lists, due already. */
        void onCubeRunning(Cube cube);

        /** The world unloads: its cube holds refuse from now on. */
        void closeCubeHolds();

        XZMap<IColumn> getForcedColumns();

        CubeSplitTickSet getScheduledTicks();

        CubeSplitTickList getThisTickScheduledTicks();

        SpawnCubes getSpawnArea();

        void setSpawnArea(SpawnCubes spawn);

        CompatGenerationScope doCompatibilityGeneration();

        /** This world's block changes since the last tick, drained into the change bus at the end of each tick. */
        ChangeJournal getChangeJournal();

        /** Cubes whose settling window will end; at the end, each takes its baseline. */
        SettlingQueue<Cube> getSettlingQueue();

        boolean isCompatGenerationScope();
    }

    interface Client extends ICubicWorldInternal {

        /**
         * Initializes the world to be a CubicChunks world. Must be done before any players are online and before any chunks
         * are loaded. Cannot be used more than once.
         * @param heightRange world height range
         * @param generationRange expected height range for world generation. Maximum Y should be above 0.
         */
        void initCubicWorldClient(IntRange heightRange, IntRange generationRange);

        CubeProviderClient getCubeCache();
    }

    interface CompatGenerationScope extends AutoCloseable {
        void close();
    }
}
