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

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.opencubicchunks.cubicchunks.core.asm.MixinUtils;
import io.github.opencubicchunks.cubicchunks.api.world.ICube;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorld;
import io.github.opencubicchunks.cubicchunks.core.world.cube.BlankCube;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

import javax.annotation.ParametersAreNonnullByDefault;

import static io.github.opencubicchunks.cubicchunks.api.util.Coords.blockToCube;

/**
 * World class mixins related to block and entity ticking.
 */
@MethodsReturnNonnullByDefault
@ParametersAreNonnullByDefault
@Mixin(World.class)
public abstract class MixinWorld_Tick implements ICubicWorld {


    private int updateEntity_entityPosY;
    private int updateEntity_entityPosX;
    private int updateEntity_entityPosZ;
    private boolean updateEntity_isPlayer;

    @Shadow @Final public boolean isRemote;

    @Shadow public abstract long getTotalWorldTime();

    //TODO: handle private isAreaLoaded correctly
    @Shadow private boolean isAreaLoaded(int x1, int y1, int z1, int x2, int y2, int z2, boolean allowEmpty) {
        throw new Error();
    }

    @Shadow public abstract boolean isValid(BlockPos pos);

    /**
     * Redirect {@code isAreaLoaded} here, to use Y coordinate of the entity.
     * <p>
     * Vanilla uses a constant Y because blocks below y=0 and above y=256 are never loaded, which means that entities
     * would be getting stuck there.
     */
    @Group(name = "updateEntity", max = 2, min = 2)
    @WrapOperation(method = "updateEntityWithOptionalForce",
              at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;isAreaLoaded(IIIIIIZ)Z"),
              require = 1)
    private boolean canUpdateEntity(World _this, int startBlockX, int oldStartBlockY, int startBlockZ, int endBlockX, int oldEndBlockY, int endBlockZ, boolean allowEmpty, Operation<Boolean> original) {
        if (!this.isCubicWorld()) {
            return isAreaLoaded(startBlockX, oldStartBlockY, startBlockZ, endBlockX, oldEndBlockY, endBlockZ, allowEmpty);
        }

        BlockPos entityPos = new BlockPos(updateEntity_entityPosX, updateEntity_entityPosY, updateEntity_entityPosZ);
        if (!isValid(entityPos)) {
            return true; // can tick everything outside of limits
        }
        int r = (endBlockX - startBlockX) >> 1;
        Cube cube = null;
        if (!this.isRemote) {
            ICube at = this.getCubeCache().getLoadedCube(blockToCube(updateEntity_entityPosX), blockToCube(updateEntity_entityPosY),
                    blockToCube(updateEntity_entityPosZ));
            cube = at instanceof Cube && !(at instanceof BlankCube) ? (Cube) at : null;
            // as Forge does for a column it keeps: a cube a ticket keeps running needs no loaded margin around it
            if (cube != null && cube.getTickets().shouldTick()) {
                return true;
            }
        }

        boolean loaded = isAreaLoaded(updateEntity_entityPosX - r, updateEntity_entityPosY - r, updateEntity_entityPosZ - r,
                updateEntity_entityPosX + r, updateEntity_entityPosY + r, updateEntity_entityPosZ + r, true);
        // on a server, an entity moves only in a cube that runs; a player is never held still
        if (!loaded || this.isRemote || updateEntity_isPlayer) {
            return loaded;
        }
        return cube != null && cube.isRunning(getTotalWorldTime());
    }

    /**
     * On a server, a block entity updates only in a cube that runs. The one lookup answers whether the block is
     * loaded as well, as vanilla asks.
     */
    @WrapOperation(method = "updateEntities",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;isBlockLoaded(Lnet/minecraft/util/math/BlockPos;Z)Z"),
            require = 1)
    private boolean cubicchunks$updateBlockEntityWhereRunning(World world, BlockPos pos, boolean allowEmpty, Operation<Boolean> original) {
        if (this.isRemote || !this.isCubicWorld()) {
            return original.call(world, pos, allowEmpty);
        }
        return cubicchunks$runsAt(pos.getX(), pos.getY(), pos.getZ());
    }

    private boolean cubicchunks$runsAt(int blockX, int blockY, int blockZ) {
        ICube cube = this.getCubeCache().getLoadedCube(blockToCube(blockX), blockToCube(blockY), blockToCube(blockZ));
        return cube instanceof Cube && !(cube instanceof BlankCube) && ((Cube) cube).isRunning(getTotalWorldTime());
    }

    /**
     * Allows to get Y position of the updated entity.
     *
     * @param entity entity to update
     * @param force true if normal chunk area loaded checks should be ignored
     * @param ci callback info
     */
    @Group(name = "updateEntity")
    @Inject(method = "updateEntityWithOptionalForce",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/World;getPersistentChunks()Lcom/google/common/collect/ImmutableSetMultimap;", remap = false),
            require = 1)
    private void onIsAreaLoadedForUpdateEntityWithOptionalForce(Entity entity, boolean force, CallbackInfo ci) {
        updateEntity_entityPosY = MathHelper.floor(entity.posY);
        updateEntity_entityPosX = MathHelper.floor(entity.posX);
        updateEntity_entityPosZ = MathHelper.floor(entity.posZ);
        updateEntity_isPlayer = entity instanceof EntityPlayer;
    }
}
