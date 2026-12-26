"""Independent reader of cubature:regions region files, for the lab's crash checks and stopped-world inspectors.

It follows OrthLib's region storage format, version 1.1 (docs/region-storage-format.md there): both roots, the
recovery rule that picks between them, the index page, and the record, each checked by its CRC32C. For a 1.1 group
(GROUP_ATOMIC) it reads the manifest too: a data root in an aborted range is void, and after an unclean stop
(W < R) it decides the last round as section 6.4.6 does, by scanning every root slot. It decodes codecs 0 (stored)
and 1 (raw deflate with the store's dictionary as preset); codec 2 needs Python's compression.zstd. It shares no code
with the Java library, so a crash check does not trust the code it checks.
"""
import re
import struct
import zlib
from pathlib import Path

_TABLE = []
for _n in range(256):
    _c = _n
    for _ in range(8):
        _c = (_c >> 1) ^ 0x82F63B78 if _c & 1 else _c >> 1
    _TABLE.append(_c)


def crc32c(data, crc=0):
    crc ^= 0xFFFFFFFF
    for byte in data:
        crc = _TABLE[(crc ^ byte) & 0xFF] ^ (crc >> 8)
    return crc ^ 0xFFFFFFFF


def _zeroed(data, at):
    return data[:at] + b'\0\0\0\0' + data[at + 4:]


def _root(data, slot):
    raw = data[slot * 4096:(slot + 1) * 4096]
    if len(raw) < 128 or raw[:4] != b'OSRT':
        return None
    major, _minor, length, crc = struct.unpack_from('<HHII', raw, 4)
    if major != 1 or not 128 <= length <= 4096 or crc32c(_zeroed(raw[:length], 12)) != crc:
        return None
    sequence, epoch = struct.unpack_from('<QQ', raw, 16)
    if sequence < 1 or sequence & 1 != slot:
        return None
    axes, shift, layout, unit = raw[76], raw[77], raw[78], raw[79]
    pages, dictionaries = struct.unpack_from('<HB', raw, 108)
    if unit != 6 or 128 + 12 * pages + 44 * dictionaries > length:
        return None
    table = [struct.unpack_from('<III', raw, 128 + 12 * i) for i in range(pages)]
    dicts = {}
    for i in range(dictionaries):
        at = 128 + 12 * pages + 44 * i
        dslot, kind, = raw[at], raw[at + 1]
        dlength, did = struct.unpack_from('<II', raw, at + 4)
        dicts[dslot] = {'kind': kind, 'length': dlength, 'id': did, 'sha256': raw[at + 12:at + 44].hex()}
    files, digest, session = struct.unpack_from('<IIQ', raw, 112)
    return {'slot': slot, 'sequence': sequence, 'epoch': epoch, 'axes': axes, 'shift': shift, 'layout': layout,
            'maxRecord': struct.unpack_from('<I', raw, 92)[0], 'maxRaw': struct.unpack_from('<I', raw, 96)[0],
            'pages': table, 'dictionaries': dicts, 'files': files, 'digest': digest, 'session': session}


def _page(data, root, number):
    offset, crc, _sequence = root['pages'][number]
    if offset == 0:
        return None
    raw = data[offset * 64:offset * 64 + 800]
    if len(raw) != 800 or raw[:4] != b'OSIX' or struct.unpack_from('<H', raw, 4)[0] != number:
        raise ValueError('index page %d: bad magic, length or number' % number)
    if struct.unpack_from('<I', raw, 28)[0] != crc or crc32c(_zeroed(raw, 28)) != crc:
        raise ValueError('index page %d: CRC mismatch' % number)
    return raw


def _record(data, root, slot_index, entry):
    offset, length, sequence = entry
    raw = data[offset * 64:offset * 64 + length]
    if len(raw) != length or length < 32 or raw[:4] != b'OSRC':
        raise ValueError('record: bad magic or length')
    codec, dslot, rslot = raw[4], raw[5], struct.unpack_from('<H', raw, 6)[0]
    stored, raw_length, rsequence, _epoch, flags, crc = struct.unpack_from('<IIIIII', raw, 8)
    if crc32c(raw[:28] + raw[32:32 + stored]) != crc:
        raise ValueError('record: CRC mismatch')
    if rslot != slot_index or rsequence != sequence or 32 + stored != length or flags:
        raise ValueError('record: slot, sequence, length or flags disagree with the index')
    if stored > root['maxRecord'] - 32 or raw_length > root['maxRaw']:
        raise ValueError('record: over the root limits')
    return {'codec': codec, 'dictionarySlot': dslot, 'rawLength': raw_length, 'payload': raw[32:32 + stored],
            'sequence': rsequence}


def _locate(root, key):
    shift = root['shift']
    mask = (1 << shift) - 1
    if root['axes'] == 3:
        x, y, z = (k & mask for k in key)
        slot = (x << 2 * shift) | (y << shift) | z
        page = ((x >> 2) << 4) | ((y >> 2) << 2) | (z >> 2)
        entry = ((x & 3) << 4) | ((y & 3) << 2) | (z & 3)
    else:
        x, z = (k & mask for k in key)
        slot = (x << shift) | z
        page = ((x >> 3) << 2) | (z >> 3)
        entry = ((x & 7) << 3) | (z & 7)
    return slot, page, entry


def _verify(data, root):
    """Section 5.2, step 3: every page the root names, and every record its own commit wrote."""
    low = root['sequence'] & 0xFFFFFFFF
    for number in range(len(root['pages'])):
        page = _page(data, root, number)
        if page is None:
            continue
        for i in range(64):
            entry = struct.unpack_from('<III', page, 32 + 12 * i)
            if entry[0] and entry[2] == low:
                record = _record(data, root, struct.unpack_from('<H', data, entry[0] * 64 + 6)[0], entry)
                if struct.unpack_from('<I', data, entry[0] * 64 + 20)[0] != root['epoch'] & 0xFFFFFFFF:
                    raise ValueError('record of the root\'s own commit has another epoch')
                del record


GROUP_ATOMIC = 1


def read_manifest(folder):
    """The group's manifest (the valid slot with the higher sequence), as a dict, or None when there is none."""
    path = Path(folder) / 'regions.manifest'
    if not path.exists():
        return None
    data = path.read_bytes()
    best = None
    for slot in (0, 1):
        raw = data[slot * 4096:(slot + 1) * 4096]
        if len(raw) < 160 or raw[:4] != b'OSMF':
            continue
        major, minor, length, crc = struct.unpack_from('<HHII', raw, 4)
        if major != 1 or not 160 <= length <= len(raw) or crc32c(_zeroed(raw[:length], 12)) != crc:
            continue
        sequence, = struct.unpack_from('<Q', raw, 16)
        if sequence & 1 != slot:
            continue
        incompat, = struct.unpack_from('<Q', raw, 40)
        reservation, decided = struct.unpack_from('<QQ', raw, 64)
        stores, dictionaries = raw[144], raw[145]
        ranges, sessions = struct.unpack_from('<HH', raw, 146)
        if length != 160 + 32 * stores + 44 * dictionaries + 16 * ranges + 16 * sessions:
            continue
        names = [raw[160 + 32 * i:176 + 32 * i].rstrip(b'\0').decode('ascii') for i in range(stores)]
        at = 160 + 32 * stores + 44 * dictionaries
        manifest = {'sequence': sequence, 'minor': minor, 'atomic': bool(incompat & GROUP_ATOMIC),
                    'reservation': reservation, 'decided': decided, 'stores': names,
                    'ranges': [struct.unpack_from('<QQ', raw, at + 16 * i) for i in range(ranges)]}
        if best is None or sequence > best['sequence']:
            best = manifest
    return best


def _in_ranges(epoch, ranges):
    return any(start <= epoch < end for start, end in ranges)


def round_digest(files):
    """Section 6.4.2: the CRC32C of the round's files, each (store index, x, y, z), sorted, as 13 bytes."""
    return crc32c(b''.join(struct.pack('<Biii', *f) for f in sorted(files)))


def _region_of(store, name):
    axes = STORES[store][0]
    match = re.fullmatch(r'(-?\d+)' + r'\.(-?\d+)' * (axes - 1) + r'\.region', name)
    if match is None:
        return None
    region = [int(g) for g in match.groups()]
    return (region[0], 0, region[1]) if axes == 2 else tuple(region)


_DECISIONS = {}


def decide(folder):
    """What recovery decides for the group in ``folder`` (section 6.4.6), as a dict: ``atomic``; ``ranges``, the
    aborted ranges a reader applies (the manifest's, and [E_last, R) when the open would abort the last round);
    ``verdict``: None (clean, or nothing undecided), ``'committed'``, ``'aborted'`` or ``'refused'`` (rule 5's
    count or digest check fails: a reader then reads file by file); ``epoch``, the last round's. The rollback
    safety part of rule 5 is not checked: a reader needs only the verdict."""
    folder = Path(folder)
    manifest = read_manifest(folder)
    if manifest is None or not manifest['atomic']:
        return {'atomic': False, 'ranges': [], 'verdict': None, 'epoch': None}
    cache_key = (str(folder.resolve()), manifest['sequence'], manifest['decided'], manifest['reservation'])
    # The caller makes sure the world is stopped, so the files do not change under one manifest.
    if cache_key in _DECISIONS:
        return _DECISIONS[cache_key]
    ranges = list(manifest['ranges'])
    out = {'atomic': True, 'ranges': ranges, 'verdict': None, 'epoch': None,
           'decided': manifest['decided'], 'reservation': manifest['reservation']}
    if manifest['decided'] < manifest['reservation']:
        found = []
        for index, store in enumerate(manifest['stores']):
            if store not in STORES or not (folder / store).is_dir():
                continue
            for path in sorted((folder / store).glob('*.region')):
                region = _region_of(store, path.name)
                if region is None:
                    continue
                data = path.read_bytes()
                for slot in (0, 1):
                    root = _root(data, slot)
                    if (root is not None and root['files'] and manifest['decided'] <= root['epoch'] < manifest['reservation']
                            and not _in_ranges(root['epoch'], ranges)):
                        found.append(((index,) + region, data, root))
        if found:
            last = max(f[2]['epoch'] for f in found)
            at = [f for f in found if f[2]['epoch'] == last]
            out['epoch'] = last
            counts = {(f[2]['files'], f[2]['digest']) for f in at}
            if len(counts) != 1:
                out['verdict'] = 'refused'
            else:
                files, digest = counts.pop()
                verified = []
                for name, data, root in at:
                    try:
                        _verify(data, root)
                        verified.append(name)
                    except ValueError:
                        pass
                if len(verified) == files and round_digest(verified) == digest:
                    out['verdict'] = 'committed'
                else:
                    out['verdict'] = 'aborted'
                    ranges.append((last, manifest['reservation']))
            out['files'] = len(at)
    _DECISIONS[cache_key] = out
    return out


def choose_root(data, ranges=()):
    """The root recovery uses: the valid one with the higher sequence if it verifies, else the other; or None. A data
    root (N > 0) whose epoch lies in one of ``ranges`` is void (format 1.1)."""
    roots = [r for r in (_root(data, 0), _root(data, 1))
             if r is not None and not (r['files'] and _in_ranges(r['epoch'], ranges))]
    roots.sort(key=lambda r: r['sequence'], reverse=True)
    for root in roots:
        try:
            _verify(data, root)
        except ValueError:
            continue
        return root
    if roots:
        raise ValueError('neither root verifies')
    return None


def _decode(record, root, folder):
    codec, payload = record['codec'], record['payload']
    if codec == 0:
        value = payload
    elif codec == 1:
        preset = b''
        if record['dictionarySlot']:
            sha = root['dictionaries'][record['dictionarySlot']]['sha256']
            dictionary = (folder / 'region-dicts' / (sha + '.dict')).read_bytes()
            preset = dictionary[-32768:]
        inflater = zlib.decompressobj(-15, zdict=preset) if preset else zlib.decompressobj(-15)
        value = inflater.decompress(payload) + inflater.flush()
        if not inflater.eof or inflater.unused_data:
            raise ValueError('codec 1: the stream does not end on the stored bytes')
    elif codec == 2:
        from compression import zstd  # Python 3.14
        zdict = None
        if record['dictionarySlot']:
            sha = root['dictionaries'][record['dictionarySlot']]['sha256']
            zdict = zstd.ZstdDict((folder / 'region-dicts' / (sha + '.dict')).read_bytes())
        value = zstd.decompress(payload, zstd_dict=zdict)
    else:
        raise ValueError('unknown codec %d' % codec)
    if len(value) != record['rawLength']:
        raise ValueError('decoded length differs from the record\'s raw length')
    return value


# Each store's axes, region shift and index layout (format section 4.4: bricks for cubes, tiles for columns).
STORES = {'cubes': (3, 4, 1), 'columns': (2, 5, 2)}


def read_entry(folder, store, key):
    """Entry ``key`` of ``store`` ('cubes' with (x, y, z), or 'columns' with (x, z)) in the group folder, as a dict:
    ``value`` (the stored bytes), ``file``, ``fileBytes``, ``rootSequence``, ``codec`` and ``storedBytes``. None when
    absent; ValueError when damaged. The caller makes sure the world is stopped."""
    axes, shift, layout = STORES[store]
    if len(key) != axes:
        raise ValueError('%s keys have %d axes' % (store, axes))
    folder = Path(folder)
    region = tuple(k >> shift for k in key)
    path = folder / store / ('.'.join('%d' % r for r in region) + '.region')
    if not path.exists():
        return None
    data = path.read_bytes()
    root = choose_root(data, decide(folder)['ranges'])
    if root is None:
        return None
    if root['axes'] != axes or root['shift'] != shift or root['layout'] != layout:
        raise ValueError('not a %s region file: %s' % (store, path))
    slot, page_number, entry_number = _locate(root, key)
    page = _page(data, root, page_number)
    if page is None:
        return None
    entry = struct.unpack_from('<III', page, 32 + 12 * entry_number)
    if entry[0] == 0:
        return None
    record = _record(data, root, slot, entry)
    return {'value': _decode(record, root, folder), 'file': str(path.resolve()), 'fileBytes': len(data),
            'rootSequence': root['sequence'], 'codec': record['codec'], 'storedBytes': len(record['payload'])}


def _unlocate(axes, page, entry):
    """The key inside its region of index page ``page``, entry ``entry``: the inverse of _locate."""
    if axes == 3:
        return (((page >> 4) & 3) << 2 | (entry >> 4) & 3, ((page >> 2) & 3) << 2 | (entry >> 2) & 3,
                (page & 3) << 2 | entry & 3)
    return (((page >> 2) & 3) << 3 | (entry >> 3) & 7, (page & 3) << 3 | entry & 7)


def scan_store(folder, store):
    """Every entry of ``store`` in the group folder, file by file in name order: (key, entry) as read_entry gives
    them. A file with no valid root holds nothing; a damaged one raises ValueError. The caller makes sure the world is
    stopped."""
    axes, shift, layout = STORES[store]
    folder = Path(folder)
    pattern = re.compile(r'(-?\d+)' + r'\.(-?\d+)' * (axes - 1) + r'\.region')
    for path in sorted((folder / store).glob('*.region')):
        match = pattern.fullmatch(path.name)
        if match is None:
            raise ValueError('unexpected file in %s: %s' % (store, path.name))
        region = tuple(int(g) for g in match.groups())
        data = path.read_bytes()
        root = choose_root(data, decide(folder)['ranges'])
        if root is None:
            continue
        if root['axes'] != axes or root['shift'] != shift or root['layout'] != layout:
            raise ValueError('not a %s region file: %s' % (store, path))
        for number in range(len(root['pages'])):
            page = _page(data, root, number)
            if page is None:
                continue
            for index in range(64):
                entry = struct.unpack_from('<III', page, 32 + 12 * index)
                if entry[0] == 0:
                    continue
                local = _unlocate(axes, number, index)
                key = tuple((r << shift) | k for r, k in zip(region, local))
                slot = _locate(root, key)[0]
                record = _record(data, root, slot, entry)
                yield key, {'value': _decode(record, root, folder), 'file': str(path.resolve()), 'fileBytes': len(data),
                            'rootSequence': root['sequence'], 'codec': record['codec'],
                            'storedBytes': len(record['payload'])}


def read_cube(folder, key):
    """The stored bytes of cube ``key`` in the group folder, or None when absent; ValueError when damaged."""
    entry = read_entry(folder, 'cubes', key)
    return None if entry is None else entry['value']


def read_column(folder, key):
    """The stored bytes of column ``key`` (x, z) in the group folder, or None when absent; ValueError when damaged."""
    entry = read_entry(folder, 'columns', key)
    return None if entry is None else entry['value']
