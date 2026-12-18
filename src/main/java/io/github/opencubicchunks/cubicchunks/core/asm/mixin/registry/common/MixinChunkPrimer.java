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

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.world.chunk.ChunkPrimer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Lets a generator that fills a {@code ChunkPrimer} place a block whose id is above 4,095.
 *
 * <p>Why a mixin: the primer keeps each block's state number in a {@code char}, 16 bits, and a block id above 4,095
 * has a state number of 65,536 or more. The array is a private final field whose type cannot change, so the bits
 * above 16 go in a second array beside it, made when the first such state is set. A primer that never holds one
 * runs the game's own code with nothing added but a null check.
 */
@Mixin(ChunkPrimer.class)
public abstract class MixinChunkPrimer {

    @Shadow @Final private char[] data;
    @Shadow @Final private static IBlockState DEFAULT_STATE;

    /** Bits 16 and up of each position's state number; null until a state is set whose number needs them. */
    @Unique private byte[] cubature$high;

    @ModifyExpressionValue(method = "setBlockState",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/util/ObjectIntIdentityMap;get(Ljava/lang/Object;)I"))
    private int cubature$keepHighBits(int stateNumber, @Local(argsOnly = true, ordinal = 0) int x,
            @Local(argsOnly = true, ordinal = 1) int y, @Local(argsOnly = true, ordinal = 2) int z) {
        byte[] high = this.cubature$high;
        if (high == null) {
            if (stateNumber >>> 16 == 0) {
                return stateNumber;
            }
            high = this.cubature$high = new byte[this.data.length];
        }
        high[x << 12 | z << 8 | y] = (byte) (stateNumber >>> 16);
        return stateNumber;
    }

    @ModifyArg(method = "getBlockState",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/util/ObjectIntIdentityMap;getByValue(I)Ljava/lang/Object;"))
    private int cubature$withHighBits(int low, @Local(argsOnly = true, ordinal = 0) int x,
            @Local(argsOnly = true, ordinal = 1) int y, @Local(argsOnly = true, ordinal = 2) int z) {
        byte[] high = this.cubature$high;
        return high == null ? low : low | (high[x << 12 | z << 8 | y] & 0xFF) << 16;
    }

    /** The game's own search for the highest block of a column that is not air, over whole state numbers. */
    @Inject(method = "findGroundBlockIdx", at = @At("HEAD"), cancellable = true)
    private void cubature$findGroundWithHighBits(int x, int z, CallbackInfoReturnable<Integer> cir) {
        byte[] high = this.cubature$high;
        if (high == null) {
            return;
        }
        int base = (x << 12 | z << 8) + 256 - 1;
        for (int y = 255; y >= 0; --y) {
            IBlockState state = Block.BLOCK_STATE_IDS.getByValue(this.data[base + y] | (high[base + y] & 0xFF) << 16);
            if (state != null && state != DEFAULT_STATE) {
                cir.setReturnValue(y);
                return;
            }
        }
        cir.setReturnValue(0);
    }
}
