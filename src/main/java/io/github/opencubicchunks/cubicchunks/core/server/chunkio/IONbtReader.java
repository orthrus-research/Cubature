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
import io.github.opencubicchunks.cubicchunks.api.world.IColumn;
import io.github.opencubicchunks.cubicchunks.api.world.IHeightMap;
import io.github.opencubicchunks.cubicchunks.core.CubicChunks;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.ICubicWorldInternal;
import io.github.opencubicchunks.cubicchunks.core.lighting.ILightingManager;
import io.github.opencubicchunks.cubicchunks.core.util.AddressTools;
import io.github.opencubicchunks.cubicchunks.core.world.ServerHeightMap;
import io.github.opencubicchunks.cubicchunks.core.world.change.SurfaceReduction;
import io.github.opencubicchunks.cubicchunks.core.world.IColumnInternal;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.block.Block;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.common.util.Constants;

import java.util.Arrays;

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

@MethodsReturnNonnullByDefault
@ParametersAreNonnullByDefault
public class IONbtReader {

    @Nullable
    static Chunk readColumn(World world, int x, int z, NBTTagCompound nbt) {
        NBTTagCompound level = nbt.getCompoundTag("Level");
        Chunk column = readBaseColumn(world, x, z, level);
        if (column == null) {
            return null;
        }
        readBiomes(level, column);
        readOpacityIndex(level, column);
        readSurfaceRecords(level, column);

        column.setModified(false); // its exactly the same as on disk so its not modified
        return column; // TODO: use Chunk, not IColumn, whenever possible
    }

    @Nullable
    private static Chunk readBaseColumn(World world, int x, int z, NBTTagCompound nbt) {// check the version number
        byte version = nbt.getByte("v");
        if (version != 1) {
            throw new IllegalArgumentException(String.format("Column has wrong version: %d", version));
        }

        // check the coords
        int xCheck = nbt.getInteger("x");
        int zCheck = nbt.getInteger("z");
        if (xCheck != x || zCheck != z) {
            CubicChunks.LOGGER
                    .warn(String.format("Column is corrupted! Expected (%d,%d) but got (%d,%d). Column will be regenerated.", x, z, xCheck, zCheck));
            return null;
        }

        // create the column
        Chunk column = new Chunk(world, x, z);

        // read the rest of the column properties
        column.setInhabitedTime(nbt.getLong("InhabitedTime"));

        if (column.getCapabilities() != null && nbt.hasKey("ForgeCaps")) {
            column.getCapabilities().deserializeNBT(nbt.getCompoundTag("ForgeCaps"));
        }
        return column;
    }

    private static void readBiomes(NBTTagCompound nbt, Chunk column) {// biomes
        System.arraycopy(nbt.getByteArray("Biomes"), 0, column.getBiomeArray(), 0, Cube.SIZE * Cube.SIZE);
    }

    private static void readSurfaceRecords(NBTTagCompound nbt, Chunk chunk) {
        int[] data = nbt.getIntArray(IONbtWriter.SURFACE_RECORDS);
        IColumnInternal column = (IColumnInternal) chunk;
        for (int i = 0; i + 2 < data.length; i += 3) {
            column.setSurfaceRecord(data[i], (long) data[i + 1] << 32 | data[i + 2] & 0xFFFFFFFFL);
        }
    }

    private static void readOpacityIndex(NBTTagCompound nbt, Chunk chunk) {// biomes
        IHeightMap hmap = ((IColumn) chunk).getOpacityIndex();
        ((ServerHeightMap) hmap).readData(nbt.getByteArray("OpacityIndex"));
    }

    @Nullable
    static Cube readCubeAsyncPart(Chunk column, final int cubeX, final int cubeY, final int cubeZ, NBTTagCompound nbt) {
        if (column.x != cubeX || column.z != cubeZ) {
            throw new IllegalArgumentException(String.format("Invalid column (%d, %d) for cube at (%d, %d, %d)",
                    column.x, column.z, cubeX, cubeY, cubeZ));
        }
        World world = column.getWorld();
        NBTTagCompound level = nbt.getCompoundTag("Level");
        Cube cube = readBaseCube(column, cubeX, cubeY, cubeZ, level, world);
        if (cube == null) {
            return null;
        }
        readBiomes(cube, level);
        readBlocks(level, world, cube);
        readWords(level, cube);

        return cube;
    }

    static void readCubeSyncPart(Cube cube, World world, NBTTagCompound nbt) {
        // a hack so that the Column won't try to get cube from CubeCache/CubeProvider.
        cube.getColumn().preCacheCube(cube);
        NBTTagCompound level = nbt.getCompoundTag("Level");
        readEntities(level, world, cube);
        readTileEntities(level, world, cube);
        readScheduledBlockTicks(level, world);
        readLightingInfo(cube, level, world);
        cube.markSaved(); // its exactly the same as on disk so its not modified
    }

    @Nullable
    private static Cube readBaseCube(Chunk column, int cubeX, int cubeY, int cubeZ, NBTTagCompound nbt, World world) {// check the version number
        byte version = nbt.getByte("v");
        if (version != CubeSectionCodec.FORMAT) {
            throw new IllegalArgumentException(String.format("Cube at CubePos:(%d, %d, %d) has cube format %d; this build reads only %d",
                    cubeX, cubeY, cubeZ, version, CubeSectionCodec.FORMAT));
        }

        // check the coordinates
        int xCheck = nbt.getInteger("x");
        int yCheck = nbt.getInteger("y");
        int zCheck = nbt.getInteger("z");
        if (xCheck != cubeX || yCheck != cubeY || zCheck != cubeZ) {
            // regenerating it would save new terrain over whatever the save holds there
            throw new IllegalStateException(String.format("Cube is corrupted! Expected (%d,%d,%d) but got (%d,%d,%d)",
                    cubeX, cubeY, cubeZ, xCheck, yCheck, zCheck));
        }

        // check against column
        assert cubeX == column.x && cubeZ == column.z :
                String.format("Cube is corrupted! Cube (%d,%d,%d) does not match column (%d,%d).", cubeX, cubeY, cubeZ, column.z,
                        column.z);


        // build the cube
        final Cube cube = new Cube(column, cubeY);

        // set the worldgen stage
        cube.setPopulated(nbt.getBoolean("populated"));
        cube.setSurfaceTracked(nbt.getBoolean("isSurfaceTracked")); // previous versions will get their surface tracking redone. This is intended
        cube.setSurfaceRecord(nbt.getLong(IONbtWriter.SURFACE_RECORD)); // none (0): tracked again as it loads (Design F)
        cube.setFullyPopulated(nbt.getBoolean("fullyPopulated"));
        if (nbt.hasKey("editVersion", Constants.NBT.TAG_LONG)) {
            NBTTagList causeTags = nbt.getTagList("editCauses", Constants.NBT.TAG_STRING);
            ResourceLocation[] causes = new ResourceLocation[causeTags.tagCount()];
            for (int i = 0; i < causes.length; i++) {
                causes[i] = new ResourceLocation(causeTags.getStringTagAt(i));
            }
            cube.setEditState(nbt.getLong("editVersion"), causes);
        }
        if (nbt.hasKey("baselineHash", Constants.NBT.TAG_LONG)) {
            int[] baseline = nbt.hasKey("baseline", Constants.NBT.TAG_INT_ARRAY) ? nbt.getIntArray("baseline")
                    : new int[SurfaceReduction.COLUMNS];
            if (baseline.length == SurfaceReduction.COLUMNS && SurfaceReduction.hash(baseline) == nbt.getLong("baselineHash")) {
                cube.loadBaseline(baseline);
            } else {
                CubicChunks.LOGGER.warn("Cube {} has a damaged change baseline; it falls back to the terrain preview", cube.getCoords());
            }
        }

        //this status will get unset again in readLightingInfo() if the lighting engine is changed (LightingInfoType).
        cube.setInitialLightingDone(nbt.getBoolean("initLightDone"));

        if (cube.getCapabilities() != null && nbt.hasKey("ForgeCaps")) {
            cube.getCapabilities().deserializeNBT(nbt.getCompoundTag("ForgeCaps"));
        }
        return cube;
    }

    private static void readBlocks(NBTTagCompound nbt, World world, Cube cube) {
        int format = nbt.getByte("v");
        if (!nbt.hasKey("Sections")) {
            if (format >= 2 && !nbt.getBoolean(IONbtWriter.EMPTY)) {
                throw new IllegalStateException(String.format("Cube at (%d, %d, %d) has no blocks and is not marked empty",
                        cube.getX(), cube.getY(), cube.getZ()));
            }
            return; // an empty cube
        }
        NBTTagCompound section = nbt.getTagList("Sections", Constants.NBT.TAG_COMPOUND).getCompoundTagAt(0);
        cube.setStorageFromSave(CubeSectionCodec.read(section, Coords.cubeToMinBlock(cube.getY()), world.provider.hasSkyLight(), format));
    }

    static void readWords(NBTTagCompound nbt, Cube cube) {
        if (nbt.hasKey("Words", Constants.NBT.TAG_COMPOUND)) {
            cube.setWords(io.github.opencubicchunks.cubicchunks.core.world.cube.WordArray.fromNbt(nbt.getCompoundTag("Words")));
        }
    }

    private static void readEntities(NBTTagCompound nbt, World world, Cube cube) {// entities
        cube.getEntityContainer().readFromNbt(nbt, "Entities", world, entity -> {
            // make sure this entity is really in the chunk
            int entityCubeX = Coords.getCubeXForEntity(entity);
            int entityCubeY = Coords.getCubeYForEntity(entity);
            int entityCubeZ = Coords.getCubeZForEntity(entity);
            if (entityCubeX != cube.getX() || entityCubeY != cube.getY() || entityCubeZ != cube.getZ()) {
                CubicChunks.LOGGER.warn(String.format("Loaded entity %s in cube (%d,%d,%d) to cube (%d,%d,%d)!", entity.getClass()
                        .getName(), entityCubeX, entityCubeY, entityCubeZ, cube.getX(), cube.getY(), cube.getZ()));
            }

            // The entity needs to know what Cube it is in, this is normally done in Cube.addEntity()
            // but Cube.addEntity() is not used when loading entities
            // (unlike vanilla which uses Chunk.addEntity() even when loading entities)
            entity.addedToChunk = true;
            entity.chunkCoordX = cube.getX();
            entity.chunkCoordY = cube.getY();
            entity.chunkCoordZ = cube.getZ();
        });
    }

    private static void readTileEntities(NBTTagCompound nbt, World world, Cube cube) {// tile entities
        NBTTagList nbtTileEntities = nbt.getTagList("TileEntities", Constants.NBT.TAG_COMPOUND);
        for (int i = 0; i < nbtTileEntities.tagCount(); i++) {
            NBTTagCompound nbtTileEntity = nbtTileEntities.getCompoundTagAt(i);
            //TileEntity.create
            TileEntity blockEntity = TileEntity.create(world, nbtTileEntity);
            if (blockEntity != null) {
                if (!cube.getCoords().containsBlock(blockEntity.getPos())) {
                    CubicChunks.LOGGER.warn("TileEntity " + blockEntity + " is not in cube at " + cube.getCoords() + ", tile entity will be skipped");
                    continue;
                }
                cube.addTileEntity(blockEntity);
            }
        }
    }

    private static void readScheduledBlockTicks(NBTTagCompound nbt, World world) {
        if (!(world instanceof WorldServer)) {
            // if not server, reading from client cache which doesn't have scheduled ticks
            return;
        }
        NBTTagList nbtScheduledTicks = nbt.getTagList("TileTicks", 10);
        for (int i = 0; i < nbtScheduledTicks.tagCount(); i++) {
            NBTTagCompound nbtScheduledTick = nbtScheduledTicks.getCompoundTagAt(i);
            Block block;
            if (nbtScheduledTick.hasKey("i", Constants.NBT.TAG_STRING)) {
                block = Block.getBlockFromName(nbtScheduledTick.getString("i"));
            } else {
                block = Block.getBlockById(nbtScheduledTick.getInteger("i"));
            }
            if (block == null) {
                continue;
            }
            world.scheduleBlockUpdate(
                    new BlockPos(
                            nbtScheduledTick.getInteger("x"),
                            nbtScheduledTick.getInteger("y"),
                            nbtScheduledTick.getInteger("z")
                    ),
                    block,
                    nbtScheduledTick.getInteger("t"),
                    nbtScheduledTick.getInteger("p")
            );
        }
    }

    private static void readLightingInfo(Cube cube, NBTTagCompound nbt, World world) {
        ILightingManager lightingManager = ((ICubicWorldInternal) cube.getWorld()).getLightingManager();
        String id = lightingManager.getId();
        String savedId = nbt.getString("LightingInfoType");
        if (!id.equals(savedId)) {
            cube.setInitialLightingDone(false);
            ExtendedBlockStorage storage = cube.getStorage();
            if (storage != null) {
                //noinspection ConstantConditions
                if (storage.getSkyLight() != null) {
                    Arrays.fill(storage.getSkyLight().getData(), (byte) 0);
                }
                Arrays.fill(storage.getBlockLight().getData(), (byte) 0);
            }
            cube.setSurfaceTracked(false);
            lightingManager.readFromNbt(cube, new NBTTagCompound());
            return;
        }
        NBTTagCompound lightingInfo = nbt.getCompoundTag("LightingInfo");
        lightingManager.readFromNbt(cube, lightingInfo);
    }

    private static void readBiomes(Cube cube, NBTTagCompound nbt) {// biomes
        if (nbt.hasKey("Biomes3D")) {
            cube.setBiomeArray(nbt.getByteArray("Biomes3D"));
        }
        if (nbt.hasKey("Biomes")) {
            cube.setBiomeArray(convertFromOldCubeBiomes(nbt.getByteArray("Biomes")));
        }
    }

    private static byte[] convertFromOldCubeBiomes(byte[] biomes) {
        byte[] newBiomes = new byte[4 * 4 * 4];
        for (int x = 0; x < 4; x++) {
            for (int y = 0; y < 4; y++) {
                for (int z = 0; z < 4; z++) {
                    // NOTE: spread the biomes from 4 2x2 segments into the 4 vertical 4x4x4 segments
                    // this ensures that no biome data has been lost, but some of it may get arranged weirdly
                    newBiomes[AddressTools.getBiomeAddress3d(x, y, z)] = biomes[getOldBiomeAddress(x << 1 | (y & 1), z << 1 | ((y >> 1) & 1))];
                }
            }
        }
        return newBiomes;
    }

    public static int getOldBiomeAddress(int biomeX, int biomeZ) {
        return biomeX << 3 | biomeZ;
    }
}
