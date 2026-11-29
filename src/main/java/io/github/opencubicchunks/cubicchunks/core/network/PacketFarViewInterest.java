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
package io.github.opencubicchunks.cubicchunks.core.network;

import io.github.opencubicchunks.cubicchunks.core.world.farview.FarViewServer;
import io.netty.buffer.ByteBuf;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

import javax.annotation.ParametersAreNonnullByDefault;

/** Client to server: the square of blocks the client draws far terrain over, centered on a block, a radius a side. */
@MethodsReturnNonnullByDefault
@ParametersAreNonnullByDefault
public class PacketFarViewInterest implements IMessage {

    private int dimension;
    private int centerX;
    private int centerZ;
    private int radius;

    public PacketFarViewInterest() {
    }

    public PacketFarViewInterest(int dimension, int centerX, int centerZ, int radius) {
        this.dimension = dimension;
        this.centerX = centerX;
        this.centerZ = centerZ;
        this.radius = radius;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        dimension = buf.readInt();
        centerX = buf.readInt();
        centerZ = buf.readInt();
        radius = buf.readInt();
        if (radius < 0) {
            throw new IllegalArgumentException("A far view radius of " + radius);
        }
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeInt(dimension);
        buf.writeInt(centerX);
        buf.writeInt(centerZ);
        buf.writeInt(radius);
    }

    public static class Handler extends AbstractServerMessageHandler<PacketFarViewInterest> {

        @Override
        public void handleServerMessage(EntityPlayer player, PacketFarViewInterest message, MessageContext ctx) {
            if (player instanceof EntityPlayerMP) {
                FarViewServer.INSTANCE.interest((EntityPlayerMP) player, message.dimension, message.centerX,
                        message.centerZ, message.radius);
            }
        }
    }
}
