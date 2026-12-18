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
package io.github.opencubicchunks.cubicchunks.api.world.word;

/**
 * A block that owns a word ({@link BlockWords}). Optional: any block may hold a word, but one that implements this has
 * every word set at it trimmed to its bits and sanitized, so a stray value cannot reach it.
 *
 * <p>Code that does not know words moves and copies such a block with word zero, so zero must be the safest value:
 * the lowest grade, no material, the first variant. A block whose word must not be lost should not be pushable.
 */
public interface IWordBlock {

    /** How many low bits of the word this block uses, 1 to 32; the others read zero. */
    int wordBits();

    /** Clamps a word, already trimmed to {@link #wordBits}, to one this block knows, or to the safest. */
    default int sanitize(int word) {
        return word;
    }
}
