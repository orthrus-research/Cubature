package io.github.opencubicchunks.cubicchunks.core.world.chunkloader;

import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.util.math.ChunkPos;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import javax.annotation.ParametersAreNonnullByDefault;

/**
 * Which cubes one chunk loading ticket forces. A cube is forced either because a mod asked for it by position, or
 * because the mod forced its column through Forge and the cube was taken with the column. Both are kept by column,
 * which is what is saved; the cubes asked for by position are also kept in the order they were asked for, which is
 * what the ticket's cube depth counts and what decides which cube goes first when the depth is exceeded.
 */
@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
public final class ForcedCubeRecord {

    private final LinkedHashSet<CubePos> asked = new LinkedHashSet<>();
    private Map<ChunkPos, IntSet> byColumn = new HashMap<>();

    /** A mod asked for this cube by position. Asking again moves nothing: the cube keeps its place in the order. */
    public void ask(CubePos pos) {
        byColumn.computeIfAbsent(pos.chunkPos(), column -> new IntOpenHashSet(32)).add(pos.getY());
        asked.add(pos);
    }

    /** The cube is no longer forced, however it came to be. */
    public void drop(CubePos pos) {
        asked.remove(pos);
        IntSet cubes = byColumn.get(pos.chunkPos());
        if (cubes != null) {
            cubes.remove(pos.getY());
            if (cubes.isEmpty()) {
                byColumn.remove(pos.chunkPos());
            }
        }
    }

    /** The cubes taken with a forced column. Cubes of that column asked for by position stay asked for. */
    public void setColumn(ChunkPos column, IntSet cubeYs) {
        byColumn.put(column, cubeYs);
        for (CubePos pos : asked) {
            if (pos.getX() == column.x && pos.getZ() == column.z) {
                cubeYs.add(pos.getY());
            }
        }
    }

    /** The column was unforced: none of its cubes is forced any more, asked for by position or not. */
    public void clearColumn(ChunkPos column) {
        byColumn.remove(column);
        asked.removeIf(pos -> pos.getX() == column.x && pos.getZ() == column.z);
    }

    /** Replaces the whole record, as when it is read from the save. Nothing in it counts as asked for by position. */
    public void setAll(Map<ChunkPos, IntSet> cubesByColumn) {
        byColumn = cubesByColumn;
        asked.clear();
    }

    /** Every forced cube, by column. */
    public Map<ChunkPos, IntSet> byColumn() {
        return Collections.unmodifiableMap(byColumn);
    }

    /** The cubes asked for by position, oldest first. */
    public Set<CubePos> asked() {
        return Collections.unmodifiableSet(asked);
    }
}
