import hashlib
from pathlib import Path
import struct
import tempfile
import unittest
import zlib

import lab_regions_decode as decode

try:
    from compression import zstd  # Python 3.14
except ImportError:
    zstd = None
from lab_storage_crash import inspect_crash_files

KEY = (-17, -9, 31)


def _crc(data, at):
    return decode.crc32c(data[:at] + b'\0\0\0\0' + data[at + 4:])


def _pad(data):
    return data + b'\0' * (-len(data) % 64)


def record(slot, sequence, epoch, payload, raw_length, codec=0, dslot=0):
    header = bytearray(b'OSRC' + struct.pack('<BBHIIIII', codec, dslot, slot, len(payload), raw_length, sequence, epoch, 0) + b'\0\0\0\0')
    struct.pack_into('<I', header, 28, decode.crc32c(bytes(header[:28]) + payload))
    return bytes(header) + payload


def page(number, sequence, epoch, entries):
    raw = bytearray(800)
    raw[:4] = b'OSIX'
    struct.pack_into('<HHIII', raw, 4, number, 1, sequence, epoch, len(entries))
    for index, (offset, length, rsequence) in entries.items():
        struct.pack_into('<III', raw, 32 + 12 * index, offset, length, rsequence)
    struct.pack_into('<I', raw, 28, _crc(bytes(raw), 28))
    return bytes(raw)


def root(sequence, epoch, pages, dictionaries=(), region=(-2, -1, 1), files=0, digest=0):
    length = 128 + 12 * 64 + 44 * len(dictionaries)
    raw = bytearray(length)
    raw[:4] = b'OSRT'
    struct.pack_into('<HHII', raw, 4, 1, 0, length, 0)
    struct.pack_into('<QQ', raw, 16, sequence, epoch)
    raw[72:76] = b'cube'
    raw[76:80] = bytes([3, 4, 1, 6])
    struct.pack_into('<iii', raw, 80, *region)
    struct.pack_into('<II', raw, 92, 16 << 20, 32 << 20)
    struct.pack_into('<HB', raw, 108, 64, len(dictionaries))
    struct.pack_into('<II', raw, 112, files, digest)
    for number, (offset, crc, psequence) in pages.items():
        struct.pack_into('<III', raw, 128 + 12 * number, offset, crc, psequence)
    for i, (dslot, dictionary) in enumerate(dictionaries):
        at = 128 + 12 * 64 + 44 * i
        raw[at] = dslot
        raw[at + 1] = 1
        struct.pack_into('<II', raw, at + 4, len(dictionary), 40000)
        raw[at + 12:at + 44] = hashlib.sha256(dictionary).digest()
    struct.pack_into('<I', raw, 12, _crc(bytes(raw), 12))
    return bytes(raw).ljust(4096, b'\0')


class Builder:
    """Writes a cube region file of the fixture key's region, one commit at a time, as the format lays it out."""

    def __init__(self, key=KEY):
        self.data = bytearray(8192)
        self.slots = [None, None]
        self.key = key
        self.region = tuple(k >> 4 for k in key)

    def commit(self, sequence, epoch, payload, raw_length, codec=0, dslot=0, dictionaries=(), files=0, digest=0):
        slot, number, entry = decode._locate({'shift': 4, 'axes': 3}, self.key)
        rec = _pad(record(slot, sequence, epoch, payload, raw_length, codec, dslot))
        record_offset = len(self.data) // 64
        self.data += rec
        pg = page(number, sequence, epoch, {entry: (record_offset, 32 + len(payload), sequence)})
        page_offset = len(self.data) // 64
        self.data += _pad(pg)
        r = root(sequence, epoch, {number: (page_offset, struct.unpack_from('<I', pg, 28)[0], sequence)}, dictionaries,
                 self.region, files, digest)
        self.data[(sequence & 1) * 4096:(sequence & 1) * 4096 + 4096] = r
        return record_offset

    def write(self, folder):
        (folder / 'cubes').mkdir(parents=True, exist_ok=True)
        (folder / 'cubes' / ('%d.%d.%d.region' % self.region)).write_bytes(bytes(self.data))


def manifest(folder, decided, reservation, ranges=(), stores=('cubes', 'columns')):
    """A 1.1 manifest (GROUP_ATOMIC) in slot 1, with no dictionaries and no sessions."""
    length = 160 + 32 * len(stores) + 16 * len(ranges)
    raw = bytearray(4096)
    raw[:4] = b'OSMF'
    struct.pack_into('<HHII', raw, 4, 1, 1, length, 0)
    struct.pack_into('<Q', raw, 16, 1)
    struct.pack_into('<Q', raw, 40, decode.GROUP_ATOMIC)
    struct.pack_into('<QQ', raw, 64, reservation, decided)
    raw[144], raw[145] = len(stores), 0
    struct.pack_into('<HH', raw, 146, len(ranges), 0)
    for i, name in enumerate(stores):
        raw[160 + 32 * i:160 + 32 * i + len(name)] = name.encode('ascii')
    for i, (start, end) in enumerate(ranges):
        struct.pack_into('<QQ', raw, 160 + 32 * len(stores) + 16 * i, start, end)
    struct.pack_into('<I', raw, 12, _crc(bytes(raw[:length]), 12))
    (folder / 'regions.manifest').write_bytes(bytes(4096) + bytes(raw))


class RegionsDecodeTest(unittest.TestCase):
    def test_crc32c_matches_the_standard_check_value(self):
        self.assertEqual(0xE3069283, decode.crc32c(b'123456789'))

    def test_the_newer_root_wins_and_a_damaged_newer_commit_falls_back(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            b = Builder()
            b.commit(1, 7, b'old', 3)
            second = b.commit(2, 8, b'new', 3)
            b.write(folder)
            self.assertEqual(b'new', decode.read_cube(folder, KEY))
            b.data[second * 64 + 33] ^= 0xFF
            b.write(folder)
            self.assertEqual(b'old', decode.read_cube(folder, KEY), 'recovery verifies the root\'s own records')

    def test_codec_1_uses_the_dictionarys_last_32_KiB_as_preset(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            dictionary = bytes(range(256)) * 160
            (folder / 'region-dicts').mkdir()
            (folder / 'region-dicts' / (hashlib.sha256(dictionary).hexdigest() + '.dict')).write_bytes(dictionary)
            value = dictionary[-5000:-3000] * 2
            deflater = zlib.compressobj(6, zlib.DEFLATED, -15, zdict=dictionary[-32768:])
            payload = deflater.compress(value) + deflater.flush()
            b = Builder()
            b.commit(1, 1, payload, len(value), codec=1, dslot=1, dictionaries=[(1, dictionary)])
            b.write(folder)
            self.assertEqual(value, decode.read_cube(folder, KEY))

    @unittest.skipIf(zstd is None, 'codec 2 needs Python 3.14 compression.zstd')
    def test_codec_2_decodes_a_zstd_frame_against_the_shipped_cube_dictionary(self):
        dictionary = (Path(__file__).resolve().parent.parent / 'src/main/resources/assets/cubicchunks/storage/cubes.dict').read_bytes()
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            (folder / 'region-dicts').mkdir()
            (folder / 'region-dicts' / (hashlib.sha256(dictionary).hexdigest() + '.dict')).write_bytes(dictionary)
            value = bytes((i * 7) % 16 for i in range(2300))
            payload = zstd.compress(value, level=5, zstd_dict=zstd.ZstdDict(dictionary))
            self.assertLess(len(payload), len(value))
            b = Builder()
            b.commit(1, 1, payload, len(value), codec=2, dslot=1, dictionaries=[(1, dictionary)])
            b.write(folder)
            self.assertEqual(value, decode.read_cube(folder, KEY))
            # A frame without a dictionary reads too, and a record whose raw length disagrees is refused.
            b = Builder()
            b.commit(1, 1, zstd.compress(value), len(value), codec=2)
            b.write(folder)
            self.assertEqual(value, decode.read_cube(folder, KEY))
            b = Builder()
            b.commit(1, 1, payload, len(value) + 1, codec=2, dslot=1, dictionaries=[(1, dictionary)])
            b.write(folder)
            with self.assertRaises(ValueError):
                decode.read_cube(folder, KEY)

    def test_absent_file_page_or_entry_reads_as_none(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            self.assertIsNone(decode.read_cube(folder, KEY))
            b = Builder()
            b.commit(1, 1, b'x', 1)
            b.write(folder)
            self.assertIsNone(decode.read_cube(folder, (-17, -9, 30)), 'same page, empty entry')
            self.assertIsNone(decode.read_cube(folder, (-32, -16, 16)), 'absent page')

    def test_crash_inspection_of_the_regions_boundaries(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            (folder / 'previous.bin').write_bytes(b'old')
            (folder / 'replacement.bin').write_bytes(b'new')
            b = Builder()
            b.commit(1, 1, b'old', 3)
            b.write(folder)
            self.assertTrue(inspect_crash_files(folder, 'regions-rootWrite')['passed'])
            self.assertTrue(inspect_crash_files(folder, 'regions-commitForce')['passed'])
            self.assertFalse(inspect_crash_files(folder, 'regions-after-barrier')['passed'])
            b.commit(2, 2, b'new', 3)
            b.write(folder)
            self.assertFalse(inspect_crash_files(folder, 'regions-rootWrite')['passed'])
            self.assertTrue(inspect_crash_files(folder, 'regions-commitForce')['passed'])
            self.assertTrue(inspect_crash_files(folder, 'regions-after-barrier')['passed'])

    def test_files_the_java_storage_wrote_read_with_each_stores_layout(self):
        # The golden 1.0 world of TestRegionsCubeStorage: columns use layout 2 (tiles), cubes layout 1 (bricks).
        golden = Path(__file__).resolve().parent.parent / 'src' / 'test' / 'resources' / 'regions-v1'
        column = decode.read_entry(golden, 'columns', (-40, 3))
        self.assertEqual(column['value'][-5:], b'\x00\x00\x00\x09\x00', 'tag(9)')
        for i in range(4):
            cube = decode.read_cube(golden, (7 * i, -i, 16 * i))
            self.assertEqual(cube[-5:], struct.pack('>i', i) + b'\x00', 'tag(%d)' % i)
        self.assertEqual(len(list(decode.scan_store(golden, 'columns'))), 1)


OTHER = (-17, 7, 31)


class AtomicRoundsTest(unittest.TestCase):
    """Format 1.1: aborted ranges void data roots, and an unclean open decides the last round whole."""

    def round_of_two(self, folder, both=True, digest=None):
        files = [(0, -2, -1, 1), (0, -2, 0, 1)]
        digest = decode.round_digest(files) if digest is None else digest
        for key, writes in ((KEY, True), (OTHER, both)):
            b = Builder(key)
            b.commit(1, 3, b'old', 3, files=1, digest=decode.round_digest([(0,) + b.region]))
            if writes:
                b.commit(2, 5, b'new', 3, files=2, digest=digest)
            b.write(folder)

    def test_a_durable_range_voids_the_rounds_roots(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            self.round_of_two(folder)
            manifest(folder, 100, 100, ranges=[(5, 6)])
            self.assertEqual([b'old', b'old'], [decode.read_cube(folder, KEY), decode.read_cube(folder, OTHER)])
            self.assertIsNone(decode.decide(folder)['verdict'], 'a clean group decides nothing')

    def test_an_unclean_open_commits_a_round_found_whole(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            self.round_of_two(folder)
            manifest(folder, 4, 100)
            self.assertEqual(('committed', 5), (decode.decide(folder)['verdict'], decode.decide(folder)['epoch']))
            self.assertEqual([b'new', b'new'], [decode.read_cube(folder, KEY), decode.read_cube(folder, OTHER)])

    def test_an_unclean_open_aborts_a_round_with_a_file_missing(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            self.round_of_two(folder, both=False)
            manifest(folder, 4, 100)
            self.assertEqual('aborted', decode.decide(folder)['verdict'])
            self.assertEqual([b'old', b'old'], [decode.read_cube(folder, KEY), decode.read_cube(folder, OTHER)])

    def test_an_unclean_open_aborts_a_round_whose_digest_names_other_files(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            self.round_of_two(folder, digest=decode.round_digest([(0, -2, -1, 1), (0, 5, 5, 5)]))
            manifest(folder, 4, 100)
            self.assertEqual('aborted', decode.decide(folder)['verdict'])
            self.assertEqual(b'old', decode.read_cube(folder, KEY))

    def test_without_a_manifest_the_newer_root_wins_as_in_1_0(self):
        with tempfile.TemporaryDirectory() as temp:
            folder = Path(temp)
            self.round_of_two(folder, both=False)
            self.assertEqual([b'new', b'old'], [decode.read_cube(folder, KEY), decode.read_cube(folder, OTHER)])


if __name__ == '__main__':
    unittest.main()
