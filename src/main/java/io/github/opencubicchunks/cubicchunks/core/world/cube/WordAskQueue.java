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

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * The positions a client is to ask the server's word for, and the ones it has asked and not heard of: no position
 * waits twice, none is asked again while its answer may still come, and the asks leave at a pace the server answers
 * in full. It knows nothing of the game; a position is whatever its user gives it.
 *
 * <p>The pace: a message holds at most {@link #MAX_PER_MESSAGE} positions, one message leaves in a tick, and after a
 * full message only {@link #PER_TICK} positions a tick may follow until the allowance has grown back. So no twenty
 * ticks ask for more than {@code MAX_PER_MESSAGE + 19 * PER_TICK} positions, which is under what a server answers
 * one player in twenty of its ticks. A few lost words are asked for at once; a great many take their time.
 *
 * <p>An ask the server declines is never answered. The server's ticks may run slower than the client's, so the pace
 * alone does not keep every ask within the server's limit: an ask that has stood {@link #REASK_TICKS} unanswered is
 * made again, up to {@link #MAX_ASKS} times for a position, and then given up, since a server that will not answer
 * for a position (it does not show it to this player, or holds another block there) never will. A position given up
 * is asked for again when it is noted again.
 *
 * <p>A position may also be noted as a guess: its user wrote a word there that the server may not hold. Whether such
 * a position still wants an answer cannot be read off the position, so the queue remembers it, with the word it held
 * before the guess, until the server's word arrives, a state is written there, its user says that what it guessed
 * has been replaced ({@link #forgetGuesses}), the user says at its turn that it wants no answer, or the guess lapses. A guess lapses when its ask is given up or it finds no room to wait: no word
 * of the server will come for it, and {@link #lapsed} hands it back so that its user can undo the guess.
 */
public final class WordAskQueue<P> {

    /** The most positions one message asks for, and so the most asked in one tick. */
    public static final int MAX_PER_MESSAGE = 64;
    /** The positions a tick adds to what may be asked, up to a full message. */
    public static final int PER_TICK = 8;
    /** The most positions that wait; a position noted beyond it is dropped. */
    public static final int MAX_WAITING = 4096;
    /** How long an ask stands unanswered before it is made again. */
    public static final int REASK_TICKS = 40;
    /** How often a position is asked for before it is given up. */
    public static final int MAX_ASKS = 4;

    /** The positions that wait, oldest first, each with the asks already made for it. */
    private final LinkedHashMap<P, Integer> waiting = new LinkedHashMap<>();
    /** The positions asked and not answered: the tick of the ask, and the asks made so far. */
    private final Map<P, long[]> asked = new HashMap<>();
    /** The positions noted as guesses and not yet resolved, each with the word it held before the guess. */
    private final Map<P, Integer> guessed = new HashMap<>();
    /** The guesses that lapsed since {@link #lapsed} was last called, each with the word before the guess. */
    private Map<P, Integer> lapsed = new LinkedHashMap<>();
    private int allowance = MAX_PER_MESSAGE;
    private long allowedAt;
    private boolean started;
    private int noted;
    private int sent;
    private int settled;
    private int dropped;
    private int again;
    private int givenUp;

    /**
     * A position's word may be lost: a state was written there with no word. A guess at the position ends with it,
     * since the word it guessed is gone.
     *
     * @return whether it waits now; false when it waits already, was asked a moment ago, or there is no room
     */
    public boolean note(P position, long tick) {
        this.guessed.remove(position);
        return enqueue(position, tick);
    }

    private boolean enqueue(P position, long tick) {
        long[] at = this.asked.get(position);
        if (at != null && tick >= at[0] && tick - at[0] < REASK_TICKS) {
            return false; // its answer is on the way, and is of a time after what was noted here
        }
        if (this.waiting.containsKey(position)) {
            return false;
        }
        if (this.waiting.size() >= MAX_WAITING) {
            this.dropped++;
            return false;
        }
        this.asked.remove(position);
        this.waiting.put(position, 0);
        this.noted++;
        return true;
    }

    /**
     * A position's word is the user's own guess. It waits as a noted one does, and {@link #guessed} answers true
     * for it from now on. A guess made while an ask for the position is out is not asked for at once: the answer on
     * its way overwrites the guess with what the server held, and whatever the server changes after that it sends
     * itself. Should no answer come, the ask is made again, and the guess is still known then. A guess that finds no
     * room to wait lapses at once.
     *
     * @param before the word the position held before the guess; of several guesses at a position the first counts
     * @return whether it waits now, as {@link #note} answers
     */
    public boolean noteGuess(P position, long tick, int before) {
        boolean waits = enqueue(position, tick);
        if (waits || this.waiting.containsKey(position) || this.asked.containsKey(position)) {
            this.guessed.putIfAbsent(position, before);
        } else {
            this.lapsed.putIfAbsent(position, before);
        }
        return waits;
    }

    /** Whether a position was noted as a guess and has not been resolved since. */
    public boolean guessed(P position) {
        return this.guessed.containsKey(position);
    }

    /** A guess at a position ends: its user wrote something else there. The position waits on if it does. */
    public void forgetGuess(P position) {
        this.guessed.remove(position);
    }

    /**
     * The guesses at the positions the test holds for end, lapsed ones not yet handed back among them: what was
     * guessed there has been replaced. The positions wait on if they do.
     */
    public void forgetGuesses(Predicate<P> which) {
        if (!this.guessed.isEmpty()) {
            this.guessed.keySet().removeIf(which);
        }
        if (!this.lapsed.isEmpty()) {
            this.lapsed.keySet().removeIf(which);
        }
    }

    /**
     * The guesses that lapsed since the last call, oldest first, each with the word its position held before the
     * guess. The server will send no word for them, so their user puts that word back.
     */
    public Map<P, Integer> lapsed() {
        if (this.lapsed.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<P, Integer> out = this.lapsed;
        this.lapsed = new LinkedHashMap<>();
        return out;
    }

    /** The server's word for a position arrived: it neither waits nor is asked any more. */
    public void settle(P position) {
        this.guessed.remove(position);
        this.waiting.remove(position);
        if (this.asked.remove(position) != null) {
            this.settled++;
        }
    }

    /**
     * The positions to ask now, oldest first: as many of those waiting that still want an answer as the pace allows.
     * Those that no longer want one stop waiting unasked; the rest wait on. An ask that has stood unanswered for
     * {@link #REASK_TICKS} waits again first, or is given up after {@link #MAX_ASKS}.
     */
    public List<P> take(long tick, Predicate<P> wanted) {
        if (!this.started || tick < this.allowedAt) {
            this.allowance = MAX_PER_MESSAGE;
        } else {
            long grown = Math.min(tick - this.allowedAt, MAX_PER_MESSAGE) * PER_TICK;
            this.allowance = (int) Math.min(MAX_PER_MESSAGE, this.allowance + grown);
        }
        this.started = true;
        this.allowedAt = tick;
        for (Iterator<Map.Entry<P, long[]>> i = this.asked.entrySet().iterator(); i.hasNext();) {
            Map.Entry<P, long[]> entry = i.next();
            long at = entry.getValue()[0];
            if (tick - at < REASK_TICKS && tick >= at) {
                continue;
            }
            i.remove();
            if (entry.getValue()[1] < MAX_ASKS && this.waiting.size() < MAX_WAITING) {
                this.waiting.put(entry.getKey(), (int) entry.getValue()[1]);
            } else {
                Integer before = this.guessed.remove(entry.getKey());
                if (before != null) {
                    this.lapsed.putIfAbsent(entry.getKey(), before);
                }
                this.givenUp++;
            }
        }
        List<P> out = new ArrayList<>();
        for (Iterator<Map.Entry<P, Integer>> i = this.waiting.entrySet().iterator(); i.hasNext() && out.size() < this.allowance;) {
            Map.Entry<P, Integer> entry = i.next();
            i.remove();
            if (wanted.test(entry.getKey())) {
                out.add(entry.getKey());
                this.asked.put(entry.getKey(), new long[] {tick, entry.getValue() + 1});
                if (entry.getValue() > 0) {
                    this.again++;
                }
            } else {
                this.guessed.remove(entry.getKey());
            }
        }
        this.allowance -= out.size();
        this.sent += out.size();
        return out;
    }

    /** Forgets every position, as when the client leaves its world; the next asks start with a full allowance. */
    public void clear() {
        this.waiting.clear();
        this.asked.clear();
        this.guessed.clear();
        this.lapsed.clear();
        this.started = false;
    }

    public int waiting() {
        return this.waiting.size();
    }

    public int asked() {
        return this.asked.size();
    }

    /**
     * Counts since the start: noted, asked of the server, answered while asked, dropped for want of room, asked
     * again after no answer, given up.
     */
    public int[] counts() {
        return new int[] {this.noted, this.sent, this.settled, this.dropped, this.again, this.givenUp};
    }
}
