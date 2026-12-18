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
import net.minecraftforge.registries.GameData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * Raises the loader's block cap from id 4,095 to 65,535 and its item cap from id 31,999 to 65,534.
 *
 * <p>Why a mixin: both caps are private constants that {@code GameData.init} hands to the two registries as it makes
 * them, a registry's maximum is a final field with no setter, and {@code RegistryBuilder.setMaxID} serves only a
 * registry a mod creates. The loader offers no other way to register more blocks or items. {@code init} runs from
 * the class's static initialiser, so this applies only because the configuration is registered before the class
 * loads.
 */
@Mixin(value = GameData.class, remap = false)
public abstract class MixinGameData {

    @ModifyConstant(method = "init", constant = @Constant(intValue = IdCaps.LOADER_MAX_BLOCK_ID), allow = 1)
    private static int cubature$maxBlockId(int loaderCap) {
        return IdCaps.MAX_BLOCK_ID;
    }

    @ModifyConstant(method = "init", constant = @Constant(intValue = IdCaps.LOADER_MAX_ITEM_ID), allow = 1)
    private static int cubature$maxItemId(int loaderCap) {
        return IdCaps.MAX_ITEM_ID;
    }
}
