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
import net.minecraft.stats.StatList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * Sizes the statistics arrays for every block and item id the raised caps allow.
 *
 * <p>Why a mixin: the class's static initialiser makes one array of 4,096 for blocks mined and five of 32,000 for
 * items crafted, used, broken, picked up and dropped, and the game fills them by id for every registered block and
 * item as it starts. An id past an array's end stops the game there. The lengths are literals in the initialiser,
 * whose name is the same under every mapping, so the two handlers are not remapped.
 */
@Mixin(StatList.class)
public abstract class MixinStatList {

    @ModifyConstant(method = "<clinit>", constant = @Constant(intValue = 4096), require = 1, allow = 1, remap = false)
    private static int cubature$blockStats(int length) {
        return IdCaps.MAX_BLOCK_ID + 1;
    }

    @ModifyConstant(method = "<clinit>", constant = @Constant(intValue = 32000), require = 5, allow = 5, remap = false)
    private static int cubature$itemStats(int length) {
        return IdCaps.MAX_ITEM_ID + 1;
    }
}
