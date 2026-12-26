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
package io.github.opencubicchunks.cubicchunks.core.world.kind;

import io.github.opencubicchunks.cubicchunks.api.world.kind.KindTable;
import io.github.opencubicchunks.cubicchunks.api.world.kind.KindTableException;
import io.github.opencubicchunks.cubicchunks.api.world.kind.KindTableFiles;
import io.github.opencubicchunks.cubicchunks.api.world.kind.Kinds;
import io.github.opencubicchunks.cubicchunks.core.CubicChunks;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

/**
 * Cubature's side of {@link Kinds}: as a server opens its world, every set of kinds is bound to that world's own
 * table, kept in the world's {@code cubature/kinds} folder; as the server stops, to the table the build ships.
 */
public final class KindWorlds {

    /** The folder of a world's kind tables, inside the world's own. */
    public static final String FOLDER = "cubature/kinds";

    private KindWorlds() {
    }

    /**
     * Opens every set's table for a world. All of them are read and checked before one is written or bound, so a
     * world that is refused keeps its files as they were. A table that grew, and one whose copies needed repair, is
     * written at once: its new slots are on the disk before any cube that holds one can be saved.
     *
     * @param world the world's folder, the one that holds {@code level.dat}
     * @return why the world cannot be opened, or null when every set is bound
     */
    @Nullable
    public static String open(Path world) {
        Path folder = world.resolve(FOLDER);
        List<Kinds> sets = new ArrayList<>(Kinds.all());
        List<KindTable> tables = new ArrayList<>();
        List<Boolean> write = new ArrayList<>();
        for (Kinds set : sets) {
            try {
                KindTableFiles.Loaded loaded = KindTableFiles.load(folder, set.id());
                if (loaded.note != null) {
                    CubicChunks.LOGGER.warn("Kinds of {}: {}", set.id(), loaded.note);
                }
                KindTable table = KindTable.open(loaded.table, set.shipped(), set.oldestEpoch(), set.maxSlots());
                tables.add(table);
                write.add(loaded.repair || !table.equals(loaded.table));
            } catch (KindTableException e) {
                return "The kinds of " + set.id() + " cannot be opened for this world: " + e.getMessage()
                        + ". The world was left untouched.";
            }
        }
        for (int i = 0; i < sets.size(); i++) {
            Kinds set = sets.get(i);
            KindTable table = tables.get(i);
            if (write.get(i)) {
                try {
                    KindTableFiles.save(folder, set.id(), table);
                } catch (IOException e) {
                    return "The kind table of " + set.id() + " could not be written (" + e
                            + "), and a world must not run on slots that are not saved.";
                }
            }
            set.bind(table);
            CubicChunks.LOGGER.info("Kinds of {}: epoch {}, {} slots, {} running kinds, {}; digest {}", set.id(),
                    table.epoch(), table.size(), set.kinds().size(), write.get(i) ? "table written" : "table as saved",
                    table.digest());
        }
        return null;
    }

    /** The server has stopped: every set goes back to the table the build ships, which a client of another server reads. */
    public static void close() {
        for (Kinds set : Kinds.all()) {
            set.bind(set.shipped());
        }
    }
}
