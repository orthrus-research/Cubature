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
package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.world.word.BlockWords;
import io.github.opencubicchunks.cubicchunks.core.world.WorldSavedCubicChunksData;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import io.github.opencubicchunks.cubicchunks.core.world.cube.WordArray;
import net.minecraft.init.Bootstrap;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.chunk.NibbleArray;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Random;

/**
 * Block words in a cube's save: the Words compound as the writer and reader handle it, through the region storage and
 * back, and the world marker that refuses a world saved before words.
 */
public class TestCubeWordsSave {

    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @BeforeClass public static void bootstrap() { Bootstrap.register(); }

    private static final int[] WIDTHS = {0, 1, 2, 4, 8, 16, 32};

    private static Cube cube(CubePos pos) {
        return new Cube(null, null, null, pos, null, null, new HashMap<>(), null) { };
    }

    private static int[] randomWords(int bits, long seed) {
        Random random = new Random(seed);
        int distinct = bits == 0 ? 1 : bits == 32 ? WordArray.SIZE : bits == 16 ? WordArray.MOST_AT_16 : 1 << bits;
        int[] values = new int[distinct];
        for (int v = 0; v < distinct; v++) values[v] = bits == 0 ? 11 : random.nextInt();
        int[] words = new int[WordArray.SIZE];
        for (int i = 0; i < words.length; i++) words[i] = values[i < distinct ? i : random.nextInt(distinct)];
        return words;
    }

    @Test public void anAllZeroCubeSavesNoWordsKey() {
        Cube never = cube(new CubePos(0, 0, 0));
        NBTTagCompound level = new NBTTagCompound();
        IONbtWriter.writeWords(never, level);
        assertFalse(level.hasKey("Words"));

        Cube cleared = cube(new CubePos(0, 1, 0));
        cleared.setWord(5, 77);
        cleared.setWord(5, 0);
        level = new NBTTagCompound();
        IONbtWriter.writeWords(cleared, level);
        assertFalse("set, then all zero again", level.hasKey("Words"));

        Cube read = cube(new CubePos(0, 2, 0));
        IONbtReader.readWords(new NBTTagCompound(), read);
        assertNull("absent reads as every word zero", read.getWords());
    }

    /**
     * Words that went wide while played, past 256 values to 32 bits, and then back to three: the save writes the
     * narrow form and the live words take it too, so a cube does not stay wide for the rest of its life. What the save
     * holds is not shared with them.
     */
    @Test public void aSaveNarrowsWordsThatWentWideAndBack() {
        Cube cube = cube(new CubePos(4, 4, 4));
        for (int i = 0; i < 300; i++) cube.setWord(i, 1000 + i);
        assertEquals("past 256 values, live words go to 32 bits", 32, cube.getWords().bits());
        for (int i = 3; i < 300; i++) cube.setWord(i, 0);
        assertEquals("zeroing alone narrows nothing", 32, cube.getWords().bits());

        NBTTagCompound level = new NBTTagCompound();
        IONbtWriter.writeWords(cube, level);
        assertEquals("three values and zero fit in 2 bits", 2, cube.getWords().bits());
        assertEquals("the save is as narrow", 2, level.getCompoundTag("Words").getByte("B"));
        int[] expected = new int[WordArray.SIZE];
        expected[0] = 1000; expected[1] = 1001; expected[2] = 1002;
        assertArrayEquals("the live words read the same", expected, cube.getWords().toArray());

        cube.setWord(0, 5);
        cube.setWord(7, 6);
        Cube read = cube(new CubePos(4, 5, 4));
        IONbtReader.readWords(level, read);
        assertArrayEquals("changing the live words after the save leaves the save alone", expected, read.getWords().toArray());

        NBTTagCompound again = new NBTTagCompound();
        IONbtWriter.writeWords(cube, again);
        assertEquals("a second save of the same form keeps the width", 4, cube.getWords().bits());
    }

    /** Live words of 257 to 1,024 values stay at 32 bits through a save: at 16 the next set would widen them again. */
    @Test public void aSaveLeavesWordsWideThatWouldNarrowOnlyTo16Bits() {
        Cube cube = cube(new CubePos(4, 6, 4));
        for (int i = 0; i < 300; i++) cube.setWord(i, 1000 + i);
        NBTTagCompound level = new NBTTagCompound();
        IONbtWriter.writeWords(cube, level);
        assertEquals("the save is at 16 bits", 16, level.getCompoundTag("Words").getByte("B"));
        assertEquals("the live words stay at 32", 32, cube.getWords().bits());
    }

    /**
     * Random words at every width, written as the writer writes them into region storage, the storage closed and
     * opened again, and every one of the 4,096 words of every cube compared. The live words change after the save
     * was taken, as a cube goes on being played while its write waits; the save keeps what it took.
     */
    @Test public void randomWordsSurviveRegionStorageAndReopening() throws IOException {
        Path path = temporary.newFolder().toPath();
        int[][] expected = new int[WIDTHS.length][];
        try (RegionsCubeStorage storage = new RegionsCubeStorage(path)) {
            for (int w = 0; w < WIDTHS.length; w++) {
                Cube cube = cube(new CubePos(w, -w, 3 * w));
                int[] words = randomWords(WIDTHS[w], 1000 + w);
                for (int i = 0; i < words.length; i++) cube.setWord(i, words[i]);
                expected[w] = words;
                NBTTagCompound level = new NBTTagCompound();
                IONbtWriter.writeWords(cube, level);
                NBTTagCompound root = new NBTTagCompound();
                root.setTag("Level", level);
                for (int i = 0; i < words.length; i++) cube.setWord(i, ~words[i]); // played on while the write waits
                storage.writeCube(cube.getCoords(), root);
            }
            storage.flush();
        }
        try (RegionsCubeStorage reopened = new RegionsCubeStorage(path)) {
            for (int w = 0; w < WIDTHS.length; w++) {
                CubePos pos = new CubePos(w, -w, 3 * w);
                NBTTagCompound root = reopened.readCube(pos);
                assertNotNull(root);
                Cube loaded = cube(pos);
                IONbtReader.readWords(root.getCompoundTag("Level"), loaded);
                int[] actual = new int[WordArray.SIZE];
                for (int i = 0; i < actual.length; i++) actual[i] = loaded.getWord(i);
                assertArrayEquals("width " + WIDTHS[w], expected[w], actual);
            }
        }
    }

    /** A plausible stone-and-ore cube's section, as the writer makes it. */
    private static NBTTagCompound section(long seed) {
        Random random = new Random(seed);
        NBTTagCompound section = new NBTTagCompound();
        byte[] blocks = new byte[4096];
        NibbleArray data = new NibbleArray();
        for (int i = 0; i < 4096; i++) {
            boolean ore = random.nextInt(10) == 0;
            blocks[i] = (byte) (ore ? 15 : 1); // iron ore or stone
            data.setIndex(i, ore ? 0 : random.nextInt(4) == 0 ? random.nextInt(7) : 0);
        }
        section.setByteArray("Blocks", blocks);
        section.setByteArray("Data", data.getData());
        section.setByteArray("BlockLight", new byte[2048]);
        section.setByteArray("SkyLight", new byte[2048]);
        return section;
    }

    private static int[] sizes(NBTTagCompound root) throws IOException {
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        CompressedStreamTools.write(root, new DataOutputStream(raw));
        ByteArrayOutputStream gz = new ByteArrayOutputStream();
        CompressedStreamTools.writeCompressed(root, gz);
        return new int[] {raw.size(), gz.size()};
    }

    /** Printed for the record: a cube's save with and without words, raw and as compressed for region storage. */
    @Test public void saveSizeWithAndWithoutWords() throws IOException {
        StringBuilder line = new StringBuilder("Cube save bytes (raw/gzip):");
        for (String kind : new String[] {"none", "ore bands 4b on 10%", "random 32b"}) {
            Cube cube = cube(new CubePos(0, 0, 0));
            Random random = new Random(7);
            NBTTagCompound section = section(3);
            byte[] blocks = section.getByteArray("Blocks");
            for (int i = 0; i < 4096; i++) {
                if (kind.startsWith("ore") && blocks[i] == 15) cube.setWord(i, random.nextInt(10));
                if (kind.startsWith("random")) cube.setWord(i, random.nextInt());
            }
            NBTTagCompound level = new NBTTagCompound();
            // Sections in the old layout: only the share the words add is measured.
            level.setByte("v", (byte) 1);
            NBTTagList sections = new NBTTagList();
            sections.appendTag(section);
            level.setTag("Sections", sections);
            IONbtWriter.writeWords(cube, level);
            NBTTagCompound root = new NBTTagCompound();
            root.setTag("Level", level);
            int[] size = sizes(root);
            line.append(" ").append(kind).append("=").append(size[0]).append("/").append(size[1]);
        }
        System.out.println(line);
    }

    // The world marker.

    /** A new cubic world's data as the game makes it. */
    private static WorldSavedCubicChunksData made(boolean cubic) {
        return new WorldSavedCubicChunksData("cubicChunksData", cubic, 0, 256);
    }

    @Test public void theMarkerRoundTripsAndOnlyANewWorldStartsWithIt() {
        WorldSavedCubicChunksData made = made(true);
        assertEquals(BlockWords.FORMAT, made.cubatureFormat);
        NBTTagCompound saved = made.writeToNBT(new NBTTagCompound());
        assertEquals(2, saved.getInteger("cubatureFormat"));
        WorldSavedCubicChunksData read = new WorldSavedCubicChunksData("cubicChunksData");
        read.readFromNBT(saved);
        assertEquals(2, read.cubatureFormat);

        WorldSavedCubicChunksData column = made(false);
        assertFalse("a column world is not marked", column.writeToNBT(new NBTTagCompound()).hasKey("cubatureFormat"));
    }

    @Test public void worldsWithoutTheMarkerAreRefusedBeforeAnythingIsWritten() throws IOException {
        // As an earlier build saved it: no cubatureFormat.
        NBTTagCompound old = new NBTTagCompound();
        old.setInteger("minHeight", 0);
        old.setInteger("maxHeight", 256);
        old.setBoolean("isCubicChunks", true);
        old.setString("compatibilityGeneratorType", "cubicchunks:default");
        old.setString("storageFormat", "cubicchunks:anvil3d");
        WorldSavedCubicChunksData earlier = new WorldSavedCubicChunksData("cubicChunksData");
        earlier.readFromNBT(old);
        assertEquals(0, earlier.cubatureFormat);
        String refusal = WorldSavedCubicChunksData.refusal(earlier, true, true);
        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("Cubature format 0") && refusal.contains("left untouched"));

        assertNull("a column world is not Cubature's to refuse", WorldSavedCubicChunksData.refusal(earlier, false, true));
        assertNull("a new world", WorldSavedCubicChunksData.refusal(null, true, false));
        assertNotNull("a world played without Cubature", WorldSavedCubicChunksData.refusal(null, true, true));
        WorldSavedCubicChunksData newer = new WorldSavedCubicChunksData("cubicChunksData");
        newer.cubatureFormat = 3;
        assertNotNull("a newer format", WorldSavedCubicChunksData.refusal(newer, true, true));
        WorldSavedCubicChunksData current = made(true);
        assertNull(WorldSavedCubicChunksData.refusal(current, true, true));

        Path dimension = temporary.newFolder().toPath();
        assertFalse(WorldSavedCubicChunksData.hasTerrain(dimension));
        Files.createDirectories(dimension.resolve("region3d"));
        assertFalse("an empty folder", WorldSavedCubicChunksData.hasTerrain(dimension));
        Files.write(dimension.resolve("region3d").resolve("0.0.0.3dr"), new byte[] {1});
        assertTrue(WorldSavedCubicChunksData.hasTerrain(dimension));
    }

    @Test
    public void aRunningServerIsNotStoppedForAWorldItDoesNotOpenAndSaysWhatItDidInstead() {
        WorldSavedCubicChunksData earlier = new WorldSavedCubicChunksData("cubicChunksData");
        earlier.cubatureFormat = 0;
        String refusal = WorldSavedCubicChunksData.refusal(earlier, true, true);
        assertNotNull(refusal);
        String logged = WorldSavedCubicChunksData.openedWhileRunning(77, refusal);
        assertTrue(logged, logged.startsWith("Dimension 77 opened while the server runs and Cubature cannot open it as "
                + "a cubic world: " + refusal));
        assertTrue(logged, logged.contains("with its saving turned off") && logged.contains("refuses travel into it")
                && logged.contains("unloads it once it is empty"));
        assertTrue(logged, logged.endsWith("The server and its other worlds go on."));
        assertFalse("a running server is not told it cannot start", logged.contains("cannot start"));
        String told = WorldSavedCubicChunksData.travelRefusal(77);
        assertTrue(told, told.startsWith("Cubature: dimension 77 ") && told.endsWith("so travel there is refused."));
        String moved = WorldSavedCubicChunksData.movedOut(77);
        assertTrue(moved, moved.startsWith("Cubature: dimension 77 ") && moved.endsWith("so you were moved to the overworld."));
        assertFalse("neither speaks of block ids, which have no part in it", told.contains("block id") || moved.contains("block id"));
    }

    @Test
    public void aStartRefusedForItsSavesNamesEachDimensionWithItsOwnReasonAndSaysNothingWasWritten() {
        WorldSavedCubicChunksData earlier = new WorldSavedCubicChunksData("cubicChunksData");
        earlier.cubatureFormat = 1;
        WorldSavedCubicChunksData newer = new WorldSavedCubicChunksData("cubicChunksData");
        newer.cubatureFormat = 3;
        String ofEarlier = WorldSavedCubicChunksData.refusal(earlier, true, true);
        String ofNewer = WorldSavedCubicChunksData.refusal(newer, true, true);
        String ofPlayed = WorldSavedCubicChunksData.refusal(null, true, true);
        java.util.SortedMap<Integer, String> one = new java.util.TreeMap<>();
        one.put(-1, ofEarlier);
        assertEquals(ofEarlier + " That world is dimension -1. The start is refused before anything is written, to that "
                + "world or to any other.", WorldSavedCubicChunksData.startRefusal(one));
        java.util.SortedMap<Integer, String> three = new java.util.TreeMap<>(one);
        three.put(77, ofPlayed);
        three.put(1, ofNewer);
        assertEquals(ofEarlier + " That world is dimension -1. " + ofNewer + " That world is dimension 1. " + ofPlayed
                + " That world is dimension 77. The start is refused before anything is written, to those worlds or to "
                + "any other.", WorldSavedCubicChunksData.startRefusal(three));
        // What the pass may refuse is what the check as a dimension opens refuses: a save that is not cubic is neither's.
        assertNull(WorldSavedCubicChunksData.refusal(earlier, false, true));
        assertNull(WorldSavedCubicChunksData.refusal(null, false, true));
    }

    @Test
    public void aDimensionRefusedAfterOthersOpenedInAStartIsNamedWithWhatBecomesOfThem() {
        WorldSavedCubicChunksData earlier = new WorldSavedCubicChunksData("cubicChunksData");
        String refusal = WorldSavedCubicChunksData.refusal(earlier, true, true);
        assertNotNull(refusal);
        String later = WorldSavedCubicChunksData.ofALaterDimension(-1, refusal);
        assertTrue(later, later.startsWith(refusal));
        assertTrue(later, later.endsWith("That world is dimension -1: nothing of it was written, and the worlds opened before "
                + "it are saved as any stop saves them."));
    }

    @Test
    public void cubesThisBuildCannotReadAreRefusedWithTheTextsOfTheCubeProvidersStops() {
        net.minecraft.util.ResourceLocation regions = RegionsCubeStorage.FORMAT;
        net.minecraft.util.ResourceLocation nowhere = new net.minecraft.util.ResourceLocation("cubiclab", "nowhere");
        java.util.function.Predicate<net.minecraft.util.ResourceLocation> known = regions::equals;
        assertNull(WorldSavedCubicChunksData.cubeRefusal(CubeSectionCodec.FORMAT, regions, known));
        assertNull("format 1 cubes are read and rewritten as they are saved", WorldSavedCubicChunksData.cubeRefusal(1, regions, known));
        assertEquals("this world holds cubes in format 3, newer than this build reads (2); open it with a newer build",
                WorldSavedCubicChunksData.cubeRefusal(CubeSectionCodec.FORMAT + 1, regions, known));
        assertEquals("the cube format is asked first", "this world holds cubes in format 3, newer than this build reads (2); "
                + "open it with a newer build", WorldSavedCubicChunksData.cubeRefusal(CubeSectionCodec.FORMAT + 1, nowhere, known));
        assertEquals("unsupported storage format \"cubiclab:nowhere\"",
                WorldSavedCubicChunksData.cubeRefusal(CubeSectionCodec.FORMAT, nowhere, known));
    }

    /**
     * A world saved in the RegionLib layout, under either name its record may hold, is refused with a reason that names
     * the old layout, even though both names stay registered; nothing selects that layout any more, and every new record
     * names cubature:regions.
     */
    @Test
    public void aRegionLibLayoutWorldIsRefusedWithAReasonNamingTheOldLayout() {
        net.minecraft.util.ResourceLocation cubature = io.github.opencubicchunks.cubicchunks.api.world.storage.StorageFormatProviderBase.DEFAULT;
        net.minecraft.util.ResourceLocation anvil3d = io.github.opencubicchunks.cubicchunks.api.world.storage.StorageFormatProviderBase.LEGACY_ANVIL3D;
        net.minecraft.util.ResourceLocation regions = RegionsCubeStorage.FORMAT;
        // As the game runs: the registry holds all three names.
        java.util.function.Predicate<net.minecraft.util.ResourceLocation> known =
                name -> name.equals(cubature) || name.equals(anvil3d) || name.equals(regions);

        // The record of a world Cubature 0.2.x saved in the RegionLib layout.
        NBTTagCompound saved = new NBTTagCompound();
        saved.setInteger("minHeight", 0);
        saved.setInteger("maxHeight", 256);
        saved.setBoolean("isCubicChunks", true);
        saved.setString("compatibilityGeneratorType", "cubicchunks:default");
        saved.setString("storageFormat", "cubicchunks:cubature");
        saved.setInteger("cubeFormat", CubeSectionCodec.FORMAT);
        saved.setInteger("cubatureFormat", BlockWords.FORMAT);
        WorldSavedCubicChunksData old = new WorldSavedCubicChunksData("cubicChunksData");
        old.readFromNBT(saved);
        assertNull("its Cubature format is current, so only its storage refuses it", WorldSavedCubicChunksData.refusal(old, true, true));
        String refusal = WorldSavedCubicChunksData.cubeRefusal(old.cubeFormat, old.storageFormat, known);
        assertEquals("this world is saved in the RegionLib layout (storage format cubicchunks:cubature, region2d/ and "
                + "region3d/), which this build no longer opens: Cubature saves worlds only as cubature:regions, and "
                + "nothing reads or converts the old layout. The world was left untouched; start a new world", refusal);
        assertEquals(WorldSavedCubicChunksData.regionLibRefusal(cubature), refusal);

        String ofAnvil3d = WorldSavedCubicChunksData.cubeRefusal(1, anvil3d, known);
        assertNotNull("anvil3d records name the RegionLib layout too", ofAnvil3d);
        assertTrue(ofAnvil3d, ofAnvil3d.contains("RegionLib layout (storage format cubicchunks:anvil3d"));
        saved.removeTag("storageFormat");
        old.readFromNBT(saved);
        assertEquals("a record with no storage format is the RegionLib layout's oldest", anvil3d, old.storageFormat);
        assertNotNull(WorldSavedCubicChunksData.cubeRefusal(old.cubeFormat, old.storageFormat, known));

        assertNull(WorldSavedCubicChunksData.cubeRefusal(CubeSectionCodec.FORMAT, regions, known));
        assertEquals(regions, WorldSavedCubicChunksData.REGIONS);
        for (boolean cubic : new boolean[] {true, false}) {
            WorldSavedCubicChunksData made = made(cubic);
            assertEquals("a new record, cubic or not, names cubature:regions", regions, made.storageFormat);
            assertNull("so a dimension that opens cubic from it is not refused",
                    WorldSavedCubicChunksData.cubeRefusal(made.cubeFormat, made.storageFormat, known));
        }
    }

    /**
     * A folder whose record names cubature:regions but which also holds the RegionLib layout (a restored or merged
     * folder) is refused by the check every world makes as it opens and the start makes for each dimension, before
     * anything is written, with a reason naming the layout. Before, that check passed it: the overworld's record was
     * rewritten and the regions storage then failed the start with an IOException. Nothing in the folder changes.
     */
    @Test
    public void aRegionsRecordBesideTheRegionLibLayoutIsRefusedBeforeAnythingIsWritten() throws IOException {
        WorldSavedCubicChunksData current = made(true);
        assertEquals(RegionsCubeStorage.FORMAT, current.storageFormat);
        for (String old : new String[] {"region3d", "region2d"}) {
            Path folder = temporary.newFolder().toPath();
            Files.createDirectories(folder.resolve("cubes"));
            Files.write(folder.resolve("cubes/0.0.0.region"), new byte[8192]);
            Files.createDirectories(folder.resolve(old));
            Files.write(folder.resolve(old).resolve(old.equals("region3d") ? "0.0.0.3dr" : "0.0.2dr"), new byte[] {1, 2, 3});
            java.util.Map<String, String> before = digests(folder);

            String refusal = WorldSavedCubicChunksData.refusal(current, true, folder);
            assertEquals("this world's folder holds cubes or columns in the RegionLib layout (" + old + "/) beside its "
                    + "cubature:regions record, which this build no longer opens: Cubature saves worlds only as "
                    + "cubature:regions, and nothing reads or converts the old layout. The world was left untouched; "
                    + "start a new world", refusal);
            assertEquals(refusal, WorldSavedCubicChunksData.layoutRefusal(folder));
            assertNull("a world that opens as the game's own is not Cubature's to refuse",
                    WorldSavedCubicChunksData.refusal(current, false, folder));
            assertEquals("nothing in the folder changed", before, digests(folder));
        }

        Path clean = temporary.newFolder().toPath();
        Files.createDirectories(clean.resolve("cubes"));
        Files.createDirectories(clean.resolve("region3d"));
        Files.createDirectories(clean.resolve("region2d"));
        assertNull("empty RegionLib folders are not the old layout", WorldSavedCubicChunksData.refusal(current, true, clean));
        assertNull("a new world", WorldSavedCubicChunksData.refusal(null, true, temporary.newFolder().toPath()));
        Path unrecorded = temporary.newFolder().toPath();
        Files.createDirectories(unrecorded.resolve("region3d"));
        Files.write(unrecorded.resolve("region3d/0.0.0.3dr"), new byte[] {1});
        String played = WorldSavedCubicChunksData.refusal(null, true, unrecorded);
        assertNotNull("terrain with no record is still refused as played without Cubature", played);
        assertTrue(played, played.startsWith("This world was played without Cubature"));
    }

    private static java.util.Map<String, String> digests(Path folder) throws IOException {
        java.util.Map<String, String> found = new java.util.TreeMap<>();
        try (java.util.stream.Stream<Path> files = Files.walk(folder)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                String key = folder.relativize(file).toString();
                found.put(key, Files.isDirectory(file) ? "dir" : java.util.Arrays.toString(Files.readAllBytes(file))
                        + '@' + Files.getLastModifiedTime(file).toMillis());
            }
        }
        return found;
    }
}
