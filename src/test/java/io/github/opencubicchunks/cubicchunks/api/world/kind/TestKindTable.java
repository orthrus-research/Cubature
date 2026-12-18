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
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class TestKindTable {

    private static KindTable table(int epoch, String... names) {
        return KindTable.of(epoch, Arrays.asList(names));
    }

    private static void refused(String what, KindTable saved, KindTable shipped, int oldest, int max) {
        try {
            KindTable.open(saved, shipped, oldest, max);
            fail(what + " was opened");
        } catch (KindTableException expected) {
        }
    }

    // ---- zero

    @Test
    public void zeroIsNeverAssigned() {
        KindTable t = table(1, "a", "b", "c");
        assertEquals(1, t.slot("a"));
        assertEquals(3, t.slot("c"));
        assertEquals(3, t.size());
        assertNull(t.name(KindTable.NONE));
        assertNull(t.name(-1));
        assertNull(t.name(4));
        assertEquals(KindTable.NONE, t.slot("missing"));
        for (String name : t.names()) {
            assertNotEquals(KindTable.NONE, t.slot(name));
        }
        assertEquals(0, table(1).size());
        assertNull(table(1).name(0));
        assertEquals(1, table(1).grown(Collections.singletonList("first")).slot("first"));
    }

    // ---- grow only

    @Test
    public void growingKeepsEverySlotAndAddsAfterTheLast() {
        KindTable saved = table(1, "a", "b", "c");
        KindTable grown = saved.grown(Arrays.asList("d", "b", "e", "a"));
        assertEquals(Arrays.asList("a", "b", "c", "d", "e"), grown.names());
        for (String name : saved.names()) {
            assertEquals(saved.slot(name), grown.slot(name));
        }
        assertEquals(1, saved.epoch());
        assertEquals(1, grown.epoch());
        assertEquals(3, saved.size()); // the table grown from is not changed
    }

    @Test
    public void growingByNothingNewGivesTheSameTable() {
        KindTable saved = table(1, "a", "b", "c");
        assertSame(saved, saved.grown(Arrays.asList("c", "a")));
        assertSame(saved, saved.grown(Collections.emptyList()));
    }

    @Test
    public void aNameTheGameDroppedKeepsItsSlotAndNoOtherNameGetsIt() {
        KindTable saved = table(1, "a", "retired", "c");
        // The running game no longer has "retired" and has a new "d".
        KindTable grown = saved.grown(Arrays.asList("a", "c", "d"));
        assertEquals(2, grown.slot("retired"));
        assertEquals("retired", grown.name(2));
        assertEquals(4, grown.slot("d"));
        // And again, a version later, with "c" gone as well: still no slot is given twice.
        KindTable later = grown.grown(Arrays.asList("a", "d", "e"));
        assertEquals(Arrays.asList("a", "retired", "c", "d", "e"), later.names());
    }

    @Test
    public void aNameGivenTwiceIsAddedOnce() {
        assertEquals(Arrays.asList("a", "b"), table(1, "a").grown(Arrays.asList("b", "b")).names());
        try {
            table(1, "a", "a");
            fail("a table held a name twice");
        } catch (IllegalArgumentException expected) {
        }
    }

    // ---- prefix

    @Test
    public void aTableIsAPrefixOfWhatItGrowsInto() {
        KindTable saved = table(2, "a", "b");
        KindTable grown = saved.grown(Arrays.asList("c", "d"));
        assertTrue(saved.isPrefixOf(grown));
        assertTrue(saved.isPrefixOf(saved));
        assertFalse(grown.isPrefixOf(saved));
        assertTrue(table(2).isPrefixOf(saved));
    }

    @Test
    public void aReorderedRenumberedOrOtherEpochTableIsNoPrefix() {
        KindTable saved = table(2, "a", "b");
        assertFalse(saved.isPrefixOf(table(2, "b", "a", "c")));
        assertFalse(saved.isPrefixOf(table(2, "a", "x", "b")));
        assertFalse(saved.isPrefixOf(table(3, "a", "b", "c")));
        assertFalse(saved.isPrefixOf(table(2, "a")));
    }

    // ---- opening a world: the shipped table, growth, the epoch

    @Test
    public void aNewWorldStartsFromTheShippedTable() throws KindTableException {
        KindTable shipped = table(3, "a", "b");
        assertSame(shipped, KindTable.open(null, shipped, 1, 100));
    }

    @Test
    public void aWorldKeepsItsOwnNumberingAndEpochAndGainsTheNewNames() throws KindTableException {
        KindTable saved = table(1, "old", "a", "b");
        // A later release shipped a compacted table under a new epoch: "old" is gone and the order changed.
        KindTable shipped = table(2, "b", "a", "new");
        KindTable opened = KindTable.open(saved, shipped, 1, 100);
        assertEquals(1, opened.epoch());
        assertEquals(Arrays.asList("old", "a", "b", "new"), opened.names());
        assertTrue(saved.isPrefixOf(opened));
        // A new world of the same release is numbered by the compacted table.
        assertEquals(1, KindTable.open(null, shipped, 1, 100).slot("b"));
        assertEquals(3, opened.slot("b"));
    }

    @Test
    public void aWorldOfAnEpochNoLongerSupportedIsRefused() {
        refused("a world of epoch 1 under a build that opens 2 to 3", table(1, "a"), table(3, "a"), 2, 100);
    }

    @Test
    public void aWorldOfANewerEpochIsRefused() {
        refused("a world of epoch 4 under a build of epoch 3", table(4, "a"), table(3, "a"), 1, 100);
    }

    @Test
    public void everySupportedEpochOpens() throws KindTableException {
        KindTable shipped = table(3, "a");
        for (int epoch = 2; epoch <= 3; epoch++) {
            assertEquals(epoch, KindTable.open(table(epoch, "a"), shipped, 2, 100).epoch());
        }
    }

    @Test
    public void aTableThatWouldOutgrowTheCarrierIsRefusedNotWrapped() throws KindTableException {
        KindTable shipped = table(1, "a", "b", "c");
        assertEquals(3, KindTable.open(null, shipped, 1, 3).size());
        refused("a new world of 3 kinds on a carrier of 2 slots", null, shipped, 1, 2);
        // Retired names still hold their slots, so a world can be full though the game runs fewer kinds.
        refused("a world of 2 retired and 2 running kinds on a carrier of 3 slots",
                table(1, "gone1", "gone2"), table(1, "a", "b"), 1, 3);
    }

    @Test
    public void anEpochBelowOneIsNoEpoch() {
        try {
            table(0, "a");
            fail("a table of epoch 0 was made");
        } catch (IllegalArgumentException expected) {
        }
    }

    // ---- the two copies

    @Test
    public void ofTwoCopiesTheLongerThatContinuesTheOtherIsTheTable() throws KindTableException {
        KindTable shorter = table(1, "a", "b");
        KindTable longer = table(1, "a", "b", "c");
        assertSame(longer, KindTable.reconcile(longer, shorter));
        assertSame(longer, KindTable.reconcile(shorter, longer));
        assertSame(shorter, KindTable.reconcile(shorter, table(1, "a", "b")));
        assertSame(shorter, KindTable.reconcile(shorter, null));
        assertSame(shorter, KindTable.reconcile(null, shorter));
        assertNull(KindTable.reconcile(null, null));
    }

    @Test
    public void copiesThatDisagreeAreRefused() {
        KindTable[][] pairs = {
                {table(1, "a", "b"), table(1, "b", "a")},
                {table(1, "a", "b"), table(1, "a", "c", "b")},
                {table(1, "a", "b"), table(2, "a", "b")},
        };
        for (KindTable[] pair : pairs) {
            try {
                KindTable.reconcile(pair[0], pair[1]);
                fail(pair[0].names() + " and " + pair[1].names() + " were reconciled");
            } catch (KindTableException expected) {
            }
        }
    }

    // ---- text

    @Test
    public void aTableReadsBackAsItWasWritten() throws KindTableException {
        List<String> names = new ArrayList<>();
        for (int i = 1; i <= 10000; i++) {
            names.add("cubiclab:kind_" + i);
        }
        KindTable big = KindTable.of(7, names);
        KindTable read = KindTable.read(big.write());
        assertEquals(big, read);
        assertEquals(7, read.epoch());
        assertEquals(10000, read.slot("cubiclab:kind_10000"));
        assertEquals(big.digest(), read.digest());
        assertEquals(table(1), KindTable.read(table(1).write()));
    }

    @Test
    public void aTableCutShortOrChangedByHandIsRefused() {
        String text = table(1, "a", "b", "c").write();
        String[] damaged = {
                text.substring(0, text.length() - 1),                    // the last newline lost
                text.substring(0, text.lastIndexOf("sha256 ")),          // the checksum line lost
                text.substring(0, text.indexOf("b\n")),                  // cut in the names
                text.replace("\nb\n", "\nx\n"),                          // a name changed
                text.replace("epoch 1", "epoch 2"),                      // the epoch changed
                text.replace("\nb\n", "\n"),                             // a name removed
                "",
        };
        for (String d : damaged) {
            try {
                KindTable.read(d);
                fail("a damaged table was read: " + d.replace('\n', '|'));
            } catch (KindTableException expected) {
            }
        }
    }

    @Test
    public void aNameMustBePrintableWithNoSpace() {
        assertNull(KindTable.nameProblem("gtceur:copper/ingot.small_1"));
        for (String bad : new String[] {"", "a b", "a\nb", "a\tb", "é", null}) {
            assertTrue(String.valueOf(bad), KindTable.nameProblem(bad) != null);
        }
        StringBuilder longName = new StringBuilder();
        for (int i = 0; i < 256; i++) {
            longName.append('a');
        }
        assertTrue(KindTable.nameProblem(longName.toString()) != null);
        assertNull(KindTable.nameProblem(longName.substring(1)));
    }

    @Test
    public void theDigestTellsTablesApart() {
        assertEquals(table(1, "a", "b").digest(), table(1, "a", "b").digest());
        assertNotEquals(table(1, "a", "b").digest(), table(1, "b", "a").digest());
        assertNotEquals(table(1, "a", "b").digest(), table(2, "a", "b").digest());
        assertNotEquals(table(1, "a", "b").digest(), table(1, "a", "b", "c").digest());
        assertNotEquals(table(1, "ab").digest(), table(1, "a", "b").digest());
    }
}
