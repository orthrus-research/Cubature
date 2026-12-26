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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;

/**
 * The slots of one carrier's kinds: which number stands for which name. A kind is known by a stable name; a world
 * knows it by its slot, the number kept in block words and in item damage. The table is the only place the two meet.
 *
 * <p>The rules, which every method here keeps:
 * <ul>
 * <li><b>Zero is never assigned.</b> Slot 0 is no kind: what a word of zero, a block moved without its word and an
 * empty table all read. The first name has slot 1.</li>
 * <li><b>The table only grows.</b> A name keeps its slot for as long as the table lives; new names are added after
 * the last. A name the running game no longer has keeps its slot too, so no slot is ever given to a second name.</li>
 * <li><b>A world keeps its own table.</b> A new world starts from the table the game ships; from then on the world's
 * table is the one that counts, and the game's names missing from it are added at its end.</li>
 * <li><b>An epoch stamps the numbering.</b> A release may ship a compacted table under a higher epoch for new worlds.
 * A world keeps the epoch it was made with; a build opens it only while it still supports that epoch, and never a
 * world of a later epoch than its own.</li>
 * </ul>
 * A table is immutable; growing one gives another. This class knows nothing of the game, so that the rules can be
 * tested without it.
 */
public final class KindTable {

    /** The slot that is no kind. */
    public static final int NONE = 0;
    /** The first line of a table's text. */
    private static final String MAGIC = "cubature kinds 1";

    private final int epoch;
    /** Names by slot, less one. */
    private final String[] names;
    private final Map<String, Integer> slots;

    private KindTable(int epoch, String[] names) {
        if (epoch < 1) {
            throw new IllegalArgumentException("A kind table's epoch is at least 1, not " + epoch);
        }
        this.epoch = epoch;
        this.names = names;
        Map<String, Integer> bySlot = new HashMap<>(names.length * 2);
        for (int i = 0; i < names.length; i++) {
            String problem = nameProblem(names[i]);
            if (problem != null) {
                throw new IllegalArgumentException("Kind name of slot " + (i + 1) + " " + problem);
            }
            if (bySlot.put(names[i], i + 1) != null) {
                throw new IllegalArgumentException("Kind name " + names[i] + " is in the table twice");
            }
        }
        this.slots = bySlot;
    }

    /** A table of the names in the order given: the first has slot 1. */
    public static KindTable of(int epoch, List<String> names) {
        return new KindTable(epoch, names.toArray(new String[0]));
    }

    /** Why a name cannot be a kind's, or null: a name is 1 to 255 printable ASCII characters with no space. */
    @Nullable
    public static String nameProblem(@Nullable String name) {
        if (name == null || name.isEmpty()) {
            return "is empty";
        }
        if (name.length() > 255) {
            return "is longer than 255 characters";
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c <= ' ' || c > '~') {
                return "has a character that is not printable ASCII, or a space";
            }
        }
        return null;
    }

    public int epoch() {
        return epoch;
    }

    /** How many slots are assigned, which is also the highest slot. */
    public int size() {
        return names.length;
    }

    /** The slot of a name, or {@link #NONE} when the table does not hold it. */
    public int slot(String name) {
        Integer slot = slots.get(name);
        return slot == null ? NONE : slot;
    }

    /** The name of a slot, or null for {@link #NONE} and for a slot never assigned. */
    @Nullable
    public String name(int slot) {
        return slot < 1 || slot > names.length ? null : names[slot - 1];
    }

    /** Every name, in slot order from slot 1. */
    public List<String> names() {
        return Collections.unmodifiableList(Arrays.asList(names));
    }

    /**
     * This table with the given names that it lacks added after its last, in the order given. Nothing it holds moves
     * or goes, so it is a {@linkplain #isPrefixOf prefix} of the result. With nothing to add the result is this table.
     */
    public KindTable grown(Collection<String> running) {
        List<String> added = null;
        for (String name : running) {
            if (!slots.containsKey(name) && (added == null || !added.contains(name))) {
                if (added == null) {
                    added = new ArrayList<>();
                }
                added.add(name);
            }
        }
        if (added == null) {
            return this;
        }
        String[] next = Arrays.copyOf(names, names.length + added.size());
        for (int i = 0; i < added.size(); i++) {
            next[names.length + i] = added.get(i);
        }
        return new KindTable(epoch, next);
    }

    /** Whether the other table has this one's epoch and gives every name of this one the slot it has here. */
    public boolean isPrefixOf(KindTable other) {
        if (epoch != other.epoch || names.length > other.names.length) {
            return false;
        }
        for (int i = 0; i < names.length; i++) {
            if (!names[i].equals(other.names[i])) {
                return false;
            }
        }
        return true;
    }

    /**
     * The table a world runs on: its saved one grown by the names the game ships, or the shipped one for a world that
     * has none yet.
     *
     * @param saved       the world's table, or null for a world that never had one
     * @param shipped     the table this build ships for new worlds
     * @param oldestEpoch the oldest epoch this build still opens
     * @param maxSlots    the highest slot the carrier can hold in its word and its item
     * @throws KindTableException if the world's epoch is newer than the build's or older than it supports, or if
     *                            the table would outgrow the carrier
     */
    public static KindTable open(@Nullable KindTable saved, KindTable shipped, int oldestEpoch, int maxSlots)
            throws KindTableException {
        KindTable opened;
        if (saved == null) {
            opened = shipped;
        } else if (saved.epoch > shipped.epoch) {
            throw new KindTableException("the world's kinds are numbered by epoch " + saved.epoch
                    + ", newer than this build's epoch " + shipped.epoch);
        } else if (saved.epoch < oldestEpoch) {
            throw new KindTableException("the world's kinds are numbered by epoch " + saved.epoch
                    + ", and this build opens only epochs " + oldestEpoch + " to " + shipped.epoch);
        } else {
            opened = saved.grown(shipped.names());
        }
        if (opened.size() > maxSlots) {
            throw new KindTableException("the world would need " + opened.size() + " kind slots, and the carrier holds "
                    + maxSlots + " (slots are never given a second name)");
        }
        return opened;
    }

    /**
     * The one table two copies of it stand for. The copies are written one after the other, so after a stop between
     * the two writes one is a prefix of the other, and the longer is the table. Copies that disagree in any other way
     * are refused: one of them was changed by something else.
     *
     * @return the table, or null when there is no copy at all
     */
    @Nullable
    public static KindTable reconcile(@Nullable KindTable main, @Nullable KindTable backup) throws KindTableException {
        if (main == null || backup == null) {
            return main == null ? backup : main;
        }
        if (backup.isPrefixOf(main)) {
            return main;
        }
        if (main.isPrefixOf(backup)) {
            return backup;
        }
        throw new KindTableException("the kind table and its backup disagree: neither continues the other (epochs "
                + main.epoch + " and " + backup.epoch + ", " + main.size() + " and " + backup.size() + " slots)");
    }

    /** The SHA-256 of the epoch and the names in slot order, in hex: equal for equal tables. */
    public String digest() {
        return sha256(body());
    }

    private String body() {
        StringBuilder text = new StringBuilder(32 + names.length * 24);
        text.append(MAGIC).append('\n').append("epoch ").append(epoch).append('\n').append("count ")
                .append(names.length).append('\n');
        for (String name : names) {
            text.append(name).append('\n');
        }
        return text.toString();
    }

    /**
     * The table as text: a header line, the epoch, the count, one name a line in slot order, and the SHA-256 of all
     * of that, so that a file cut short or edited by hand is found out.
     */
    public String write() {
        String body = body();
        return body + "sha256 " + sha256(body) + '\n';
    }

    /** The table {@link #write} wrote. */
    public static KindTable read(String text) throws KindTableException {
        int last = text.lastIndexOf("sha256 ");
        if (last < 0 || !text.endsWith("\n") || (last > 0 && text.charAt(last - 1) != '\n')) {
            throw new KindTableException("the kind table has no checksum line: it was cut short");
        }
        String body = text.substring(0, last);
        String sum = text.substring(last + "sha256 ".length(), text.length() - 1);
        if (!sum.equals(sha256(body))) {
            throw new KindTableException("the kind table's checksum does not match its contents");
        }
        String[] lines = body.split("\n", -1);
        // The body ends with a newline, so the last piece is empty.
        if (lines.length < 4 || !MAGIC.equals(lines[0]) || !lines[1].startsWith("epoch ")
                || !lines[2].startsWith("count ")) {
            throw new KindTableException("the kind table's header is not one this build reads");
        }
        try {
            int epoch = Integer.parseInt(lines[1].substring("epoch ".length()));
            int count = Integer.parseInt(lines[2].substring("count ".length()));
            if (count != lines.length - 4) {
                throw new KindTableException("the kind table says " + count + " names and holds " + (lines.length - 4));
            }
            return new KindTable(epoch, Arrays.copyOfRange(lines, 3, 3 + count));
        } catch (IllegalArgumentException e) {
            throw new KindTableException("the kind table cannot be read: " + e.getMessage());
        }
    }

    private static String sha256(String text) {
        try {
            byte[] sum = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : sum) {
                hex.append(Character.forDigit(b >> 4 & 15, 16)).append(Character.forDigit(b & 15, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof KindTable && ((KindTable) other).epoch == epoch
                && Arrays.equals(((KindTable) other).names, names);
    }

    @Override
    public int hashCode() {
        return epoch * 31 + Arrays.hashCode(names);
    }

    @Override
    public String toString() {
        return "kind table of epoch " + epoch + " with " + names.length + " slots";
    }
}
