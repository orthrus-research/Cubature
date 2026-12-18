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

import net.minecraft.block.SoundType;
import net.minecraft.item.ItemStack;
import net.minecraft.util.NonNullList;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;

import javax.annotation.Nullable;

/**
 * One kind of a carrier block: what a position of the carrier is, by the slot in its block word. A kind has a stable
 * name, which is what a world's {@link KindTable} numbers, and gives the answers the carrier is asked by position.
 *
 * <p>What a kind can answer is what the game asks with a position: light given off, hardness, blast resistance,
 * sound, the collision and outline boxes, drops and the picked item. What the game asks of the state alone (material,
 * opacity, whether it is a full or opaque cube, the render layer, the push reaction, the harvest tool) is the
 * carrier's and the same for all its kinds; {@link KindBlock} lists those.
 *
 * <p>Set a kind up before it is added to its {@link Kinds}; after that it is read from any thread and must not change.
 */
public class Kind {

    /** The whole block, as a box of its own so that this class loads without the game's block class. */
    public static final AxisAlignedBB FULL = new AxisAlignedBB(0, 0, 0, 1, 1, 1);

    private final String name;
    /** The slot in the table bound now; {@link KindTable#NONE} while its set is not bound to a table that holds it. */
    private volatile int slot;
    private int light;
    private float hardness = 1.5F;
    private float resistance = 6.0F;
    @Nullable private SoundType sound;
    @Nullable private AxisAlignedBB collision = FULL;
    private AxisAlignedBB bounds = FULL;

    /**
     * @param name the kind's stable name: what worlds know it by for good, so never reuse one for another kind
     * @throws IllegalArgumentException if the name is not one a {@link KindTable} takes
     */
    public Kind(String name) {
        String problem = KindTable.nameProblem(name);
        if (problem != null) {
            throw new IllegalArgumentException("Kind name " + problem);
        }
        this.name = name;
    }

    public final String name() {
        return name;
    }

    /** The kind's slot in the table its set is bound to, or {@link KindTable#NONE} for the set's no-kind. */
    public final int slot() {
        return slot;
    }

    final void bind(int slot) {
        this.slot = slot;
    }

    /** Whether this is its set's no-kind: what slot 0 and every slot without a running kind read as. */
    public final boolean isNone() {
        return slot == KindTable.NONE;
    }

    /** Light given off, 0 to 15. */
    public int light() {
        return light;
    }

    public Kind light(int light) {
        if (light < 0 || light > 15) {
            throw new IllegalArgumentException("Light is 0 to 15, not " + light);
        }
        this.light = light;
        return this;
    }

    /** Hardness as the game takes it: 0 breaks at once, -1 never. */
    public float hardness() {
        return hardness;
    }

    public Kind hardness(float hardness) {
        this.hardness = hardness;
        return this;
    }

    /** Blast resistance, as {@code Block.getExplosionResistance} returns it: stone's is 6. */
    public float resistance() {
        return resistance;
    }

    public Kind resistance(float resistance) {
        this.resistance = resistance;
        return this;
    }

    /** The kind's sounds, or null for the carrier's own. */
    @Nullable
    public SoundType sound() {
        return sound;
    }

    public Kind sound(@Nullable SoundType sound) {
        this.sound = sound;
        return this;
    }

    /** The box entities collide with, in the block's own coordinates, or null for none. */
    @Nullable
    public AxisAlignedBB collision() {
        return collision;
    }

    public Kind collision(@Nullable AxisAlignedBB collision) {
        this.collision = collision;
        return this;
    }

    /** The box a player's aim hits and the outline shows, in the block's own coordinates. */
    public AxisAlignedBB bounds() {
        return bounds;
    }

    public Kind bounds(AxisAlignedBB bounds) {
        this.bounds = bounds;
        return this;
    }

    /**
     * Adds what a position of this kind drops when it is harvested or blown up. The default is one of the carrier's
     * item for this kind; the no-kind drops nothing, since nothing can say what it was.
     */
    public void drops(NonNullList<ItemStack> into, KindBlock carrier, IBlockAccess world, BlockPos pos, int fortune) {
        if (!isNone()) {
            into.add(carrier.stack(this, 1));
        }
    }

    @Override
    public String toString() {
        return name + " (slot " + slot + ")";
    }
}
