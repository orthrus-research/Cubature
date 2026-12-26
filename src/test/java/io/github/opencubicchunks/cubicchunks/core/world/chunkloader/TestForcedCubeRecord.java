package io.github.opencubicchunks.cubicchunks.core.world.chunkloader;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import it.unimi.dsi.fastutil.ints.IntArraySet;
import it.unimi.dsi.fastutil.ints.IntSet;
import net.minecraft.util.math.ChunkPos;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

public class TestForcedCubeRecord {

    private static IntSet ys(int... cubeYs) {
        return new IntArraySet(cubeYs);
    }

    @Test public void cubesAskedForByPositionAreKeptInTheOrderTheyWereAskedFor() {
        ForcedCubeRecord record = new ForcedCubeRecord();
        record.ask(new CubePos(1, 300, 1));
        record.ask(new CubePos(1, -200, 1));
        record.ask(new CubePos(-4, 0, 9));
        record.ask(new CubePos(1, 300, 1));

        assertEquals(Arrays.asList(new CubePos(1, 300, 1), new CubePos(1, -200, 1), new CubePos(-4, 0, 9)),
                new ArrayList<>(record.asked()));
        assertEquals(ys(300, -200), record.byColumn().get(new ChunkPos(1, 1)));
        assertEquals(ys(0), record.byColumn().get(new ChunkPos(-4, 9)));
    }

    @Test public void aDroppedCubeLeavesBothTheOrderAndItsColumn() {
        ForcedCubeRecord record = new ForcedCubeRecord();
        record.ask(new CubePos(1, 5, 1));
        record.ask(new CubePos(1, 6, 1));
        record.drop(new CubePos(1, 5, 1));

        assertEquals(Arrays.asList(new CubePos(1, 6, 1)), new ArrayList<>(record.asked()));
        assertEquals(ys(6), record.byColumn().get(new ChunkPos(1, 1)));

        record.drop(new CubePos(1, 6, 1));
        assertTrue(record.asked().isEmpty());
        assertTrue("a column with no forced cube is not kept", record.byColumn().isEmpty());
    }

    @Test public void droppingAndAskingAgainPutsACubeLast() {
        ForcedCubeRecord record = new ForcedCubeRecord();
        record.ask(new CubePos(0, 1, 0));
        record.ask(new CubePos(0, 2, 0));
        record.drop(new CubePos(0, 1, 0));
        record.ask(new CubePos(0, 1, 0));

        assertEquals(Arrays.asList(new CubePos(0, 2, 0), new CubePos(0, 1, 0)), new ArrayList<>(record.asked()));
    }

    @Test public void cubesTakenWithAColumnAreForcedButNotCountedAsAskedFor() {
        ForcedCubeRecord record = new ForcedCubeRecord();
        record.setColumn(new ChunkPos(2, 2), ys(-1, 0, 1));

        assertEquals(ys(-1, 0, 1), record.byColumn().get(new ChunkPos(2, 2)));
        assertTrue(record.asked().isEmpty());
    }

    @Test public void settingAColumnDoesNotLoseACubeOfItAskedForByPosition() {
        ForcedCubeRecord record = new ForcedCubeRecord();
        record.ask(new CubePos(2, 40, 2));
        record.setColumn(new ChunkPos(2, 2), ys(0, 1));

        assertEquals(ys(0, 1, 40), record.byColumn().get(new ChunkPos(2, 2)));
        assertTrue(record.asked().contains(new CubePos(2, 40, 2)));
    }

    @Test public void anUnforcedColumnTakesItsCubesWithItAndLeavesOtherColumnsAlone() {
        ForcedCubeRecord record = new ForcedCubeRecord();
        record.ask(new CubePos(2, 40, 2));
        record.ask(new CubePos(3, 40, 2));
        record.setColumn(new ChunkPos(2, 2), ys(0, 1));
        record.clearColumn(new ChunkPos(2, 2));

        assertFalse(record.byColumn().containsKey(new ChunkPos(2, 2)));
        assertEquals(Arrays.asList(new CubePos(3, 40, 2)), new ArrayList<>(record.asked()));
        assertEquals(ys(40), record.byColumn().get(new ChunkPos(3, 2)));
    }

    @Test public void aRecordReadFromTheSaveForcesItsCubesAndCountsNoneAsAskedFor() {
        ForcedCubeRecord record = new ForcedCubeRecord();
        record.ask(new CubePos(9, 9, 9));
        Map<ChunkPos, IntSet> saved = new HashMap<>();
        saved.put(new ChunkPos(-3, 9), ys(-2, 0, 255));
        record.setAll(saved);

        assertEquals(saved, record.byColumn());
        assertTrue(record.asked().isEmpty());
    }

    @Test public void aReleasedTicketIsLeftWithNothing() {
        ForcedCubeRecord record = new ForcedCubeRecord();
        record.ask(new CubePos(1, 1, 1));
        record.setColumn(new ChunkPos(5, 5), ys(3));
        record.setAll(new HashMap<>());

        assertTrue(record.byColumn().isEmpty());
        assertTrue(record.asked().isEmpty());
    }
}
