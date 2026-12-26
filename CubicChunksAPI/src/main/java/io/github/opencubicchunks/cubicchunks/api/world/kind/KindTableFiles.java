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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

import javax.annotation.Nullable;

/**
 * A world's kind tables on disk: for each carrier a file and a backup beside it, both whole copies of the table.
 *
 * <p>A table is written before any slot it added can reach a cube: each copy goes to a temporary file, is forced to
 * the disk and then moved over the old copy, the table first and the backup after it. A stop at any moment so leaves
 * two readable copies, of which one continues the other, and {@link KindTable#reconcile} picks the longer.
 */
public final class KindTableFiles {

    private static final String SUFFIX = ".kinds";
    private static final String BACKUP = ".kinds.bak";

    private KindTableFiles() {
    }

    /** What a folder held for one carrier. */
    public static final class Loaded {
        /** The table, or null when the folder holds neither copy: a world that never had this carrier. */
        @Nullable public final KindTable table;
        /** Whether a copy is missing, unreadable or behind the other, so that both should be written again. */
        public final boolean repair;
        /** What was wrong with a copy, for the log, or null. */
        @Nullable public final String note;

        Loaded(@Nullable KindTable table, boolean repair, @Nullable String note) {
            this.table = table;
            this.repair = repair;
            this.note = note;
        }
    }

    /** The file name of a carrier's table: its id with every character outside a-z, 0-9, dot, dash made an underscore. */
    public static String fileName(String id) {
        return id.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9.-]", "_") + SUFFIX;
    }

    /**
     * Reads a carrier's table from a folder. A copy that is missing or unreadable is made up for by the other; with
     * no readable copy but an unreadable one the table is refused, since numbering the kinds afresh would give the
     * world's saved slots to other names.
     */
    public static Loaded load(Path folder, String id) throws KindTableException {
        Path main = folder.resolve(fileName(id));
        Path backup = folder.resolve(fileName(id).replace(SUFFIX, BACKUP));
        String[] problems = new String[2];
        KindTable first = read(main, problems, 0);
        KindTable second = read(backup, problems, 1);
        if (first == null && second == null) {
            if (problems[0] != null || problems[1] != null) {
                throw new KindTableException("no copy of the kind table of " + id + " can be read ("
                        + (problems[0] != null ? main.getFileName() + ": " + problems[0] : main.getFileName() + " is missing")
                        + "; " + (problems[1] != null ? backup.getFileName() + ": " + problems[1]
                        : backup.getFileName() + " is missing") + ")");
            }
            return new Loaded(null, false, null);
        }
        KindTable table;
        try {
            table = KindTable.reconcile(first, second);
        } catch (KindTableException e) {
            throw new KindTableException(e.getMessage() + " for " + id);
        }
        boolean repair = first == null || second == null || !first.equals(second);
        String note = null;
        if (problems[0] != null) {
            note = main.getFileName() + " could not be read (" + problems[0] + "); the backup was used";
        } else if (problems[1] != null) {
            note = backup.getFileName() + " could not be read (" + problems[1] + "); the table was used";
        } else if (repair) {
            note = "the table of " + id + " and its backup differ in length or one is missing; the longer was used";
        }
        return new Loaded(table, repair, note);
    }

    @Nullable
    private static KindTable read(Path file, String[] problems, int at) {
        if (!Files.exists(file)) {
            return null;
        }
        try {
            return KindTable.read(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
        } catch (KindTableException | IOException e) {
            problems[at] = String.valueOf(e.getMessage());
            return null;
        }
    }

    /** Writes both copies of a carrier's table, the table first, each whole and forced to the disk before it replaces the old. */
    public static void save(Path folder, String id, KindTable table) throws IOException {
        Files.createDirectories(folder);
        byte[] bytes = table.write().getBytes(StandardCharsets.UTF_8);
        Path main = folder.resolve(fileName(id));
        replace(main, bytes);
        replace(folder.resolve(fileName(id).replace(SUFFIX, BACKUP)), bytes);
    }

    private static void replace(Path target, byte[] bytes) throws IOException {
        Path temporary = target.resolveSibling(target.getFileName() + ".tmp");
        try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
        try {
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
