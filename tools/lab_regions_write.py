"""A minimal writer of cubature:regions region files (codec 0, one commit per file), for the tools' own tests.

It lays files out as OrthLib's region storage format, version 1, describes them, so the independent reader
(lab_regions_decode) and the stopped-world inspectors can be tested without the game or the Java library.
"""
import struct
from pathlib import Path

import lab_regions_decode as decode

_KINDS = {'cubes': b'cube', 'columns': b'colm'}


def _crc(data, at):
    return decode.crc32c(data[:at] + b'\0\0\0\0' + data[at + 4:])


def _pad(data):
    return data + b'\0' * (-len(data) % 64)


def _record(slot, sequence, epoch, payload):
    header = bytearray(b'OSRC' + struct.pack('<BBHIIIII', 0, 0, slot, len(payload), len(payload), sequence, epoch, 0)
                       + b'\0\0\0\0')
    struct.pack_into('<I', header, 28, decode.crc32c(bytes(header[:28]) + payload))
    return bytes(header) + payload


def _page(number, sequence, epoch, entries):
    raw = bytearray(800)
    raw[:4] = b'OSIX'
    struct.pack_into('<HHIII', raw, 4, number, 1, sequence, epoch, len(entries))
    for index, (offset, length, rsequence) in entries.items():
        struct.pack_into('<III', raw, 32 + 12 * index, offset, length, rsequence)
    struct.pack_into('<I', raw, 28, _crc(bytes(raw), 28))
    return bytes(raw)


def _root(store, region, sequence, epoch, pages, page_count):
    axes, shift, layout = decode.STORES[store]
    length = 128 + 12 * page_count
    raw = bytearray(length)
    raw[:4] = b'OSRT'
    struct.pack_into('<HHII', raw, 4, 1, 0, length, 0)
    struct.pack_into('<QQ', raw, 16, sequence, epoch)
    raw[72:76] = _KINDS[store]
    raw[76:80] = bytes([axes, shift, layout, 6])
    struct.pack_into('<' + 'i' * axes, raw, 80, *region)
    struct.pack_into('<II', raw, 92, 16 << 20, 32 << 20)
    struct.pack_into('<HB', raw, 108, page_count, 0)
    for number, (offset, crc, psequence) in pages.items():
        struct.pack_into('<III', raw, 128 + 12 * number, offset, crc, psequence)
    struct.pack_into('<I', raw, 12, _crc(bytes(raw), 12))
    return bytes(raw).ljust(4096, b'\0')


def write_store(folder, store, values, sequence=1, epoch=1):
    """Writes ``values`` ({key: stored bytes}) into ``store`` of the group folder, one region file per region, and
    returns the files written."""
    axes, shift, layout = decode.STORES[store]
    page_count = 64 if axes == 3 else 16
    regions = {}
    for key, value in values.items():
        regions.setdefault(tuple(k >> shift for k in key), {})[key] = value
    written = []
    for region, entries in sorted(regions.items()):
        data = bytearray(8192)
        pages = {}
        for key, value in sorted(entries.items()):
            slot, number, entry = decode._locate({'axes': axes, 'shift': shift}, key)
            offset = len(data) // 64
            data += _pad(_record(slot, sequence, epoch, value))
            pages.setdefault(number, {})[entry] = (offset, 32 + len(value), sequence)
        table = {}
        for number, page_entries in sorted(pages.items()):
            pg = _page(number, sequence, epoch, page_entries)
            table[number] = (len(data) // 64, struct.unpack_from('<I', pg, 28)[0], sequence)
            data += _pad(pg)
        slot = sequence & 1
        data[slot * 4096:(slot + 1) * 4096] = _root(store, region, sequence, epoch, table, page_count)
        path = Path(folder) / store / ('.'.join('%d' % r for r in region) + '.region')
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(bytes(data))
        written.append(path)
    return written
