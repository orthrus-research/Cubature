package io.github.opencubicchunks.cubicchunks.core.server.chunkio;

import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagByteArray;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagIntArray;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagString;

/**
 * About how many heap bytes an NBT tree takes, for the writer's reports of what it holds in memory: the arrays and
 * strings at their size, and a fixed overhead for each tag and compound entry. An estimate, not a measurement; a cube's
 * snapshot is mostly its block and light arrays, which it counts exactly.
 */
final class NbtBytes {
    /** Object header and fields of a tag. */
    static final int TAG = 16;
    /** A compound's map entry and its key. */
    static final int ENTRY = 48;

    private NbtBytes() {
    }

    static long estimate(NBTBase tag) {
        if (tag instanceof NBTTagCompound) {
            NBTTagCompound compound = (NBTTagCompound) tag;
            long bytes = TAG + ENTRY;
            for (String key : compound.getKeySet()) {
                bytes += ENTRY + 2L * key.length() + estimate(compound.getTag(key));
            }
            return bytes;
        }
        if (tag instanceof NBTTagList) {
            NBTTagList list = (NBTTagList) tag;
            long bytes = TAG + 16;
            for (int i = 0; i < list.tagCount(); i++) {
                bytes += 8 + estimate(list.get(i));
            }
            return bytes;
        }
        if (tag instanceof NBTTagByteArray) {
            return TAG + 16 + ((NBTTagByteArray) tag).getByteArray().length;
        }
        if (tag instanceof NBTTagIntArray) {
            return TAG + 16 + 4L * ((NBTTagIntArray) tag).getIntArray().length;
        }
        if (tag instanceof NBTTagString) {
            return TAG + 40 + 2L * ((NBTTagString) tag).getString().length();
        }
        // Numbers, and long arrays, which 1.12 gives no reader for (rare in a cube or column).
        return TAG + 8;
    }
}
