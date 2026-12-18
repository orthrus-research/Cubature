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
package io.github.opencubicchunks.cubicchunks.core.world;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import net.minecraft.block.Block;
import net.minecraft.init.Bootstrap;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

public class TestBlockStateLimit {

    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @BeforeClass public static void bootstrap() {
        Bootstrap.register();
    }

    @Test
    public void aDimensionsSavedStateIsReadFromItsFolderWithoutItsWorld() throws IOException {
        Path folder = temporary.newFolder().toPath();
        assertNull("a dimension that was never opened", WorldSavedCubicChunksData.read(folder));
        Path file = folder.resolve("data").resolve("cubicChunksData.dat");
        Files.createDirectories(file.getParent());
        for (boolean cubic : new boolean[] {false, true}) {
            // as the dimension's own storage writes it: the data under "data", compressed
            NBTTagCompound data = new NBTTagCompound();
            data.setInteger("minHeight", 0);
            data.setInteger("maxHeight", 256);
            data.setBoolean("isCubicChunks", cubic);
            NBTTagCompound saved = new NBTTagCompound();
            saved.setTag("data", data);
            try (OutputStream out = Files.newOutputStream(file)) {
                CompressedStreamTools.writeCompressed(saved, out);
            }
            WorldSavedCubicChunksData read = WorldSavedCubicChunksData.read(folder);
            assertNotNull(read);
            assertEquals(cubic, read.isCubicChunks);
        }
        Files.write(file, new byte[] {1, 2, 3});
        try {
            WorldSavedCubicChunksData.read(folder);
            org.junit.Assert.fail("a file that cannot be read is not a dimension without saved state");
        } catch (IOException expected) {
            // left to the check as the dimension opens
        }
    }

    @Test
    public void theLimitIsTwentyBits() {
        assertTrue(BlockStateLimit.fits((1 << 20) - 1));
        assertFalse(BlockStateLimit.fits(1 << 20));
    }

    @Test
    public void aWorldThatIsNotCubicIsRefusedOnceABlockIdPassesTheGamesCap() {
        assertNull("a cubic world holds every id", BlockStateLimit.refusal(true, 0, 65_535, "pack:top"));
        assertNull("the game's own cap fits the game's own world", BlockStateLimit.refusal(false, 0, 4_095, "pack:last"));
        String refusal = BlockStateLimit.refusal(false, -1, 4_096, "pack:first_high");
        assertNotNull(refusal);
        // the words a launch reads as the reason the game did not start
        assertTrue(refusal, refusal.startsWith("Cubature cannot start without dimension -1 being cubic"));
        assertTrue(refusal, refusal.contains("4096") && refusal.contains("pack:first_high"));
        assertTrue(refusal, refusal.endsWith("Nothing of dimension -1 was written."));
    }

    @Test
    public void aStartingServerIsRefusedAndARunningOneGoesOn() {
        assertEquals("a cubic world opens", BlockStateLimit.Opening.OPEN, BlockStateLimit.onOpen(true, 65_535, false));
        assertEquals("a cubic world opens", BlockStateLimit.Opening.OPEN, BlockStateLimit.onOpen(true, 65_535, true));
        assertEquals("the game's own blocks leave the game's own world open", BlockStateLimit.Opening.OPEN,
                BlockStateLimit.onOpen(false, 4_095, false));
        assertEquals(BlockStateLimit.Opening.OPEN, BlockStateLimit.onOpen(false, 4_095, true));
        assertEquals("every registered dimension opens at the start, so the start is refused",
                BlockStateLimit.Opening.REFUSE_START, BlockStateLimit.onOpen(false, 4_096, false));
        assertEquals("a running server keeps its other worlds", BlockStateLimit.Opening.CLOSE_TO_TRAVEL,
                BlockStateLimit.onOpen(false, 4_096, true));
    }

    @Test
    public void thePassOverTheRegisteredDimensionsRunsOnceInAStart() {
        BlockStateLimit.serverStopped();
        assertTrue("the first world of a start", BlockStateLimit.startPassDue());
        assertFalse("the worlds after it", BlockStateLimit.startPassDue());
        BlockStateLimit.serverStarted();
        assertFalse("never under a running server", BlockStateLimit.startPassDue());
        BlockStateLimit.serverStopped();
        assertTrue("the next start", BlockStateLimit.startPassDue());
        BlockStateLimit.serverStarted();
        BlockStateLimit.serverStopped();
    }

    @Test
    public void anExcludedDimensionThatOpensCubicAllTheSameIsNotNamed() {
        // LOAD ALWAYS overrides the exclusion
        assertTrue(BlockStateLimit.opensCubic(false, false, null, false, true, true, false, true));
        assertNull(BlockStateLimit.whyNotCubic(true, true, null, false, false, true, false, true));
        // a save made cubic, while exclusions are not forced on existing worlds
        assertTrue(BlockStateLimit.opensCubic(false, false, true, true, true, false, false, false));
        assertNull(BlockStateLimit.whyNotCubic(true, true, true, false, true, false, false, false));
        // a cubic world type may have a generator for it, which only its world knows: left to its opening
        assertTrue(BlockStateLimit.opensCubic(true, true, null, false, true, true, false, false));
        assertNull(BlockStateLimit.whyNotCubic(true, true, null, true, false, true, false, false));
        assertNull(BlockStateLimit.whyNotCubic(true, true, false, true, true, true, false, false));
    }

    @Test
    public void anExcludedDimensionThatWouldNotOpenCubicIsNamedForItsExclusion() {
        // a new dimension of a world made cubic: only the exclusion stands in its way
        String why = BlockStateLimit.whyNotCubic(true, true, null, false, true, false, false, false);
        assertEquals(BlockStateLimit.EXCLUDED, why);
        assertTrue(why, why.startsWith("Cubature's configuration excludes it"));
        // a save made cubic, with exclusions forced on existing worlds
        assertEquals(BlockStateLimit.EXCLUDED,
                BlockStateLimit.whyNotCubic(true, true, true, false, true, true, false, false));
        // LOAD_NOT_EXCLUDED does not reach an excluded dimension
        assertEquals(BlockStateLimit.EXCLUDED,
                BlockStateLimit.whyNotCubic(true, true, null, false, false, false, true, false));
        // where the dimension would not be cubic without the exclusion either, both are said
        assertEquals(BlockStateLimit.SAVED_NOT_CUBIC + BlockStateLimit.ALSO_EXCLUDED,
                BlockStateLimit.whyNotCubic(true, true, false, false, true, false, false, false));
        assertEquals(BlockStateLimit.WORLD_NOT_CUBIC + BlockStateLimit.ALSO_EXCLUDED,
                BlockStateLimit.whyNotCubic(true, true, null, false, false, false, false, false));
    }

    @Test
    public void everyDimensionNamedIsOneThatWouldNotOpenCubicAndItsRemedyMakesItCubic() {
        for (int bits = 0; bits < 1 << 8; bits++) {
            boolean type = (bits & 1) != 0, world = (bits & 2) != 0, forced = (bits & 4) != 0;
            boolean notExcluded = (bits & 8) != 0, always = (bits & 16) != 0;
            Boolean saved = (bits & 32) == 0 ? null : (bits & 64) != 0;
            boolean excluded = (bits & 128) != 0;
            String at = "case " + bits;
            String why = BlockStateLimit.whyNotCubic(excluded, true, saved, type, world, forced, notExcluded, always);
            boolean cubic = BlockStateLimit.opensCubic(false, type, saved, world, excluded, forced, notExcluded, always);
            if (excluded && type) {
                assertNull(at + ": a generator for it is known only to its world", why);
                continue;
            }
            assertEquals(at + ": named exactly when the rule says it does not open cubic", cubic, why == null);
            if (why == null) {
                continue;
            }
            if (why.equals(BlockStateLimit.EXCLUDED)) {
                assertTrue(at, excluded);
                assertTrue(at + ": out of excludedDimensions, it opens cubic",
                        BlockStateLimit.opensCubic(false, type, saved, world, false, forced, notExcluded, always));
                continue;
            }
            assertEquals(at + ": the exclusion is said of an excluded dimension, and of no other", excluded,
                    why.endsWith(BlockStateLimit.ALSO_EXCLUDED));
            if (excluded) {
                assertFalse(at + ": out of excludedDimensions alone, it does not open cubic",
                        BlockStateLimit.opensCubic(false, type, saved, world, false, forced, notExcluded, always));
            }
            if (why.startsWith(BlockStateLimit.SAVED_NOT_CUBIC)) {
                assertTrue(at + ": its folder removed and not excluded, it is made cubic",
                        BlockStateLimit.opensCubic(false, type, null, world, false, forced, notExcluded, always));
                if (excluded) {
                    assertFalse(at + ": its folder removed while it is excluded, it is not",
                            BlockStateLimit.opensCubic(false, type, null, world, true, forced, notExcluded, always));
                }
            } else {
                assertTrue(at, why.startsWith(BlockStateLimit.WORLD_NOT_CUBIC));
                assertTrue(at + ": in a world made cubic, anew and not excluded, it is cubic",
                        BlockStateLimit.opensCubic(false, type, null, true, false, forced, notExcluded, always));
            }
        }
    }

    @Test
    public void aDimensionSavedAsNotCubicStaysSoAndIsNamed() {
        // a world made cubic: a dimension with no saved state is made cubic, one saved as not cubic is not
        assertNull(BlockStateLimit.whyNotCubic(false, true, null, false, true, false, false, false));
        assertNull(BlockStateLimit.whyNotCubic(false, true, true, false, true, false, false, false));
        String why = BlockStateLimit.whyNotCubic(false, true, false, false, true, false, false, false);
        assertEquals(BlockStateLimit.SAVED_NOT_CUBIC, why);
        assertTrue(why, why.startsWith("it was saved as a world that is not cubic"));
        // a cubic world type and the two forced modes open it cubic all the same
        assertNull(BlockStateLimit.whyNotCubic(false, true, false, true, true, false, false, false));
        assertNull(BlockStateLimit.whyNotCubic(false, true, false, false, true, false, true, false));
        assertNull(BlockStateLimit.whyNotCubic(false, true, false, false, true, false, false, true));
    }

    @Test
    public void aDimensionSavedAsNotCubicInAWorldThatIsNotCubicIsNamedForTheWorld() {
        // its folder removed, it would be made not cubic again: the world is the reason, and its remedy the true one
        assertEquals(BlockStateLimit.WORLD_NOT_CUBIC,
                BlockStateLimit.whyNotCubic(false, true, false, false, false, false, false, false));
        assertEquals(BlockStateLimit.WORLD_NOT_CUBIC,
                BlockStateLimit.whyNotCubic(false, true, false, false, false, true, false, false));
        // whichever reason is given, the dimension is named exactly when the rule says it does not open cubic
        for (int bits = 0; bits < 128; bits++) {
            boolean type = (bits & 1) != 0, world = (bits & 2) != 0, forced = (bits & 4) != 0;
            boolean notExcluded = (bits & 8) != 0, always = (bits & 16) != 0;
            Boolean saved = (bits & 32) == 0 ? null : (bits & 64) != 0;
            String why = BlockStateLimit.whyNotCubic(false, true, saved, type, world, forced, notExcluded, always);
            boolean cubic = BlockStateLimit.opensCubic(false, type, saved, world, false, forced, notExcluded, always);
            assertEquals("case " + bits, cubic, why == null);
            if (BlockStateLimit.SAVED_NOT_CUBIC.equals(why)) {
                assertTrue("case " + bits, BlockStateLimit.opensCubic(false, type, null, world, false, forced,
                        notExcluded, always));
            }
        }
    }

    @Test
    public void aWorldThatIsNotCubicNamesEveryDimensionAndWhatCannotBeReadIsLeftToItsOpening() {
        String why = BlockStateLimit.whyNotCubic(false, true, null, false, false, false, false, false);
        assertEquals(BlockStateLimit.WORLD_NOT_CUBIC, why);
        assertTrue(why, why.startsWith("the world is not a cubic world"));
        assertNull("a dimension saved cubic stays cubic",
                BlockStateLimit.whyNotCubic(false, true, true, false, false, false, false, false));
        assertNull("a saved state that could not be read decides nothing",
                BlockStateLimit.whyNotCubic(false, false, null, false, false, false, false, false));
    }

    @Test
    public void theRuleIsTheOneAWorldOpensBy() {
        // every case of the rule as it stood in the world's opening, against the one rule
        for (int bits = 0; bits < 1 << 9; bits++) {
            boolean generator = (bits & 1) != 0, type = (bits & 2) != 0, hasSaved = (bits & 4) != 0;
            boolean savedSaysCubic = (bits & 8) != 0, world = (bits & 16) != 0, excluded = (bits & 32) != 0;
            boolean forced = (bits & 64) != 0, notExcluded = (bits & 128) != 0, always = (bits & 256) != 0;
            boolean savedCC = hasSaved && savedSaysCubic;
            boolean ccWorldInfo = world && (!hasSaved || savedSaysCubic);
            boolean expected = generator || (type && !excluded) || (savedCC && !excluded) || (savedCC && !forced)
                    || (ccWorldInfo && !excluded) || (notExcluded && !excluded) || always;
            assertEquals("case " + bits, expected, BlockStateLimit.opensCubic(generator, type,
                    hasSaved ? savedSaysCubic : null, world, excluded, forced, notExcluded, always));
        }
    }

    @Test
    public void theStartIsRefusedWithEveryDimensionNamed() {
        java.util.List<String> named = java.util.Arrays.asList(
                BlockStateLimit.named(-1, BlockStateLimit.EXCLUDED),
                BlockStateLimit.named(77, BlockStateLimit.SAVED_NOT_CUBIC));
        assertNull("no dimension at fault", BlockStateLimit.startRefusal(java.util.Collections.emptyList(), 65_535, "pack:top"));
        assertNull("no block id above the game's cap", BlockStateLimit.startRefusal(named, 4_095, "pack:last"));
        String refusal = BlockStateLimit.startRefusal(named, 4_457, "pack:high");
        assertNotNull(refusal);
        assertTrue(refusal, refusal.startsWith("Cubature cannot start: block ids reach 4457 (pack:high)"));
        assertTrue(refusal, refusal.contains("dimension -1 (" + BlockStateLimit.EXCLUDED + "), dimension 77 ("
                + BlockStateLimit.SAVED_NOT_CUBIC + "). Make them cubic, or remove mods"));
        assertTrue(refusal, refusal.endsWith("Nothing was written."));
    }

    @Test
    public void aServerThatHasJustStartedIsStoppedWithEveryDimensionNamed() {
        java.util.List<String> named = java.util.Arrays.asList(
                BlockStateLimit.named(78, BlockStateLimit.EXCLUDED),
                BlockStateLimit.named(79, BlockStateLimit.OPENED_NOT_CUBIC));
        assertNull("no dimension at fault", BlockStateLimit.stopAfterStart(java.util.Collections.emptyList(), 65_535, "pack:top"));
        assertNull("no block id above the game's cap", BlockStateLimit.stopAfterStart(named, 4_095, "pack:last"));
        String stop = BlockStateLimit.stopAfterStart(named, 4_457, "pack:high");
        assertNotNull(stop);
        assertTrue(stop, stop.startsWith("Cubature stops the server it has just started: block ids reach 4457 (pack:high)"));
        assertTrue(stop, stop.contains("dimension 78 (" + BlockStateLimit.EXCLUDED + "), dimension 79 ("
                + BlockStateLimit.OPENED_NOT_CUBIC + "). Make them cubic, or remove mods"));
        assertFalse("its worlds were made, and are saved", stop.contains("Nothing was written"));
        assertTrue(stop, stop.endsWith("The worlds that are open are saved as any stop saves them."));
    }

    @Test
    public void aWorldCubatureNeverSawIsRefusedByItsDimension() {
        assertNull(BlockStateLimit.unseenRefusal(79, 4_095, "pack:last"));
        String refusal = BlockStateLimit.unseenRefusal(79, 4_457, "pack:high");
        assertNotNull(refusal);
        assertTrue(refusal, refusal.startsWith("Cubature cannot start without dimension 79 being cubic"));
        assertTrue(refusal, refusal.contains("4457 (pack:high)") && refusal.contains("without the event"));
        assertTrue(refusal, refusal.endsWith("Dimension 79 is not saved by this stop."));
    }

    @Test
    public void aRunningServerSaysWhatItDidAboutADimensionThatIsNotCubic() {
        String warned = BlockStateLimit.registeredWhileRunning(78, BlockStateLimit.EXCLUDED, 4_457);
        assertTrue(warned, warned.startsWith("Cubature: dimension 78 was registered while the server runs and would "
                + "not be cubic (" + BlockStateLimit.EXCLUDED + ")"));
        assertTrue(warned, warned.contains("4457") && warned.contains("travel into it is refused"));
        assertFalse("a running server is not stopped", warned.contains("cannot start") || warned.contains("stops"));
        String moved = BlockStateLimit.movedOut(77, 4_457);
        assertTrue(moved, moved.contains("dimension 77") && moved.contains("4457")
                && moved.endsWith("so you were moved to the overworld."));
        String logged = BlockStateLimit.openedWhileRunning(77, 4_457, "pack:high");
        assertTrue(logged, logged.contains("unloads it once it is empty"));
    }

    @Test
    public void theServerRunsFromItsStartToItsStop() {
        BlockStateLimit.serverStopped();
        assertFalse(BlockStateLimit.serverRunning());
        BlockStateLimit.serverStarted();
        assertTrue(BlockStateLimit.serverRunning());
        BlockStateLimit.serverStopped();
        assertFalse(BlockStateLimit.serverRunning());
    }

    @Test
    public void whatIsSaidOfADimensionThatIsNotCubicNamesIt() {
        String told = BlockStateLimit.travelRefusal(77, 4_457);
        assertTrue(told, told.contains("dimension 77") && told.contains("4457") && told.contains("travel there is refused"));
        String logged = BlockStateLimit.openedWhileRunning(77, 4_457, "pack:high");
        assertTrue(logged, logged.contains("Dimension 77") && logged.contains("pack:high")
                && logged.contains("The server and its other worlds go on"));
        assertFalse("a running server is not told it cannot start", logged.contains("cannot start"));
    }

    @Test
    public void theGamesOwnBlocksLeaveEveryWorldOpen() {
        Block highest = BlockStateLimit.highestBlock();
        assertNotNull(highest);
        assertEquals(255, Block.getIdFromBlock(highest));
        assertNull(BlockStateLimit.refusal(false, 0, Block.getIdFromBlock(highest), String.valueOf(highest.getRegistryName())));
    }

    @Test
    public void theGameAloneFits() {
        int highest = BlockStateLimit.highestId(Block.BLOCK_STATE_IDS);
        assertTrue(highest > 0);
        assertTrue(BlockStateLimit.fits(highest));
    }
}
