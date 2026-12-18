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
package io.github.opencubicchunks.cubicchunks.api.world.kind;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import io.github.opencubicchunks.cubicchunks.api.world.word.WordField;
import org.junit.Test;

import java.util.Arrays;

public class TestKinds {

    private static int made;

    /** A sealed set of the named kinds on a field of 4 bits at bit 3, so 15 slots. */
    private static Kinds set(String... names) {
        Kinds kinds = new Kinds("test:set" + made++, WordField.of(3, 4), 2, 1, new Kind("none"));
        for (String name : names) {
            kinds.add(new Kind(name));
        }
        kinds.seal();
        return kinds;
    }

    @Test
    public void aSealedSetRunsOnTheTableItShips() {
        Kinds kinds = set("a", "b", "c");
        assertEquals(Arrays.asList("a", "b", "c"), kinds.shipped().names());
        assertEquals(2, kinds.shipped().epoch());
        assertSame(kinds.shipped(), kinds.table());
        assertEquals(1, kinds.named("a").slot());
        assertEquals(3, kinds.named("c").slot());
        assertSame(kinds.named("b"), kinds.ofSlot(2));
        assertTrue(Kinds.all().contains(kinds));
    }

    @Test
    public void zeroAndEverySlotWithoutAKindAreTheNoKind() {
        Kinds kinds = set("a", "b");
        assertSame(kinds.none(), kinds.ofSlot(0));
        assertSame(kinds.none(), kinds.ofSlot(3));
        assertSame(kinds.none(), kinds.ofSlot(-1));
        assertSame(kinds.none(), kinds.ofSlot(Integer.MAX_VALUE));
        assertSame(kinds.none(), kinds.ofWord(0));
        assertTrue(kinds.none().isNone());
        assertEquals(KindTable.NONE, kinds.none().slot());
        assertFalse(kinds.named("a").isNone());
    }

    @Test
    public void aWordNamesAKindByItsFieldAlone() {
        Kinds kinds = set("a", "b", "c");
        Kind c = kinds.named("c");
        int word = kinds.with(0xFFFFFF87, c); // every bit outside the field set
        assertEquals(0xFFFFFF87 | 3 << 3, word);
        assertSame(c, kinds.ofWord(word));
        assertSame(c, kinds.ofWord(3 << 3));
        assertSame(kinds.none(), kinds.ofWord(0x7)); // bits below the field only
        assertEquals(0, kinds.with(3 << 3, kinds.none()));
    }

    @Test
    public void aWorldsTableRenumbersTheRunningKinds() throws KindTableException {
        Kinds kinds = set("a", "b", "c");
        // The world was made when the game had "old" and "b", in that order, and "old" has since gone.
        KindTable world = KindTable.open(KindTable.of(1, Arrays.asList("old", "b")), kinds.shipped(), 1, kinds.maxSlots());
        kinds.bind(world);
        assertEquals(Arrays.asList("old", "b", "a", "c"), kinds.table().names());
        assertEquals(2, kinds.named("b").slot());
        assertEquals(3, kinds.named("a").slot());
        assertEquals(4, kinds.named("c").slot());
        assertSame("a retired name's slot reads as the no-kind", kinds.none(), kinds.ofSlot(1));
        assertSame(kinds.named("b"), kinds.ofSlot(2));
        // The server stops: back to the shipped numbering.
        kinds.bind(kinds.shipped());
        assertEquals(1, kinds.named("a").slot());
        assertSame(kinds.named("a"), kinds.ofSlot(1));
    }

    @Test
    public void aKindTheTableLacksHasNoSlot() {
        Kinds kinds = set("a", "b");
        kinds.bind(KindTable.of(2, Arrays.asList("b")));
        assertEquals(KindTable.NONE, kinds.named("a").slot());
        assertTrue(kinds.named("a").isNone());
        assertEquals(1, kinds.named("b").slot());
    }

    @Test
    public void theCarrierHoldsWhatItsFieldAndAnItemBothTake() {
        Kind none = new Kind("none");
        assertEquals(15, new Kinds("test:m1", WordField.low(4), 1, 1, none).maxSlots());
        assertEquals(16383, new Kinds("test:m2", WordField.low(14), 1, 1, none).maxSlots());
        assertEquals(32766, new Kinds("test:m3", WordField.low(15), 1, 1, none).maxSlots());
        assertEquals(32766, new Kinds("test:m4", WordField.low(20), 1, 1, none).maxSlots());
        assertEquals(32766, new Kinds("test:m5", WordField.low(32), 1, 1, none).maxSlots());
    }

    @Test
    public void aSetTakesNoMoreKindsThanItsSlotsAndNoneTwice() {
        Kinds kinds = new Kinds("test:full", WordField.low(1), 1, 1, new Kind("none"));
        kinds.add(new Kind("a"));
        try {
            kinds.add(new Kind("b"));
            fail("a second kind was added to a set of one slot");
        } catch (IllegalStateException expected) {
        }
        Kinds twice = new Kinds("test:twice", WordField.low(4), 1, 1, new Kind("none"));
        twice.add(new Kind("a"));
        try {
            twice.add(new Kind("a"));
            fail("a name was added twice");
        } catch (IllegalArgumentException expected) {
        }
    }

    @Test
    public void aSealedSetIsClosed() {
        Kinds kinds = set("a");
        try {
            kinds.add(new Kind("b"));
            fail("a kind was added to a sealed set");
        } catch (IllegalStateException expected) {
        }
        try {
            kinds.seal();
            fail("a set was sealed twice");
        } catch (IllegalStateException expected) {
        }
        assertNull(kinds.named("b"));
    }

    @Test
    public void anOldestEpochAboveTheBuildsIsRefused() {
        try {
            new Kinds("test:epoch", WordField.low(4), 2, 3, new Kind("none"));
            fail("a set that opens no epoch was made");
        } catch (IllegalArgumentException expected) {
        }
    }
}
