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
package io.github.opencubicchunks.cubicchunks.core.asm.mixin.core.common;

import com.llamalad7.mixinextras.expression.Definition;
import com.llamalad7.mixinextras.expression.Expression;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import static io.github.opencubicchunks.cubicchunks.api.util.Coords.blockToCube;
import static io.github.opencubicchunks.cubicchunks.api.util.Coords.blockToLocal;

import com.google.common.base.Predicate;
import io.github.opencubicchunks.cubicchunks.api.util.Coords;
import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.world.IColumn;
import io.github.opencubicchunks.cubicchunks.api.world.ICube;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorld;
import io.github.opencubicchunks.cubicchunks.api.world.IHeightMap;
import io.github.opencubicchunks.cubicchunks.api.world.IMinMaxHeight;
import io.github.opencubicchunks.cubicchunks.core.CubicChunksConfig;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.ICubicWorldInternal;
import io.github.opencubicchunks.cubicchunks.core.world.ClientHeightMap;
import io.github.opencubicchunks.cubicchunks.core.world.IColumnInternal;
import io.github.opencubicchunks.cubicchunks.core.world.ServerHeightMap;
import io.github.opencubicchunks.cubicchunks.core.world.StagingHeightMap;
import io.github.opencubicchunks.cubicchunks.core.world.column.ColumnTileEntityMap;
import io.github.opencubicchunks.cubicchunks.core.world.column.CubeMap;
import io.github.opencubicchunks.cubicchunks.core.world.cube.BlankCube;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ClassInheritanceMultiMap;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ChunkPrimer;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.ChunkEvent.Load;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Implements;
import org.spongepowered.asm.mixin.Interface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

/**
 * Modifies vanilla code in Chunk to use Cubes
 */
// TODO: redirect isChunkLoaded where needed
@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
@Mixin(value = Chunk.class, priority = 999)
// soft implements for IColumn and IColumnInternal
// we can't implement them directly as that causes FG6+ to reobfuscate IColumn#getHeightValue(int, int)
// into vanilla SRG name, which breaks API and mixins
@Implements({
        @Interface(iface = IColumn.class, prefix = "chunk$", remap = Interface.Remap.ONLY_PREFIXED),
        @Interface(iface = IColumnInternal.class, prefix = "chunk_internal$", remap = Interface.Remap.ONLY_PREFIXED)
})
public abstract class MixinChunk_Cubes {

    @Shadow @Final private ExtendedBlockStorage[] storageArrays;
    @Shadow @Final public static ExtendedBlockStorage NULL_BLOCK_STORAGE;

    @Shadow @Final public int x;
    @Shadow @Final public int z;
    @Shadow @Final private ClassInheritanceMultiMap<Entity>[] entityLists;

    @Shadow @Final @Mutable private Map<BlockPos, TileEntity> tileEntities;

    @Shadow @Final private int[] heightMap;
    @Shadow @Final private World world;
    @Shadow private boolean loaded;
    @Shadow private boolean ticked;
    @Shadow private boolean isLightPopulated;
    @Shadow private boolean dirty;
    /*
     * WARNING: WHEN YOU RENAME ANY OF THESE 3 FIELDS RENAME CORRESPONDING
     * FIELDS IN "cubicchunks.asm.mixin.core.client.MixinChunk_Cubes" and
     * "cubicchunks.asm.mixin.core.common.MixinChunk_Columns".
     */
    private CubeMap cubeMap;
    private IHeightMap opacityIndex;
    private Cube cachedCube; // todo: make it always nonnull using BlankCube
    private StagingHeightMap stagingHeightMap;
    private boolean isColumn = false;

    private ChunkPrimer compatGenerationPrimer;

    @Shadow public abstract byte[] getBiomeArray();

    @SuppressWarnings({"deprecation", "RedundantSuppression"})
    @Shadow public abstract int getHeightValue(int x, int z);

    @Shadow public abstract int getLightFor(EnumSkyBlock type, BlockPos pos);

    @Unique @SuppressWarnings({"unchecked", "AddedMixinMembersNamePattern"})
    public <T extends World & ICubicWorldInternal> T getWorld() {
        return (T) this.world;
    }

    // TODO: make it go through cube raw access methods
    // TODO: make cube an interface, use the implementation only here
    @Unique @Nullable
    private ExtendedBlockStorage getEBS_CubicChunks(int index) {
        if (!isColumn) {
            // vanilla case, subtract minHeight for extended height support
            return storageArrays[index - Coords.blockToCube(getWorld().getMinHeight())];
        }
        if (cachedCube != null && cachedCube.getY() == index) {
            return cachedCube.getStorage();
        }
        Cube cube = getWorld().getCubeCache().getCube(this.x, index, this.z);
        if (!(cube instanceof BlankCube)) {
            cachedCube = cube;
        }
        return cube.getStorage();
    }

    // setEBS is unlikely to be used extremely frequently, no caching
    @Unique private void setEBS_CubicChunks(int index, ExtendedBlockStorage ebs) {
        if (!isColumn) {
            // vanilla case, subtract minHeight for extended height support
            storageArrays[index - Coords.blockToCube(getWorld().getMinHeight())] = ebs;
            return;
        }
        if (index >= 0 && index < 16) {
            storageArrays[index] = ebs;
        }
        if (cachedCube != null && cachedCube.getY() == index) {
            cachedCube.setStorage(ebs);
            return;
        }
        Cube loaded = getWorld().getCubeCache().getLoadedCube(this.x, index, this.z);
        if (loaded == null) {
            // BlankCube clientside. This is the only case where getEBS doesn't create cube
            return;
        }
        if (loaded.getStorage() == null) {
            loaded.setStorage(ebs);
        } else {
            throw new IllegalStateException(String.format(
                    "Attempted to set a Cube ExtendedBlockStorage that already exists. "
                            + "This is not supported. "
                            + "CubePos(%d, %d, %d), loadedCube(%s), loadedCubeStorage(%s)",
                    this.x, index, this.z,
                    loaded, loaded.getStorage()));
        }
    }

    // modify vanilla:

    @Inject(method = "<init>(Lnet/minecraft/world/World;II)V", at = @At(value = "RETURN"))
    private void cubicChunkColumn_construct(World world, int x, int z, CallbackInfo cbi) {
        if (world == null) {
            // Some mods construct chunks with null world, ignore them
            return;
        }
        if (!((ICubicWorld) world).isCubicWorld()) {
            return;
        }
        this.isColumn = true;
        // this.lightManager = world.getLightingManager();

        this.cubeMap = new CubeMap();
        //clientside we don't really need that much data. we actually only need top and bottom block Y positions
        if (world.isRemote) {
            this.opacityIndex = new ClientHeightMap((Chunk) (Object) this, heightMap);
        } else {
            this.opacityIndex = new ServerHeightMap(heightMap);
        }
        this.stagingHeightMap = new StagingHeightMap();
        // instead of redirecting access to this map, just make the map do the work
        this.tileEntities = new ColumnTileEntityMap((IColumn) this);

        // this.chunkSections = null;
        // this.skylightUpdateMap = null;

        Arrays.fill(getBiomeArray(), (byte) -1);
    }

    @Definition(id = "storageArrays", field = "Lnet/minecraft/world/chunk/Chunk;storageArrays:[Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;")
    @Expression("this.storageArrays[?]")
    @WrapOperation(method = "<init>(Lnet/minecraft/world/World;Lnet/minecraft/world/chunk/ChunkPrimer;II)V",
            at = @At("MIXINEXTRAS:EXPRESSION"))
    private ExtendedBlockStorage init_getStorage(ExtendedBlockStorage[] ebs, int y, Operation<ExtendedBlockStorage> original) {
        return original.call(ebs, y - (this.isColumn ? 0 : Coords.blockToCube(((IMinMaxHeight) world).getMinHeight())));
    }

    @Definition(id = "storageArrays", field = "Lnet/minecraft/world/chunk/Chunk;storageArrays:[Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;")
    @Expression("this.storageArrays[?] = ?")
    @WrapOperation(method = "<init>(Lnet/minecraft/world/World;Lnet/minecraft/world/chunk/ChunkPrimer;II)V",
            at = @At("MIXINEXTRAS:EXPRESSION"))
    private void getBlockState_getMaxHeight(ExtendedBlockStorage[] ebs, int y, ExtendedBlockStorage val, Operation<Void> original) {
        original.call(ebs, y - (this.isColumn ? 0 : Coords.blockToCube(((IMinMaxHeight) world).getMinHeight())), val);
    }

    @ModifyExpressionValue(method = "<init>(Lnet/minecraft/world/World;Lnet/minecraft/world/chunk/ChunkPrimer;II)V",
            at = @At(value = "CONSTANT", args = "intValue=16", ordinal = 0), require = 1)
    private int getInitChunkLoopEnd(int _16, World world, ChunkPrimer primer, int x, int z) {
        if (((ICubicWorldInternal.Server) world).isCompatGenerationScope()) {
            this.compatGenerationPrimer = primer;
            return -1;
        }
        return _16;
    }

    public ChunkPrimer chunk_internal$getCompatGenerationPrimer() {
        return compatGenerationPrimer;
    }

    // private ExtendedBlockStorage getLastExtendedBlockStorage() - shouldn't be used by anyone

    // this method can't be saved by just redirecting EBS access
    @Inject(method = "getTopFilledSegment", at = @At(value = "HEAD"), cancellable = true)
    private void getTopFilledSegment_CubicChunks(CallbackInfoReturnable<Integer> cbi) {
        if (!isColumn) {
            return;
        }
        int blockY = Coords.NO_HEIGHT;
        for (int localX = 0; localX < Cube.SIZE; localX++) {
            for (int localZ = 0; localZ < Cube.SIZE; localZ++) {
                int y = this.opacityIndex.getTopBlockY(localX, localZ);
                if (y > blockY) {
                    blockY = y;
                }
            }
        }
        if (blockY < getWorld().getMinHeight()) {
            // PANIC!
            // this column doesn't have any blocks in it that aren't air!
            // but we can't return null here because vanilla code expects there to be a surface down there somewhere
            // we don't actually know where the surface is yet, because maybe it hasn't been generated
            // but we do know that the surface has to be at least at sea level,
            // so let's go with that for now and hope for the best

            int ret = Coords.cubeToMinBlock(Coords.blockToCube(this.getWorld().provider.getAverageGroundLevel()));
            cbi.setReturnValue(ret);
            return;
        }
        int ret = Coords.cubeToMinBlock(Coords.blockToCube(blockY)); // return the lowest block in the Cube (kinda weird I know)
        cbi.setReturnValue(ret);
    }

    /*
    Light update code called from this:

    if (addedNewCube) {
      generateSkylightMap();
    } else {
      if (placingOpaque) {
        if (placingNewTopBlock) {
          relightBlock(x, y + 1, z);
        } else if (removingTopBlock) {
          relightBlock(x, y, z);
        }
      }
      // equivalent to opacityDecreased || (opacityChanged && receivesLight)
      // which means: propagateSkylight if it lets more light through, or (it receives any light and opacity changed)
      if (opacityChanged && (opacityDecreased || blockReceivesLight)) {
        propagateSkylightOcclusion(x, z);
      }
    }
    */
    // ==============================================
    //             generateSkylightMap
    // ==============================================

    @Inject(method = "generateSkylightMap", at = @At(value = "HEAD"), cancellable = true)
    private void generateSkylightMap_CubicChunks_Replace(CallbackInfo cbi) {
        if (isColumn) {
            // TODO: update skylight in cubes marked for update
            cbi.cancel();
        }
    }


    @Nullable
    @Definition(id = "storageArrays", field = "Lnet/minecraft/world/chunk/Chunk;storageArrays:[Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;")
    @Expression("this.storageArrays[?]")
    @WrapOperation(method = "generateSkylightMap", at = @At("MIXINEXTRAS:EXPRESSION"))
    private ExtendedBlockStorage generateSkylightMapRedirectEBSAccess(ExtendedBlockStorage[] array, int index, Operation<ExtendedBlockStorage> original) {
        return getEBS_CubicChunks(index);
    }

    // ==============================================
    //           propagateSkylightOcclusion
    // ==============================================

    @Inject(method = "propagateSkylightOcclusion", at = @At(value = "HEAD"), cancellable = true)
    private void propagateSkylightOcclusion_CubicChunks_Replace(int x, int z, CallbackInfo cbi) {
        if (isColumn) {
            cbi.cancel();
        }
    }

    // ==============================================
    //                 recheckGaps
    // ==============================================

    @Inject(method = "recheckGaps", at = @At(value = "HEAD"), cancellable = true)
    private void recheckGaps_CubicChunks_Replace(boolean p_150803_1_, CallbackInfo cbi) {
        if (isColumn) {
            cbi.cancel();
        }
    }

    // private void checkSkylightNeighborHeight(int x, int z, int maxValue) - shouldn't be used by anyone

    // private void updateSkylightNeighborHeight(int x, int z, int startY, int endY) - shouldn't be used by anyone

    // ==============================================
    //                 relightBlock
    // ==============================================

    /**
     * Modifies the flag variable so that the code always gets into the branch with Chunk.relightBlock redirected below
     */
    @ModifyVariable(
            method = "setBlockState",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;set(IIILnet/minecraft/block/state/IBlockState;)V"
            ),
            index = 13,
            name = "flag"
    )
    private boolean setBlockStateInjectGenerateSkylightMapVanilla(boolean generateSkylight) {
        if (!isColumn) {
            return generateSkylight;
        }
        return false;
    }

    @Inject(method = "setBlockState", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/chunk/Chunk;relightBlock(III)V"),
            locals = LocalCapture.CAPTURE_FAILHARD)
    private void setBlockState_CubicChunks_relightBlockReplace(BlockPos pos, IBlockState state, CallbackInfoReturnable<IBlockState> cir,
            int localX, int y, int localZ, int packedXZ, int oldHeightValue, IBlockState oldState, Block newBlock, Block oldBlock,
            int oldOpacity, ExtendedBlockStorage ebs, boolean createdNewEbsAboveTop, int newOpacity) {

        if (isColumn && ((IColumn) this).getCube(blockToCube(y)).isInitialLightingDone()) {
            if (oldHeightValue == y + 1) { // oldHeightValue is the previous block Y above the top block, so this is the "removing to block" case
                getWorld().getLightingManager().doOnBlockSetLightUpdates((Chunk) (Object) this, localX, getHeightValue(localX, localZ), y, localZ);
            } else {
                getWorld().getLightingManager().doOnBlockSetLightUpdates((Chunk) (Object) this, localX, oldHeightValue, y, localZ);
            }
        }
    }

    @WrapOperation(method = "setBlockState", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/Chunk;getLightFor(Lnet/minecraft/world/EnumSkyBlock;Lnet/minecraft/util/math/BlockPos;)I"))
    private int setBlockState_CubicChunks_noGetLightFor(Chunk instance, EnumSkyBlock type, BlockPos pos, Operation<Integer> original) {
        if (!isColumn) {
            return original.call(instance, type, pos);
        }
        return 0;
    }
    
    // make relightBlock no-op for cubic chunks, handles by injection above
    @Inject(method = "relightBlock", at = @At(value = "HEAD"), cancellable = true)
    private void relightBlock_CubicChunks_Replace(int x, int y, int z, CallbackInfo cbi) {
        if (isColumn) {
            cbi.cancel();
        }
    }

    // ==============================================
    //            getBlockLightOpacity
    // ==============================================

    @WrapOperation(method = "getBlockLightOpacity(III)I", at = @At(value = "FIELD", target = "Lnet/minecraft/world/chunk/Chunk;loaded:Z"))
    private boolean getBlockLightOpacity_isChunkLoadedCubeRedirect(Chunk chunk, Operation<Boolean> original, int x, int y, int z) {
        if (!isColumn) {
            return original.call(chunk);
        }
        ICube cube = ((IColumn) this).getLoadedCube(blockToCube(y));
        return cube != null && cube.isCubeLoaded();
    }

    // ==============================================
    //                 getBlockState
    // ==============================================

    @Expression("? >= @(0)")
    @ModifyExpressionValue(method = "getBlockState(III)Lnet/minecraft/block/state/IBlockState;",
            at = @At(value = "MIXINEXTRAS:EXPRESSION"),
            require = 1)
    private int getBlockState_getMinHeight(int zero) {
        return isColumn ? Integer.MIN_VALUE : getWorld().getMinHeight(); // this one is in block coords, max is in cube coords. Mojang logic.
    }

    @Definition(id = "storageArrays", field = "Lnet/minecraft/world/chunk/Chunk;storageArrays:[Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;")
    @Expression("this.storageArrays.length")
    @ModifyExpressionValue(method = "getBlockState(III)Lnet/minecraft/block/state/IBlockState;",
            at = @At("MIXINEXTRAS:EXPRESSION"))
    private int getBlockState_getMaxHeight(int length) {
        return isColumn ? Integer.MAX_VALUE : (length - Coords.blockToCube(getWorld().getMinHeight()));
    }

    @Definition(id = "storageArrays", field = "Lnet/minecraft/world/chunk/Chunk;storageArrays:[Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;")
    @Expression("this.storageArrays[?]")
    @WrapOperation(method = "getBlockState(III)Lnet/minecraft/block/state/IBlockState;",
            at = @At("MIXINEXTRAS:EXPRESSION"))
    private ExtendedBlockStorage getBlockState_getStorage(ExtendedBlockStorage[] ebs, int y, Operation<ExtendedBlockStorage> original) {
        return getEBS_CubicChunks(y);
    }

    // ==============================================
    //                 setBlockState
    // ==============================================

    // The block word goes with the state: reached only when the state really changes, before breakBlock and
    // onBlockAdded, on both sides. An atomic set's word is taken here; any other change resets the word to zero.
    @Inject(method = "setBlockState", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;set"
            + "(IIILnet/minecraft/block/state/IBlockState;)V"))
    private void onEBSSet_setBlockState_resetWord(BlockPos pos, IBlockState state, CallbackInfoReturnable<IBlockState> cir) {
        if (!isColumn) {
            return;
        }
        Cube cube = (Cube) ((IColumn) this).getCube(blockToCube(pos.getY()));
        cube.onStateWrite(pos);
        // The state it replaces, still in place: whether the change moves the server's height map (setOpacity below).
        cubature$replacedOpaque = !world.isRemote && cube.isSurfaceTracked()
                && cube.getBlockState(pos).getLightOpacity(world, pos) != 0;
    }

    /** Set by the hook just before a block state is stored, and read by the one just after. Server thread. */
    @Unique private boolean cubature$replacedOpaque;

    @Inject(method = "setBlockState", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;set"
            + "(IIILnet/minecraft/block/state/IBlockState;)V", shift = At.Shift.AFTER))
    private void onEBSSet_setBlockState_setOpacity(BlockPos pos, IBlockState state, CallbackInfoReturnable<IBlockState> cir) {
        if (!isColumn) {
            return;
        }
        this.dirty = true;
        ICube cube = ((IColumn) this).getCube(blockToCube(pos.getY()));
        if (cube.isSurfaceTracked()) {
            int opacity = state.getLightOpacity(world, pos);
            opacityIndex.onOpacityChange(blockToLocal(pos.getX()), pos.getY(), blockToLocal(pos.getZ()), opacity);
            getWorld().getLightingManager().onHeightUpdate(pos);
            if (!world.isRemote && (opacity != 0) != cubature$replacedOpaque) {
                ((Cube) cube).markOpacityChanged();
            }
        } else {
            stagingHeightMap.onOpacityChange(blockToLocal(pos.getX()), pos.getY(), blockToLocal(pos.getZ()), state.getLightOpacity(world, pos));
        }
    }

    @Definition(id = "storageArrays", field = "Lnet/minecraft/world/chunk/Chunk;storageArrays:[Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;")
    @Expression("this.storageArrays[?]")
    @WrapOperation(method = "setBlockState", at = @At("MIXINEXTRAS:EXPRESSION"))
    private ExtendedBlockStorage setBlockState_CubicChunks_EBSGetRedirect(ExtendedBlockStorage[] array, int index, Operation<ExtendedBlockStorage> original) {
        return getEBS_CubicChunks(index);
    }

    @Definition(id = "storageArrays", field = "Lnet/minecraft/world/chunk/Chunk;storageArrays:[Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;")
    @Expression("this.storageArrays[?] = ?")
    @WrapOperation(method = "setBlockState", at = @At("MIXINEXTRAS:EXPRESSION"))
    private void setBlockState_CubicChunks_EBSSetRedirect(ExtendedBlockStorage[] array, int index, ExtendedBlockStorage val, Operation<Void> original) {
        setEBS_CubicChunks(index, val);
    }

    // An Expression, not @At(FIELD, array=set): CleanMix's refmap gives field targets a {,1} quantifier, which
    // stops at the first access to the field, and the store is the second.
    @Definition(id = "storageArrays", field = "Lnet/minecraft/world/chunk/Chunk;storageArrays:[Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;")
    @Expression("this.storageArrays[?] = ?")
    @Inject(method = "setBlockState", at = @At("MIXINEXTRAS:EXPRESSION"), cancellable = true)
    private void setBlockState_CubicChunks_EBSSetInject(BlockPos pos, IBlockState state, CallbackInfoReturnable<IBlockState> cir) {
        if (isColumn && getWorld().getCubeCache().getLoadedCube(CubePos.fromBlockCoords(pos)) == null) {
            cir.setReturnValue(null);
        }
    }
    
    @WrapOperation(method = "setBlockState", at = @At(value = "FIELD", target = "Lnet/minecraft/world/chunk/Chunk;dirty:Z"))
    private void setIsModifiedFromSetBlockState_Field(Chunk chunk, boolean isModifiedIn, Operation<Void> original, BlockPos pos, IBlockState state) {
        if (isColumn) {
            Cube cube = getWorld().getCubeFromBlockCoords(pos);
            cube.markDirty();
            cube.onBlockWritten(pos); // the change bus feed: once for each block that really changes
        } else {
            original.call(chunk, isModifiedIn);
        }
    }

    // ==============================================
    //                 getLightFor
    // ==============================================

    @Inject(method = "getLightFor", at = @At("HEAD"), cancellable = true)
    private void replacedGetLightForCC(EnumSkyBlock type, BlockPos pos, CallbackInfoReturnable<Integer> cir) {
        if (!isColumn) {
            return;
        }
        ((ICubicWorldInternal) world).getLightingManager().onGetLight(type, pos);
        cir.setReturnValue(((Cube) ((IColumn) this).getCube(blockToCube(pos.getY()))).getCachedLightFor(type, pos));
    }

    @Nullable
    @Definition(id = "storageArrays", field = "Lnet/minecraft/world/chunk/Chunk;storageArrays:[Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;")
    @Expression("this.storageArrays[?]")
    @WrapOperation(method = "getLightFor", at = @At("MIXINEXTRAS:EXPRESSION"))
    private ExtendedBlockStorage getLightFor_CubicChunks_EBSGetRedirect(ExtendedBlockStorage[] array, int index, Operation<ExtendedBlockStorage> original) {
        return getEBS_CubicChunks(index);
    }

    // ==============================================
    //               LIGHTING HOOKS
    // ==============================================

    @Inject(method = "getLightSubtracted", at = @At("HEAD"))
    private void onGetLightSubtracted(BlockPos pos, int amount, CallbackInfoReturnable<Integer> cir) {
        if (!isColumn) {
            return;
        }
        getWorld().getLightingManager().onGetLightSubtracted(pos);
    }


    // ==============================================
    //                 setLightFor
    // ==============================================

    @Definition(id = "storageArrays", field = "Lnet/minecraft/world/chunk/Chunk;storageArrays:[Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;")
    @Expression("this.storageArrays[?]")
    @WrapOperation(method = "setLightFor", at = @At("MIXINEXTRAS:EXPRESSION"))
    @Nullable
    private ExtendedBlockStorage setLightFor_CubicChunks_EBSGetRedirect(ExtendedBlockStorage[] array, int index, Operation<ExtendedBlockStorage> original) {
        return getEBS_CubicChunks(index);
    }

    @Definition(id = "storageArrays", field = "Lnet/minecraft/world/chunk/Chunk;storageArrays:[Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;")
    @Expression("this.storageArrays[?] = ?")
    @WrapOperation(method = "setLightFor", at = @At("MIXINEXTRAS:EXPRESSION"))
    private void setLightFor_CubicChunks_EBSSetRedirect(ExtendedBlockStorage[] array, int index, ExtendedBlockStorage ebs, Operation<Void> original) {
        setEBS_CubicChunks(index, ebs);
    }

    @WrapOperation(method = "setLightFor", at = @At(value = "FIELD", target = "Lnet/minecraft/world/chunk/Chunk;dirty:Z"))
    private void setIsModifiedFromSetLightFor_Field(Chunk chunk, boolean isModifiedIn, Operation<Void> original, EnumSkyBlock type, BlockPos pos, int value) {
        if (isColumn) {
            getWorld().getCubeFromBlockCoords(pos).markDirty();
        } else {
            original.call(chunk, isModifiedIn);
        }
    }

    // ==============================================
    //             getLightSubtracted
    // ==============================================

    @Nullable
    @Definition(id = "storageArrays", field = "Lnet/minecraft/world/chunk/Chunk;storageArrays:[Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;")
    @Expression("this.storageArrays[?]")
    @WrapOperation(method = "getLightSubtracted", at = @At("MIXINEXTRAS:EXPRESSION"))
    private ExtendedBlockStorage getLightSubtracted_CubicChunks_EBSGetRedirect(ExtendedBlockStorage[] array, int index, Operation<ExtendedBlockStorage> original) {
        return getEBS_CubicChunks(index);
    }

    // ==============================================
    //                  addEntity
    // ==============================================

    @Expression("? >= @(0)")
    @ModifyExpressionValue(method = "addEntity",
            at = {@At(value = "MIXINEXTRAS:EXPRESSION"), @At(value = "CONSTANT", args = "intValue=0")},
            slice = @Slice(
                    from = @At(
                            value = "INVOKE:LAST",
                            target = "Lnet/minecraft/util/math/MathHelper;floor(D)I"),
                    to = @At(
                            value = "FIELD:FIRST",
                            target = "Lnet/minecraft/world/chunk/Chunk;entityLists:[Lnet/minecraft/util/ClassInheritanceMultiMap;")
            ),
            require = 1
    )
    private int addEntity_getMinY(int zero) {
        return blockToCube(getWorld().getMinHeight());
    }

    @Definition(id = "entityLists", field = "Lnet/minecraft/world/chunk/Chunk;entityLists:[Lnet/minecraft/util/ClassInheritanceMultiMap;")
    @Expression("this.entityLists.length")
    @ModifyExpressionValue(method = "addEntity",
            at = @At("MIXINEXTRAS:EXPRESSION"),
            require = 2)
    private int addEntity_getMaxHeight(int length) {
        return isColumn ? blockToCube(getWorld().getMaxHeight()) : (length - Coords.blockToCube(getWorld().getMinHeight()));
    }

    @Definition(id = "entityLists", field = "Lnet/minecraft/world/chunk/Chunk;entityLists:[Lnet/minecraft/util/ClassInheritanceMultiMap;")
    @Expression("this.entityLists[?]")
    @WrapOperation(method = "addEntity",
            at = @At("MIXINEXTRAS:EXPRESSION"),
            require = 1)
    private ClassInheritanceMultiMap<?> addEntity_getEntityList(ClassInheritanceMultiMap<?>[] entityLists, int idx, Operation<ClassInheritanceMultiMap<?>> original, Entity entity) {
        if (!isColumn) {
            return original.call(entityLists, idx - Coords.blockToCube(getWorld().getMinHeight()));
        } else if (cachedCube != null && cachedCube.getY() == idx) {
            cachedCube.getEntityContainer().addEntity(entity);
            return null;
        } else {
            getWorld().getCubeCache().getCube(this.x, idx, this.z).getEntityContainer().addEntity(entity);
            return null;
        }
    }

    @WrapOperation(method = "addEntity",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/util/ClassInheritanceMultiMap;add(Ljava/lang/Object;)Z"
            ),
            require = 1)
    private boolean addEntity_getEntityList(ClassInheritanceMultiMap<Object> obj, Object entity, Operation<Boolean> original) {
        if (!isColumn) {
            return original.call(obj, entity);
        }
        assert obj == null;
        return true; // ignored
    }

    // ==============================================
    //             removeEntityAtIndex
    // ==============================================

    @Expression("? >= @(0)")
    @ModifyExpressionValue(method = "removeEntityAtIndex",
            at = {@At(value = "MIXINEXTRAS:EXPRESSION"), @At(value = "CONSTANT", args = "intValue=0")},
            require = 2,
            slice = @Slice(
                    from = @At("HEAD"),
                    to = @At(value = "INVOKE", target = "Lnet/minecraft/util/ClassInheritanceMultiMap;remove(Ljava/lang/Object;)Z")
            )
    )
    private int removeEntityAtIndex_getMinY(int zero) {
        return blockToCube(getWorld().getMinHeight());
    }

    @Definition(id = "entityLists", field = "Lnet/minecraft/world/chunk/Chunk;entityLists:[Lnet/minecraft/util/ClassInheritanceMultiMap;")
    @Expression("this.entityLists.length")
    @ModifyExpressionValue(method = "removeEntityAtIndex",
            at = @At("MIXINEXTRAS:EXPRESSION"),
            require = 2)
    private int removeEntityAtIndex_getMaxHeight(int length) {
        return isColumn ? blockToCube(getWorld().getMaxHeight()) : (length - Coords.blockToCube(getWorld().getMinHeight()));
    }

    @Definition(id = "entityLists", field = "Lnet/minecraft/world/chunk/Chunk;entityLists:[Lnet/minecraft/util/ClassInheritanceMultiMap;")
    @Expression("this.entityLists[?]")
    @WrapOperation(method = "removeEntityAtIndex",
            at = @At("MIXINEXTRAS:EXPRESSION"),
            require = 1)
    private ClassInheritanceMultiMap<?> removeEntityAtIndex_getEntityList(ClassInheritanceMultiMap<?>[] entityLists, int idx, Operation<ClassInheritanceMultiMap<?>> original, Entity entity, int index) {
        if (!isColumn) {
            return original.call(entityLists, idx - Coords.blockToCube(getWorld().getMinHeight()));
        } else if (cachedCube != null && cachedCube.getY() == idx) {
            cachedCube.getEntityContainer().remove(entity);
            return null;
        } else {
            getWorld().getCubeCache().getCube(this.x, idx, this.z).getEntityContainer().remove(entity);
            return null;
        }
    }

    @WrapOperation(method = "removeEntityAtIndex",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/util/ClassInheritanceMultiMap;remove(Ljava/lang/Object;)Z"
            ),
            require = 1)
    private boolean removeEntityAtIndex_getEntityList(ClassInheritanceMultiMap<Object> obj, Object entity, Operation<Boolean> original) {
        if (!isColumn) {
            return original.call(obj, entity);
        }
        assert obj == null;
        return true; // ignored
    }

    // ==============================================
    //                addTileEntity
    // ==============================================

    @WrapOperation(method = "addTileEntity(Lnet/minecraft/tileentity/TileEntity;)V",
            at = @At(value = "FIELD", target = "Lnet/minecraft/world/chunk/Chunk;loaded:Z"))
    private boolean addTileEntity_isChunkLoadedCubeRedirect(Chunk chunk, Operation<Boolean> original, TileEntity te) {
        if (!isColumn) {
            return original.call(chunk);
        }
        ICube cube = ((IColumn) this).getLoadedCube(blockToCube(te.getPos().getY()));
        return cube != null && cube.isCubeLoaded();
    }

    // ==============================================
    //              removeTileEntity
    // ==============================================

    @WrapOperation(method = "removeTileEntity", at = @At(value = "FIELD", target = "Lnet/minecraft/world/chunk/Chunk;loaded:Z"))
    private boolean removeTileEntity_isChunkLoadedCubeRedirect(Chunk chunk, Operation<Boolean> original, BlockPos pos) {
        if (!isColumn) {
            return original.call(chunk);
        }
        ICube cube = ((IColumn) this).getLoadedCube(blockToCube(pos.getY()));
        return cube != null && cube.isCubeLoaded();
    }

    // ==============================================
    //                  onLoad
    // ==============================================

    @Inject(method = "onLoad", at = @At("HEAD"), cancellable = true)
    private void onChunkLoad_CubicChunks(CallbackInfo cbi) {
        if (!isColumn) {
            return;
        }
        cbi.cancel();
        this.loaded = true;
        for (Cube cube : cubeMap) {
            // A native column-data listener may already have loaded and initialized this cube.
            if (!cube.isCubeLoaded()) {
                cube.onLoad();
            }
        }
        MinecraftForge.EVENT_BUS.post(new Load((Chunk) (Object) this));
    }

    // ==============================================
    //                onUnload
    // ==============================================

    @Inject(method = "onUnload", at = @At("HEAD"), cancellable = true)
    private void onChunkUnload_CubicChunks(CallbackInfo cbi) {
        if (!isColumn) {
            return;
        }
        cbi.cancel();
        this.loaded = false;

        for (Cube cube : cubeMap) {
            cube.onUnload();
        }
        MinecraftForge.EVENT_BUS.post(new net.minecraftforge.event.world.ChunkEvent.Unload((Chunk) (Object) this));
    }

    // ==============================================
    //        getEntitiesWithinAABBForEntity
    // ==============================================

    @Inject(method = "getEntitiesWithinAABBForEntity", at = @At("HEAD"), cancellable = true)
    private void getEntitiesWithinAABBForEntity_CubicChunks(@Nullable Entity entityIn, AxisAlignedBB aabb,
            List<Entity> listToFill, Predicate<? super Entity> filter, CallbackInfo cbi) {
        if (!isColumn) {
            return;
        }
        cbi.cancel();

        int minY = MathHelper.floor((aabb.minY - World.MAX_ENTITY_RADIUS) / Cube.SIZE_D);
        int maxY = MathHelper.floor((aabb.maxY + World.MAX_ENTITY_RADIUS) / Cube.SIZE_D);
        minY = MathHelper.clamp(minY,
                blockToCube(getWorld().getMinHeight()),
                blockToCube(getWorld().getMaxHeight()));
        maxY = MathHelper.clamp(maxY,
                blockToCube(getWorld().getMinHeight()),
                blockToCube(getWorld().getMaxHeight()));

        for (Cube cube : cubeMap.cubes(minY, maxY)) {
            if (cube.getEntityContainer().getEntitySet().isEmpty()) {
                continue;
            }
            for (Entity entity : cube.getEntityContainer().getEntitySet()) {
                if (!entity.getEntityBoundingBox().intersects(aabb) || entity == entityIn) {
                    continue;
                }
                if (filter == null || filter.apply(entity)) {
                    listToFill.add(entity);
                }

                Entity[] parts = entity.getParts();

                if (parts != null) {
                    for (Entity part : parts) {
                        if (part != entityIn && part.getEntityBoundingBox().intersects(aabb)
                                && (filter == null || filter.apply(part))) {
                            listToFill.add(part);
                        }
                    }
                }
            }
        }
    }

    // ==============================================
    //          getEntitiesOfTypeWithinAABB
    // ==============================================

    @Inject(method = "getEntitiesOfTypeWithinAABB", at = @At("HEAD"), cancellable = true)
    private <T extends Entity> void getEntitiesOfTypeWithinAAAB_CubicChunks(Class<? extends T> entityClass,
            AxisAlignedBB aabb, List<T> listToFill, Predicate<? super T> filter, CallbackInfo cbi) {
        if (!isColumn) {
            return;
        }
        cbi.cancel();

        int minY = MathHelper.floor((aabb.minY - World.MAX_ENTITY_RADIUS) / Cube.SIZE_D);
        int maxY = MathHelper.floor((aabb.maxY + World.MAX_ENTITY_RADIUS) / Cube.SIZE_D);
        minY = MathHelper.clamp(minY,
                blockToCube(getWorld().getMinHeight()),
                blockToCube(getWorld().getMaxHeight()));
        maxY = MathHelper.clamp(maxY,
                blockToCube(getWorld().getMinHeight()),
                blockToCube(getWorld().getMaxHeight()));

        for (Cube cube : cubeMap.cubes(minY, maxY)) {
            for (T t : cube.getEntityContainer().getEntitySet().getByClass(entityClass)) {
                if (t.getEntityBoundingBox().intersects(aabb) && (filter == null || filter.apply(t))) {
                    listToFill.add(t);
                }
            }
        }
    }

    // public boolean needsSaving(boolean p_76601_1_) - TODO: needsSaving

    // ==============================================
    //            getPrecipitationHeight
    // ==============================================

    @Inject(method = "getPrecipitationHeight", at = @At(value = "HEAD"), cancellable = true)
    private void getPrecipitationHeight_CubicChunks_Replace(BlockPos pos, CallbackInfoReturnable<BlockPos> cbi) {
        if (isColumn) {
            // TODO: precipitationHeightMap
            BlockPos ret = new BlockPos(pos.getX(), ((IColumn) this).getHeightValue(blockToLocal(pos.getX()), pos.getY(), blockToLocal(pos.getZ())), pos.getZ());
            cbi.setReturnValue(ret);
        }
    }

    // ==============================================
    //                    onTick
    // ==============================================

    // TODO: check if we are out of time earlier?
    @Inject(method = "onTick", at = @At(value = "RETURN"))
    private void onTick_CubicChunks_TickCubes(boolean tryToTickFaster, CallbackInfo cbi) {
        if (!isColumn) {
            return;
        }
        this.ticked = true;
        this.isLightPopulated = true;
        // do nothing, we tick cubes directly
    }

    // ==============================================
    //               isEmptyBetween
    // ==============================================

    /**
     * @param startY bottom Y coordinate
     * @param endY top Y coordinate
     * @return true if the specified height range is empty
     * @author Barteks2x
     * @reason original function limited to storage arrays.
     */
    @Overwrite
    public boolean isEmptyBetween(int startY, int endY) {
        if (startY < getWorld().getMinHeight()) {
            startY = getWorld().getMinHeight();
        }

        if (endY >= getWorld().getMaxHeight()) {
            endY = getWorld().getMaxHeight() - 1;
        }

        for (int i = startY; i <= endY; i += Cube.SIZE) {
            ExtendedBlockStorage extendedblockstorage = getEBS_CubicChunks(blockToCube(i));

            if (extendedblockstorage != NULL_BLOCK_STORAGE && !extendedblockstorage.isEmpty()) {
                return false;
            }
        }

        return true;
    }

    // ==============================================
    //              setStorageArrays
    // ==============================================

    @Inject(method = "setStorageArrays", at = @At(value = "HEAD"))
    private void setStorageArrays_CubicChunks_NotSupported(ExtendedBlockStorage[] newStorageArrays, CallbackInfo cbi) {
        if (isColumn) {
            throw new UnsupportedOperationException("setting storage arrays it not supported with cubic chunks");
        }
    }

    // ==============================================
    //                  checkLight
    // ==============================================

    @Inject(method = "checkLight()V", at = @At(value = "HEAD"), cancellable = true)
    private void checkLight_CubicChunks_NotSupported(CallbackInfo cbi) {
        if (isColumn) {
            // we use FirstLightProcessor instead
            cbi.cancel();
        }
    }

    // private void setSkylightUpdated() - noone should use it

    // private void checkLightSide(EnumFacing facing) - noone should use it

    // private boolean checkLight(int x, int z) - TODO: checkLight

    // ==============================================
    //           removeInvalidTileEntity
    // ==============================================

    @WrapOperation(method = "removeInvalidTileEntity", at = @At(value = "FIELD", target = "Lnet/minecraft/world/chunk/Chunk;loaded:Z"))
    private boolean removeInvalidTileEntity_isChunkLoadedCubeRedirect(Chunk chunk, Operation<Boolean> original, BlockPos pos) {
        if (!isColumn) {
            return original.call(chunk);
        }
        ICube cube = ((IColumn) this).getLoadedCube(blockToCube(pos.getY()));
        return cube != null && cube.isCubeLoaded();
    }

    // ==============================================
    //             enqueueRelightChecks
    // ==============================================

    @Inject(method = "enqueueRelightChecks", at = @At(value = "HEAD"), cancellable = true)
    private void enqueueRelightChecks_CubicChunks(CallbackInfo cbi) {
        if (!isColumn) {
            return;
        }
        cbi.cancel();
        if (CubicChunksConfig.relightChecksPerTickPerColumn > 0 && (!world.isRemote || CubicChunksConfig.doClientLightFixes)) {
            cubeMap.enqueueRelightChecks();
        }
    }
}
