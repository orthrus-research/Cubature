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
package io.github.opencubicchunks.cubicchunks.core.registry;

/**
 * The highest block and item ids a pack may register once Cubature has raised the loader's caps, and the caps the
 * loader ships with. A block id of {@link #MAX_BLOCK_ID} keeps every state number ({@code id << 4 | meta}) below
 * 2^20, the width cube saves, cube packets and the cube source already carry. An item id of {@link #MAX_ITEM_ID}
 * leaves 65,535 free: on the wire an item id is an unsigned short, and that value means an empty stack.
 */
public final class IdCaps {
    /** The highest block id: 16 bits. */
    public static final int MAX_BLOCK_ID = 65_535;
    /** The highest item id: 16 bits less the value that means an empty stack on the wire. */
    public static final int MAX_ITEM_ID = 65_534;
    /** The loader's own block cap, and the highest block id a world that is not cubic can hold. */
    public static final int LOADER_MAX_BLOCK_ID = 4_095;
    /** The loader's own item cap. */
    public static final int LOADER_MAX_ITEM_ID = 31_999;

    private IdCaps() {
    }

    /**
     * Whether a number from {@code Block.getStateId} is in the wide form a block id above the loader's cap gives it.
     * The game's own form, {@code id + (meta << 12)}, fills 16 bits for ids up to 4,095. A block above that takes the
     * registry's state number, {@code id << 4 | meta}, which is 65,536 or more for every such block and below 2^20.
     */
    public static boolean isWideStateId(int stateId) {
        return stateId >>> 16 != 0;
    }

    /** The wide form of a state id, for a block id above {@link #LOADER_MAX_BLOCK_ID}. */
    public static int wideStateId(int blockId, int meta) {
        return blockId << 4 | meta;
    }
}
