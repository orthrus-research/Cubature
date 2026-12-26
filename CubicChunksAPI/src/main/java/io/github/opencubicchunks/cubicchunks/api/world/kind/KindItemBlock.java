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

import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.advancements.CriteriaTriggers;
import net.minecraft.block.state.IBlockState;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.NonNullList;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import javax.annotation.ParametersAreNonnullByDefault;

/**
 * A carrier's item: one registered item whose damage is the kind's slot.
 *
 * <p>The item declares subtypes, so stacks of different kinds never merge and the damage is read as a variant. It
 * has no maximum damage, so the game never treats the slot as wear. Slots run from 1 to
 * {@link Kinds#MAX_ITEM_SLOT}: damage 32,767 is the game's wildcard for "any variant" in recipes and the ore
 * dictionary and is never a kind, and damage 0 is the no-kind, which cannot be placed.
 */
@ParametersAreNonnullByDefault
@MethodsReturnNonnullByDefault
public class KindItemBlock extends ItemBlock {

    private final KindBlock carrier;

    public KindItemBlock(KindBlock carrier) {
        super(carrier);
        this.carrier = carrier;
        setHasSubtypes(true);
        setMaxDamage(0);
    }

    /** The kind a stack of this item is: the no-kind for damage 0, the wildcard and any slot without a running kind. */
    public final Kind kind(ItemStack stack) {
        return carrier.kinds().ofSlot(stack.getMetadata());
    }

    /** The slot is the item's own; the block it places has no metadata for it. */
    @Override
    public final int getMetadata(int damage) {
        return 0;
    }

    @Override
    public String getTranslationKey(ItemStack stack) {
        return super.getTranslationKey(stack) + "." + kind(stack).name();
    }

    /** Places the stack's kind with its word, as one change. A stack of the no-kind places nothing. */
    @Override
    public boolean placeBlockAt(ItemStack stack, EntityPlayer player, World world, BlockPos pos, EnumFacing side,
            float hitX, float hitY, float hitZ, IBlockState newState) {
        Kind kind = kind(stack);
        if (kind.isNone() || !carrier.place(world, pos, newState, kind, 11)) {
            return false;
        }
        IBlockState state = world.getBlockState(pos);
        if (state.getBlock() == carrier) {
            setTileEntityNBT(world, player, pos, stack);
            carrier.onBlockPlacedBy(world, pos, state, player, stack);
            if (player instanceof EntityPlayerMP) {
                CriteriaTriggers.PLACED_BLOCK.trigger((EntityPlayerMP) player, pos, stack);
            }
        }
        return true;
    }

    /** Every running kind that has a slot, in slot order. A carrier of thousands should list fewer. */
    @Override
    public void getSubItems(CreativeTabs tab, NonNullList<ItemStack> items) {
        if (isInCreativeTab(tab)) {
            int slots = carrier.kinds().table().size();
            for (int slot = 1; slot <= slots; slot++) {
                Kind kind = carrier.kinds().ofSlot(slot);
                if (!kind.isNone()) {
                    items.add(carrier.stack(kind, 1));
                }
            }
        }
    }
}
