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
 * A run of bits of a {@linkplain BlockWords block word}: the part of the word one use of it owns. A block that keeps
 * several things in its word gives each a field, and reads and writes them without touching the others.
 *
 * <p>A field's value is unsigned: it runs from 0 to {@link #max}. A field of all zero bits reads 0, so 0 must be the
 * safest value of every field, as it is of the word.
 */
public final class WordField {

    private final int shift;
    private final int bits;
    /** The field's bits, not yet shifted into place. */
    private final int mask;

    private WordField(int shift, int bits) {
        if (bits < 1 || bits > 32 || shift < 0 || shift + bits > 32) {
            throw new IllegalArgumentException("A word field of " + bits + " bits at bit " + shift + " does not fit 32 bits");
        }
        this.shift = shift;
        this.bits = bits;
        this.mask = BlockWords.mask(bits);
    }

    /** The field of {@code bits} bits whose lowest bit is bit {@code shift} of the word. */
    public static WordField of(int shift, int bits) {
        return new WordField(shift, bits);
    }

    /** The field of the word's lowest {@code bits} bits. */
    public static WordField low(int bits) {
        return new WordField(0, bits);
    }

    /** The field of {@code bits} bits that starts where this one ends. */
    public WordField then(int bits) {
        return new WordField(shift + this.bits, bits);
    }

    /** The field wide enough to hold every value from 0 to {@code max}, whose lowest bit is bit {@code shift}. */
    public static WordField holding(int shift, int max) {
        if (max < 1) {
            throw new IllegalArgumentException("A word field holds at least the values 0 and 1");
        }
        return new WordField(shift, 32 - Integer.numberOfLeadingZeros(max));
    }

    public int shift() {
        return shift;
    }

    public int bits() {
        return bits;
    }

    /** The bit after the field's highest: what a block that owns no bits above it gives as its word's width. */
    public int end() {
        return shift + bits;
    }

    /** The largest value the field holds, as an unsigned int: -1 for a field of 32 bits. */
    public int max() {
        return mask;
    }

    /** Whether the field holds the value. */
    public boolean fits(int value) {
        return (value & ~mask) == 0;
    }

    /** The field's value in a word. */
    public int get(int word) {
        return word >>> shift & mask;
    }

    /**
     * The word with the field set to a value and every other bit as it was.
     *
     * @throws IllegalArgumentException if the field does not hold the value
     */
    public int set(int word, int value) {
        if (!fits(value)) {
            throw new IllegalArgumentException("Value " + Integer.toUnsignedString(value) + " does not fit a word field of "
                    + bits + " bits");
        }
        return word & ~(mask << shift) | value << shift;
    }

    /** The word with the field zero and every other bit as it was. */
    public int clear(int word) {
        return word & ~(mask << shift);
    }

    /** Whether the two fields share a bit. */
    public boolean overlaps(WordField other) {
        return shift < other.end() && other.shift < end();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof WordField && ((WordField) other).shift == shift && ((WordField) other).bits == bits;
    }

    @Override
    public int hashCode() {
        return shift * 33 + bits;
    }

    @Override
    public String toString() {
        return "bits " + shift + " to " + (end() - 1);
    }
}
