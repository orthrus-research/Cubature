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
package io.github.opencubicchunks.cubicchunks.core.world;

import io.github.opencubicchunks.cubicchunks.api.world.storage.StorageFormatProviderBase;
import io.github.opencubicchunks.cubicchunks.api.worldgen.VanillaCompatibilityGeneratorProviderBase;
import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig;
import io.github.opencubicchunks.cubicchunks.core.server.chunkio.CubeSectionCodec;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.storage.WorldSavedData;
import io.github.opencubicchunks.cubicchunks.api.world.word.BlockWords;

import javax.annotation.Nullable;

public class WorldSavedCubicChunksData extends WorldSavedData {

    public boolean isCubicChunks = false;
    public int minHeight = 0, maxHeight = 256;
    public ResourceLocation compatibilityGeneratorType = VanillaCompatibilityGeneratorProviderBase.DEFAULT;
    public ResourceLocation storageFormat = StorageFormatProviderBase.DEFAULT;
    /** The newest cube format the world's cubes may be in; 1 for a world made before it was recorded. */
    public int cubeFormat = 1;
    /**
     * Cubature's save format, {@code cubatureFormat}: {@link BlockWords#FORMAT} for a cubic world Cubature made, 0
     * for one saved before the marker existed, by CubicChunks or an earlier Cubature. Such a world is refused.
     */
    public int cubatureFormat = 0;

    public WorldSavedCubicChunksData(String name) {
        super(name);
    }

    public WorldSavedCubicChunksData(String name, boolean isCC, int minHeight, int maxHeight) {
        this(name);
        if (isCC) {
            this.minHeight = minHeight;
            this.maxHeight = maxHeight;
            isCubicChunks = true;
            compatibilityGeneratorType = new ResourceLocation(CubicChunksConfig.compatibilityGeneratorType);
            storageFormat = StorageFormatProviderBase.defaultStorageFormatProviderName(CubicChunksConfig.storageFormat);
            cubeFormat = CubeSectionCodec.FORMAT;
            cubatureFormat = BlockWords.FORMAT;
        }
    }

    /**
     * Why a world cannot be opened, or null when it can. Decided before anything is written, so a refused world's
     * files stay as they were.
     *
     * @param saved      the world's saved Cubature data, or null when it has none
     * @param cubic      whether the world would open as a cubic world
     * @param hasTerrain whether the dimension's folder already holds terrain (a {@code region}, {@code region2d} or
     *                   {@code region3d} folder with files): false for a world or dimension being made
     */
    @Nullable
    public static String refusal(@Nullable WorldSavedCubicChunksData saved, boolean cubic, boolean hasTerrain) {
        if (!cubic) {
            return null;
        }
        if (saved == null) {
            return !hasTerrain ? null : "This world was played without Cubature. Cubature opens only cubic worlds it "
                    + "made itself (Cubature format " + BlockWords.FORMAT + "); the world was left untouched.";
        }
        if (saved.cubatureFormat < BlockWords.FORMAT) {
            return "This cubic world was saved by CubicChunks or an earlier Cubature (Cubature format "
                    + saved.cubatureFormat + "). This build reads only Cubature format " + BlockWords.FORMAT
                    + " and does not convert older worlds; the world was left untouched.";
        }
        if (saved.cubatureFormat > BlockWords.FORMAT) {
            return "This cubic world was saved by a newer Cubature (Cubature format " + saved.cubatureFormat
                    + "); this build reads Cubature format " + BlockWords.FORMAT + ". The world was left untouched.";
        }
        return null;
    }

    /**
     * Why this build cannot read the cubes of the server whose overworld holds this record, or null when it can: a
     * cube format newer than this build reads, or a storage format it does not know. Every cube provider of a server
     * takes both from the overworld's record. The texts are those of the two stops the cube provider has made since
     * before the start check, which now makes them first, before anything is written.
     */
    @Nullable
    public String cubeRefusal() {
        return cubeRefusal(cubeFormat, storageFormat,
                storage -> StorageFormatProviderBase.REGISTRY.getValue(storage) != null);
    }

    /**
     * The same, with what the storage registry knows given.
     *
     * @param known whether the storage registry holds a format of that name
     */
    @Nullable
    public static String cubeRefusal(int cubeFormat, ResourceLocation storageFormat,
            java.util.function.Predicate<ResourceLocation> known) {
        if (cubeFormat > CubeSectionCodec.FORMAT) {
            return "this world holds cubes in format " + cubeFormat + ", newer than this build reads ("
                    + CubeSectionCodec.FORMAT + "); open it with a newer build";
        }
        // A record of anvil3d is renamed to the format that replaced it before its storage is looked up.
        ResourceLocation storage = StorageFormatProviderBase.LEGACY_ANVIL3D.equals(storageFormat)
                ? StorageFormatProviderBase.DEFAULT : storageFormat;
        if (!known.test(storage)) {
            return "unsupported storage format \"" + storage + '"';
        }
        return null;
    }

    /**
     * The refusal of a start for the saves its registered dimensions hold, made at the first world before anything
     * is written: each save's own refusal with its dimension, and what becomes of the worlds.
     *
     * @param refusals each refused dimension with why, from {@link #refusal}
     */
    public static String startRefusal(java.util.SortedMap<Integer, String> refusals) {
        StringBuilder text = new StringBuilder();
        refusals.forEach((dimension, refusal) -> text.append(refusal).append(" That world is dimension ")
                .append(dimension).append(". "));
        return text.append("The start is refused before anything is written, to ")
                .append(refusals.size() == 1 ? "that world" : "those worlds").append(" or to any other.").toString();
    }

    /**
     * The refusal of a dimension that opens in a start after other worlds have: which dimension it is, and what
     * becomes of the worlds before it. The refusal itself speaks of one world only.
     *
     * @param refusal why it is refused, from {@link #refusal}
     */
    public static String ofALaterDimension(int dimension, String refusal) {
        return refusal + " That world is dimension " + dimension + ": nothing of it was written, and the worlds opened "
                + "before it are saved as any stop saves them.";
    }

    /**
     * What the log and the operators are told of a dimension refused by {@link #refusal} as it opens under a running
     * server. The server is not stopped for it.
     *
     * @param refusal why it is refused, from {@link #refusal}
     */
    public static String openedWhileRunning(int dimension, String refusal) {
        return "Dimension " + dimension + " opened while the server runs and Cubature cannot open it as a cubic world: "
                + refusal + " It opened as the game's own world with its saving turned off: no file in its folder is "
                + "changed, and the game adds only an empty region file where a chunk is asked for. Cubature refuses "
                + "travel into it and unloads it once it is empty. The server and its other worlds go on.";
    }

    /** What a player is told when travel into such a dimension is refused. */
    public static String travelRefusal(int dimension) {
        return "Cubature: dimension " + dimension + " holds a save this build of Cubature does not open as a cubic "
                + "world, so travel there is refused.";
    }

    /** What a player is told when found in such a dimension and moved out of it. */
    public static String movedOut(int dimension) {
        return "Cubature: dimension " + dimension + " holds a save this build of Cubature does not open as a cubic "
                + "world, so you were moved to the overworld.";
    }

    /**
     * A dimension's saved data read from its folder without opening its world, or null when it has none: the file
     * the dimension's own storage reads it from, {@code data/cubicChunksData.dat}.
     *
     * @throws java.io.IOException when the file is there and cannot be read
     */
    @Nullable
    public static WorldSavedCubicChunksData read(java.nio.file.Path dimensionFolder) throws java.io.IOException {
        java.io.File file = dimensionFolder.resolve("data").resolve("cubicChunksData.dat").toFile();
        if (!file.isFile()) {
            return null;
        }
        try (java.io.InputStream in = new java.io.FileInputStream(file)) {
            NBTTagCompound saved = net.minecraft.nbt.CompressedStreamTools.readCompressed(in);
            WorldSavedCubicChunksData data = new WorldSavedCubicChunksData("cubicChunksData");
            data.readFromNBT(saved.getCompoundTag("data"));
            return data;
        }
    }

    /** Whether a dimension folder already holds terrain of any format. */
    public static boolean hasTerrain(java.nio.file.Path dimensionFolder) {
        for (String name : new String[] {"region", "region2d", "region3d"}) {
            java.io.File[] files = dimensionFolder.resolve(name).toFile().listFiles();
            if (files != null && files.length > 0) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void readFromNBT(NBTTagCompound nbt) {
        minHeight = nbt.getInteger("minHeight") & ~0xF; // set 4 least significant bits to zero to ensure they are always multiples of 16
        maxHeight = nbt.getInteger("maxHeight") & ~0xF;
        isCubicChunks = !nbt.hasKey("isCubicChunks") || nbt.getBoolean("isCubicChunks");
        if(nbt.hasKey("compatibilityGeneratorType"))
            compatibilityGeneratorType = new ResourceLocation(nbt.getString("compatibilityGeneratorType"));
        else
            compatibilityGeneratorType = VanillaCompatibilityGeneratorProviderBase.DEFAULT;
        if(nbt.hasKey("storageFormat"))
            storageFormat = new ResourceLocation(nbt.getString("storageFormat"));
        else
            //if no storage format is set, we should assume that this world was created before the custom storage API. therefore, it
            // must be using anvil3d.
            storageFormat = StorageFormatProviderBase.LEGACY_ANVIL3D;
        cubeFormat = nbt.hasKey("cubeFormat") ? nbt.getInteger("cubeFormat") : 1;
        cubatureFormat = nbt.hasKey("cubatureFormat") ? nbt.getInteger("cubatureFormat") : 0;
    }

    @Override
    public NBTTagCompound writeToNBT(NBTTagCompound compound) {
        compound.setInteger("minHeight", minHeight);
        compound.setInteger("maxHeight", maxHeight);
        compound.setBoolean("isCubicChunks", isCubicChunks);
        compound.setString("compatibilityGeneratorType", compatibilityGeneratorType.toString());
        compound.setString("storageFormat", storageFormat.toString());
        compound.setInteger("cubeFormat", cubeFormat);
        if (cubatureFormat != 0) {
            compound.setInteger("cubatureFormat", cubatureFormat);
        }
        return compound;
    }

}
