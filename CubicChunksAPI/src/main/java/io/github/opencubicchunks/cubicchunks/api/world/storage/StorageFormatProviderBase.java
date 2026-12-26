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
package io.github.opencubicchunks.cubicchunks.api.world.storage;

import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import net.minecraftforge.registries.IForgeRegistry;
import net.minecraftforge.registries.IForgeRegistryEntry;
import net.minecraftforge.registries.RegistryBuilder;

import java.io.IOException;
import java.nio.file.Path;

public abstract class StorageFormatProviderBase implements IForgeRegistryEntry<StorageFormatProviderBase> {
    /**
     * The RegionLib layout ({@code region2d/} and {@code region3d/}) as worlds of cube format 2 name it. Cubature no
     * longer reads or writes that layout: since 2026-12-19 every world is saved as {@code cubature:regions}, and a world
     * that names this format is refused with its reason, untouched. The name stays registered only because such worlds
     * keep it in the registry ids saved with them.
     */
    public static final ResourceLocation DEFAULT = new ResourceLocation("cubicchunks", "cubature");
    /**
     * The RegionLib layout as worlds made before cube format 2 name it; refused like {@link #DEFAULT}, and registered for
     * the same reason.
     */
    public static final ResourceLocation LEGACY_ANVIL3D = new ResourceLocation("cubicchunks", "anvil3d");
    public static IForgeRegistry<StorageFormatProviderBase> REGISTRY;

    public static void init() {
        REGISTRY = new RegistryBuilder<StorageFormatProviderBase>()
                .setType(StorageFormatProviderBase.class)
                .setIDRange(0, 256)
                .setName(new ResourceLocation("cubicchunks", "storage_format_provider_registry"))
                .addCallback(StorageFormatCallbacks.INSTANCE)
                .create();
    }

    public ResourceLocation registryName;
    public String unlocalizedName;

    @Override
    public ResourceLocation getRegistryName() {
        return this.registryName;
    }

    @Override
    public StorageFormatProviderBase setRegistryName(ResourceLocation registryNameIn) {
        this.registryName = registryNameIn;
        return this;
    }

    @Override
    public Class<StorageFormatProviderBase> getRegistryType() {
        return StorageFormatProviderBase.class;
    }

    public String getUnlocalizedName() {
        return this.unlocalizedName;
    }

    public StorageFormatProviderBase setUnlocalizedName(String nameIn) {
        this.unlocalizedName = nameIn;
        return this;
    }

    public abstract ICubicStorage provideStorage(World world, Path path) throws IOException;

    /**
     * Read by nothing since {@code cubature:regions} became the only storage of new worlds; kept only so providers
     * that still override it compile.
     *
     * @return false
     */
    public boolean canBeDefault() {
        return false;
    }

    private static class StorageFormatCallbacks implements IForgeRegistry.MissingFactory<StorageFormatProviderBase> {
        private static final StorageFormatCallbacks INSTANCE = new StorageFormatCallbacks();

        @Override
        public StorageFormatProviderBase createMissing(ResourceLocation key, boolean isNetwork) {
            //allow players without a storage format to connect to a server with the storage format (which is perfectly fine, because the storage format
            //  should never be being used on the client)
            return isNetwork ? new DummyStorageFormat().setRegistryName(key) : null;
        }

        private static class DummyStorageFormat extends StorageFormatProviderBase {
            @Override
            public ICubicStorage provideStorage(World world, Path path) throws IOException {
                throw new IllegalStateException("attempted to initialize storage for world " + world + " using dummy storage format " + this.getRegistryName());
            }
        }
    }
}
