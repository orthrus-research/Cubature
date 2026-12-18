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
package io.github.opencubicchunks.cubicchunks.lab.ids;

import io.github.opencubicchunks.cubicchunks.api.util.IntRange;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorldType;
import io.github.opencubicchunks.cubicchunks.api.worldgen.ICubeGenerator;
import io.github.opencubicchunks.cubicchunks.core.worldgen.generator.vanilla.VanillaCompatibilityGenerator;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldType;

/**
 * A cubic world type with a generator of its own for every dimension but one: the game's terrain, made in cubes.
 * A world of it is cubic whatever Cubature's configuration excludes, wherever the type has a generator; where it has
 * none, an excluded dimension is not cubic. {@code -Dcubiclab.ids.worldType=true} registers it as
 * {@code cubiclab_gen}, and {@code -Dcubiclab.ids.noGeneratorFor} names the dimension it has no generator for.
 */
final class LabIdsWorldType extends WorldType implements ICubicWorldType {
    static final String NAME = "cubiclab_gen";
    private static final Integer NO_GENERATOR_FOR = Integer.getInteger("cubiclab.ids.noGeneratorFor");

    LabIdsWorldType() {
        super(NAME);
    }

    @Override public ICubeGenerator createCubeGenerator(World world) {
        return new VanillaCompatibilityGenerator(world.provider.createChunkGenerator(), world);
    }

    @Override public IntRange calculateGenerationHeightRange(WorldServer world) {
        return new IntRange(0, 256);
    }

    @Override public boolean hasCubicGeneratorForWorld(World world) {
        return NO_GENERATOR_FOR == null || world.provider.getDimension() != NO_GENERATOR_FOR;
    }
}
