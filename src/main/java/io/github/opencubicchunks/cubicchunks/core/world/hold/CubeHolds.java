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
import io.github.opencubicchunks.cubicchunks.core.CubicChunks;
import io.github.opencubicchunks.cubicchunks.core.util.ticket.ITicket;
import io.github.opencubicchunks.cubicchunks.core.util.ticket.TicketHolder;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import mcp.MethodsReturnNonnullByDefault;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

/**
 * The holds of one server world, and the clock that ends their leases. A hold puts one ticket on each cube it
 * holds; the ticket keeps the cube loaded, and keeps it running if the hold runs.
 * <p>
 * Each held cube with a lease has at most one entry waiting on the clock. Setting a lease anew does not add an
 * entry unless the new lease ends sooner, so a mod that renews its leases every tick costs nothing more.
 */
@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
public final class CubeHolds {

    /** What the holds need of their world. */
    public interface Cubes {

        /** The world's total time, in ticks. */
        long now();

        /** The tickets of the cube if it is loaded and has blocks, or null. */
        @Nullable TicketHolder loaded(int cubeX, int cubeY, int cubeZ);

        /** Loads the cube on this thread as far as {@code upTo} asks; its tickets, or null if it could not be had. */
        @Nullable TicketHolder load(int cubeX, int cubeY, int cubeZ, Requirement upTo);

        /** Loads the cube off this thread as far as {@code upTo} asks; {@code done} is told on this thread. */
        void loadAsync(int cubeX, int cubeY, int cubeZ, Requirement upTo, Consumer<TicketHolder> done);
    }

    private static final long NONE = Long.MIN_VALUE;
    private static final long FOREVER = Long.MAX_VALUE;

    private final Cubes cubes;
    private final TreeMap<Long, List<Lease>> clock = new TreeMap<>();
    private boolean closed;

    public CubeHolds(Cubes cubes) {
        this.cubes = cubes;
    }

    public ICubeHold newHold(boolean running) {
        checkOpen();
        return new Hold(running);
    }

    /** Ends the leases that are due. Once a tick, on the server thread. */
    public void tick() {
        long now = cubes.now();
        while (!clock.isEmpty() && clock.firstKey() <= now) {
            for (Lease lease : clock.pollFirstEntry().getValue()) {
                lease.hold.leaseDue(lease.pos, lease.at);
            }
        }
    }

    /** The world unloads: every hold of it refuses from now on. Its cubes go with the world. */
    public void close() {
        closed = true;
        clock.clear();
    }

    /** How many leases wait on the clock; for tests. */
    int waitingLeases() {
        int n = 0;
        for (List<Lease> leases : clock.values()) {
            n += leases.size();
        }
        return n;
    }

    private void checkOpen() {
        if (closed) {
            throw new IllegalStateException("The world of this cube hold has unloaded");
        }
    }

    private static final class Lease {
        final Hold hold;
        final CubePos pos;
        final long at;

        Lease(Hold hold, CubePos pos, long at) {
            this.hold = hold;
            this.pos = pos;
            this.at = at;
        }
    }

    private static final class Pending {
        long until;
        int loads;
    }

    private final class Hold implements ICubeHold, ITicket {

        private final boolean running;
        /** Held cubes, and the tick each lease ends at, or FOREVER. */
        private final Object2LongOpenHashMap<CubePos> held = new Object2LongOpenHashMap<>();
        /** The tick each held cube's entry on the clock is for. */
        private final Object2LongOpenHashMap<CubePos> due = new Object2LongOpenHashMap<>();
        /** Cubes still loading for this hold. */
        private final Map<CubePos, Pending> loading = new HashMap<>();

        Hold(boolean running) {
            this.running = running;
            held.defaultReturnValue(NONE);
            due.defaultReturnValue(NONE);
        }

        @Override public boolean shouldTick() {
            return running;
        }

        @Override public boolean runs() {
            return running;
        }

        @Override public boolean hold(int cubeX, int cubeY, int cubeZ, Requirement upTo, int ticks) {
            checkOpen();
            CubePos pos = new CubePos(cubeX, cubeY, cubeZ);
            long until = until(ticks);
            if (held.containsKey(pos)) {
                lease(pos, until);
                return true;
            }
            TicketHolder tickets = upTo == Requirement.GET_CACHED ? cubes.loaded(cubeX, cubeY, cubeZ) : cubes.load(cubeX, cubeY, cubeZ, upTo);
            if (tickets == null) {
                return false;
            }
            loading.remove(pos);
            take(tickets, pos, until);
            return true;
        }

        @Override public void holdAsync(int cubeX, int cubeY, int cubeZ, Requirement upTo, int ticks, Consumer<Boolean> done) {
            checkOpen();
            CubePos pos = new CubePos(cubeX, cubeY, cubeZ);
            long until = until(ticks);
            if (held.containsKey(pos)) {
                lease(pos, until);
                done.accept(true);
                return;
            }
            TicketHolder loaded = cubes.loaded(cubeX, cubeY, cubeZ);
            if (loaded != null) {
                loading.remove(pos);
                take(loaded, pos, until);
                done.accept(true);
                return;
            }
            if (upTo == Requirement.GET_CACHED) {
                done.accept(false);
                return;
            }
            Pending pending = loading.computeIfAbsent(pos, p -> new Pending());
            pending.until = until;
            pending.loads++;
            cubes.loadAsync(cubeX, cubeY, cubeZ, upTo, tickets -> done.accept(loaded(pos, pending, tickets)));
        }

        private boolean loaded(CubePos pos, Pending pending, @Nullable TicketHolder tickets) {
            pending.loads--;
            if (closed) {
                return false;
            }
            if (held.containsKey(pos)) {
                return true;
            }
            if (loading.get(pos) != pending) {
                return false; // released while it loaded
            }
            if (tickets == null) {
                if (pending.loads == 0) {
                    loading.remove(pos);
                }
                return false;
            }
            loading.remove(pos);
            take(tickets, pos, pending.until);
            return true;
        }

        @Override public boolean release(int cubeX, int cubeY, int cubeZ) {
            checkOpen();
            CubePos pos = new CubePos(cubeX, cubeY, cubeZ);
            if (loading.remove(pos) != null) {
                return true;
            }
            if (!held.containsKey(pos)) {
                return false;
            }
            letGo(pos);
            return true;
        }

        @Override public void releaseAll() {
            checkOpen();
            loading.clear();
            for (CubePos pos : new ArrayList<>(held.keySet())) {
                letGo(pos);
            }
        }

        @Override public boolean holds(int cubeX, int cubeY, int cubeZ) {
            checkOpen();
            return held.containsKey(new CubePos(cubeX, cubeY, cubeZ));
        }

        @Override public int size() {
            checkOpen();
            return held.size();
        }

        private long until(int ticks) {
            return ticks <= 0 ? FOREVER : cubes.now() + ticks;
        }

        private void take(TicketHolder tickets, CubePos pos, long until) {
            tickets.add(this);
            lease(pos, until);
        }

        private void lease(CubePos pos, long until) {
            held.put(pos, until);
            if (until == FOREVER) {
                return;
            }
            long waiting = due.getLong(pos);
            if (waiting == NONE || until < waiting) {
                due.put(pos, until);
                clock.computeIfAbsent(until, at -> new ArrayList<>()).add(new Lease(this, pos, until));
            }
        }

        void leaseDue(CubePos pos, long at) {
            if (due.getLong(pos) != at) {
                return; // a sooner entry replaced this one, or the cube was let go
            }
            due.removeLong(pos);
            long until = held.getLong(pos);
            if (until == NONE || until == FOREVER) {
                return;
            }
            if (until <= at) {
                letGo(pos);
            } else {
                due.put(pos, until);
                clock.computeIfAbsent(until, t -> new ArrayList<>()).add(new Lease(this, pos, until));
            }
        }

        private void letGo(CubePos pos) {
            held.removeLong(pos);
            due.removeLong(pos);
            TicketHolder tickets = cubes.loaded(pos.getX(), pos.getY(), pos.getZ());
            if (tickets != null) {
                tickets.remove(this);
            } else {
                CubicChunks.LOGGER.error("A cube {} held by {} is not loaded", pos, this);
            }
        }

        @Override public String toString() {
            return "CubeHold{running=" + running + ", held=" + held.size() + ", loading=" + loading.size() + "}";
        }
    }
}
