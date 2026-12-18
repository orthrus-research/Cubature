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
package io.github.opencubicchunks.cubicchunks.core.world.cube;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import io.github.opencubicchunks.cubicchunks.api.worldgen.CubePrimer;
import io.netty.buffer.Unpooled;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.network.PacketBuffer;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.chunk.BlockStateContainer;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import org.junit.Test;

import java.lang.reflect.Field;

/**
 * A cube's section holds every state number a block id up to 65,535 gives, in memory and on the wire, where the
 * game's own container does not.
 */
public class TestCubeSection {

    private static final IBlockState AIR = Blocks.AIR.getDefaultState();

    private static void fill(ExtendedBlockStorage section, IBlockState[] blocks) {
        for (int i = 0; i < 4096; i++) {
            section.set(i & 15, i >> 8, i >> 4 & 15, blocks[i]);
        }
    }

    private static void assertBlocks(IBlockState[] expected, ExtendedBlockStorage section) {
        for (int i = 0; i < 4096; i++) {
            assertSame("block " + i, expected[i], section.get(i & 15, i >> 8, i >> 4 & 15));
            assertSame("block " + i + " through the container", expected[i], section.getData().get(i & 15, i >> 8, i >> 4 & 15));
        }
    }

    private static int count(ExtendedBlockStorage section, String name) {
        try {
            Field field = ExtendedBlockStorage.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.getInt(section);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static int notAir(IBlockState[] blocks) {
        int count = 0;
        for (IBlockState state : blocks) {
            if (state.getBlock() != Blocks.AIR) count++;
        }
        return count;
    }

    private static int ticking(IBlockState[] blocks) {
        int count = 0;
        for (IBlockState state : blocks) {
            if (state.getBlock() != Blocks.AIR && state.getBlock().getTickRandomly()) count++;
        }
        return count;
    }

    private static int bits(ExtendedBlockStorage section) {
        return ((CubeBlockStates) section.getData()).bits();
    }

    /** The fault this section is for: the game's container sizes itself by how many states there are. */
    @Test public void theGamesContainerRefusesAHighNumberPastItsPalette() {
        IBlockState[] blocks = HighStates.blocks(300, false);
        int gameBits = MathHelper.log2DeBruijn(Block.BLOCK_STATE_IDS.size());
        assertTrue("the game packs numbers in " + gameBits + " bits here", gameBits < 20);
        BlockStateContainer container = new BlockStateContainer();
        for (int i = 0; i < 4096; i++) {
            container.set(i & 15, i >> 8, i >> 4 & 15, blocks[i]);
        }
        try {
            container.set(0, 0, 0, HighStates.HIGH.get(3));
            fail("the game's container took state number " + HighStates.HIGH_NUMBERS[3] + " in " + gameBits + " bits");
        } catch (IllegalArgumentException expected) {
            // BitArray refuses a value its bits cannot hold
        }
    }

    @Test public void aPaletteHoldsHighNumbersAsTheGameHoldsThem() {
        IBlockState[] blocks = HighStates.blocks(200, true);
        CubeSection section = new ReflectedCubeSection(0, true);
        fill(section, blocks);
        assertFalse("256 states or fewer stay in the game's container", section.isWide());
        assertBlocks(blocks, section);
        assertEquals(notAir(blocks), count(section, "blockRefCount"));
    }

    @Test public void pastThePaletteEveryNumberIsHeld() {
        IBlockState[] blocks = HighStates.blocks(600, true);
        CubeSection section = new ReflectedCubeSection(0, true);
        fill(section, blocks);
        assertTrue(section.isWide());
        assertBlocks(blocks, section);
        assertEquals("the highest number is 1,048,574", 20, bits(section));
        assertEquals(notAir(blocks), count(section, "blockRefCount"));
        assertEquals(ticking(blocks), count(section, "tickRefCount"));
        assertFalse(section.isEmpty());

        // blocks set and cleared afterwards are counted as the game counts them
        section.set(1, 0, 0, Blocks.GRASS.getDefaultState());
        section.set(2, 0, 0, HighStates.HIGH.get(0));
        section.set(100 & 15, 100 >> 8, 100 >> 4 & 15, AIR);
        assertSame(Blocks.GRASS.getDefaultState(), section.get(1, 0, 0));
        assertSame(HighStates.HIGH.get(0), section.get(2, 0, 0));
        assertSame(AIR, section.get(100 & 15, 100 >> 8, 100 >> 4 & 15));
        assertEquals(notAir(blocks) + 1, count(section, "blockRefCount"));
        assertEquals("grass ticks randomly", ticking(blocks) + 1, count(section, "tickRefCount"));
        section.recalculateRefCounts();
        assertEquals(notAir(blocks) + 1, count(section, "blockRefCount"));
        assertEquals(ticking(blocks) + 1, count(section, "tickRefCount"));
    }

    @Test public void aSectionIsNoWiderThanItsNumbersNeedAndWidensForAHigherOne() {
        IBlockState[] blocks = HighStates.blocks(600, false);
        CubeSection section = new ReflectedCubeSection(0, true);
        fill(section, blocks);
        assertTrue(section.isWide());
        int highest = 0;
        for (IBlockState state : blocks) highest = Math.max(highest, Block.BLOCK_STATE_IDS.get(state));
        assertEquals(CubeBlockStates.bitsFor(highest), bits(section));
        assertTrue("the game's own numbers need 12 bits", bits(section) <= 12);

        section.set(5, 5, 5, HighStates.HIGH.get(1));
        blocks[5 << 8 | 5 << 4 | 5] = HighStates.HIGH.get(1);
        assertEquals(CubeBlockStates.bitsFor(HighStates.HIGH_NUMBERS[1]), bits(section));
        assertBlocks(blocks, section);
    }

    @Test public void theWireCarriesASectionEitherWay() {
        for (int distinct : new int[] {10, 200, 600}) {
            for (boolean high : new boolean[] {false, true}) {
                IBlockState[] blocks = HighStates.blocks(distinct, high);
                CubeSection sent = new ReflectedCubeSection(0, true);
                fill(sent, blocks);
                PacketBuffer buf = new PacketBuffer(Unpooled.buffer());
                sent.getData().write(buf);
                int written = buf.writerIndex();
                assertEquals("the size the encoder asks for", written, sent.getData().getSerializedSize());

                CubeSection received = new ReflectedCubeSection(0, true);
                received.readBlocks(buf);
                assertEquals("every byte is read", written, buf.readerIndex());
                received.recalculateRefCounts();
                assertEquals(sent.isWide(), received.isWide());
                assertBlocks(blocks, received);
                assertEquals(notAir(blocks), count(received, "blockRefCount"));

                buf.readerIndex(0);
                CubeSection.skipBlocks(buf);
                assertEquals("a section that is not read is skipped whole", written, buf.readerIndex());

                // a section that held other blocks takes what is sent, whichever way each was held
                for (int other : new int[] {10, 600}) {
                    CubeSection reused = new ReflectedCubeSection(0, true);
                    fill(reused, HighStates.blocks(other, true));
                    buf.readerIndex(0);
                    reused.readBlocks(buf);
                    assertEquals(sent.isWide(), reused.isWide());
                    assertBlocks(blocks, reused);
                }
            }
        }
    }

    @Test public void aSectionTheGameMadeIsTakenOverWithItsLight() {
        IBlockState[] blocks = HighStates.blocks(40, true);
        ExtendedBlockStorage game = new ExtendedBlockStorage(48, true);
        fill(game, blocks);
        game.setBlockLight(3, 4, 5, 11);
        game.setSkyLight(6, 7, 8, 13);

        CubeSection section = CubeSection.adopt(game);
        assertEquals(48, section.getYLocation());
        assertBlocks(blocks, section);
        assertEquals(count(game, "blockRefCount"), count(section, "blockRefCount"));
        assertEquals(count(game, "tickRefCount"), count(section, "tickRefCount"));
        assertEquals(11, section.getBlockLight(3, 4, 5));
        assertEquals(13, section.getSkyLight(6, 7, 8));
        assertSame("light set through the game's reference still reaches the cube", game.getBlockLight(), section.getBlockLight());
        assertSame(game.getSkyLight(), section.getSkyLight());

        ExtendedBlockStorage dark = new ExtendedBlockStorage(0, false);
        assertNotNull(CubeSection.adopt(dark));
        assertSame("a section without sky light stays without", null, CubeSection.adopt(dark).getSkyLight());
    }

    @Test public void aBlockChangeCarriesTheHighestNumber() {
        // PacketCubeBlockChange sends a state number as a varint of up to four bytes
        PacketBuffer buf = new PacketBuffer(Unpooled.buffer());
        ByteBufUtils.writeVarInt(buf, HighStates.HIGH_NUMBERS[3], 4);
        assertSame(HighStates.HIGH.get(3), Block.BLOCK_STATE_IDS.getByValue(ByteBufUtils.readVarInt(buf, 4)));
    }

    @Test public void aPrimerHoldsHighNumbers() {
        IBlockState high = HighStates.HIGH.get(3);
        IBlockState stone = Blocks.STONE.getDefaultState();
        CubePrimer primer = new CubePrimer();
        primer.setBlockState(1, 2, 3, high);
        primer.setBlockState(4, 5, 6, HighStates.HIGH.get(0));
        assertSame(high, primer.getBlockState(1, 2, 3));
        assertSame(HighStates.HIGH.get(0), primer.getBlockState(4, 5, 6));
        assertSame(AIR, primer.getBlockState(0, 0, 0));

        primer.setBlockState(1, 2, 3, stone);
        assertSame("a block of 16 bits set over a longer one leaves none of it", stone, primer.getBlockState(1, 2, 3));

        CubePrimer filled = CubePrimer.createFilled(high);
        assertSame(high, filled.getBlockState(0, 0, 0));
        assertSame(high, filled.getBlockState(15, 15, 15));
        filled.setBlockState(15, 15, 15, stone);
        assertSame(stone, filled.getBlockState(15, 15, 15));
    }

    @Test public void aCubeBuiltFromAPrimerHoldsHighNumbers() {
        IBlockState[] blocks = HighStates.blocks(600, true);
        CubePrimer primer = new CubePrimer();
        for (int i = 0; i < 4096; i++) {
            primer.setBlockState(i & 15, i >> 8, i >> 4 & 15, blocks[i]);
        }
        ExtendedBlockStorage built = Cube.copyBlocks(primer, () -> new ReflectedCubeSection(0, true), null);
        assertNotNull(built);
        for (int i = 0; i < 4096; i++) {
            // the copy leaves a block of air material as air
            @SuppressWarnings("deprecation")
            IBlockState expected = blocks[i].getMaterial() == net.minecraft.block.material.Material.AIR ? AIR : blocks[i];
            assertSame("block " + i, expected, built.get(i & 15, i >> 8, i >> 4 & 15));
        }
    }
}
