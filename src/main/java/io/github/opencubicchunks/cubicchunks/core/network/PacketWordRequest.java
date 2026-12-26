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

import io.github.opencubicchunks.cubicchunks.core.server.WordResend;
import io.github.opencubicchunks.cubicchunks.core.world.cube.WordAskQueue;
import io.netty.buffer.ByteBuf;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

import java.util.List;

import javax.annotation.ParametersAreNonnullByDefault;

/**
 * A client asks for the server's block and word at some positions, where it wrote a state without a word
 * ({@link io.github.opencubicchunks.cubicchunks.core.world.cube.WordAsks}). The server answers with a
 * {@link PacketCubeBlockChange} to that client alone, or not at all ({@link WordResend#answer}).
 *
 * <p>Three whole numbers a position, since a cubic world is taller than a packed position holds. A message that
 * claims more than {@link #MAX} positions, or more than it carries, is read as asking for none.
 */
@MethodsReturnNonnullByDefault
@ParametersAreNonnullByDefault
public class PacketWordRequest implements IMessage {

    public static final int MAX = WordAskQueue.MAX_PER_MESSAGE;
    private static final BlockPos[] NONE = new BlockPos[0];

    BlockPos[] positions = NONE;

    public PacketWordRequest() {
    }

    public PacketWordRequest(List<BlockPos> positions) {
        if (positions.size() > MAX) {
            throw new IllegalArgumentException(positions.size() + " positions in one ask, over " + MAX);
        }
        this.positions = positions.toArray(NONE);
    }

    @Override
    public void fromBytes(ByteBuf in) {
        this.positions = NONE;
        if (in.readableBytes() < 1) {
            return;
        }
        int count = in.readUnsignedByte();
        if (count > MAX || in.readableBytes() != count * 12) {
            in.skipBytes(in.readableBytes());
            return;
        }
        BlockPos[] read = new BlockPos[count];
        for (int i = 0; i < count; i++) {
            read[i] = new BlockPos(in.readInt(), in.readInt(), in.readInt());
        }
        this.positions = read;
    }

    @Override
    public void toBytes(ByteBuf out) {
        out.writeByte(this.positions.length);
        for (BlockPos pos : this.positions) {
            out.writeInt(pos.getX());
            out.writeInt(pos.getY());
            out.writeInt(pos.getZ());
        }
    }

    public static class Handler extends AbstractServerMessageHandler<PacketWordRequest> {

        @Override
        public void handleServerMessage(EntityPlayer player, PacketWordRequest message, MessageContext ctx) {
            if (player instanceof EntityPlayerMP) {
                WordResend.answer((EntityPlayerMP) player, message.positions);
            }
        }
    }
}
