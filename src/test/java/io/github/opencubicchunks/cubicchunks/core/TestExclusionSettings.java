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
package io.github.opencubicchunks.cubicchunks.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.google.common.collect.Range;
import com.google.common.collect.TreeRangeSet;
import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig.ForceCCMode;
import org.junit.After;
import org.junit.Test;

public class TestExclusionSettings {

    @After public void noServerRuns() {
        ExclusionSettings.release();
    }

    private static ExclusionSettings settings(ForceCCMode mode, boolean forced, String[] written, TreeRangeSet<Integer> ids) {
        return new ExclusionSettings(mode, forced, written, ids);
    }

    private static TreeRangeSet<Integer> ids(int... dimensions) {
        TreeRangeSet<Integer> ids = TreeRangeSet.create();
        for (int dimension : dimensions) {
            ids.add(Range.singleton(dimension));
        }
        return ids;
    }

    @Test
    public void aServerHoldsTheSettingsFromItsStartToItsStopAndTheNextHoldsItsOwn() {
        assertNull("no server runs", ExclusionSettings.held());
        ExclusionSettings first = settings(ForceCCMode.NEW_WORLD, false, new String[] {"78"}, ids(78));
        ExclusionSettings.hold(first);
        assertSame(first, ExclusionSettings.held());
        ExclusionSettings.release();
        assertNull("the server stopped", ExclusionSettings.held());
        ExclusionSettings second = settings(ForceCCMode.ALWAYS, true, new String[0], ids());
        ExclusionSettings.hold(second);
        assertSame("the next start holds what the configuration says then", second, ExclusionSettings.held());
    }

    @Test
    public void whatIsHeldDoesNotFollowWhatItWasTakenFrom() {
        String[] written = {"78", "5:7"};
        TreeRangeSet<Integer> ids = ids(78);
        ids.add(Range.closed(5, 7));
        ExclusionSettings held = settings(ForceCCMode.NEW_WORLD, false, written, ids);
        written[0] = "1";
        ids.clear();
        assertArrayEquals(new String[] {"78", "5:7"}, held.excludedDimensions());
        assertTrue(held.excludes(78) && held.excludes(5) && held.excludes(6) && held.excludes(7));
        assertFalse(held.excludes(1) || held.excludes(4) || held.excludes(8) || held.excludes(0));
        held.excludedDimensions()[0] = "0";
        assertArrayEquals("nor what it hands out", new String[] {"78", "5:7"}, held.excludedDimensions());
    }

    @Test
    public void aChangeToAnyOfTheThreeIsSeen() {
        ExclusionSettings held = settings(ForceCCMode.NEW_WORLD, false, new String[] {"78"}, ids(78));
        assertTrue(held.are(ForceCCMode.NEW_WORLD, false, new String[] {"78"}));
        assertFalse(held.are(ForceCCMode.NONE, false, new String[] {"78"}));
        assertFalse(held.are(ForceCCMode.NEW_WORLD, true, new String[] {"78"}));
        assertFalse(held.are(ForceCCMode.NEW_WORLD, false, new String[0]));
        assertFalse(held.are(ForceCCMode.NEW_WORLD, false, new String[] {"78", "79"}));
    }

    @Test
    public void theThreeAreNamedAsTheSetCommandNamesThemAndEachSaysItsValue() throws NoSuchFieldException {
        assertEquals(3, ExclusionSettings.NAMES.size());
        for (String name : ExclusionSettings.NAMES) {
            // each is an option of the configuration: the set command names its options by their fields
            CubicChunksConfig.class.getField(name);
        }
        ExclusionSettings held = settings(ForceCCMode.LOAD_NOT_EXCLUDED, true, new String[] {"-1", "78"}, ids(-1, 78));
        assertEquals("[-1, 78]", held.valueOf("excludedDimensions"));
        assertEquals("true", held.valueOf("forceDimensionExcludes"));
        assertEquals("LOAD_NOT_EXCLUDED", held.valueOf("forceLoadCubicChunks"));
        assertEquals("excludedDimensions=[-1, 78], forceDimensionExcludes=true, forceLoadCubicChunks=LOAD_NOT_EXCLUDED",
                held.toString());
    }
}
