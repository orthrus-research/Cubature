/*
 *  This file is part of Cubic Chunks Mod, licensed under the MIT License (MIT).
 *
 *  Copyright (c) 2015-2021 OpenCubicChunks
 *  Copyright (c) 2015-2021 contributors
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
package io.github.opencubicchunks.cubicchunks.core.world.hold;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.world.ICubeHold;
import io.github.opencubicchunks.cubicchunks.api.world.ICubeProviderServer.Requirement;
import io.github.opencubicchunks.cubicchunks.core.util.ticket.ITicket;
import io.github.opencubicchunks.cubicchunks.core.util.ticket.TicketHolder;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import javax.annotation.Nullable;

import static org.junit.Assert.*;

public class TestCubeHolds {

    private static final class Tickets implements TicketHolder {
        final Set<ITicket> tickets = new HashSet<>();

        @Override public void add(ITicket ticket) {
            tickets.add(ticket);
        }

        @Override public void remove(ITicket ticket) {
            assertTrue("removed a ticket that was not there", tickets.remove(ticket));
        }
    }

    /** Cubes on disk can be loaded; loaded cubes keep their tickets; async loads wait until finished. */
    private static final class FakeCubes implements CubeHolds.Cubes {
        long now;
        final Set<CubePos> onDisk = new HashSet<>();
        final Map<CubePos, Tickets> loaded = new HashMap<>();
        final List<Runnable> loading = new ArrayList<>();

        @Override public long now() {
            return now;
        }

        @Nullable @Override public TicketHolder loaded(int x, int y, int z) {
            return loaded.get(new CubePos(x, y, z));
        }

        @Nullable @Override public TicketHolder load(int x, int y, int z, Requirement upTo) {
            CubePos pos = new CubePos(x, y, z);
            if (loaded.containsKey(pos)) {
                return loaded.get(pos);
            }
            if (onDisk.contains(pos) || upTo.compareTo(Requirement.GENERATE) >= 0) {
                Tickets tickets = new Tickets();
                loaded.put(pos, tickets);
                return tickets;
            }
            return null;
        }

        @Override public void loadAsync(int x, int y, int z, Requirement upTo, Consumer<TicketHolder> done) {
            loading.add(() -> done.accept(load(x, y, z, upTo)));
        }

        void finishLoads() {
            List<Runnable> now = new ArrayList<>(loading);
            loading.clear();
            now.forEach(Runnable::run);
        }

        Set<ITicket> ticketsAt(int x, int y, int z) {
            Tickets tickets = loaded.get(new CubePos(x, y, z));
            return tickets == null ? new HashSet<>() : tickets.tickets;
        }
    }

    private final FakeCubes cubes = new FakeCubes();
    private final CubeHolds holds = new CubeHolds(cubes);

    @Test public void aRunningHoldTicksAndAKeepingHoldDoesNot() {
        assertTrue(((ITicket) holds.newHold(true)).shouldTick());
        assertFalse(((ITicket) holds.newHold(false)).shouldTick());
        assertTrue(holds.newHold(true).runs());
    }

    @Test public void loadingNeverGeneratesAndCachedNeverLoads() {
        ICubeHold hold = holds.newHold(true);
        assertFalse(hold.hold(0, 0, 0, Requirement.LOAD, 0));
        assertFalse(cubes.loaded.containsKey(new CubePos(0, 0, 0)));
        cubes.onDisk.add(new CubePos(1, 0, 0));
        assertFalse(hold.hold(1, 0, 0, Requirement.GET_CACHED, 0));
        assertTrue(hold.hold(1, 0, 0, Requirement.LOAD, 0));
        assertTrue(cubes.ticketsAt(1, 0, 0).contains(hold));
        assertTrue(hold.hold(2, 0, 0, Requirement.GENERATE, 0));
        assertEquals(2, hold.size());
    }

    @Test public void releaseTakesTheTicketOffOnce() {
        ICubeHold hold = holds.newHold(false);
        cubes.onDisk.add(new CubePos(0, 0, 0));
        assertTrue(hold.hold(0, 0, 0, Requirement.LOAD, 0));
        assertTrue(hold.hold(0, 0, 0, Requirement.LOAD, 0));
        assertEquals(1, cubes.ticketsAt(0, 0, 0).size());
        assertTrue(hold.release(0, 0, 0));
        assertFalse(hold.release(0, 0, 0));
        assertTrue(cubes.ticketsAt(0, 0, 0).isEmpty());
        assertFalse(hold.holds(0, 0, 0));
    }

    @Test public void aLeaseEndsWhenDueAndARenewalMovesIt() {
        ICubeHold hold = holds.newHold(true);
        assertTrue(hold.hold(0, 0, 0, Requirement.GENERATE, 10));
        cubes.now = 5;
        holds.tick();
        assertTrue(hold.hold(0, 0, 0, Requirement.GENERATE, 10)); // now ends at 15
        cubes.now = 10;
        holds.tick();
        assertTrue(hold.holds(0, 0, 0));
        cubes.now = 15;
        holds.tick();
        assertFalse(hold.holds(0, 0, 0));
        assertTrue(cubes.ticketsAt(0, 0, 0).isEmpty());
    }

    @Test public void renewingEveryTickKeepsOneEntryOnTheClock() {
        ICubeHold hold = holds.newHold(true);
        for (int t = 0; t < 100; t++) {
            cubes.now = t;
            holds.tick();
            assertTrue(hold.hold(0, 0, 0, Requirement.GENERATE, 20));
        }
        assertEquals(1, holds.waitingLeases());
    }

    @Test public void aShorterLeaseEndsSooner() {
        ICubeHold hold = holds.newHold(true);
        hold.hold(0, 0, 0, Requirement.GENERATE, 100);
        hold.hold(0, 0, 0, Requirement.GENERATE, 3);
        cubes.now = 3;
        holds.tick();
        assertFalse(hold.holds(0, 0, 0));
        cubes.now = 100;
        holds.tick(); // the older entry finds nothing to end
        assertEquals(0, holds.waitingLeases());
    }

    @Test public void anEndlessHoldOutlivesTheClock() {
        ICubeHold hold = holds.newHold(true);
        hold.hold(0, 0, 0, Requirement.GENERATE, 5);
        hold.hold(0, 0, 0, Requirement.GENERATE, 0);
        cubes.now = 1000;
        holds.tick();
        assertTrue(hold.holds(0, 0, 0));
    }

    @Test public void anAsyncHoldTakesTheCubeWhenItLoads() {
        ICubeHold hold = holds.newHold(true);
        cubes.onDisk.add(new CubePos(0, 0, 0));
        List<Boolean> answers = new ArrayList<>();
        hold.holdAsync(0, 0, 0, Requirement.LOAD, 0, answers::add);
        assertTrue(answers.isEmpty());
        assertFalse(hold.holds(0, 0, 0));
        cubes.finishLoads();
        assertEquals(List.of(true), answers);
        assertTrue(cubes.ticketsAt(0, 0, 0).contains(hold));
    }

    @Test public void aReleaseBeforeTheLoadCancelsTheHold() {
        ICubeHold hold = holds.newHold(true);
        cubes.onDisk.add(new CubePos(0, 0, 0));
        List<Boolean> answers = new ArrayList<>();
        hold.holdAsync(0, 0, 0, Requirement.LOAD, 0, answers::add);
        assertTrue(hold.release(0, 0, 0));
        cubes.finishLoads();
        assertEquals(List.of(false), answers);
        assertTrue(cubes.ticketsAt(0, 0, 0).isEmpty());
        assertEquals(0, hold.size());
    }

    @Test public void aMissingCubeIsNotHeldAsync() {
        ICubeHold hold = holds.newHold(false);
        List<Boolean> answers = new ArrayList<>();
        hold.holdAsync(0, 0, 0, Requirement.LOAD, 0, answers::add);
        cubes.finishLoads();
        assertEquals(List.of(false), answers);
        hold.holdAsync(0, 0, 0, Requirement.GET_CACHED, 0, answers::add);
        assertEquals(List.of(false, false), answers);
    }

    @Test public void twoAsyncHoldsOfOneCubeTakeOneTicket() {
        ICubeHold hold = holds.newHold(true);
        List<Boolean> answers = new ArrayList<>();
        hold.holdAsync(0, 0, 0, Requirement.LOAD, 0, answers::add);
        hold.holdAsync(0, 0, 0, Requirement.GENERATE, 0, answers::add);
        cubes.finishLoads();
        assertEquals(List.of(false, true), answers);
        assertEquals(1, cubes.ticketsAt(0, 0, 0).size());
        assertEquals(1, hold.size());
    }

    @Test public void releaseAllLetsEverythingGo() {
        ICubeHold hold = holds.newHold(true);
        hold.hold(0, 0, 0, Requirement.GENERATE, 0);
        hold.hold(0, 1, 0, Requirement.GENERATE, 50);
        hold.holdAsync(0, 2, 0, Requirement.GENERATE, 0, held -> {});
        hold.releaseAll();
        cubes.finishLoads();
        assertEquals(0, hold.size());
        assertTrue(cubes.ticketsAt(0, 0, 0).isEmpty());
        assertTrue(cubes.ticketsAt(0, 2, 0).isEmpty());
    }

    @Test public void aHoldOfAnUnloadedWorldRefuses() {
        ICubeHold hold = holds.newHold(true);
        holds.close();
        assertThrows(IllegalStateException.class, () -> hold.hold(0, 0, 0, Requirement.GENERATE, 0));
        assertThrows(IllegalStateException.class, () -> holds.newHold(false));
    }
}
