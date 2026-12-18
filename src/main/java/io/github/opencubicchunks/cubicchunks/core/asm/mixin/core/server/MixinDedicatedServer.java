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
package io.github.opencubicchunks.cubicchunks.core.asm.mixin.core.server;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.opencubicchunks.cubicchunks.core.CubicChunks;
import io.github.opencubicchunks.cubicchunks.core.server.ServerRefusal;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.server.dedicated.DedicatedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import javax.annotation.ParametersAreNonnullByDefault;

/**
 * {@code DedicatedServer}: its height limits, and the code its process exits with.
 */
@MethodsReturnNonnullByDefault
@ParametersAreNonnullByDefault
@Mixin(DedicatedServer.class)
public class MixinDedicatedServer {

    /**
     * Replace the default build height (256).
     */
    @ModifyExpressionValue(method = "init", at = @At(value = "CONSTANT", args = "intValue=256"), require = 2)
    private int getDefaultBuildHeight(int oldValue) {
        return CubicChunks.MAX_SUPPORTED_BLOCK_Y + 1;
    }

    /**
     * The game exits with 0 here whatever stopped the server. A server Cubature stopped exits with
     * {@link ServerRefusal#EXIT_CODE} instead, and every other stop with what the game gives.
     */
    @ModifyArg(method = "systemExitNow", at = @At(value = "INVOKE", target = "Ljava/lang/System;exit(I)V", remap = false),
            require = 1)
    private int exitCode(int given) {
        return ServerRefusal.exitCode(given);
    }
}
