/*
 *  This file is part of Cubic Chunks Mod, licensed under the MIT License (MIT).
 *
 *  Copyright (c) 2015-2021 OpenCubicChunks
 *  Copyright (c) 2015-2021 contributors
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

import io.github.opencubicchunks.cubicchunks.api.util.Coords;
import io.github.opencubicchunks.cubicchunks.api.world.CubeDataEvent;
import io.github.opencubicchunks.cubicchunks.api.world.IColumn;
import io.github.opencubicchunks.cubicchunks.api.world.IHeightMap;
import io.github.opencubicchunks.cubicchunks.core.CubicChunks;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.ICubicWorldInternal;
import io.github.opencubicchunks.cubicchunks.core.lighting.ILightingManager;
import io.github.opencubicchunks.cubicchunks.core.world.ClientHeightMap;
import io.github.opencubicchunks.cubicchunks.core.world.ServerHeightMap;
import io.github.opencubicchunks.cubicchunks.core.world.change.SurfaceReduction;
import io.github.opencubicchunks.cubicchunks.core.world.IColumnInternal;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.block.Block;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagString;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.NextTickListEntry;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.event.world.ChunkDataEvent;
import net.minecraftforge.fml.common.FMLCommonHandler;

import javax.annotation.ParametersAreNonnullByDefault;
import java.util.ArrayList;
import java.util.List;

import static net.minecraftforge.common.MinecraftForge.EVENT_BUS;

@MethodsReturnNonnullByDefault
@ParametersAreNonnullByDefault
class IONbtWriter {

    /** A cube with no blocks, which format 2 says outright rather than by leaving its sections out. */
    static final String EMPTY = "Empty";
    
    static NBTTagCompound write(Chunk column) {
        NBTTagCompound columnNbt = new NBTTagCompound();
        NBTTagCompound level = new NBTTagCompound();
        columnNbt.setTag("Level", level);
        columnNbt.setInteger("DataVersion", FMLCommonHandler.instance().getDataFixer().version);
        FMLCommonHandler.instance().getDataFixer().writeVersionData(columnNbt);
        writeBaseColumn(column, level);
        writeBiomes(column, level);
        writeOpacityIndex(column, level);
        writeSurfaceRecords(column, level);
        EVENT_BUS.post(new ChunkDataEvent.Save(column, columnNbt));
        return columnNbt;
    }

    static NBTTagCompound write(final Cube cube) {
        NBTTagCompound cubeNbt = new NBTTagCompound();
        //Added to preserve compatibility with vanilla NBT chunk format.
        NBTTagCompound level = new NBTTagCompound();
        cubeNbt.setTag("Level", level);
        cubeNbt.setInteger("DataVersion", FMLCommonHandler.instance().getDataFixer().version);
        FMLCommonHandler.instance().getDataFixer().writeVersionData(cubeNbt);
        writeBaseCube(cube, level);
        writeBlocks(cube, level);
        writeWords(cube, level);
        writeEntities(cube, level);
        writeTileEntities(cube, level);
        writeScheduledTicks(cube, level);
        writeLightingInfo(cube, level);
        writeBiomes(cube, level);
        writeModData(cube, cubeNbt);
        return cubeNbt;
    }

    private static void writeBaseColumn(Chunk column, NBTTagCompound nbt) {// coords
        nbt.setInteger("x", column.x);
        nbt.setInteger("z", column.z);

        // column properties
        nbt.setByte("v", (byte) 1);
        nbt.setLong("InhabitedTime", column.getInhabitedTime());

        if (column.getCapabilities() != null) {
            try {
                nbt.setTag("ForgeCaps", column.getCapabilities().serializeNBT());
            } catch (Exception exception) {
                CubicChunks.LOGGER.error("A capability provider has thrown an exception trying to write state. It will not persist. "
                                + "Report this to the mod author", exception);
            }
        }
    }

    private static void writeBiomes(Chunk column, NBTTagCompound nbt) {// biomes
        nbt.setByteArray("Biomes", column.getBiomeArray().clone());
    }

    /** The key of a column's surface records (Design F): cube Y, then the record's high and low halves, per cube. */
    static final String SURFACE_RECORDS = "cubature:surfaceRecords";
    /** The key of a cube's surface record (Design F); absent when it has none. */
    static final String SURFACE_RECORD = "cubature:surfaceRecord";

    private static void writeSurfaceRecords(Chunk column, NBTTagCompound nbt) {
        it.unimi.dsi.fastutil.ints.Int2LongMap records = ((IColumnInternal) column).getSurfaceRecords();
        if (records.isEmpty()) return;
        int[] data = new int[records.size() * 3];
        int i = 0;
        for (it.unimi.dsi.fastutil.ints.Int2LongMap.Entry e : records.int2LongEntrySet()) {
            data[i++] = e.getIntKey();
            data[i++] = (int) (e.getLongValue() >>> 32);
            data[i++] = (int) e.getLongValue();
        }
        nbt.setIntArray(SURFACE_RECORDS, data);
    }

    private static void writeOpacityIndex(Chunk column, NBTTagCompound nbt) {// light index
        IHeightMap hmap = ((IColumn) column).getOpacityIndex();
        if (hmap instanceof ServerHeightMap) {
            nbt.setByteArray("OpacityIndex", ((ServerHeightMap) hmap).getData());
        } else {
            nbt.setByteArray("OpacityIndexClient", ((ClientHeightMap) hmap).getData());
        }
    }

    private static void writeBaseCube(Cube cube, NBTTagCompound cubeNbt) {
        cubeNbt.setByte("v", (byte) CubeSectionCodec.FORMAT);

        // coords
        cubeNbt.setInteger("x", cube.getX());
        cubeNbt.setInteger("y", cube.getY());
        cubeNbt.setInteger("z", cube.getZ());

        // save the worldgen stage and the target stage
        cubeNbt.setBoolean("populated", cube.isPopulated());
        cubeNbt.setBoolean("isSurfaceTracked", cube.isSurfaceTracked());
        if (cube.getSurfaceRecord() != 0) cubeNbt.setLong(SURFACE_RECORD, cube.getSurfaceRecord());
        cubeNbt.setBoolean("fullyPopulated", cube.isFullyPopulated());
        // the change bus: the cube's latest change, absent until it has one (older builds ignore both tags)
        if (cube.getEditVersion() != 0) {
            cubeNbt.setLong("editVersion", cube.getEditVersion());
            NBTTagList causes = new NBTTagList();
            for (ResourceLocation cause : cube.getEditCauses()) {
                causes.appendTag(new NBTTagString(cause.toString()));
            }
            cubeNbt.setTag("editCauses", causes);
        }
        // the generation baseline: absent until settling ends; an all-absent one saves as its hash alone
        int[] baseline = cube.getBaseline();
        if (baseline != null) {
            cubeNbt.setLong("baselineHash", SurfaceReduction.hash(baseline));
            if (!SurfaceReduction.isEmpty(baseline)) {
                cubeNbt.setIntArray("baseline", baseline);
            }
        }

        cubeNbt.setBoolean("initLightDone", cube.isInitialLightingDone());

        if (cube.getCapabilities() != null) {
            try {
                cubeNbt.setTag("ForgeCaps", cube.getCapabilities().serializeNBT());
            } catch (Exception exception) {
                CubicChunks.LOGGER.error("A capability provider has thrown an exception trying to write state. It will not persist. "
                        + "Report this to the mod author", exception);
            }
        }
    }

    private static void writeBlocks(Cube cube, NBTTagCompound cubeNbt) {
        ExtendedBlockStorage ebs = cube.getStorage();
        if (ebs == null) {
            // said outright, so that a cube whose blocks are missing is never read as one with none
            cubeNbt.setBoolean(EMPTY, true);
            return;
        }
        NBTTagList sectionList = new NBTTagList();
        sectionList.appendTag(CubeSectionCodec.write(ebs, cube.getWorld().provider.hasSkyLight()));
        cubeNbt.setTag("Sections", sectionList);
    }

    /**
     * The block words, as {@code Words}: absent when every word is zero. Beside the sections, not in them, as a cube
     * without block storage can still hold words. A compacted copy: the save never shares the live words, which take
     * the compacted form too when it is smaller. On the world thread, as every cube save is written.
     */
    static void writeWords(Cube cube, NBTTagCompound cubeNbt) {
        io.github.opencubicchunks.cubicchunks.core.world.cube.WordArray words = cube.getWords();
        if (words != null && !words.allZero()) {
            cubeNbt.setTag("Words", words.toNbtCompacting());
        }
    }

    private static void writeEntities(Cube cube, NBTTagCompound cubeNbt) {// entities
        cube.getEntityContainer().writeToNbt(cubeNbt, "Entities", entity -> {
            // make sure this entity is really in the chunk
            int cubeX = Coords.getCubeXForEntity(entity);
            int cubeY = Coords.getCubeYForEntity(entity);
            int cubeZ = Coords.getCubeZForEntity(entity);
            if (cubeX != cube.getX() || cubeY != cube.getY() || cubeZ != cube.getZ()) {
                CubicChunks.LOGGER.warn(String.format("Saved entity %s in cube (%d,%d,%d) to cube (%d,%d,%d)! Entity thinks its in (%d,%d,%d)",
                        entity.getClass().getName(),
                        cubeX, cubeY, cubeZ,
                        cube.getX(), cube.getY(), cube.getZ(),
                        entity.chunkCoordX, entity.chunkCoordY, entity.chunkCoordZ
                ));
            }
        });
    }

    private static void writeTileEntities(Cube cube, NBTTagCompound cubeNbt) {// tile entities
        NBTTagList nbtTileEntities = new NBTTagList();
        cubeNbt.setTag("TileEntities", nbtTileEntities);
        for (TileEntity blockEntity : cube.getTileEntityMap().values()) {
            NBTTagCompound nbtTileEntity = new NBTTagCompound();
            blockEntity.writeToNBT(nbtTileEntity);
            nbtTileEntities.appendTag(nbtTileEntity);
        }
    }

    private static void writeScheduledTicks(Cube cube, NBTTagCompound cubeNbt) {// scheduled block ticks
        Iterable<NextTickListEntry> scheduledTicks = getScheduledTicks(cube);
        long time = cube.getWorld().getTotalWorldTime();

        NBTTagList nbtTicks = new NBTTagList();
        cubeNbt.setTag("TileTicks", nbtTicks);
        for (NextTickListEntry scheduledTick : scheduledTicks) {
            NBTTagCompound nbtScheduledTick = new NBTTagCompound();
            ResourceLocation resourcelocation = Block.REGISTRY.getNameForObject(scheduledTick.getBlock());
            nbtScheduledTick.setString("i", resourcelocation.toString());
            nbtScheduledTick.setInteger("x", scheduledTick.position.getX());
            nbtScheduledTick.setInteger("y", scheduledTick.position.getY());
            nbtScheduledTick.setInteger("z", scheduledTick.position.getZ());
            nbtScheduledTick.setInteger("t", (int) (scheduledTick.scheduledTime - time));
            nbtScheduledTick.setInteger("p", scheduledTick.priority);
            nbtTicks.appendTag(nbtScheduledTick);
        }
    }

    private static void writeLightingInfo(Cube cube, NBTTagCompound cubeNbt) {
        ILightingManager lightingManager = ((ICubicWorldInternal) cube.getWorld()).getLightingManager();
        cubeNbt.setString("LightingInfoType", lightingManager.getId());
        NBTTagCompound lightingInfo = new NBTTagCompound();
        cubeNbt.setTag("LightingInfo", lightingInfo);
        lightingManager.writeToNbt(cube, lightingInfo);
    }

    private static void writeModData(Cube cube, NBTTagCompound level) {
        EVENT_BUS.post(new CubeDataEvent.Save(cube, level));
    }

    private static void writeBiomes(Cube cube, NBTTagCompound nbt) {// biomes
        byte[] biomes = cube.getBiomeArray();
        if (biomes != null)
            nbt.setByteArray("Biomes3D", biomes.clone());
    }

    private static List<NextTickListEntry> getScheduledTicks(Cube cube) {
        ArrayList<NextTickListEntry> out = new ArrayList<>();

        // make sure this is a server, otherwise don't save these, writing to client cache
        if (!(cube.getWorld() instanceof WorldServer)) {
            return out;
        }
        WorldServer worldServer = cube.getWorld();

        out.addAll(((ICubicWorldInternal.Server) worldServer).getScheduledTicks().getForCube(cube.getCoords()));
        out.addAll(((ICubicWorldInternal.Server) worldServer).getThisTickScheduledTicks().getForCube(cube.getCoords()));
        // the ticks that wait for the cube to run belong to it as much as the scheduled ones
        out.addAll(((ICubicWorldInternal.Server) worldServer).getWaitingTicks(cube.getCoords()));

        return out;
    }
}
