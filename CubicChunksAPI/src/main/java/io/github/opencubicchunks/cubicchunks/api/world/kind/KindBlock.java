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
package io.github.opencubicchunks.cubicchunks.api.world.kind;

import io.github.opencubicchunks.cubicchunks.api.world.word.BlockWords;
import io.github.opencubicchunks.cubicchunks.api.world.word.IWordBlock;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.block.Block;
import net.minecraft.block.SoundType;
import net.minecraft.block.material.EnumPushReaction;
import net.minecraft.block.material.MapColor;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.BlockFaceShape;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.NonNullList;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.world.Explosion;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

/**
 * A carrier block: one registered block whose positions are each one of many {@linkplain Kind kinds}, named by a slot
 * in the position's {@linkplain BlockWords block word}. It answers by its kind everything the game asks with a
 * position, and so holds thousands of kinds on one block id, with no block entity.
 *
 * <p><b>What a kind answers</b> (the methods overridden here): light given off, hardness, blast resistance, sound,
 * the collision box, the outline box, the face shape, drops, the picked item and the item a position stands for.
 *
 * <p><b>What only the carrier answers</b>, because the game asks it of the state alone, with no position: the
 * material and so the harvest rule, the map color the constructor takes, opacity (the game has a by-position call,
 * but Cubature's height maps and renderers' light tables read the state's), whether it is a full, opaque or normal
 * cube, the render type and layer, the push reaction, the harvest tool and level, and the silk-touch drop. Kinds
 * that must differ in any of these belong on different carriers.
 *
 * <p><b>The word goes with the state.</b> Anything that sets this block's state without its word (a command, a
 * structure, another mod, a falling block entity made of it) leaves the no-kind, whose answers are the set's safest.
 * A carrier is never pushed by a piston, since a piston moves a state and drops its word. Silk touch never applies.
 * Place a kind with {@link #place}; a plain {@code setBlockState} of the carrier places the no-kind.
 *
 * <p>The word is read through whatever block access the game passes. A world, a snapshot and the game's own render
 * region cache of a cubic world answer; any other access reads 0, the no-kind.
 */
@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
public abstract class KindBlock extends Block implements IWordBlock {

    private final Kinds kinds;

    protected KindBlock(Material material, MapColor color, Kinds kinds) {
        super(material, color);
        this.kinds = kinds;
    }

    public final Kinds kinds() {
        return kinds;
    }

    /** The carrier's item, which holds a kind's slot as its damage: a {@link KindItemBlock} of this block. */
    public Item item() {
        return Item.getItemFromBlock(this);
    }

    /** A stack of the carrier's item for a kind. The no-kind has no item: it gives the empty stack. */
    public ItemStack stack(Kind kind, int count) {
        int slot = kind.slot();
        return slot < 1 || slot > Kinds.MAX_ITEM_SLOT ? ItemStack.EMPTY : new ItemStack(item(), count, slot);
    }

    /** The kind at a position of this carrier. */
    public final Kind kind(IBlockAccess access, BlockPos pos) {
        return kinds.ofWord(BlockWords.get(access, pos));
    }

    /**
     * Places a kind: the carrier's state and the kind's word as one change, so that nothing sees the carrier without
     * its kind. Over the same state it changes the kind alone, keeps the word's other bits, and has the light looked
     * at again when the two kinds give off different light, which a change of word alone does not do.
     *
     * <p>During an item's use on a server, Forge keeps a snapshot of the position either way, since a change of kind
     * alone is {@linkplain BlockWords#setCaptured captured} as a change of state is: the placement event names the
     * position, and a cancelled use puts back the kind that was there.
     *
     * @param flags as for {@link World#setBlockState}; 2 sends the change to clients
     * @return whether the state or the word changed
     */
    public boolean place(World world, BlockPos pos, IBlockState state, Kind kind, int flags) {
        if (state.getBlock() != this) {
            throw new IllegalArgumentException(state + " is not a state of " + getRegistryName());
        }
        boolean rekind = world.getBlockState(pos) == state;
        int before = rekind ? BlockWords.get(world, pos) : 0;
        int light = rekind ? kinds.ofWord(before).light() : 0;
        int word = kinds.with(before, kind);
        boolean changed = rekind ? BlockWords.setCaptured(world, pos, word, flags)
                : BlockWords.setWithState(world, pos, state, word, flags);
        if (!changed) {
            return false;
        }
        if (rekind && light != kind.light()) {
            world.checkLight(pos);
        }
        return true;
    }

    // ---- the word

    /** The kind field alone, unless a subclass keeps more in the word and says so. */
    @Override
    public int wordBits() {
        return kinds.field().end();
    }

    // ---- asked of the state alone: the carrier's, the same for every kind

    /** Never pushed: a piston moves a block's state and drops its word. */
    @Override
    public final EnumPushReaction getPushReaction(IBlockState state) {
        return EnumPushReaction.BLOCK;
    }

    /** Never: the silk-touch drop is asked of the state alone, which does not know the kind. */
    @Override
    public final boolean canSilkHarvest(World world, BlockPos pos, IBlockState state, EntityPlayer player) {
        return false;
    }

    // ---- asked with a position: the kind's

    @Override
    public int getLightValue(IBlockState state, IBlockAccess world, BlockPos pos) {
        return kind(world, pos).light();
    }

    @Override
    public float getBlockHardness(IBlockState state, World world, BlockPos pos) {
        return kind(world, pos).hardness();
    }

    @Override
    public float getExplosionResistance(World world, BlockPos pos, @Nullable Entity exploder, Explosion explosion) {
        return kind(world, pos).resistance();
    }

    @Override
    public SoundType getSoundType(IBlockState state, World world, BlockPos pos, @Nullable Entity entity) {
        SoundType sound = kind(world, pos).sound();
        return sound == null ? super.getSoundType(state, world, pos, entity) : sound;
    }

    @Nullable
    @Override
    public AxisAlignedBB getCollisionBoundingBox(IBlockState state, IBlockAccess world, BlockPos pos) {
        return kind(world, pos).collision();
    }

    @Override
    public AxisAlignedBB getBoundingBox(IBlockState state, IBlockAccess source, BlockPos pos) {
        return kind(source, pos).bounds();
    }

    @Override
    public BlockFaceShape getBlockFaceShape(IBlockAccess world, IBlockState state, BlockPos pos, EnumFacing face) {
        return Kind.FULL.equals(kind(world, pos).collision()) ? BlockFaceShape.SOLID : BlockFaceShape.UNDEFINED;
    }

    @Override
    public boolean isPassable(IBlockAccess world, BlockPos pos) {
        return kind(world, pos).collision() == null;
    }

    /**
     * The kind that drops. While the carrier is still in place (a blast, a flood, {@code World.destroyBlock}) it is
     * the position's own. A player's harvest clears the block first, so there it is the kind of the word that the
     * clearing took, which Cubature keeps for the tick.
     */
    protected Kind dropping(IBlockAccess world, BlockPos pos) {
        if (world.getBlockState(pos).getBlock() == this) {
            return kind(world, pos);
        }
        return world instanceof World ? kinds.ofWord(BlockWords.removed((World) world, pos)) : kinds.none();
    }

    @Override
    public void getDrops(NonNullList<ItemStack> drops, IBlockAccess world, BlockPos pos, IBlockState state, int fortune) {
        dropping(world, pos).drops(drops, this, world, pos, fortune);
    }

    @Override
    public ItemStack getPickBlock(IBlockState state, RayTraceResult target, World world, BlockPos pos, EntityPlayer player) {
        return stack(kind(world, pos), 1);
    }

    @Override
    public ItemStack getItem(World world, BlockPos pos, IBlockState state) {
        return stack(kind(world, pos), 1);
    }
}
