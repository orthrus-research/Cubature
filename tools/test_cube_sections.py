"""Both cube formats decode to the same block state ids; format 2 values straddle longs as BitArray packs them."""
import random
import unittest

import nbtlib
import numpy as np
from cube_sections import cube_sections, section_ids_bytes, section_state_ids

MASK64 = (1 << 64) - 1


def pack_bitarray(values, bits):
    """BitArray.setAt, value by value, into signed longs as NBT saves them."""
    longs, mask = [0] * (bits * 64), (1 << bits) - 1
    for i, value in enumerate(values):
        bit = i * bits
        low, high, offset = bit >> 6, ((i + 1) * bits - 1) >> 6, bit & 63
        longs[low] = (longs[low] & ~(mask << offset) | (value & mask) << offset) & MASK64
        if low != high:
            longs[high] = longs[high] & ~(mask >> (64 - offset)) | (value & mask) >> (64 - offset)
    return [value - (1 << 64) if value >> 63 else value for value in longs]


def format2_section(ids, palette=True, bits=None, **tags):
    """CubeBlockData.writeIds: palette in first-seen order, at least 4 bits; without a palette the values are the ids."""
    if palette:
        order = list(dict.fromkeys(ids)); index = {value: i for i, value in enumerate(order)}
        values, bits = [index[value] for value in ids], bits or max(4, (len(order) - 1).bit_length())
        tags['Palette'] = nbtlib.IntArray(order)
    else:
        values = [value & 0xFFFFFFFF for value in ids]
    return nbtlib.Compound({**tags, 'Bits': nbtlib.Byte(bits), 'BlockStates': nbtlib.LongArray(pack_bitarray(values, bits))})


def format1_section(ids, **tags):
    def nibble_array(shift):
        data = bytearray(2048)
        for i, value in enumerate(ids): data[i >> 1] |= (value >> shift & 15) << (4 * (i & 1))
        return nbtlib.ByteArray(np.frombuffer(bytes(data), np.int8).copy())
    blocks = bytes(value >> 4 & 255 for value in ids)
    section = nbtlib.Compound({**tags, 'Blocks': nbtlib.ByteArray(np.frombuffer(blocks, np.int8).copy()), 'Data': nibble_array(0)})
    for key, shift in (('Add', 12), ('Add2', 16)):
        if any(value >> shift & 15 for value in ids): section[key] = nibble_array(shift)
    return section


def sample_ids(seed=7):
    generator = random.Random(seed)
    states = [0, 1 << 4, 41 << 4, 0x1241 << 4 | 7, 0xFFFF << 4 | 15]
    return [generator.choice(states) for _ in range(4096)]


class CubeSectionDecodeTest(unittest.TestCase):
    def test_straddling_values_decode_for_odd_and_even_widths(self):
        for bits in (4, 5, 9, 13):
            self.assertTrue(bits == 4 or any((i * bits & 63) + bits > 64 for i in range(4096)))
            generator = random.Random(bits)
            values = [generator.randrange(1 << bits) for _ in range(4096)]
            raw = section_state_ids(format2_section(values, palette=False, bits=bits))
            self.assertEqual(values, raw.tolist())
            palette = [(k * 7919 + 3) & 0xFFFFF for k in range(1 << bits)]
            section = nbtlib.Compound({'Palette': nbtlib.IntArray(palette), 'Bits': nbtlib.Byte(bits),
                                       'BlockStates': nbtlib.LongArray(pack_bitarray(values, bits))})
            self.assertEqual([palette[value] for value in values], section_state_ids(section).tolist())

    def test_absent_palette_reads_values_as_ids_including_a_signed_32_bit_value(self):
        ids = [5 << 4 | 3] * 4095 + [-1]
        self.assertEqual(ids, section_state_ids(format2_section(ids, palette=False, bits=32)).tolist())

    def test_both_formats_of_the_same_blocks_decode_and_frame_alike(self):
        ids = sample_ids()
        first, second = format1_section(ids, Y=nbtlib.Byte(0)), format2_section(ids)
        self.assertIn('Add2', first)
        self.assertEqual(ids, section_state_ids(first).tolist())
        self.assertEqual(ids, section_state_ids(second).tolist())
        self.assertEqual(section_ids_bytes([first]), section_ids_bytes([second]))
        self.assertNotEqual(section_ids_bytes([first]), section_ids_bytes([format2_section(ids, Y=nbtlib.Byte(1))]))

    def test_unknown_palette_state_is_minus_one(self):
        ids = [-1] + [0] * 4095
        decoded = section_state_ids(format2_section(ids))
        self.assertEqual(-1, int(decoded[0]))
        self.assertEqual(0xFFFFF, int(np.frombuffer(section_ids_bytes([format2_section(ids)])[8:12], '>i4')[0]))

    def test_index_past_palette_and_malformed_packing_raise(self):
        section = format2_section([0, 1, 2] + [0] * 4093)
        section['Palette'] = nbtlib.IntArray([0, 16])
        with self.assertRaisesRegex(ValueError, 'palette index 2 of 2'): section_state_ids(section)
        mutations = [lambda s: s.__setitem__('Bits', nbtlib.Byte(5)), lambda s: s.__setitem__('Bits', nbtlib.Byte(0)),
            lambda s: s.__setitem__('Bits', nbtlib.Byte(33)), lambda s: s.__setitem__('Bits', nbtlib.Int(4)), lambda s: s.pop('Bits'),
            lambda s: s.__setitem__('BlockStates', nbtlib.LongArray([0] * 255)), lambda s: s.__setitem__('BlockStates', nbtlib.IntArray([0] * 256)),
            lambda s: s.__setitem__('Palette', nbtlib.ByteArray([0])), lambda s: s.__setitem__('Palette', nbtlib.IntArray([]))]
        for mutate in mutations:
            section = format2_section([0, 16] * 2048); mutate(section)
            with self.assertRaises(ValueError): section_state_ids(section)

    def test_malformed_legacy_arrays_raise(self):
        for key in ('Blocks', 'Data', 'Add', 'Add2'):
            section = format1_section(sample_ids()); section[key] = nbtlib.ByteArray([0])
            with self.assertRaises(ValueError): section_state_ids(section)
        section = format1_section(sample_ids()); del section['Blocks']
        with self.assertRaises(ValueError): section_state_ids(section)

    def test_empty_cube_has_no_sections(self):
        self.assertEqual([], cube_sections(nbtlib.Compound({'v': nbtlib.Byte(2), 'Empty': nbtlib.Byte(1)})))
        self.assertEqual(b'\0\0\0\0', section_ids_bytes([]))


if __name__ == '__main__': unittest.main()
