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
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Gives the states of a block whose id is above 4,095 a state id of their own.
 *
 * <p>Why a mixin: {@code Block.getStateId} and {@code getStateById} are static methods that pack a block id into 12
 * bits beside 4 bits of metadata, and the game sends that number for break effects, particles, falling blocks and
 * entity data. A block id above 4,095 would lose its high bits there and come out as another block. A block at or
 * below 4,095 keeps the game's number bit for bit; one above takes the wide form {@link IdCaps} describes, which
 * no block at or below 4,095 can produce.
 */
@Mixin(Block.class)
public abstract class MixinBlock_StateIds {

    @Inject(method = "getStateId", at = @At("HEAD"), cancellable = true)
    private static void cubature$wideStateId(IBlockState state, CallbackInfoReturnable<Integer> cir) {
        Block block = state.getBlock();
        int id = Block.getIdFromBlock(block);
        if (id > IdCaps.LOADER_MAX_BLOCK_ID) {
            cir.setReturnValue(IdCaps.wideStateId(id, block.getMetaFromState(state)));
        }
    }

    @Inject(method = "getStateById", at = @At("HEAD"), cancellable = true)
    private static void cubature$wideStateById(int id, CallbackInfoReturnable<IBlockState> cir) {
        if (IdCaps.isWideStateId(id)) {
            cir.setReturnValue(Block.getBlockById(id >>> 4).getStateFromMeta(id & 15));
        }
    }
}
