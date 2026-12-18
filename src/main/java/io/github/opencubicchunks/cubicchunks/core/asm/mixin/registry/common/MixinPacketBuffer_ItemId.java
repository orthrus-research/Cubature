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

import net.minecraft.network.PacketBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Reads a stack's item id from the wire as an unsigned short, so ids 32,768 to 65,534 arrive as themselves.
 *
 * <p>Why a mixin: every slot, equipment and click packet reads its stack here, and the method reads the id as a
 * signed short and takes any negative value for an empty stack. The writers need no change: they hand the id to
 * {@code writeShort(int)}, which already sends its low 16 bits, and send -1, 65,535 on the wire, for an empty
 * stack. So 65,535 still means empty here and every other value is an id, which is why the item cap is 65,534.
 * Only the id changes; the count and the damage are read as before.
 */
@Mixin(PacketBuffer.class)
public abstract class MixinPacketBuffer_ItemId {

    @ModifyVariable(method = "readItemStack", at = @At(value = "STORE", ordinal = 0), ordinal = 0)
    private int cubature$unsignedItemId(int signed) {
        int id = signed & 0xFFFF;
        return id == 0xFFFF ? -1 : id;
    }
}
