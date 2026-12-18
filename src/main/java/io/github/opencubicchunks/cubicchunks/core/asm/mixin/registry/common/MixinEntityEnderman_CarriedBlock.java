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
package io.github.opencubicchunks.cubicchunks.core.asm.mixin.registry.common;

import io.github.opencubicchunks.cubicchunks.core.registry.IdCaps;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.monster.EntityEnderman;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.annotation.Nullable;

/**
 * Saves the block an enderman carries by name when its id is above 4,095.
 *
 * <p>Why a mixin: the entity saves the carried block's id as a short, and reads a short back signed, so an id above
 * 32,767 would come back as no block. The game's own reader already takes the block's name when {@code carried} is
 * a string, which no cap limits, so only the writer changes, and only for a block the old cap could not hold.
 */
@Mixin(EntityEnderman.class)
public abstract class MixinEntityEnderman_CarriedBlock {

    @Shadow @Nullable public abstract IBlockState getHeldBlockState();

    @Inject(method = "writeEntityToNBT", at = @At("RETURN"))
    private void cubature$carriedByName(NBTTagCompound compound, CallbackInfo ci) {
        IBlockState held = getHeldBlockState();
        if (held == null || Block.getIdFromBlock(held.getBlock()) <= IdCaps.LOADER_MAX_BLOCK_ID) {
            return;
        }
        ResourceLocation name = held.getBlock().getRegistryName();
        if (name != null) {
            compound.setString("carried", name.toString());
        }
    }
}
