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
package io.github.opencubicchunks.cubicchunks.lab.ids;

import io.github.opencubicchunks.cubicchunks.api.world.ICube;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorld;
import io.github.opencubicchunks.cubicchunks.core.world.cube.CubeBlockStates;
import io.github.opencubicchunks.cubicchunks.core.world.cube.CubeSection;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.monster.EntityEnderman;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.inventory.Container;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Consumer;
import java.util.zip.CRC32;

/** What a side reads back of its own world and player, in the same words on the server and on the client. */
final class LabIdsReport {
    static final String ENDERMAN = "cubiclabids";

    private LabIdsReport() {
    }

    static String at(BlockPos pos) {
        return pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    static String desc(IBlockState state) {
        return state.getBlock().getRegistryName() + "#" + state.getBlock().getMetaFromState(state);
    }

    static String stack(ItemStack stack) {
        if (stack.isEmpty()) return "item=empty id=-1 count=0 meta=0";
        return "item=" + stack.getItem().getRegistryName() + " id=" + Item.getIdFromItem(stack.getItem())
                + " count=" + stack.getCount() + " meta=" + stack.getMetadata();
    }

    /**
     * A cube as this side holds it: its section's class, whether its blocks are held as numbers and in how many
     * bits, and a checksum of every block's name and metadata in the section's order.
     */
    static String cube(World world, int cubeX, int cubeY, int cubeZ) {
        ICube cube = ((ICubicWorld) world).getCubeFromCubeCoords(cubeX, cubeY, cubeZ);
        ExtendedBlockStorage storage = cube.getStorage();
        CRC32 digest = new CRC32();
        Set<IBlockState> distinct = Collections.newSetFromMap(new IdentityHashMap<>());
        int notAir = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    IBlockState state = world.getBlockState(pos.setPos(cubeX * 16 + x, cubeY * 16 + y, cubeZ * 16 + z));
                    digest.update(desc(state).getBytes(StandardCharsets.UTF_8));
                    distinct.add(state);
                    if (state.getBlock() != Blocks.AIR) notAir++;
                }
            }
        }
        boolean wide = storage instanceof CubeSection && ((CubeSection) storage).isWide();
        return "cube=" + cubeX + "," + cubeY + "," + cubeZ + " holder=" + cube.getClass().getSimpleName()
                + " section=" + (storage == null ? "none" : storage.getClass().getSimpleName())
                + " wide=" + wide + " bits=" + (wide ? ((CubeBlockStates) storage.getData()).bits() : 0)
                + " digest=" + Long.toHexString(digest.getValue()) + " notAir=" + notAir + " distinct=" + distinct.size()
                + " empty=" + cube.isEmpty();
    }

    /** Every stack of the player's own container by its slot, the stack on the cursor, and a closing line. */
    static void inventory(EntityPlayer player, Consumer<String> out) {
        Container container = player.inventoryContainer;
        int held = 0;
        for (int i = 0; i < container.inventorySlots.size(); i++) {
            ItemStack stack = container.getSlot(i).getStack();
            if (!stack.isEmpty()) {
                out.accept("slot=" + i + " " + stack(stack));
                held++;
            }
        }
        out.accept("slot=cursor " + stack(player.inventory.getItemStack()));
        out.accept("slot=done held=" + held);
    }

    /** The block each of the lab's endermen holds, and a closing line. */
    static void endermen(World world, Consumer<String> out) {
        int found = 0;
        for (Entity entity : world.loadedEntityList) {
            if (entity instanceof EntityEnderman && ENDERMAN.equals(entity.getCustomNameTag())) {
                IBlockState held = ((EntityEnderman) entity).getHeldBlockState();
                // as the entity saves it: a block by number, or by name
                NBTTagCompound saved = new NBTTagCompound();
                ((EntityEnderman) entity).writeEntityToNBT(saved);
                String carried = saved.hasKey("carried", 8) ? "name:" + saved.getString("carried") : "number:" + saved.getShort("carried");
                out.accept("held=" + (held == null ? "none" : desc(held)) + " pos=" + at(entity.getPosition())
                        + " carried=" + carried + " carriedData=" + saved.getShort("carriedData"));
                found++;
            }
        }
        out.accept("held=done found=" + found);
    }
}
