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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Stream;

public class TestKindTableFiles {

    private static final String ID = "cubiclab:kind_carrier";

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private static KindTable table(String... names) {
        return KindTable.of(1, Arrays.asList(names));
    }

    private Path folder() throws IOException {
        return temporary.getRoot().toPath().resolve("cubature").resolve("kinds");
    }

    private Path main() throws IOException {
        return folder().resolve("cubiclab_kind_carrier.kinds");
    }

    private Path backup() throws IOException {
        return folder().resolve("cubiclab_kind_carrier.kinds.bak");
    }

    private void refused(String what) throws IOException {
        try {
            KindTableFiles.load(folder(), ID);
            fail(what + " was loaded");
        } catch (KindTableException expected) {
        }
    }

    @Test
    public void aWorldThatNeverHadTheCarrierHasNoTable() throws Exception {
        KindTableFiles.Loaded loaded = KindTableFiles.load(folder(), ID);
        assertNull(loaded.table);
        assertFalse(loaded.repair);
        assertNull(loaded.note);
    }

    @Test
    public void aSavedTableIsLoadedFromTwoEqualCopies() throws Exception {
        KindTable saved = table("a", "b", "c");
        KindTableFiles.save(folder(), ID, saved);
        assertTrue(Files.exists(main()));
        assertTrue(Files.exists(backup()));
        assertEquals(new String(Files.readAllBytes(main()), StandardCharsets.UTF_8),
                new String(Files.readAllBytes(backup()), StandardCharsets.UTF_8));
        try (Stream<Path> files = Files.list(folder())) {
            assertEquals("no temporary file is left", 2, files.count());
        }
        KindTableFiles.Loaded loaded = KindTableFiles.load(folder(), ID);
        assertEquals(saved, loaded.table);
        assertFalse(loaded.repair);
        assertNull(loaded.note);
    }

    @Test
    public void aLostOrUnreadableCopyIsMadeUpForByTheOther() throws Exception {
        KindTable saved = table("a", "b", "c");
        KindTableFiles.save(folder(), ID, saved);
        Files.delete(main());
        KindTableFiles.Loaded loaded = KindTableFiles.load(folder(), ID);
        assertEquals(saved, loaded.table);
        assertTrue(loaded.repair);

        KindTableFiles.save(folder(), ID, saved);
        Files.write(main(), "cubature kinds 1\nepoch 1\ncount 3\na\n".getBytes(StandardCharsets.UTF_8)); // cut short
        loaded = KindTableFiles.load(folder(), ID);
        assertEquals(saved, loaded.table);
        assertTrue(loaded.repair);
        assertNotNull(loaded.note);

        KindTableFiles.save(folder(), ID, saved);
        Files.write(backup(), new byte[0]);
        loaded = KindTableFiles.load(folder(), ID);
        assertEquals(saved, loaded.table);
        assertTrue(loaded.repair);
        assertNotNull(loaded.note);
    }

    @Test
    public void aStopBetweenTheTwoWritesLeavesTheLongerTable() throws Exception {
        KindTable before = table("a", "b");
        KindTable after = before.grown(Arrays.asList("c", "d"));
        KindTableFiles.save(folder(), ID, before);
        // The table was replaced and the server stopped before the backup was.
        Files.write(main(), after.write().getBytes(StandardCharsets.UTF_8));
        KindTableFiles.Loaded loaded = KindTableFiles.load(folder(), ID);
        assertEquals(after, loaded.table);
        assertTrue(loaded.repair);
        KindTableFiles.save(folder(), ID, loaded.table);
        assertFalse(KindTableFiles.load(folder(), ID).repair);
    }

    @Test
    public void aTableIsNotNumberedAfreshWhenNoCopyCanBeRead() throws Exception {
        KindTableFiles.save(folder(), ID, table("a", "b"));
        Files.write(main(), "not a table\n".getBytes(StandardCharsets.UTF_8));
        Files.delete(backup());
        refused("an unreadable table with no backup");
        Files.write(backup(), "nor this\n".getBytes(StandardCharsets.UTF_8));
        refused("two unreadable copies");
    }

    @Test
    public void copiesThatDisagreeAreRefused() throws Exception {
        KindTableFiles.save(folder(), ID, table("a", "b"));
        Files.write(backup(), table("b", "a").write().getBytes(StandardCharsets.UTF_8));
        refused("a table and a backup in another order");
    }

    @Test
    public void savingAgainReplacesBothCopies() throws Exception {
        KindTableFiles.save(folder(), ID, table("a"));
        KindTable grown = table("a").grown(Arrays.asList("b"));
        KindTableFiles.save(folder(), ID, grown);
        assertEquals(grown, KindTableFiles.load(folder(), ID).table);
        assertEquals(grown, KindTable.read(new String(Files.readAllBytes(backup()), StandardCharsets.UTF_8)));
    }

    @Test
    public void aCarriersIdNamesItsFile() {
        assertEquals("gtceur_pipe.small-1.kinds", KindTableFiles.fileName("GTCEuR:pipe.small-1"));
        assertEquals("a_b_c.kinds", KindTableFiles.fileName("a/b\\c"));
    }
}
