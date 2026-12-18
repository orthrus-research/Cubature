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

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class TestWordAskBudget {

    @Test
    public void asksWithinTheBudgetAreAllAnswered() {
        WordAskBudget budget = new WordAskBudget();
        assertEquals(64, budget.allow(0, 64));
        assertEquals(64, budget.allow(1, 64));
    }

    @Test
    public void asksBeyondTheBudgetOfAWindowAreCutShort() {
        WordAskBudget budget = new WordAskBudget();
        assertEquals(WordAskBudget.PER_WINDOW - 6, budget.allow(100, WordAskBudget.PER_WINDOW - 6));
        assertEquals(6, budget.allow(101, 64));
        assertEquals(0, budget.allow(102, 64));
        assertEquals(0, budget.allow(100 + WordAskBudget.WINDOW_TICKS - 1, 1));
    }

    @Test
    public void aNewWindowBringsTheBudgetBack() {
        WordAskBudget budget = new WordAskBudget();
        budget.allow(100, WordAskBudget.PER_WINDOW);
        assertEquals(0, budget.allow(101, 1));
        assertEquals(64, budget.allow(100 + WordAskBudget.WINDOW_TICKS, 64));
    }

    @Test
    public void aClockThatWentBackStartsANewWindow() {
        WordAskBudget budget = new WordAskBudget();
        budget.allow(5000, WordAskBudget.PER_WINDOW);
        assertEquals(10, budget.allow(3, 10));
    }

    @Test
    public void nothingAskedTakesNothing() {
        WordAskBudget budget = new WordAskBudget();
        assertEquals(0, budget.allow(0, 0));
        assertEquals(WordAskBudget.PER_WINDOW, budget.allow(0, WordAskBudget.PER_WINDOW + 50));
    }
}
