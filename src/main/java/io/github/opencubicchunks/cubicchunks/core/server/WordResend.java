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
package io.github.opencubicchunks.cubicchunks.core.server;

import static io.github.opencubicchunks.cubicchunks.api.util.Coords.blockToLocal;

import gnu.trove.list.array.TShortArrayList;
import io.github.opencubicchunks.cubicchunks.api.util.CubePos;
import io.github.opencubicchunks.cubicchunks.api.world.ICube;
import io.github.opencubicchunks.cubicchunks.api.world.ICubicWorld;
import io.github.opencubicchunks.cubicchunks.api.world.word.BlockWords;
import io.github.opencubicchunks.cubicchunks.api.world.word.IWordBlock;
import io.github.opencubicchunks.cubicchunks.core.network.PacketCubeBlockChange;
import io.github.opencubicchunks.cubicchunks.core.network.PacketDispatcher;
import io.github.opencubicchunks.cubicchunks.core.util.AddressTools;
import io.github.opencubicchunks.cubicchunks.core.world.cube.BlankCube;
import io.github.opencubicchunks.cubicchunks.core.world.cube.Cube;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.management.PlayerChunkMap;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.util.BlockSnapshot;
import net.minecraftforge.event.world.BlockEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.PlayerEvent;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Sends a block's word again where the game's own block change packet may have lost it on a client. That packet
 * carries a state alone, and a client that sets a state resets the word, so a client that had guessed a block away
 * and is given it back holds it with no word.
 *
 * <p>Two ways, both by Cubature's own block change, which carries the word. Where Forge announces the refusal (a
 * break or a placement that a listener cancelled), the position is sent to everyone who watches it, at the end of
 * the tick like any change. Where nothing announces it (a dig the server has not finished, spawn protection), the
 * client asks ({@link io.github.opencubicchunks.cubicchunks.core.network.PacketWordRequest}) and is answered alone.
 */
public final class WordResend {

    private static final Map<UUID, WordAskBudget> BUDGETS = new HashMap<>();
    private static int afterBreak;
    private static int afterPlace;
    private static int asks;
    private static int answered;
    private static int declined;

    /** A listener cancelled a break: the game tells the breaker the state alone. */
    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void onBreakRefused(BlockEvent.BreakEvent event) {
        if (event.isCanceled() && resend(event.getWorld(), event.getPos())) {
            afterBreak++;
        }
    }

    /**
     * A listener cancelled a placement, of one block or of several. Forge puts back what was there once every
     * listener has run, so the positions still hold what was placed: one with a word is sent again, and what goes
     * out at the end of the tick is what stands there then.
     */
    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void onPlaceRefused(BlockEvent.PlaceEvent event) {
        if (!event.isCanceled()) {
            return;
        }
        if (event instanceof BlockEvent.MultiPlaceEvent) {
            for (BlockSnapshot placed : ((BlockEvent.MultiPlaceEvent) event).getReplacedBlockSnapshots()) {
                if (resend(event.getWorld(), placed.getPos())) {
                    afterPlace++;
                }
            }
        } else if (resend(event.getWorld(), event.getPos())) {
            afterPlace++;
        }
    }

    @SubscribeEvent
    public void onLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        BUDGETS.remove(event.player.getUniqueID());
    }

    /** Marks a position that holds a word to be sent to its watchers again. */
    private static boolean resend(World world, BlockPos pos) {
        if (world.isRemote || BlockWords.get(world, pos) == 0) {
            return false;
        }
        IBlockState state = world.getBlockState(pos);
        world.notifyBlockUpdate(pos, state, state, 2);
        return true;
    }

    /**
     * Answers a player's ask: for each position in a cube the player has been sent, that is loaded and holds a block
     * that reads its word, the block and the word as they stand. Other positions are left unanswered, and so are
     * those beyond the player's budget. Server thread. It loads nothing.
     */
    public static void answer(EntityPlayerMP player, BlockPos[] positions) {
        asks++;
        WorldServer world = player.getServerWorld();
        PlayerChunkMap map = world.getPlayerChunkMap();
        if (positions.length == 0 || !((ICubicWorld) world).isCubicWorld() || !(map instanceof PlayerCubeMap)) {
            declined += positions.length;
            return;
        }
        PlayerCubeMap watched = (PlayerCubeMap) map;
        int allowed = BUDGETS.computeIfAbsent(player.getUniqueID(), id -> new WordAskBudget())
                .allow(world.getMinecraftServer().getTickCounter(), positions.length);
        declined += positions.length - allowed;
        Map<Cube, TShortArrayList> byCube = new LinkedHashMap<>();
        for (int i = 0; i < allowed; i++) {
            BlockPos pos = positions[i];
            CubePos at = CubePos.fromBlockCoords(pos);
            ICube cube = watched.isPlayerWatchingCube(player, at.getX(), at.getY(), at.getZ())
                    ? ((ICubicWorld) world).getCubeCache().getLoadedCube(at) : null;
            if (!(cube instanceof Cube) || cube instanceof BlankCube
                    || !(cube.getBlockState(pos).getBlock() instanceof IWordBlock)) {
                declined++;
                continue;
            }
            byCube.computeIfAbsent((Cube) cube, c -> new TShortArrayList()).add((short) AddressTools.getLocalAddress(
                    blockToLocal(pos.getX()), blockToLocal(pos.getY()), blockToLocal(pos.getZ())));
        }
        for (Map.Entry<Cube, TShortArrayList> entry : byCube.entrySet()) {
            PacketDispatcher.sendTo(new PacketCubeBlockChange(entry.getKey(), entry.getValue()), player);
            answered += entry.getValue().size();
        }
    }

    /** Counts since the server started: resent after a refused break, after a refused placement, asks, positions
     * answered, positions left unanswered. */
    public static int[] counts() {
        return new int[] {afterBreak, afterPlace, asks, answered, declined};
    }
}
