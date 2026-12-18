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
package io.github.opencubicchunks.cubicchunks.core.network;

import static io.github.opencubicchunks.cubicchunks.api.util.Coords.blockToLocal;
import static net.minecraftforge.fml.common.network.ByteBufUtils.readVarInt;

import gnu.trove.TShortCollection;
import gnu.trove.iterator.TIntIterator;
import gnu.trove.set.TIntSet;
import gnu.trove.set.hash.TIntHashSet;
import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.core.CubicChunks;
import io.github.opencubicchunks.cubicchunks.core.asm.mixin.ICubicWorldInternal;
import io.github.opencubicchunks.cubicchunks.core.client.CubeProviderClient;
import io.github.opencubicchunks.cubicchunks.core.lighting.ILightingManager;
import io.github.opencubicchunks.cubicchunks.core.util.AddressTools;
import io.github.opencubicchunks.cubicchunks.core.world.ClientHeightMap;
import io.github.opencubicchunks.cubicchunks.core.world.IColumnInternal;
import io.github.opencubicchunks.cubicchunks.core.world.cube.BlankCube;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import io.github.opencubicchunks.cubicchunks.core.world.cube.WordArray;
import io.github.opencubicchunks.cubicchunks.core.world.cube.WordAsks;
import io.netty.buffer.ByteBuf;
import mcp.MethodsReturnNonnullByDefault;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;

@MethodsReturnNonnullByDefault
@ParametersAreNonnullByDefault
public class PacketCubeBlockChange implements IMessage {

    int[] heightValues;
    CubePos cubePos;
    short[] localAddresses;
    IBlockState[] blockStates;
    /** The block word at each address, as it stands with its state. */
    int[] words;

    public PacketCubeBlockChange() {
    }

    public PacketCubeBlockChange(Cube cube, TShortCollection localAddresses) {
        this.cubePos = cube.getCoords();
        this.localAddresses = localAddresses.toArray();
        this.blockStates = new IBlockState[localAddresses.size()];
        this.words = new int[localAddresses.size()];
        int i = localAddresses.size() - 1;
        TIntSet xzAddresses = new TIntHashSet();
        for (; i >= 0; i--) {
            int localAddress = this.localAddresses[i];
            int x = AddressTools.getLocalX(localAddress);
            int y = AddressTools.getLocalY(localAddress);
            int z = AddressTools.getLocalZ(localAddress);
            this.blockStates[i] = cube.getBlockState(x, y, z);
            this.words[i] = cube.getWord(WordArray.index(x, y, z));
            xzAddresses.add(AddressTools.getLocalAddress(x, z));
        }
        this.heightValues = new int[xzAddresses.size()];
        i = 0;
        TIntIterator it = xzAddresses.iterator();
        while (it.hasNext()) {
            int v = it.next();
            int height = ((IColumnInternal) cube.getColumn()).getTopYWithStaging(blockToLocal(v), blockToLocal(v));
            v |= height << 8;
            heightValues[i] = v;
            i++;
        }
    }

    @SuppressWarnings("deprecation") // Forge thinks we are trying to register a block or something :P
    @Override
    public void fromBytes(ByteBuf in) {
        this.cubePos = new CubePos(in.readInt(), in.readInt(), in.readInt());
        short numBlocks = in.readShort();
        localAddresses = new short[numBlocks];
        blockStates = new IBlockState[numBlocks];
        words = new int[numBlocks];

        for (int i = 0; i < numBlocks; i++) {
            localAddresses[i] = in.readShort();
            blockStates[i] = Block.BLOCK_STATE_IDS.getByValue(readVarInt(in, 4));
            words[i] = readVarInt(in, 5);
        }
        int numHmapChanges = in.readUnsignedByte();
        heightValues = new int[numHmapChanges];
        for (int i = 0; i < numHmapChanges; i++) {
            heightValues[i] = in.readInt();
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void toBytes(ByteBuf out) {
        out.writeInt(cubePos.getX());
        out.writeInt(cubePos.getY());
        out.writeInt(cubePos.getZ());
        out.writeShort(localAddresses.length);
        for (int i = 0; i < localAddresses.length; i++) {
            out.writeShort(localAddresses[i]);
            ByteBufUtils.writeVarInt(out, Block.BLOCK_STATE_IDS.get(blockStates[i]), 4);
            ByteBufUtils.writeVarInt(out, words[i], 5);
        }
        out.writeByte(heightValues.length);
        for (int v : heightValues) {
            out.writeInt(v);
        }
    }

    /**
     * Gives a client cube the server's word at a position, after its state ({@link Cube#takeWord}).
     *
     * @return whether the word changed
     */
    static boolean applyWord(Cube cube, BlockPos pos, int word) {
        return cube.takeWord(pos, word);
    }

    public static class Handler extends AbstractClientMessageHandler<PacketCubeBlockChange> {

        @Nullable @Override
        public void handleClientMessage(World world, EntityPlayer player, PacketCubeBlockChange packet, MessageContext ctx) {
            WorldClient worldClient = (WorldClient) world;
            CubeProviderClient cubeCache = (CubeProviderClient) worldClient.getChunkProvider();

            // get the cube
            Cube cube = cubeCache.getCube(packet.cubePos);
            if (cube instanceof BlankCube) {
                CubicChunks.LOGGER.error("Ignored block update to blank cube {}", packet.cubePos);
                return;
            }

            // Apply the blocks against the client's own heights first, as the server did: a block set
            // above its column's top relights the column below it, and storage created here starts
            // with the sky light of those heights. Taking the server's heights first skipped both,
            // leaving the edited columns of a new cube unlit above the edit.
            // These writes are followed by their words, so none of them is a word to ask the server for.
            WordAsks.own(true);
            try {
                for (int i = 0; i < packet.localAddresses.length; i++) {
                    BlockPos pos = cube.localAddressToBlockPos(packet.localAddresses[i]);
                    worldClient.invalidateBlockReceiveRegion(pos.getX(), pos.getY(), pos.getZ(), pos.getX(), pos.getY(), pos.getZ());
                    worldClient.setBlockState(pos, packet.blockStates[i], 3);
                    // Then its word: a changed state reset it, and a word may have changed alone.
                    applyWord(cube, pos, packet.words[i]);
                    WordAsks.settled(pos);
                }
            } finally {
                WordAsks.own(false);
            }
            // Then the server's heights, relighting where the client's estimate differs.
            ClientHeightMap index = (ClientHeightMap) cube.getColumn().getOpacityIndex();
            ILightingManager lighting = ((ICubicWorldInternal) worldClient).getLightingManager();
            for (int hmapUpdate : packet.heightValues) {
                int x = hmapUpdate & 0xF;
                int z = (hmapUpdate >> 4) & 0xF;
                //height is signed, so don't use unsigned shift
                int height = hmapUpdate >> 8;
                int oldHeight = index.getTopBlockY(x, z);
                if (oldHeight != height) {
                    index.setHeight(x, z, height);
                    lighting.updateLightBetween(cube.getColumn(), x, oldHeight, height, z);
                }
            }
            cube.getTileEntityMap().values().forEach(TileEntity::updateContainingBlockInfo);
        }
    }
}
