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

import io.github.opencubicchunks.cubicchunks.api.farview.FarPatch;
import io.github.opencubicchunks.cubicchunks.api.farview.FarTiles;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.Test;

public class TestPacketFarView {

    @Test public void aPatchCrossesTheWireUnchanged() {
        int[] data = {FarTiles.cell(-1, 0), 2, -3, 1, 5 << 4 | 15, 4, 2, 1 << 4 | 7, 900_000 << 4 | 15,
                FarTiles.cell(64, 64), 1, 0, 1, 2 << 4 | 15};
        FarPatch sent = new FarPatch(-1, 7, -12, 40_000, 1L << 40, 2, data);
        ByteBuf buf = Unpooled.buffer();
        new PacketFarViewPatch(sent).toBytes(buf);
        PacketFarViewPatch read = new PacketFarViewPatch();
        read.fromBytes(buf);
        FarPatch got = read.patch();
        assertEquals(0, buf.readableBytes());
        assertEquals(-1, got.dimension());
        assertEquals(7, got.level());
        assertEquals(-12, got.tileX());
        assertEquals(40_000, got.tileZ());
        assertEquals(1L << 40, got.version());
        assertEquals(2, got.cells());
        assertArrayEquals(data, got.data());
    }

    @Test public void anIndexAnswerCrossesTheWireUnchanged() {
        PacketFarViewIndex sent = new PacketFarViewIndex(3, PacketFarViewIndex.ANSWER, -5, -6, 7, 8, 2,
                new int[] {-5, 7}, new int[] {8, -6}, new long[] {1, Long.MAX_VALUE});
        ByteBuf buf = Unpooled.buffer();
        sent.toBytes(buf);
        PacketFarViewIndex read = new PacketFarViewIndex();
        read.fromBytes(buf);
        assertEquals(0, buf.readableBytes());
        assertEquals(PacketFarViewIndex.ANSWER, read.kind());
        assertEquals(-5, read.minTileX());
        assertEquals(8, read.maxTileZ());
        assertEquals(2, read.count());
        assertEquals(7, read.tileX(1));
        assertEquals(-6, read.tileZ(1));
        assertEquals(Long.MAX_VALUE, read.version(1));
    }
}
