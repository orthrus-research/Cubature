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

import io.netty.buffer.ByteBuf;

/** Variable-length integers for the far view's messages: seven bits a byte, signed values zigzagged. */
final class FarViewWire {

    private FarViewWire() {
    }

    static void writeVarLong(ByteBuf buf, long value) {
        while ((value & ~0x7FL) != 0) {
            buf.writeByte((int) (value & 0x7F) | 0x80);
            value >>>= 7;
        }
        buf.writeByte((int) value);
    }

    static long readVarLong(ByteBuf buf) {
        long value = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            byte b = buf.readByte();
            value |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return value;
            }
        }
        throw new IllegalArgumentException("A variable-length integer longer than ten bytes");
    }

    static void writeVarInt(ByteBuf buf, int value) {
        writeVarLong(buf, value & 0xFFFFFFFFL);
    }

    static int readVarInt(ByteBuf buf) {
        long value = readVarLong(buf);
        if ((value >>> 32) != 0) {
            throw new IllegalArgumentException("A variable-length integer past 32 bits");
        }
        return (int) value;
    }

    static void writeSigned(ByteBuf buf, int value) {
        writeVarInt(buf, (value << 1) ^ (value >> 31));
    }

    static int readSigned(ByteBuf buf) {
        int value = readVarInt(buf);
        return (value >>> 1) ^ -(value & 1);
    }

    /** A count read from the wire, refused past a limit or past what the buffer could hold. */
    static int readCount(ByteBuf buf, int limit) {
        int count = readVarInt(buf);
        if (count < 0 || count > limit || count > buf.readableBytes()) {
            throw new IllegalArgumentException("A far view count of " + count);
        }
        return count;
    }
}
