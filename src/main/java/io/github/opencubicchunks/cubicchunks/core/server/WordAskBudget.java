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
package io.github.opencubicchunks.cubicchunks.core.server;

/** How many positions one player may ask the server's word for: {@link #PER_WINDOW} in {@link #WINDOW_TICKS}. */
public final class WordAskBudget {

    public static final int PER_WINDOW = 256;
    public static final int WINDOW_TICKS = 20;

    private long windowStart = -WINDOW_TICKS;
    private int used;

    /** How many of {@code count} positions asked at a tick are answered; the others are left unanswered. */
    public int allow(long tick, int count) {
        if (tick - this.windowStart >= WINDOW_TICKS || tick < this.windowStart) {
            this.windowStart = tick;
            this.used = 0;
        }
        int allowed = Math.max(0, Math.min(count, PER_WINDOW - this.used));
        this.used += allowed;
        return allowed;
    }
}
