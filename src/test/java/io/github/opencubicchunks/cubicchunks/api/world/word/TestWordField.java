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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class TestWordField {

    @Test
    public void aValueSetIsTheValueReadAtEveryPlaceAndWidth() {
        for (int bits = 1; bits <= 32; bits++) {
            for (int shift = 0; shift + bits <= 32; shift++) {
                WordField field = WordField.of(shift, bits);
                int[] values = {0, 1, field.max(), field.max() >>> 1, 0x5A5A5A5A & field.max()};
                for (int value : values) {
                    assertEquals(value, field.get(field.set(0, value)));
                    assertEquals(value, field.get(field.set(-1, value)));
                }
            }
        }
    }

    @Test
    public void settingAFieldLeavesEveryOtherBit() {
        WordField field = WordField.of(9, 14);
        int others = ~(BlockWords.mask(14) << 9);
        for (int word : new int[] {0, -1, 0x12345678, 0x80000001}) {
            int set = field.set(word, 10000);
            assertEquals(word & others, set & others);
            assertEquals(10000, field.get(set));
            assertEquals(word & others, field.clear(word));
        }
    }

    @Test
    public void fieldsLaidEndToEndDoNotDisturbEachOther() {
        WordField kind = WordField.low(14);
        WordField connections = kind.then(6);
        WordField paint = connections.then(12);
        assertEquals(14, connections.shift());
        assertEquals(20, paint.shift());
        assertEquals(32, paint.end());
        assertFalse(kind.overlaps(connections));
        assertFalse(connections.overlaps(paint));
        assertTrue(kind.overlaps(WordField.of(13, 2)));

        int word = paint.set(connections.set(kind.set(0, 10000), 63), 4095);
        assertEquals(10000, kind.get(word));
        assertEquals(63, connections.get(word));
        assertEquals(4095, paint.get(word));
        word = connections.set(word, 0);
        assertEquals(10000, kind.get(word));
        assertEquals(0, connections.get(word));
        assertEquals(4095, paint.get(word));
    }

    @Test
    public void theTopBitIsAnOrdinaryBit() {
        WordField top = WordField.of(31, 1);
        assertEquals(1, top.get(0x80000000));
        assertEquals(0x80000000, top.set(0, 1));
        WordField high = WordField.of(18, 14);
        assertEquals(16383, high.get(high.set(0, 16383)));
        assertEquals(16383, high.max());
        WordField whole = WordField.low(32);
        assertEquals(-1, whole.max());
        assertEquals(0xDEADBEEF, whole.get(whole.set(0, 0xDEADBEEF)));
        assertTrue(whole.fits(-1));
    }

    @Test
    public void aZeroWordReadsZeroInEveryField() {
        assertEquals(0, WordField.low(14).get(0));
        assertEquals(0, WordField.of(14, 18).get(0));
    }

    @Test
    public void aValueTooWideIsRefusedNotTrimmed() {
        WordField field = WordField.low(14);
        assertTrue(field.fits(16383));
        assertFalse(field.fits(16384));
        assertFalse(field.fits(-1));
        try {
            field.set(0, 16384);
            fail("a value of 15 bits was set in a field of 14");
        } catch (IllegalArgumentException expected) {
        }
    }

    @Test
    public void aFieldOutsideTheWordIsRefused() {
        int[][] bad = {{0, 0}, {0, 33}, {-1, 4}, {30, 3}, {32, 1}};
        for (int[] b : bad) {
            try {
                WordField.of(b[0], b[1]);
                fail(b[1] + " bits at bit " + b[0] + " made a field");
            } catch (IllegalArgumentException expected) {
            }
        }
        try {
            WordField.of(20, 12).then(1);
            fail("a field was made past bit 31");
        } catch (IllegalArgumentException expected) {
        }
    }

    @Test
    public void aFieldHoldingACountIsAsWideAsTheCountNeeds() {
        assertEquals(14, WordField.holding(0, 10000).bits());
        assertEquals(14, WordField.holding(0, 16383).bits());
        assertEquals(15, WordField.holding(0, 16384).bits());
        assertEquals(1, WordField.holding(5, 1).bits());
        assertEquals(5, WordField.holding(5, 1).shift());
    }

    @Test
    public void fieldsAreEqualByPlaceAndWidth() {
        assertEquals(WordField.of(3, 5), WordField.low(3).then(5));
        assertNotEquals(WordField.of(3, 5), WordField.of(3, 6));
        assertEquals(WordField.of(3, 5).hashCode(), WordField.low(3).then(5).hashCode());
    }
}
