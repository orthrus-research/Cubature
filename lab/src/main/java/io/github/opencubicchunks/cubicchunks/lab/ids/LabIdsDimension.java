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

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.DimensionType;
import net.minecraft.world.WorldProvider;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldServerMulti;
import net.minecraft.world.storage.ISaveHandler;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.WorldEvent;

/**
 * A dimension registered while the server runs, as mods with dimensions of their own make them. A server opens
 * every dimension registered when it starts, so only one registered later can first open under a running server.
 * Whether it is cubic is Cubature's configuration's to say ({@code excludedDimensions}).
 */
final class LabIdsDimension {
    private static DimensionType type;

    private LabIdsDimension() {
    }

    /** Registers the dimension unless it is registered; whether it was registered now. */
    static boolean register(int id) {
        if (DimensionManager.isDimensionRegistered(id)) return false;
        if (type == null) type = DimensionType.register("cubiclab_late", "_cubiclab_late", id, Late.class, false);
        DimensionManager.registerDimension(id, type);
        return true;
    }

    /**
     * Makes the dimension's world as a mod with a world class of its own might: the world never fires the
     * capabilities event, where Cubature takes a world over, and its load event is posted as the game posts it.
     */
    static WorldServer makeQuietly(MinecraftServer server, int id) {
        register(id);
        WorldServer overworld = DimensionManager.getWorld(0);
        WorldServer made = (WorldServer) new Quiet(server, overworld.getSaveHandler(), id, overworld).init();
        MinecraftForge.EVENT_BUS.post(new WorldEvent.Load(made));
        return made;
    }

    /** A world that keeps the capabilities event to itself. */
    static final class Quiet extends WorldServerMulti {
        Quiet(MinecraftServer server, ISaveHandler saves, int id, WorldServer delegate) {
            super(server, saves, id, delegate, server.profiler);
        }

        @Override protected void initCapabilities() {
        }
    }

    /** The game's own surface world, under another id. */
    public static final class Late extends WorldProvider {
        @Override public DimensionType getDimensionType() {
            return type;
        }
    }
}
