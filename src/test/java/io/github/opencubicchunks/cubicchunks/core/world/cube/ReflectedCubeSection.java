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

import net.minecraft.block.state.IBlockState;
import net.minecraft.util.IntIdentityHashBiMap;
import net.minecraft.world.chunk.BlockStateContainer;
import net.minecraft.world.chunk.BlockStatePaletteHashMap;
import net.minecraft.world.chunk.IBlockStatePalette;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import java.lang.reflect.Field;

/** A cube section for unit tests, which run without Mixin: it reaches the game's container by reflection. */
public class ReflectedCubeSection extends CubeSection {
    private static final Field PALETTE = field(BlockStateContainer.class, "palette");
    private static final Field STATES = field(BlockStatePaletteHashMap.class, "statePaletteMap");
    private static final Field BLOCKS = field(ExtendedBlockStorage.class, "blockRefCount");
    private static final Field TICKING = field(ExtendedBlockStorage.class, "tickRefCount");

    public ReflectedCubeSection(int minBlockY, boolean skyLight) {
        super(minBlockY, skyLight);
    }

    private static Field field(Class<?> owner, String name) {
        try {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field;
        } catch (NoSuchFieldException e) {
            throw new AssertionError(e);
        }
    }

    private static Object read(Field field, Object owner) {
        try {
            return field.get(owner);
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
    }

    @Override protected IBlockStatePalette paletteOf(BlockStateContainer narrow) {
        return (IBlockStatePalette) read(PALETTE, narrow);
    }

    // Counted as the accessors count in game, by adding: a cube built by runs adds a run's blocks itself.
    @Override protected void addCounts(int blocks, int ticking) {
        try {
            BLOCKS.setInt(this, BLOCKS.getInt(this) + blocks);
            TICKING.setInt(this, TICKING.getInt(this) + ticking);
        } catch (IllegalAccessException e) {
            throw new AssertionError(e);
        }
    }

    @SuppressWarnings("unchecked")
    @Override protected IntIdentityHashBiMap<IBlockState> statesOf(BlockStatePaletteHashMap palette) {
        return (IntIdentityHashBiMap<IBlockState>) read(STATES, palette);
    }
}
