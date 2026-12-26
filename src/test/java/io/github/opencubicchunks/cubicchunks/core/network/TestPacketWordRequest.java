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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.util.math.BlockPos;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class TestPacketWordRequest {

    private static PacketWordRequest read(ByteBuf buffer) {
        PacketWordRequest read = new PacketWordRequest();
        read.fromBytes(buffer);
        return read;
    }

    @Test
    public void positionsComeBackAsSentAtAnyHeight() {
        BlockPos[] positions = {new BlockPos(224, 200, 65), new BlockPos(-30000000, -1073741824, 29999999),
                new BlockPos(0, 1073741823, 0)};
        ByteBuf buffer = Unpooled.buffer();
        new PacketWordRequest(Arrays.asList(positions)).toBytes(buffer);
        assertEquals(1 + 3 * 12, buffer.readableBytes());
        assertArrayEquals(positions, read(buffer).positions);
        assertEquals(0, buffer.readableBytes());
    }

    @Test
    public void aFullMessageComesBackWhole() {
        List<BlockPos> positions = new ArrayList<>();
        for (int i = 0; i < PacketWordRequest.MAX; i++) {
            positions.add(new BlockPos(i, -i, i * 3));
        }
        ByteBuf buffer = Unpooled.buffer();
        new PacketWordRequest(positions).toBytes(buffer);
        assertArrayEquals(positions.toArray(), read(buffer).positions);
    }

    @Test(expected = IllegalArgumentException.class)
    public void moreThanAMessageHoldsIsNotSent() {
        List<BlockPos> positions = new ArrayList<>();
        for (int i = 0; i <= PacketWordRequest.MAX; i++) {
            positions.add(new BlockPos(i, 0, 0));
        }
        new PacketWordRequest(positions);
    }

    @Test
    public void aCountOverTheLimitAsksForNothing() {
        ByteBuf buffer = Unpooled.buffer();
        buffer.writeByte(PacketWordRequest.MAX + 1);
        for (int i = 0; i < (PacketWordRequest.MAX + 1) * 3; i++) {
            buffer.writeInt(i);
        }
        assertEquals(0, read(buffer).positions.length);
        assertEquals(0, buffer.readableBytes());
    }

    @Test
    public void aCountThatDoesNotMatchWhatIsCarriedAsksForNothing() {
        ByteBuf more = Unpooled.buffer();
        more.writeByte(3);
        more.writeInt(1).writeInt(2).writeInt(3);
        assertEquals(0, read(more).positions.length);
        ByteBuf less = Unpooled.buffer();
        less.writeByte(1);
        less.writeInt(1).writeInt(2).writeInt(3).writeInt(4);
        assertEquals(0, read(less).positions.length);
        assertEquals(0, read(Unpooled.buffer()).positions.length);
    }
}
