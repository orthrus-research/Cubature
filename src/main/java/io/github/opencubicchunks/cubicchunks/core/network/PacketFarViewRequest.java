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

import io.github.opencubicchunks.cubicchunks.api.farview.FarTiles;
import io.github.opencubicchunks.cubicchunks.core.world.farview.FarViewServer;
import io.netty.buffer.ByteBuf;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

import javax.annotation.ParametersAreNonnullByDefault;

/** Client to server: far tiles whose patches the client asks for, at most {@link #MAXIMUM} a message. */
@MethodsReturnNonnullByDefault
@ParametersAreNonnullByDefault
public class PacketFarViewRequest implements IMessage {

    public static final int MAXIMUM = 64;

    private int dimension;
    private int count;
    private int[] level = new int[0];
    private int[] tileX = new int[0];
    private int[] tileZ = new int[0];

    public PacketFarViewRequest() {
    }

    public PacketFarViewRequest(int dimension, int count, int[] level, int[] tileX, int[] tileZ) {
        this.dimension = dimension;
        this.count = count;
        this.level = level;
        this.tileX = tileX;
        this.tileZ = tileZ;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        dimension = buf.readInt();
        count = FarViewWire.readCount(buf, MAXIMUM);
        level = new int[count];
        tileX = new int[count];
        tileZ = new int[count];
        for (int i = 0; i < count; i++) {
            level[i] = buf.readUnsignedByte();
            if (level[i] >= FarTiles.LEVELS) {
                throw new IllegalArgumentException("Far view level " + level[i]);
            }
            tileX[i] = FarViewWire.readSigned(buf);
            tileZ[i] = FarViewWire.readSigned(buf);
        }
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeInt(dimension);
        FarViewWire.writeVarInt(buf, count);
        for (int i = 0; i < count; i++) {
            buf.writeByte(level[i]);
            FarViewWire.writeSigned(buf, tileX[i]);
            FarViewWire.writeSigned(buf, tileZ[i]);
        }
    }

    public static class Handler extends AbstractServerMessageHandler<PacketFarViewRequest> {

        @Override
        public void handleServerMessage(EntityPlayer player, PacketFarViewRequest message, MessageContext ctx) {
            if (player instanceof EntityPlayerMP) {
                FarViewServer.INSTANCE.request((EntityPlayerMP) player, message.dimension, message.count,
                        message.level, message.tileX, message.tileZ);
            }
        }
    }
}
