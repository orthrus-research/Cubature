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
package io.github.opencubicchunks.cubicchunks.core.asm.mixin.registry.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.opencubicchunks.cubicchunks.core.registry.IdCaps;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.RenderGlobal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Plays the break sound and particles of the block that was broken when its id is above 4,095.
 *
 * <p>Why a mixin: the break effect (world event 2001) carries a state id, and {@code RenderGlobal.playEvent} takes
 * the block from its low 12 bits and the metadata from the 8 bits above them, inside the method. A state id in the
 * wide form is read whole here instead; one in the game's own form goes through the game's own two calls.
 */
@Mixin(RenderGlobal.class)
public abstract class MixinRenderGlobal_BreakEvent {

    @WrapOperation(method = "playEvent",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/block/Block;getBlockById(I)Lnet/minecraft/block/Block;"))
    private Block cubature$brokenBlock(int lowTwelveBits, Operation<Block> original,
            @Local(argsOnly = true, ordinal = 1) int data) {
        return IdCaps.isWideStateId(data) ? Block.getStateById(data).getBlock() : original.call(lowTwelveBits);
    }

    @WrapOperation(method = "playEvent", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/block/Block;getStateFromMeta(I)Lnet/minecraft/block/state/IBlockState;"))
    private IBlockState cubature$brokenState(Block block, int meta, Operation<IBlockState> original,
            @Local(argsOnly = true, ordinal = 1) int data) {
        return IdCaps.isWideStateId(data) ? Block.getStateById(data) : original.call(block, meta);
    }
}
