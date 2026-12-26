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

import io.github.opencubicchunks.cubicchunks.api.world.word.WordField;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;

/**
 * The kinds of one carrier block: the field of the block word that holds a position's slot, the kinds by name, and
 * the {@link KindTable} that numbers them now.
 *
 * <p>A mod makes a set as it makes its carrier, {@linkplain #add adds} every kind in the order a new world should
 * number them, and {@linkplain #seal seals} it before the game's registries close. From then on the set is bound to
 * a table: the shipped one until a server opens a world, that world's own while the server runs, and the shipped one
 * again once it has stopped. Cubature opens and writes each world's tables itself; a mod only makes its sets.
 *
 * <p>A client that joined a server on another machine runs on its own shipped table. That is the server's table only
 * while both ship the same kinds and the world is as new as they are; sending a world's table to its clients is the
 * network layer's work and is not done here.
 */
public final class Kinds {

    /** The highest slot an item can carry as damage: 32,767 is the game's wildcard and is never a slot. */
    public static final int MAX_ITEM_SLOT = 32766;

    private static final Map<String, Kinds> SETS = new LinkedHashMap<>();

    private final String id;
    private final WordField field;
    private final int epoch;
    private final int oldestEpoch;
    private final Kind none;
    private final Map<String, Kind> byName = new LinkedHashMap<>();
    @Nullable private KindTable shipped;
    private volatile Bound bound;

    /** A table and the running kinds by its slots: one object, so that a reader never sees one without the other. */
    private static final class Bound {
        final KindTable table;
        /** By slot; index 0 and every slot whose name has no running kind hold the no-kind. */
        final Kind[] bySlot;

        Bound(KindTable table, Kind[] bySlot) {
            this.table = table;
            this.bySlot = bySlot;
        }
    }

    /**
     * @param id          the set's id, which names its table's file in a world: the carrier's registry name
     * @param field       the bits of the carrier's word that hold the slot
     * @param epoch       the epoch of the numbering this build ships, at least 1
     * @param oldestEpoch the oldest epoch whose worlds this build still opens
     * @param none        what slot 0 and every slot without a running kind answer as: the safest kind there is
     */
    public Kinds(String id, WordField field, int epoch, int oldestEpoch, Kind none) {
        if (oldestEpoch < 1 || oldestEpoch > epoch) {
            throw new IllegalArgumentException("The oldest epoch opened is 1 to " + epoch + ", not " + oldestEpoch);
        }
        this.id = id;
        this.field = field;
        this.epoch = epoch;
        this.oldestEpoch = oldestEpoch;
        this.none = none;
        this.bound = new Bound(KindTable.of(epoch, Collections.emptyList()), new Kind[] {none});
    }

    public String id() {
        return id;
    }

    public WordField field() {
        return field;
    }

    public int oldestEpoch() {
        return oldestEpoch;
    }

    /** The highest slot the carrier can hold: what its word field and an item's damage both take. */
    public int maxSlots() {
        int max = field.max();
        return max < 0 || max > MAX_ITEM_SLOT ? MAX_ITEM_SLOT : max;
    }

    /** Adds a kind; the order of adding is the order a new world numbers them in. Before {@link #seal} only. */
    public synchronized Kinds add(Kind kind) {
        if (shipped != null) {
            throw new IllegalStateException("The kinds of " + id + " are sealed");
        }
        if (kind == none || byName.containsKey(kind.name())) {
            throw new IllegalArgumentException("Kind " + kind.name() + " is already one of " + id);
        }
        if (byName.size() >= maxSlots()) {
            throw new IllegalStateException(id + " holds at most " + maxSlots() + " kinds");
        }
        byName.put(kind.name(), kind);
        return this;
    }

    /** Closes the set, binds it to the table it ships and makes it known to Cubature, which opens worlds for it. */
    public synchronized void seal() {
        if (shipped != null) {
            throw new IllegalStateException("The kinds of " + id + " are sealed");
        }
        shipped = KindTable.of(epoch, new ArrayList<>(byName.keySet()));
        bind(shipped);
        synchronized (SETS) {
            if (SETS.putIfAbsent(id, this) != null) {
                throw new IllegalStateException("Two sets of kinds are called " + id);
            }
        }
    }

    /** Every sealed set, for Cubature as it opens and closes a world. */
    public static Collection<Kinds> all() {
        synchronized (SETS) {
            return new ArrayList<>(SETS.values());
        }
    }

    /** The table this build ships for new worlds. */
    public synchronized KindTable shipped() {
        if (shipped == null) {
            throw new IllegalStateException("The kinds of " + id + " are not sealed yet");
        }
        return shipped;
    }

    /** The table the set is bound to now. */
    public KindTable table() {
        return bound.table;
    }

    /**
     * Binds the set to a table: a world's, as Cubature opens it, or the shipped one. Every running kind takes the
     * slot the table gives its name; a kind the table lacks has no slot until a table that holds it is bound.
     */
    public synchronized void bind(KindTable table) {
        Kind[] bySlot = new Kind[table.size() + 1];
        java.util.Arrays.fill(bySlot, none);
        for (Kind kind : byName.values()) {
            int slot = table.slot(kind.name());
            kind.bind(slot);
            if (slot != KindTable.NONE) {
                bySlot[slot] = kind;
            }
        }
        none.bind(KindTable.NONE);
        bound = new Bound(table, bySlot);
    }

    /** What slot 0 and every slot without a running kind answer as. */
    public Kind none() {
        return none;
    }

    /** The kind of a slot: the no-kind for 0, for a slot never assigned and for one whose kind no longer runs. */
    public Kind ofSlot(int slot) {
        Kind[] bySlot = bound.bySlot;
        return slot > 0 && slot < bySlot.length ? bySlot[slot] : none;
    }

    /** The kind a block word names. */
    public Kind ofWord(int word) {
        return ofSlot(field.get(word));
    }

    /** The running kind of a name, or null. */
    @Nullable
    public Kind named(String name) {
        return byName.get(name);
    }

    /** The running kinds, in the order they were added. */
    public List<Kind> kinds() {
        return Collections.unmodifiableList(new ArrayList<>(byName.values()));
    }

    /** A word with this set's field naming the kind and every other bit as it was. */
    public int with(int word, Kind kind) {
        return field.set(word, kind.slot());
    }
}
