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

import net.minecraft.block.Block;
import net.minecraft.block.BlockFalling;
import net.minecraft.block.SoundType;
import net.minecraft.block.material.Material;
import net.minecraft.block.properties.PropertyInteger;
import net.minecraft.block.state.BlockStateContainer;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.particle.ParticleManager;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import javax.annotation.Nullable;

/** The id filler's probe blocks. Each logs what reaches it, on the side it is reached on. */
final class LabIdsBlocks {
    private LabIdsBlocks() {
    }

    /**
     * A block of 16 states, one a metadata value. It logs a block event it receives (the server's, and the client's
     * when the event's packet names this block), and on the client the sound and the particles of its breaking,
     * which the client finds from the break event's number alone.
     */
    static final class Probe extends Block {
        static final PropertyInteger V = PropertyInteger.create("v", 0, 15);

        Probe() {
            super(Material.ROCK);
            setDefaultState(this.blockState.getBaseState().withProperty(V, 0));
        }

        @Override protected BlockStateContainer createBlockState() {
            return new BlockStateContainer(this, V);
        }

        @SuppressWarnings("deprecation")
        @Override public IBlockState getStateFromMeta(int meta) {
            return getDefaultState().withProperty(V, meta & 15);
        }

        @Override public int getMetaFromState(IBlockState state) {
            return state.getValue(V);
        }

        @SuppressWarnings("deprecation")
        @Override public boolean eventReceived(IBlockState state, World world, BlockPos pos, int id, int param) {
            LabIds.say("event block=" + LabIdsReport.desc(state) + " pos=" + LabIdsReport.at(pos) + " id=" + id + " param=" + param);
            return true;
        }

        @Override public SoundType getSoundType(IBlockState state, World world, BlockPos pos, @Nullable Entity entity) {
            if (world.isRemote) {
                LabIds.say("sound state=" + LabIdsReport.desc(state) + " pos=" + LabIdsReport.at(pos));
            }
            return super.getSoundType(state, world, pos, entity);
        }

        @SideOnly(Side.CLIENT)
        @Override public boolean addDestroyEffects(World world, BlockPos pos, ParticleManager manager) {
            LabIds.say("particles block=" + getRegistryName() + " pos=" + LabIdsReport.at(pos));
            return super.addDestroyEffects(world, pos, manager);
        }
    }

    /** A block that falls as sand does: its falling entity is spawned on the client from a state number. */
    static final class Falling extends BlockFalling {
        Falling() {
            super(Material.SAND);
        }
    }
}
