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
package io.github.opencubicchunks.cubicchunks.core.world.hold;

import io.github.opencubicchunks.cubicchunks.api.world.ICubeProviderServer.Requirement;
import io.github.opencubicchunks.cubicchunks.core.server.CubeProviderServer;
import io.github.opencubicchunks.cubicchunks.core.util.ticket.TicketHolder;
import io.github.opencubicchunks.cubicchunks.core.world.cube.BlankCube;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.world.WorldServer;

import java.util.function.Consumer;

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

/** The cubes of a server world, as its holds see them. A cube without blocks cannot be held. */
@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
public final class ServerCubes implements CubeHolds.Cubes {

    private final WorldServer world;
    private final CubeProviderServer provider;

    public ServerCubes(WorldServer world, CubeProviderServer provider) {
        this.world = world;
        this.provider = provider;
    }

    @Override public long now() {
        return world.getTotalWorldTime();
    }

    @Nullable @Override public TicketHolder loaded(int cubeX, int cubeY, int cubeZ) {
        return tickets(provider.getLoadedCube(cubeX, cubeY, cubeZ));
    }

    @Nullable @Override public TicketHolder load(int cubeX, int cubeY, int cubeZ, Requirement upTo) {
        return tickets(provider.getCubeNow(cubeX, cubeY, cubeZ, upTo));
    }

    @Override public void loadAsync(int cubeX, int cubeY, int cubeZ, Requirement upTo, Consumer<TicketHolder> done) {
        // only a cube the provider now holds as loaded; a load that found no column hands back a cube nothing keeps
        provider.asyncGetCube(cubeX, cubeY, cubeZ, upTo,
                cube -> done.accept(cube != null && provider.getLoadedCube(cubeX, cubeY, cubeZ) == cube ? tickets(cube) : null));
    }

    @Nullable private static TicketHolder tickets(@Nullable Cube cube) {
        return cube == null || cube instanceof BlankCube ? null : cube.getTickets();
    }
}
