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
package io.github.opencubicchunks.cubicchunks.core.world;

import io.github.opencubicchunks.cubicchunks.api.client.ICubeSource;
import io.github.opencubicchunks.cubicchunks.core.CubicChunks;
import io.github.opencubicchunks.cubicchunks.core.registry.IdCaps;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;

import javax.annotation.Nullable;

/**
 * What block ids and block state numbers a world can hold. A state's number is its block's id times 16 plus its
 * metadata ({@code Block.BLOCK_STATE_IDS}).
 *
 * <p>A cubic world holds block ids up to {@link IdCaps#MAX_BLOCK_ID}, so state numbers below
 * {@link ICubeSource#MAX_BLOCK_STATES} (20 bits): a cube, its save (cube format 2) and its packets hold a number
 * whole, and the far view keeps 20 bits of it. A number of that or more is warned of once the registries are
 * complete; the loader's raised block cap admits none.
 *
 * <p>A world that is not cubic is the game's own: its chunks and its saves keep block ids up to
 * {@link IdCaps#LOADER_MAX_BLOCK_ID} only. Once a block has a higher id, Cubature keeps such a world shut, in two
 * lines.
 *
 * <p>The first is one pass as the server starts ({@link #startPassDue}, {@link #whyNotCubic},
 * {@link #startRefusal}). It runs when the first world opens, which is the first moment the block ids are those of
 * the save and the world's own settings are known, and before anything is written. It goes over every registered
 * dimension, not only the one opening, and refuses the start with all of them named that their saved state, the
 * world's settings and the configuration will not open as cubic. A dimension the configuration excludes is named
 * only when it would not open cubic all the same. What it cannot know without opening a dimension (its world's
 * class, whether a cubic world type has a generator for an excluded dimension, and a saved state that cannot be
 * read) it leaves to the second. The same pass runs again once the server has started ({@link #stopAfterStart}),
 * for the dimensions registered since, and stops the server before its first tick.
 *
 * <p>The second is each world as it opens ({@link #onOpen}). A server opens every registered dimension as it
 * starts, so one that is not cubic still refuses the start, before anything of it is written; the dimensions that
 * opened before it are saved as any stop saves them. A dimension that first opens while the server runs (one
 * registered while it runs; the configuration's settings are held from the start and exclude nothing new) cannot
 * be kept from opening and must not stop the server and its other worlds: it opens as the game's own, travel into it is refused ({@link #travelRefusal}), a
 * player found in it is moved out ({@link #movedOut}), and it is unloaded once it is empty.
 */
public final class BlockStateLimit {

    /** What becomes of a world as it opens. */
    public enum Opening {
        /** It opens: it is cubic, or no block id passes the game's cap. */
        OPEN,
        /** The server is starting: it does not start. */
        REFUSE_START,
        /** The server runs: the world opens as the game's own, and nothing travels into it. */
        CLOSE_TO_TRAVEL
    }

    /**
     * Why a dimension will not be cubic, and what would make it so: the configuration excludes it, and nothing else
     * stands in its way.
     */
    static final String EXCLUDED = "Cubature's configuration excludes it: take it out of excludedDimensions";
    /** Added to another reason, of a dimension the configuration excludes as well. */
    static final String ALSO_EXCLUDED = "; Cubature's configuration excludes it as well, so take it out of "
            + "excludedDimensions too";
    /** Of a dimension that is open and is not cubic, when nothing above says why. */
    public static final String OPENED_NOT_CUBIC = "it opened as a world that is not cubic";
    /** The same of a dimension whose saved state says it is not cubic. */
    static final String SAVED_NOT_CUBIC = "it was saved as a world that is not cubic, and stays so until its folder is "
            + "removed and it is made anew";
    /** The same of a dimension with no saved state, in a world that was not made cubic. */
    static final String WORLD_NOT_CUBIC = "the world is not a cubic world: a new world is cubic when its type is a "
            + "cubic one or forceLoadCubicChunks is not NONE";

    /** Whether the server has started, so that its worlds hold what players did since. */
    private static volatile boolean serverRunning;
    /** Whether the start under way has still to go over the registered dimensions. */
    private static boolean startPassDue = true;

    private BlockStateLimit() {
    }

    /** The server has opened its worlds and takes players. */
    public static void serverStarted() {
        serverRunning = true;
    }

    /** No server runs: the next one starts anew. */
    public static synchronized void serverStopped() {
        serverRunning = false;
        startPassDue = true;
    }

    /**
     * Whether the pass over every registered dimension is due: true once in a start, for the first world that opens,
     * and never under a running server.
     */
    public static synchronized boolean startPassDue() {
        if (serverRunning || !startPassDue) {
            return false;
        }
        startPassDue = false;
        return true;
    }

    public static boolean serverRunning() {
        return serverRunning;
    }

    /** Whether a block id is one a world that is not cubic cannot hold. */
    public static boolean passesTheGamesCap(int blockId) {
        return blockId > IdCaps.LOADER_MAX_BLOCK_ID;
    }

    /**
     * What becomes of a world as it opens.
     *
     * @param cubic          whether the world opens as a cubic world
     * @param highestBlockId the highest id any registered block has
     * @param running        whether the server has started ({@link #serverRunning()})
     */
    public static Opening onOpen(boolean cubic, int highestBlockId, boolean running) {
        if (cubic || !passesTheGamesCap(highestBlockId)) {
            return Opening.OPEN;
        }
        return running ? Opening.CLOSE_TO_TRAVEL : Opening.REFUSE_START;
    }

    /**
     * Whether a world opens as a cubic world: the one rule, for a world that is opening and for a dimension the
     * start pass looks at before it opens.
     *
     * @param cubicGenerator   whether the world type has a cubic generator for this world; known only of an open
     *                         world, and it implies {@code cubicWorldType}
     * @param cubicWorldType   whether the world's type is a cubic one
     * @param savedCubic       what the dimension's saved Cubature data says, or null when it has none
     * @param worldIsCubic     whether the world was made cubic (the flag in its level.dat)
     * @param excluded         whether Cubature's configuration excludes the dimension
     * @param exclusionsForced the configuration's {@code forceDimensionExcludes}
     * @param loadNotExcluded  whether {@code forceLoadCubicChunks} is LOAD_NOT_EXCLUDED
     * @param loadAlways       whether {@code forceLoadCubicChunks} is ALWAYS
     */
    public static boolean opensCubic(boolean cubicGenerator, boolean cubicWorldType, @Nullable Boolean savedCubic,
            boolean worldIsCubic, boolean excluded, boolean exclusionsForced, boolean loadNotExcluded,
            boolean loadAlways) {
        boolean saved = savedCubic != null && savedCubic;
        boolean byWorld = worldIsCubic && (savedCubic == null || savedCubic);
        return cubicGenerator
                || (cubicWorldType && !excluded)
                || (saved && !excluded)
                || (saved && !exclusionsForced)
                || (byWorld && !excluded)
                || (loadNotExcluded && !excluded)
                || loadAlways;
    }

    /**
     * Why a registered dimension will not be cubic and what would make it so, as far as can be told without opening
     * it, or null when it will be cubic or when that cannot be told.
     *
     * <p>The rule ({@link #opensCubic}) decides, for a dimension the configuration excludes as for any other: one
     * that LOAD ALWAYS, or a save made cubic while exclusions are not forced, opens cubic all the same is not named.
     * A cubic world type's generator for a dimension is known only to its world. A dimension that is not excluded
     * does not need it, since the type alone makes it cubic; an excluded one in a world of a cubic type may have
     * one, so it cannot be told and is left to the check as it opens. Everywhere else the rule is exact here.
     *
     * <p>The reason names what would make the dimension cubic. Its saved state is the reason only where it would be
     * cubic without one: removing its folder helps there, and nowhere else. The exclusion alone is the reason only
     * where the dimension would be cubic without it; otherwise it is added to the other reason.
     *
     * @param savedKnown whether the dimension's saved Cubature data could be looked for; false leaves the dimension
     *                   to the check as it opens
     */
    @Nullable
    public static String whyNotCubic(boolean excluded, boolean savedKnown, @Nullable Boolean savedCubic,
            boolean cubicWorldType, boolean worldIsCubic, boolean exclusionsForced, boolean loadNotExcluded,
            boolean loadAlways) {
        if (!savedKnown || (excluded && cubicWorldType) || opensCubic(false, cubicWorldType, savedCubic, worldIsCubic,
                excluded, exclusionsForced, loadNotExcluded, loadAlways)) {
            return null;
        }
        if (excluded && opensCubic(false, cubicWorldType, savedCubic, worldIsCubic, false, exclusionsForced,
                loadNotExcluded, loadAlways)) {
            return EXCLUDED;
        }
        boolean cubicIfMadeAnew = opensCubic(false, cubicWorldType, null, worldIsCubic, false, exclusionsForced,
                loadNotExcluded, loadAlways);
        String why = savedCubic != null && cubicIfMadeAnew ? SAVED_NOT_CUBIC : WORLD_NOT_CUBIC;
        return excluded ? why + ALSO_EXCLUDED : why;
    }

    /**
     * Why a server cannot start with the blocks there are, or null when it can: the registered dimensions that will
     * not be cubic, all named, each with its reason.
     *
     * @param notCubic       each such dimension as {@code "dimension <id> (<why>)"}, from {@link #named}
     * @param highestBlockId the highest id any registered block has
     * @param highestBlock   that block's name, for the message
     */
    @Nullable
    public static String startRefusal(java.util.List<String> notCubic, int highestBlockId, String highestBlock) {
        if (notCubic.isEmpty() || !passesTheGamesCap(highestBlockId)) {
            return null;
        }
        return "Cubature cannot start: block ids reach " + highestBlockId + " (" + highestBlock + "), and a world "
                + "that is not cubic keeps block ids only up to " + IdCaps.LOADER_MAX_BLOCK_ID + " in its chunks and "
                + "its saves, so blocks above that would come back as other blocks. Of the registered dimensions these "
                + "would not be cubic: " + String.join(", ", notCubic) + ". Make them cubic, or remove mods until the "
                + "highest block id is " + IdCaps.LOADER_MAX_BLOCK_ID + " or below. Nothing was written.";
    }

    /**
     * Why a server that has just started stops again, or null when it goes on: the same as {@link #startRefusal},
     * for the dimensions registered while it started. Its worlds have been made by now, and the stop saves them.
     */
    @Nullable
    public static String stopAfterStart(java.util.List<String> notCubic, int highestBlockId, String highestBlock) {
        if (notCubic.isEmpty() || !passesTheGamesCap(highestBlockId)) {
            return null;
        }
        return "Cubature stops the server it has just started: block ids reach " + highestBlockId + " ("
                + highestBlock + "), and a world that is not cubic keeps block ids only up to "
                + IdCaps.LOADER_MAX_BLOCK_ID + " in its chunks and its saves, so blocks above that would come back as "
                + "other blocks. Of the registered dimensions these would not be cubic: " + String.join(", ", notCubic)
                + ". Make them cubic, or remove mods until the highest block id is " + IdCaps.LOADER_MAX_BLOCK_ID
                + " or below. The worlds that are open are saved as any stop saves them.";
    }

    /** A dimension and why it will not be cubic, as {@link #startRefusal} lists it. */
    public static String named(int dimension, String why) {
        return "dimension " + dimension + " (" + why + ")";
    }

    /** The highest block state number the game has handed out. */
    static int highestId(Iterable<IBlockState> states) {
        int highest = -1;
        for (IBlockState state : states) {
            highest = Math.max(highest, Block.BLOCK_STATE_IDS.get(state));
        }
        return highest;
    }

    /** Whether state numbers up to and including this one fit in a cubic world. */
    static boolean fits(int highestId) {
        return highestId < ICubeSource.MAX_BLOCK_STATES;
    }

    /** The registered block with the highest id, or null if no block is registered. */
    @Nullable
    public static Block highestBlock() {
        Block highest = null;
        int highestId = -1;
        for (Block block : Block.REGISTRY) {
            int id = Block.getIdFromBlock(block);
            if (id > highestId) {
                highestId = id;
                highest = block;
            }
        }
        return highest;
    }

    /**
     * Why a server cannot start with the blocks there are, or null when it can: a dimension that is not cubic
     * cannot hold a block whose id is above {@link IdCaps#LOADER_MAX_BLOCK_ID}.
     *
     * @param cubic          whether the dimension opens as a cubic world
     * @param dimension      the dimension's id, for the message
     * @param highestBlockId the highest id any registered block has
     * @param highestBlock   that block's name, for the message
     */
    @Nullable
    public static String refusal(boolean cubic, int dimension, int highestBlockId, String highestBlock) {
        if (cubic || !passesTheGamesCap(highestBlockId)) {
            return null;
        }
        return "Cubature cannot start without dimension " + dimension + " being cubic: block ids reach "
                + highestBlockId + " (" + highestBlock + "), and a world that is not cubic keeps block ids only up to "
                + IdCaps.LOADER_MAX_BLOCK_ID + " in its chunks and its saves, so blocks above that would come back as "
                + "other blocks. A dimension is not cubic when Cubature's configuration excludes it, when it was "
                + "saved as a world that is not cubic, when the world is not a cubic world, or when its world's "
                + "class is not one Cubature takes over. Make it cubic, or remove mods until the highest block id is "
                + IdCaps.LOADER_MAX_BLOCK_ID + " or below. Nothing of dimension " + dimension + " was written.";
    }

    /**
     * Why a server cannot start with a world that opened without the event Cubature takes a world over at: such a
     * world is the game's own, and Cubature could not look at it before it was made.
     */
    @Nullable
    public static String unseenRefusal(int dimension, int highestBlockId, String highestBlock) {
        if (!passesTheGamesCap(highestBlockId)) {
            return null;
        }
        return "Cubature cannot start without dimension " + dimension + " being cubic: block ids reach "
                + highestBlockId + " (" + highestBlock + "), and a world that is not cubic keeps block ids only up to "
                + IdCaps.LOADER_MAX_BLOCK_ID + " in its chunks and its saves, so blocks above that would come back as "
                + "other blocks. Its world was made without the event Cubature takes a world over at, so it is the "
                + "game's own. Remove the mod that makes it, or remove mods until the highest block id is "
                + IdCaps.LOADER_MAX_BLOCK_ID + " or below. Dimension " + dimension + " is not saved by this stop.";
    }

    /** What operators are told of a dimension registered while the server runs that will not be cubic. */
    public static String registeredWhileRunning(int dimension, String why, int highestBlockId) {
        return "Cubature: dimension " + dimension + " was registered while the server runs and would not be cubic ("
                + why + "). This server has block ids up to " + highestBlockId + ", and only a cubic world holds ids "
                + "above " + IdCaps.LOADER_MAX_BLOCK_ID + ": travel into it is refused, and blocks above that id that "
                + "anything else places there would come back as other blocks.";
    }

    /** What a player is told when found in a dimension that is not cubic and moved out of it. */
    public static String movedOut(int dimension, int highestBlockId) {
        return "Cubature: dimension " + dimension + " is not a cubic world, and this server has block ids up to "
                + highestBlockId + ". Only a cubic world holds ids above " + IdCaps.LOADER_MAX_BLOCK_ID
                + ", so you were moved to the overworld.";
    }

    /** What the log says of a dimension that is not cubic and opened while the server runs. */
    public static String openedWhileRunning(int dimension, int highestBlockId, String highestBlock) {
        return "Dimension " + dimension + " opened while the server runs and is not cubic, and block ids reach "
                + highestBlockId + " (" + highestBlock + "): it keeps block ids only up to " + IdCaps.LOADER_MAX_BLOCK_ID
                + ", so Cubature refuses travel into it and unloads it once it is empty. The server and its other "
                + "worlds go on. Blocks above id "
                + IdCaps.LOADER_MAX_BLOCK_ID + " that anything else places there would come back as other blocks.";
    }

    /** What a player is told when travel into a dimension that is not cubic is refused. */
    public static String travelRefusal(int dimension, int highestBlockId) {
        return "Cubature: dimension " + dimension + " is not a cubic world, and this server has block ids up to "
                + highestBlockId + ". Only a cubic world holds ids above " + IdCaps.LOADER_MAX_BLOCK_ID
                + ", so travel there is refused.";
    }

    /** Warns when a block state number does not fit in a cubic world. */
    public static void check() {
        int highest = highestId(Block.BLOCK_STATE_IDS);
        if (!fits(highest)) {
            CubicChunks.LOGGER.warn("Block state numbers reach {}, but a cubic world holds numbers below {} (20 bits: "
                            + "block ids up to {}). The far view keeps only 20 bits of a number, so a block whose state "
                            + "number is {} or more is drawn there as another block. Remove mods until the highest "
                            + "number is below {}.",
                    highest, ICubeSource.MAX_BLOCK_STATES, IdCaps.MAX_BLOCK_ID, ICubeSource.MAX_BLOCK_STATES,
                    ICubeSource.MAX_BLOCK_STATES);
        }
    }
}
