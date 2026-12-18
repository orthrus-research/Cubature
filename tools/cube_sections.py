"""Decode a saved cube section's 4096 block state ids in either cube format, as CubeBlockData.readIds does.

Format 1: Blocks, Data and optional Add/Add2 nibble arrays. Format 2: Bits, BlockStates packed as BitArray packs
them (values straddle longs) and an optional Palette; without one the values are the state ids. Index y<<8|z<<4|x.
"""
import struct

import nbtlib
import numpy as np

BLOCKS = 4096
LIGHT_KEYS = frozenset({'Y', 'BlockLight', 'SkyLight'})
FORMAT_KEYS = {1: LIGHT_KEYS | {'Blocks', 'Data', 'Add', 'Add2'}, 2: LIGHT_KEYS | {'Palette', 'Bits', 'BlockStates'}}


def nibbles(data):
    values = np.frombuffer(data, dtype=np.uint8)
    result = np.empty(len(data) * 2, dtype=np.uint8)
    result[::2], result[1::2] = values & 15, values >> 4
    return result


def section_format(section):
    """2 when the section packs its blocks as BlockStates, else 1."""
    return 2 if 'BlockStates' in section else 1


def legacy_ids(section):
    arrays = {}
    for key, length in (('Blocks', 4096), ('Data', 2048), ('Add', 2048), ('Add2', 2048)):
        tag = section.get(key)
        if tag is None and key in ('Add', 'Add2'): continue
        if not isinstance(tag, nbtlib.ByteArray) or len(tag) != length: raise ValueError('Missing/invalid section block array: ' + key)
        arrays[key] = tag.tobytes()
    ids = np.frombuffer(arrays['Blocks'], dtype=np.uint8).astype(np.int64) << 4 | nibbles(arrays['Data'])
    for key, shift in (('Add', 12), ('Add2', 16)):
        if key in arrays: ids |= nibbles(arrays[key]).astype(np.int64) << shift
    return ids


def packed_values(section):
    """The BitArray's 4096 values, unsigned; a little-endian bit stream of the longs read b bits at a time."""
    bits, longs = section.get('Bits'), section.get('BlockStates')
    if not isinstance(bits, nbtlib.Byte) or not 1 <= int(bits) <= 32: raise ValueError('Missing/invalid section Bits')
    bits = int(bits)
    if not isinstance(longs, nbtlib.LongArray) or len(longs) != bits * BLOCKS // 64:
        raise ValueError('Missing/invalid section BlockStates for ' + str(bits) + ' bits')
    stream = np.unpackbits(np.frombuffer(longs.tobytes(), dtype='>u8').astype('<u8').view(np.uint8), bitorder='little')
    return stream.reshape(BLOCKS, bits).astype(np.int64) @ (np.int64(1) << np.arange(bits, dtype=np.int64))


def paletted_ids(section):
    values = packed_values(section)
    if 'Palette' not in section:
        return np.where(values >= 1 << 31, values - (1 << 32), values)  # a 32-bit raw id reads as Java's signed int
    palette = section['Palette']
    if not isinstance(palette, nbtlib.IntArray): raise ValueError('Invalid section Palette')
    palette = np.asarray(palette, dtype=np.int64)
    if int(values.max()) >= len(palette): raise ValueError('Section palette index ' + str(int(values.max())) + ' of ' + str(len(palette)))
    return palette[values]


def section_state_ids(section):
    """The 4096 block state ids (signed int64; -1 is a state unknown when saved) of a section in either cube format.

    Raises ValueError on malformed block data: wrong types or lengths, bad Bits, or an index past the palette.
    """
    if not isinstance(section, nbtlib.Compound): raise ValueError('Invalid cube section')
    if section_format(section) == 2:
        if not isinstance(section['BlockStates'], nbtlib.LongArray): raise ValueError('Invalid section BlockStates')
        return paletted_ids(section)
    return legacy_ids(section)


def section_y(section):
    """The section's signed byte Y; neither cube format writer saves one, so missing reads as 0."""
    y = int(section.get('Y', 0))
    if not -128 <= y <= 127: raise ValueError('Section Y is not a signed byte')
    return y


def cube_sections(cube):
    """A cube's saved sections; an empty cube (no Sections, format 2 marks it Empty) has none."""
    sections = cube.get('Sections', [])
    if not isinstance(sections, (list, nbtlib.List)): raise ValueError('Invalid cube Sections')
    return list(sections)


def section_ids_bytes(sections):
    """Section count, then sections sorted by signed Y: each Y and its 4096 state ids masked to 20 bits, all big-endian int32."""
    sections = sorted(sections, key=section_y)
    encoded = [struct.pack('>i', len(sections))]
    for section in sections:
        encoded.append(struct.pack('>i', section_y(section)))
        encoded.append((section_state_ids(section) & 0xFFFFF).astype('>i4').tobytes())
    return b''.join(encoded)
