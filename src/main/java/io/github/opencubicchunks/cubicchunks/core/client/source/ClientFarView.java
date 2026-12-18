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
package io.github.opencubicchunks.cubicchunks.core.client.source;

import io.github.opencubicchunks.cubicchunks.api.farview.FarPatch;
import io.github.opencubicchunks.cubicchunks.api.farview.FarTiles;
import io.github.opencubicchunks.cubicchunks.api.farview.IFarView;
import io.github.opencubicchunks.cubicchunks.core.CubicChunks;
import io.github.opencubicchunks.cubicchunks.core.network.PacketDispatcher;
import io.github.opencubicchunks.cubicchunks.core.network.PacketFarViewIndex;
import io.github.opencubicchunks.cubicchunks.core.network.PacketFarViewInterest;
import io.github.opencubicchunks.cubicchunks.core.network.PacketFarViewRequest;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.world.World;

import java.util.ArrayDeque;

import javax.annotation.Nullable;

/**
 * The client's far view (docs/CHANGE-BUS.md, milestone 3): the edit versions the server told of, kept for every level
 * as the highest of the level-0 tiles under each tile, the patches that arrived, and the requests and interest waiting
 * to be sent. It belongs to the world the server's offer arrived in, and forgets everything when that world goes.
 * Client thread.
 */
public final class ClientFarView implements IFarView {

    public static final ClientFarView INSTANCE = new ClientFarView();

    private static final boolean LOG = Boolean.getBoolean("cubature.farViewLog");
    /** Patches kept for the renderer to take; past this the oldest are dropped, to be asked for again. */
    private static final int MAXIMUM_PATCHES = 4096;

    @Nullable private World world;
    private int dimension;
    private final Long2LongOpenHashMap[] versions = new Long2LongOpenHashMap[FarTiles.LEVELS];
    private long stamp;
    private final ArrayDeque<FarPatch> patches = new ArrayDeque<>();
    private final LongArrayList requests = new LongArrayList();
    private boolean interestWanted;
    private int wantX, wantZ, wantRadius;
    private boolean interestSent;
    private int sentX, sentZ, sentRadius;
    private long patchesReceived;

    private ClientFarView() {
        for (int level = 0; level < FarTiles.LEVELS; level++) {
            versions[level] = new Long2LongOpenHashMap();
        }
    }

    /** The far view of a world, or null when its server has offered none. */
    @Nullable
    public IFarView of(@Nullable World current) {
        return current != null && current == world ? this : null;
    }

    /** The client world went: everything held for it is void. */
    public void forget(@Nullable World gone) {
        if (gone == null || gone == world) {
            clear();
            world = null;
        }
    }

    private void clear() {
        for (Long2LongOpenHashMap map : versions) {
            map.clear();
        }
        patches.clear();
        requests.clear();
        interestWanted = false;
        interestSent = false;
        stamp++;
    }

    /** An index message arrived, in the world current when it was handled. */
    public void index(World arrivedIn, PacketFarViewIndex message) {
        if (message.kind() == PacketFarViewIndex.OFFER) {
            if (world != arrivedIn || dimension != message.dimension()) {
                clear();
            }
            world = arrivedIn;
            dimension = message.dimension();
            stamp++;
            return;
        }
        if (world != arrivedIn || message.dimension() != dimension) {
            return;
        }
        boolean moved = false;
        for (int i = 0; i < message.count(); i++) {
            moved |= tell(message.tileX(i), message.tileZ(i), message.version(i));
        }
        if (moved) {
            stamp++;
        }
        if (LOG) {
            CubicChunks.LOGGER.info("Far view: {} of {} tiles at {} (epoch ms)",
                    message.kind() == PacketFarViewIndex.ANSWER ? "answer" : "notice", message.count(),
                    System.currentTimeMillis());
        }
    }

    /** Takes a level-0 tile's version into every level. */
    private boolean tell(int tileX, int tileZ, long version) {
        Long2LongOpenHashMap own = versions[0];
        long key = FarTiles.key(tileX, tileZ);
        if (own.get(key) >= version) {
            return false;
        }
        for (int level = 0; level < FarTiles.LEVELS; level++) {
            long at = FarTiles.key(tileX >> level, tileZ >> level);
            Long2LongOpenHashMap map = versions[level];
            if (map.get(at) < version) {
                map.put(at, version);
            }
        }
        return true;
    }

    /** A patch arrived. */
    public void patch(World arrivedIn, FarPatch patch) {
        if (world != arrivedIn || patch.dimension() != dimension) {
            return;
        }
        patchesReceived++;
        if (patches.size() >= MAXIMUM_PATCHES) {
            patches.poll();
        }
        patches.add(patch);
        if (LOG) {
            CubicChunks.LOGGER.info("Far view: patch level {} at {}, {} v{} of {} cells received at {} (epoch ms)",
                    patch.level(), patch.tileX(), patch.tileZ(), patch.version(), patch.cells(),
                    System.currentTimeMillis());
        }
    }

    /** The end of a client tick: sends the interest if it moved enough, and the requests waiting. */
    public void tick() {
        if (world == null) {
            return;
        }
        if (interestWanted && (!interestSent || wantRadius != sentRadius
                || Math.max(Math.abs((long) wantX - sentX), Math.abs((long) wantZ - sentZ)) > wantRadius / 8)) {
            interestSent = true;
            sentX = wantX;
            sentZ = wantZ;
            sentRadius = wantRadius;
            PacketDispatcher.sendToServer(new PacketFarViewInterest(dimension, wantX, wantZ, wantRadius));
        }
        while (!requests.isEmpty()) {
            int count = Math.min(PacketFarViewRequest.MAXIMUM, requests.size());
            int[] level = new int[count];
            int[] tileX = new int[count];
            int[] tileZ = new int[count];
            for (int i = 0; i < count; i++) {
                long request = requests.getLong(requests.size() - count + i);
                level[i] = (int) (request >>> 60);
                tileX[i] = (int) (request << 4 >> 34);
                tileZ[i] = (int) (request << 34 >> 34);
            }
            requests.size(requests.size() - count);
            PacketDispatcher.sendToServer(new PacketFarViewRequest(dimension, count, level, tileX, tileZ));
        }
    }

    @Override
    public boolean offered() {
        return world != null;
    }

    @Override
    public long stamp() {
        return stamp;
    }

    @Override
    public long editVersion(int level, int tileX, int tileZ) {
        if (level < 0 || level >= FarTiles.LEVELS) {
            return 0;
        }
        return versions[level].get(FarTiles.key(tileX, tileZ));
    }

    @Override
    public void interest(int centerX, int centerZ, int radius) {
        interestWanted = true;
        wantX = centerX;
        wantZ = centerZ;
        wantRadius = Math.max(0, radius);
    }

    @Override
    public void request(int level, int tileX, int tileZ) {
        if (world == null || level < 0 || level >= FarTiles.LEVELS) {
            return;
        }
        requests.add((long) level << 60 | ((long) tileX & 0x3FFFFFFFL) << 30 | ((long) tileZ & 0x3FFFFFFFL));
    }

    @Nullable
    @Override
    public FarPatch poll() {
        return patches.poll();
    }

    /** Patches received since the client started. */
    public long patchesReceived() {
        return patchesReceived;
    }
}
