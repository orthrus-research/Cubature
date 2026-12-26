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

import io.github.opencubicchunks.cubicchunks.api.farview.FarPatch;
import io.github.opencubicchunks.cubicchunks.api.farview.FarTiles;
import io.github.opencubicchunks.cubicchunks.core.client.source.ClientFarView;
import io.netty.buffer.ByteBuf;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

import javax.annotation.ParametersAreNonnullByDefault;

/** One far tile's patch, server to client, in answer to a request (docs/CHANGE-BUS.md, milestone 3). */
@MethodsReturnNonnullByDefault
@ParametersAreNonnullByDefault
public class PacketFarViewPatch implements IMessage {

    /** At most every cell of a tile and its apron, each in at most 64 cube layers of 16 runs. */
    private static final int MAXIMUM_DATA = FarTiles.SIDE * FarTiles.SIDE * (2 + 64 * 18);

    private FarPatch patch;

    public PacketFarViewPatch() {
    }

    public PacketFarViewPatch(FarPatch patch) {
        this.patch = patch;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        int dimension = buf.readInt();
        int level = buf.readUnsignedByte();
        int tileX = buf.readInt();
        int tileZ = buf.readInt();
        long version = FarViewWire.readVarLong(buf);
        int cells = FarViewWire.readCount(buf, FarTiles.SIDE * FarTiles.SIDE);
        int length = FarViewWire.readCount(buf, MAXIMUM_DATA);
        int[] data = new int[length];
        // Cells, counts and runs are not negative; a span's cube Y is zigzagged.
        int at = 0;
        for (int c = 0; c < cells; c++) {
            data[at++] = FarViewWire.readVarInt(buf);
            int spans = data[at++] = FarViewWire.readVarInt(buf);
            for (int s = 0; s < spans; s++) {
                data[at++] = FarViewWire.readSigned(buf);
                int runs = data[at++] = FarViewWire.readVarInt(buf);
                if (runs < 1 || runs > 16) {
                    throw new IllegalArgumentException("A far view span of " + runs + " runs");
                }
                for (int r = 0; r < runs; r++) {
                    data[at++] = FarViewWire.readVarInt(buf);
                }
            }
        }
        if (at != length) {
            throw new IllegalArgumentException("Far view patch data of " + at + " against " + length);
        }
        patch = new FarPatch(dimension, level, tileX, tileZ, version, cells, data);
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeInt(patch.dimension());
        buf.writeByte(patch.level());
        buf.writeInt(patch.tileX());
        buf.writeInt(patch.tileZ());
        FarViewWire.writeVarLong(buf, patch.version());
        FarViewWire.writeVarInt(buf, patch.cells());
        int[] data = patch.data();
        FarViewWire.writeVarInt(buf, data.length);
        int at = 0;
        for (int c = 0; c < patch.cells(); c++) {
            FarViewWire.writeVarInt(buf, data[at++]);
            int spans = data[at++];
            FarViewWire.writeVarInt(buf, spans);
            for (int s = 0; s < spans; s++) {
                FarViewWire.writeSigned(buf, data[at++]);
                int runs = data[at++];
                FarViewWire.writeVarInt(buf, runs);
                for (int r = 0; r < runs; r++) {
                    FarViewWire.writeVarInt(buf, data[at++]);
                }
            }
        }
    }

    public FarPatch patch() {
        return patch;
    }

    public static class Handler extends AbstractClientMessageHandler<PacketFarViewPatch> {

        @Override
        public void handleClientMessage(World world, EntityPlayer player, PacketFarViewPatch message, MessageContext ctx) {
            ClientFarView.INSTANCE.patch(world, message.patch());
        }
    }
}
