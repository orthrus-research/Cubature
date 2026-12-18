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
package io.github.opencubicchunks.cubicchunks.core.world.cube;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import io.github.opencubicchunks.cubicchunks.core.server.WordAskBudget;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class TestWordAskQueue {

    @Test
    public void aPositionNotedTwiceWaitsOnce() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        assertTrue(queue.note("a", 1));
        assertFalse(queue.note("a", 1));
        assertEquals(1, queue.waiting());
        assertEquals(Collections.singletonList("a"), queue.take(1, p -> true));
        assertEquals(0, queue.waiting());
    }

    @Test
    public void positionsLeaveInTheOrderNoted() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.note("b", 1);
        queue.note("a", 1);
        queue.note("c", 1);
        assertEquals(Arrays.asList("b", "a", "c"), queue.take(1, p -> true));
    }

    @Test
    public void aFullMessageLeavesAtOnceAndThenAFewPositionsATick() {
        WordAskQueue<Integer> queue = new WordAskQueue<>();
        for (int i = 0; i < WordAskQueue.MAX_PER_MESSAGE + WordAskQueue.PER_TICK * 2 + 5; i++) {
            queue.note(i, 1);
        }
        List<Integer> first = queue.take(1, p -> true);
        assertEquals(WordAskQueue.MAX_PER_MESSAGE, first.size());
        assertEquals(Integer.valueOf(0), first.get(0));
        assertEquals("the same tick has nothing more to give", 0, queue.take(1, p -> true).size());
        List<Integer> second = queue.take(2, p -> true);
        assertEquals(WordAskQueue.PER_TICK, second.size());
        assertEquals(Integer.valueOf(WordAskQueue.MAX_PER_MESSAGE), second.get(0));
        assertEquals(WordAskQueue.PER_TICK, queue.take(3, p -> true).size());
        assertEquals(5, queue.take(4, p -> true).size());
        assertEquals(0, queue.take(5, p -> true).size());
    }

    @Test
    public void theAllowanceGrowsBackToAFullMessageAndNoFurther() {
        WordAskQueue<Integer> queue = new WordAskQueue<>();
        for (int i = 0; i < WordAskQueue.MAX_PER_MESSAGE * 3; i++) {
            queue.note(i, 1);
        }
        assertEquals(WordAskQueue.MAX_PER_MESSAGE, queue.take(1, p -> true).size());
        assertEquals(WordAskQueue.PER_TICK * 3, queue.take(4, p -> true).size());
        assertEquals(WordAskQueue.MAX_PER_MESSAGE, queue.take(5000, p -> true).size());
        assertEquals(WordAskQueue.PER_TICK, queue.take(5001, p -> true).size());
    }

    /** The pace is under the server's limit: no twenty ticks in a row ask for more than a player is answered. */
    @Test
    public void noTwentyTicksAskForMoreThanTheServerAnswers() {
        WordAskQueue<Integer> queue = new WordAskQueue<>();
        for (int i = 0; i < WordAskQueue.MAX_WAITING; i++) {
            queue.note(i, 1);
        }
        List<Integer> perTick = new ArrayList<>();
        for (int tick = 1; queue.waiting() > 0; tick++) {
            List<Integer> taken = queue.take(tick, p -> true);
            assertTrue(taken.size() <= WordAskQueue.MAX_PER_MESSAGE);
            perTick.add(taken.size());
            for (Integer position : taken) {
                queue.settle(position); // answered at once, so that nothing is asked twice
            }
        }
        int most = 0;
        for (int from = 0; from < perTick.size(); from++) {
            int sum = 0;
            for (int i = from; i < Math.min(perTick.size(), from + WordAskBudget.WINDOW_TICKS); i++) {
                sum += perTick.get(i);
            }
            most = Math.max(most, sum);
        }
        assertEquals(WordAskQueue.MAX_PER_MESSAGE + (WordAskBudget.WINDOW_TICKS - 1) * WordAskQueue.PER_TICK, most);
        assertTrue(most <= WordAskBudget.PER_WINDOW);
    }

    /** A client and a server that tick together: the server's budget declines nothing, however many words are lost. */
    @Test
    public void aBurstIsAnsweredInFullByAServerThatTicksWithTheClient() {
        int[] result = burst(640, 1, 400);
        assertEquals("answered", 640, result[0]);
        assertEquals("declined by the server", 0, result[1]);
        assertEquals("given up", 0, result[2]);
        assertTrue("ticks until every word was back: " + result[3], result[3] <= 80);
        result = burst(WordAskQueue.MAX_WAITING, 1, 2000);
        assertEquals(WordAskQueue.MAX_WAITING, result[0]);
        assertEquals(0, result[1]);
    }

    /** A server at half the client's pace declines some asks; they are made again, and every word comes back. */
    @Test
    public void asksASlowServerDeclinesAreMadeAgainUntilAnswered() {
        int[] result = burst(640, 2, 1000);
        assertEquals("answered", 640, result[0]);
        assertTrue("the slow server declined some", result[1] > 0);
        assertEquals("given up", 0, result[2]);
        result = burst(WordAskQueue.MAX_WAITING, 2, 4000);
        assertEquals(WordAskQueue.MAX_WAITING, result[0]);
        assertEquals(0, result[2]);
    }

    /**
     * As many words lost as may wait, and a server at a third of the client's pace: the last positions in the wait
     * are declined at each of their four asks and given up. Noted again, a position is asked for again.
     */
    @Test
    public void aFullWaitAndAServerAtAThirdOfThePaceGiveSomePositionsUp() {
        int[] result = burst(WordAskQueue.MAX_WAITING, 3, 4000);
        assertEquals("given up", 224, result[2]);
        assertEquals("the others came back", WordAskQueue.MAX_WAITING - 224, result[0]);
        assertEquals("fewer lost words, and none is given up at that pace", 0, burst(2048, 3, 4000)[2]);
    }

    /**
     * Words lost at once, asked for from a server whose budget is the real one and whose tick is one in
     * {@code clientTicksAServerTick} of the client's: answered, declined by the budget, given up, and the client
     * tick at which nothing was left to do.
     */
    private static int[] burst(int lost, int clientTicksAServerTick, int ticks) {
        WordAskQueue<Integer> queue = new WordAskQueue<>();
        WordAskBudget budget = new WordAskBudget();
        Set<Integer> wordless = new HashSet<>();
        for (int i = 0; i < lost; i++) {
            wordless.add(i);
            queue.note(i, 1);
        }
        int answered = 0, declined = 0, doneAt = -1;
        for (int tick = 1; tick <= ticks; tick++) {
            List<Integer> asks = queue.take(tick, wordless::contains);
            // As the server does it: a message with no position opens no window.
            int allowed = asks.isEmpty() ? 0 : budget.allow(tick / clientTicksAServerTick, asks.size());
            declined += asks.size() - allowed;
            for (Integer position : asks.subList(0, allowed)) {
                wordless.remove(position);
                queue.settle(position);
                answered++;
            }
            if (doneAt < 0 && queue.waiting() == 0 && queue.asked() == 0) {
                doneAt = tick;
            }
        }
        return new int[] {answered, declined, queue.counts()[5], doneAt};
    }

    @Test
    public void aPositionThatWantsNoAnswerIsDroppedUnaskedAndTakesNoRoom() {
        WordAskQueue<Integer> queue = new WordAskQueue<>();
        for (int i = 0; i < WordAskQueue.MAX_PER_MESSAGE + 10; i++) {
            queue.note(i, 1);
        }
        List<Integer> taken = queue.take(1, p -> p % 2 == 0);
        assertEquals((WordAskQueue.MAX_PER_MESSAGE + 10) / 2, taken.size());
        assertEquals(0, queue.waiting());
        assertEquals(taken.size(), queue.asked());
    }

    @Test
    public void aPositionAskedIsNotAskedAgainWhileItsAnswerMayCome() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.note("a", 10);
        queue.take(10, p -> true);
        assertFalse(queue.note("a", 11));
        assertFalse(queue.note("a", 10 + WordAskQueue.REASK_TICKS - 1));
        assertEquals(0, queue.take(11, p -> true).size());
    }

    @Test
    public void anAnsweredPositionMayBeAskedAgainAtOnce() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.note("a", 10);
        queue.take(10, p -> true);
        queue.settle("a");
        assertTrue(queue.note("a", 11));
        assertEquals(Collections.singletonList("a"), queue.take(11, p -> true));
    }

    @Test
    public void anAskNeverAnsweredIsMadeAgainAndGivenUpAfterTheLast() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.note("a", 10);
        assertEquals(Collections.singletonList("a"), queue.take(10, p -> true));
        long tick = 10;
        for (int ask = 2; ask <= WordAskQueue.MAX_ASKS; ask++) {
            assertEquals("still asked", 0, queue.take(tick + WordAskQueue.REASK_TICKS - 1, p -> true).size());
            tick += WordAskQueue.REASK_TICKS;
            assertEquals("ask " + ask, Collections.singletonList("a"), queue.take(tick, p -> true));
        }
        assertEquals(0, queue.take(tick + WordAskQueue.REASK_TICKS, p -> true).size());
        assertEquals(0, queue.asked());
        assertEquals(0, queue.waiting());
        assertArrayEquals(new int[] {1, WordAskQueue.MAX_ASKS, 0, 0, WordAskQueue.MAX_ASKS - 1, 1}, queue.counts());
    }

    @Test
    public void anAskMadeAgainIsDroppedWhenThePositionWantsNoAnswerAnyMore() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.note("a", 10);
        queue.take(10, p -> true);
        assertEquals(0, queue.take(10 + WordAskQueue.REASK_TICKS, p -> false).size());
        assertEquals(0, queue.asked());
        assertEquals(0, queue.waiting());
        assertArrayEquals(new int[] {1, 1, 0, 0, 0, 0}, queue.counts());
    }

    @Test
    public void aPositionGivenUpIsAskedForAgainWhenItIsNotedAgain() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.note("a", 0);
        for (int ask = 0; ask <= WordAskQueue.MAX_ASKS; ask++) {
            queue.take((long) ask * WordAskQueue.REASK_TICKS, p -> true);
        }
        assertEquals(1, queue.counts()[5]);
        long later = (long) (WordAskQueue.MAX_ASKS + 1) * WordAskQueue.REASK_TICKS;
        assertTrue(queue.note("a", later));
        assertEquals(Collections.singletonList("a"), queue.take(later, p -> true));
    }

    @Test
    public void anAnswerToAnAskMadeAgainSettlesIt() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.note("a", 10);
        queue.take(10, p -> true);
        queue.take(10 + WordAskQueue.REASK_TICKS, p -> true);
        queue.settle("a");
        assertEquals(0, queue.take(10 + WordAskQueue.REASK_TICKS * 2, p -> true).size());
        assertArrayEquals(new int[] {1, 2, 1, 0, 1, 0}, queue.counts());
    }

    @Test
    public void anAnswerBeforeTheAskTakesThePositionOffTheWait() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.note("a", 1);
        queue.settle("a");
        assertEquals(0, queue.take(1, p -> true).size());
        assertArrayEquals(new int[] {1, 0, 0, 0, 0, 0}, queue.counts());
    }

    @Test
    public void aFullWaitDropsWhatIsNotedAndCountsIt() {
        WordAskQueue<Integer> queue = new WordAskQueue<>();
        for (int i = 0; i < WordAskQueue.MAX_WAITING; i++) {
            assertTrue(queue.note(i, 1));
        }
        assertFalse(queue.note(-1, 1));
        assertEquals(WordAskQueue.MAX_WAITING, queue.waiting());
        assertEquals(1, queue.counts()[3]);
    }

    @Test
    public void theCountsFollowWhatHappened() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.note("a", 1);
        queue.note("b", 1);
        queue.take(1, p -> true);
        queue.settle("a");
        queue.settle("never asked");
        assertArrayEquals(new int[] {2, 2, 1, 0, 0, 0}, queue.counts());
    }

    @Test
    public void aGuessIsAskedForThoughThePositionHoldsAWord() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        assertTrue(queue.noteGuess("a", 1, 9));
        assertTrue(queue.guessed("a"));
        queue.note("b", 1);
        // What its user's test says of a position with a word: only a guess still wants an answer.
        assertEquals(Collections.singletonList("a"), queue.take(1, queue::guessed));
        assertTrue("known until the server's word comes", queue.guessed("a"));
        queue.settle("a");
        assertFalse(queue.guessed("a"));
        assertEquals(0, queue.asked());
    }

    @Test
    public void aGuessMadeWhileAnAskIsOutWaitsForThatAnswer() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.note("a", 1);
        queue.take(1, p -> true);
        assertFalse("the answer on its way is of a later time than the guess", queue.noteGuess("a", 3, 9));
        assertTrue(queue.guessed("a"));
        assertEquals(0, queue.take(4, queue::guessed).size());
        queue.settle("a");
        assertFalse(queue.guessed("a"));
        assertTrue("a guess after the answer is asked for", queue.noteGuess("a", 5, 9));
        assertEquals(Collections.singletonList("a"), queue.take(5, queue::guessed));
    }

    @Test
    public void aGuessWhoseAskIsNeverAnsweredIsAskedAgainAndThenForgotten() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.note("a", 1);
        queue.take(1, p -> true);
        queue.noteGuess("a", 3, 9);
        long tick = 1;
        for (int ask = 2; ask <= WordAskQueue.MAX_ASKS; ask++) {
            tick += WordAskQueue.REASK_TICKS;
            assertEquals("ask " + ask, Collections.singletonList("a"), queue.take(tick, queue::guessed));
            assertTrue(queue.guessed("a"));
        }
        assertTrue("nothing has lapsed while the asks go on", queue.lapsed().isEmpty());
        assertEquals(0, queue.take(tick + WordAskQueue.REASK_TICKS, queue::guessed).size());
        assertFalse("given up, and no longer a guess", queue.guessed("a"));
        assertEquals(1, queue.counts()[5]);
        assertEquals("handed back with the word from before the guess", Collections.singletonMap("a", 9), queue.lapsed());
        assertTrue("and only once", queue.lapsed().isEmpty());
    }

    @Test
    public void aPositionGivenUpThatWasNoGuessIsNotHandedBack() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.note("a", 1);
        long tick = 1;
        for (int ask = 1; ask <= WordAskQueue.MAX_ASKS; ask++) {
            queue.take(tick, p -> true);
            tick += WordAskQueue.REASK_TICKS;
        }
        queue.take(tick, p -> true);
        assertEquals(1, queue.counts()[5]);
        assertTrue(queue.lapsed().isEmpty());
    }

    @Test
    public void aGuessTheServerAnswersDoesNotLapse() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.noteGuess("a", 1, 9);
        queue.take(1, queue::guessed);
        queue.settle("a");
        queue.take(1 + WordAskQueue.REASK_TICKS * (WordAskQueue.MAX_ASKS + 1), queue::guessed);
        assertTrue(queue.lapsed().isEmpty());
    }

    @Test
    public void ofSeveralGuessesAtAPositionTheFirstWordCounts() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.noteGuess("a", 1, 9);
        queue.take(1, queue::guessed);
        queue.noteGuess("a", 2, 25); // a second click, over the first guess
        long tick = 1;
        for (int ask = 2; ask <= WordAskQueue.MAX_ASKS + 1; ask++) {
            tick += WordAskQueue.REASK_TICKS;
            queue.take(tick, queue::guessed);
        }
        assertEquals(Collections.singletonMap("a", 9), queue.lapsed());
    }

    @Test
    public void aStateWrittenAtAGuessedPositionEndsTheGuess() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.noteGuess("a", 1, 9);
        queue.note("a", 1);
        assertFalse(queue.guessed("a"));
        assertEquals("it still waits, as any position without a word", 1, queue.waiting());
        queue.noteGuess("b", 1, 9);
        queue.forgetGuess("b");
        assertFalse(queue.guessed("b"));
        long tick = 1;
        for (int ask = 1; ask <= WordAskQueue.MAX_ASKS + 1; ask++) {
            queue.take(tick, p -> true);
            tick += WordAskQueue.REASK_TICKS;
        }
        assertTrue("neither is handed back", queue.lapsed().isEmpty());
    }

    @Test
    public void guessesWhoseWordsWereReplacedEndAndAreNotHandedBack() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.noteGuess("a1", 1, 9);
        queue.noteGuess("a2", 1, 9);
        queue.noteGuess("b1", 1, 7);
        queue.take(1, queue::guessed);
        queue.forgetGuesses(p -> p.startsWith("a"));
        assertFalse(queue.guessed("a1"));
        assertFalse(queue.guessed("a2"));
        assertTrue("a guess elsewhere stands", queue.guessed("b1"));
        long tick = 1;
        for (int ask = 2; ask <= WordAskQueue.MAX_ASKS + 1; ask++) {
            tick += WordAskQueue.REASK_TICKS;
            queue.take(tick, p -> true);
        }
        assertEquals("only the guess that stood is handed back", Collections.singletonMap("b1", 7), queue.lapsed());
    }

    @Test
    public void aLapsedGuessNotYetHandedBackEndsWhenItsWordIsReplaced() {
        WordAskQueue<Integer> queue = new WordAskQueue<>();
        for (int i = 0; i < WordAskQueue.MAX_WAITING; i++) {
            queue.note(i, 1);
        }
        assertFalse("no room: it lapses at once", queue.noteGuess(-1, 1, 9));
        queue.forgetGuesses(p -> p < 0);
        assertTrue(queue.lapsed().isEmpty());
    }

    @Test
    public void aGuessThatWantsNoAnswerAtItsTurnIsForgotten() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.noteGuess("a", 1, 9);
        assertEquals("another block stands there by now", 0, queue.take(1, p -> false).size());
        assertFalse(queue.guessed("a"));
        assertEquals(0, queue.waiting());
        assertTrue("there is no word to put back", queue.lapsed().isEmpty());
    }

    @Test
    public void aGuessThatFindsNoRoomLapsesAtOnce() {
        WordAskQueue<Integer> queue = new WordAskQueue<>();
        for (int i = 0; i < WordAskQueue.MAX_WAITING; i++) {
            queue.note(i, 1);
        }
        assertFalse(queue.noteGuess(-1, 1, 9));
        assertFalse(queue.guessed(-1));
        assertEquals("it lapses at once", Collections.singletonMap(-1, 9), queue.lapsed());
        assertFalse(queue.noteGuess(0, 1, 9));
        assertTrue("one that waits already is remembered", queue.guessed(0));
    }

    @Test
    public void clearingForgetsEverything() {
        WordAskQueue<String> queue = new WordAskQueue<>();
        queue.note("a", 1);
        queue.take(1, p -> true);
        queue.note("b", 1);
        queue.noteGuess("c", 1, 9);
        queue.clear();
        assertEquals(0, queue.waiting());
        assertEquals(0, queue.asked());
        assertFalse(queue.guessed("c"));
        assertTrue(queue.lapsed().isEmpty());
        assertTrue(queue.note("a", 2));
    }
}
