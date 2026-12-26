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

import io.github.opencubicchunks.cubicchunks.core.client.source.ClientFarView;
import io.netty.buffer.ByteBuf;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.World;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

import javax.annotation.ParametersAreNonnullByDefault;

/**
 * The far view's index, server to client (docs/CHANGE-BUS.md, milestone 3). {@link #OFFER}, at join: the server
 * answers far-view requests in this dimension. {@link #ANSWER}: the edit version of every edited level-0 tile in a
 * square of tiles the client stated; a tile of the square that is not listed has none. {@link #NOTICE}: tiles whose
 * versions moved in the last second.
 */
@MethodsReturnNonnullByDefault
@ParametersAreNonnullByDefault
public class PacketFarViewIndex implements IMessage {

    public static final int OFFER = 0, ANSWER = 1, NOTICE = 2;
    private static final int MAXIMUM_TILES = 1 << 20;

    private int dimension;
    private int kind;
    private int minTileX, minTileZ, maxTileX, maxTileZ;
    private int count;
    private int[] tileX = new int[0];
    private int[] tileZ = new int[0];
    private long[] version = new long[0];

    public PacketFarViewIndex() {
    }

    public PacketFarViewIndex(int dimension, int kind, int minTileX, int minTileZ, int maxTileX, int maxTileZ,
            int count, int[] tileX, int[] tileZ, long[] version) {
        this.dimension = dimension;
        this.kind = kind;
        this.minTileX = minTileX;
        this.minTileZ = minTileZ;
        this.maxTileX = maxTileX;
        this.maxTileZ = maxTileZ;
        this.count = count;
        this.tileX = tileX;
        this.tileZ = tileZ;
        this.version = version;
    }

    public static PacketFarViewIndex offer(int dimension) {
        return new PacketFarViewIndex(dimension, OFFER, 0, 0, 0, 0, 0, new int[0], new int[0], new long[0]);
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        dimension = buf.readInt();
        kind = buf.readUnsignedByte();
        if (kind > NOTICE) {
            throw new IllegalArgumentException("Far view index kind " + kind);
        }
        if (kind == ANSWER) {
            minTileX = buf.readInt();
            minTileZ = buf.readInt();
            maxTileX = buf.readInt();
            maxTileZ = buf.readInt();
        }
        count = FarViewWire.readCount(buf, MAXIMUM_TILES);
        tileX = new int[count];
        tileZ = new int[count];
        version = new long[count];
        for (int i = 0; i < count; i++) {
            tileX[i] = FarViewWire.readSigned(buf);
            tileZ[i] = FarViewWire.readSigned(buf);
            version[i] = FarViewWire.readVarLong(buf);
        }
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeInt(dimension);
        buf.writeByte(kind);
        if (kind == ANSWER) {
            buf.writeInt(minTileX);
            buf.writeInt(minTileZ);
            buf.writeInt(maxTileX);
            buf.writeInt(maxTileZ);
        }
        FarViewWire.writeVarInt(buf, count);
        for (int i = 0; i < count; i++) {
            FarViewWire.writeSigned(buf, tileX[i]);
            FarViewWire.writeSigned(buf, tileZ[i]);
            FarViewWire.writeVarLong(buf, version[i]);
        }
    }

    public int dimension() { return dimension; }
    public int kind() { return kind; }
    public int minTileX() { return minTileX; }
    public int minTileZ() { return minTileZ; }
    public int maxTileX() { return maxTileX; }
    public int maxTileZ() { return maxTileZ; }
    public int count() { return count; }
    public int tileX(int i) { return tileX[i]; }
    public int tileZ(int i) { return tileZ[i]; }
    public long version(int i) { return version[i]; }

    public static class Handler extends AbstractClientMessageHandler<PacketFarViewIndex> {

        @Override
        public void handleClientMessage(World world, EntityPlayer player, PacketFarViewIndex message, MessageContext ctx) {
            ClientFarView.INSTANCE.index(world, message);
        }
    }
}
