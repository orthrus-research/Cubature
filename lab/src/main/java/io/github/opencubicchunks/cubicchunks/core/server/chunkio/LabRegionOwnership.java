package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import dev.orthlib.storage.io.IoFile;
import io.github.opencubicchunks.cubicchunks.core.server.CubeProviderServer;
import io.github.opencubicchunks.cubicchunks.lab.LabRegionsProbe;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.*;

/** Diagnostic-only observation of the region files a world's cubature:regions storage holds open; never changes them. */
public final class LabRegionOwnership {
    /** The world's storage's region files that are open now, as the lab probe saw them opened. */
    public static List<IoFile> files(CubeProviderServer provider) throws ReflectiveOperationException {
        AsyncBatchingCubeIO io = (AsyncBatchingCubeIO) provider.getCubeIO();
        if (!(io.storage instanceof RegionsCubeStorage)) throw new IllegalStateException("Not a cubature:regions storage: " + io.storage);
        Field field = RegionsCubeStorage.class.getDeclaredField("folder"); field.setAccessible(true);
        List<IoFile> open = new ArrayList<>();
        for (IoFile file : LabRegionsProbe.regionFiles((Path) field.get(io.storage))) if (file.isOpen()) open.add(file);
        if (open.isEmpty()) throw new IllegalStateException("No open region files observed (is the lab probe installed?)");
        return open;
    }
}
