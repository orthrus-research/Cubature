#!/usr/bin/env python3
"""The proof that the raised registry caps work: block ids to 65,535 and item ids to 65,534.

A Workbench driver of [launch.ids] (wb play cubature:ids --driver <stage> --desktop hidden). It starts its own
dedicated server and a client that joins it over a socket, on a fresh copy of the session's instance, with the lab's
id filler (lab/.../lab/ids) registering filler blocks and items so that the probe content lands above the loader's own
caps. A local connection would skip every packet writer, so the client is always a remote one. Each stage prints one
line per check, keeps the logs and results-<stage>.json in the session folder, and exits 1 when a check fails.

  gate      the first check: the mixin configuration reaches GameData before it initialises, on server and client
  proof     every path a high id takes: cubes of more than 256 states with high-id blocks, set a block at a time while
            the client watches, then saved, the server restarted and the client joined again; block events, break
            particles and sound, a piston, a falling block, an enderman's held block; stacks of high-id items to the
            client and from it, a stack of more than 127, and the recipe book
  top       the proof again with both registries full: the last block at id 65,535 and the last item at 65,534
  refusal   a world that is not cubic is refused at the server's start, and nothing of it is written
  refusal-excluded  the same refusal for a dimension the configuration excludes while the overworld is cubic
  travel    a dimension that is not cubic and first opens while the server runs: the server goes on, travel into
            it is refused and the player told, travel into a cubic dimension still works, and what the other
            worlds held unsaved is there after a restart
  travel-low  the same dimension with no block id above 4,095: it opens and the player travels into it
  refusal-started  an excluded dimension registered at the server's starting event: the server stops once it has
            started, and its worlds are saved whole
  refusal-quiet  a world made during the start without the capabilities event is refused as it loads
  exclusion-cubic  an excluded dimension that opens cubic all the same does not refuse the start: three cases
  runtime   a running server and a dimension that is not cubic: operators are warned of one registered while it
            runs, it is unloaded once empty, and a player in it after a mod's move, a respawn or a login is moved out
  config-fixed  the three settings that decide which dimensions are cubic are fixed while a server runs: the set
            command refuses them, a reload keeps them and says so, and the next start reads the file afresh
  refusal-format  a dimension saved in a format this build does not open: a start is refused at its first world,
            before anything is written, and exits with the code of a refusal; under a running server the server goes
            on, and it is kept shut and unloaded
  refusal-cubes  the overworld's record names a cube format newer than this build reads, or a storage format it
            does not know: a start is refused at its first world, before anything is written, with the code of a refusal
  draw      the probe's states drawn: a row held in a palette and the cube of more than 256 states, each
            screenshot taken once the view has settled, with the states the client holds named beside it
  draw-top  the same with both registries full and the probe the last block, so its last state is number 1,048,575
  baseline  the same server and client without the filler, for the login's time and bytes
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import os
import queue
import re
import shlex
import shutil
import subprocess
import sys
import threading
import time
from pathlib import Path

import lab_session
from lab_files import write_json
from lab_process import PLAYER, argv, await_line, send, spawn

DRIVER_ARGS_ENV = 'LAB_DRIVER_ARGS'
MARK = 'CUBICLAB_IDS'
# The loader's own caps, which the probes must land above, and the highest id a signed short carries.
LOADER_MAX_BLOCK, LOADER_MAX_ITEM, SIGNED_SHORT_MAX = 4095, 31999, 32767
# Fillers enough for that: the game and the launch's mods take a few hundred block ids, and items start at 4,096.
FILLERS = {'cubiclab.ids.blocks': '4200', 'cubiclab.ids.items': '29000'}
# Fillers that fill both registries: the filler registers until its last block takes id 65,535 and its last item
# id 65,534, the caps themselves, whatever the lab's other mods registered before it.
TOP_BLOCK, TOP_ITEM = 65535, 65534
TOP_FILLERS = {'cubiclab.ids.blocks': 'top', 'cubiclab.ids.items': 'top'}
GAME_DATA = 'net.minecraftforge.registries.GameData'
# How long a stage waits, in seconds, for a server to start, for a client to reach its server, and for the server
# to have it in the game. A start that fails is known long before; the stages with full registries wait longer.
WAITS = {'start': 150, 'client': 240, 'joined': 120}
# The seconds after which a stage's own processes are stopped, so that a stage that hangs still ends and reports
# within the ten minutes one Workbench call has.
STAGE_LIMIT = 480
# What a dedicated server's process exits with once Cubature has stopped it; any other stop exits with 0.
EXIT_REFUSED = 78
SLOW_STAGES = ('top', 'draw-top')
# Every process the stage started.
OWNED = []
CONNECTOR = 'io.github.opencubicchunks.cubicchunks.core.asm.CubicChunksMixinConnector'


class Game:
    """One owned JVM of the session: its console lines, its log and its class-load log."""

    def __init__(self, manifest, side, evidence, name, extra=()):
        self.side, self.name = side, name
        self.directory = Path(manifest[side])
        self.log = evidence / f'{name}.log'
        self.classes = evidence / f'{name}-classes.log'
        self.messages = queue.Queue()
        command = argv(manifest, side == 'client')
        at = int(manifest['commands'][side]['jvm_at'])
        # The class-load log gives the order classes were loaded in; the export keeps each class a mixin changed, as
        # it was after every transformer, under .mixin.out in the game folder.
        command[at:at] = [f'-Xlog:class+load=info:file={self.classes}:uptime', '-Dmixin.debug.export=true', *extra]
        launcher, desktop = os.environ.get('WB_DESKTOP_LAUNCHER'), os.environ.get('WB_DESKTOP')
        if side == 'client' and launcher:
            command = [sys.executable, '-I', launcher, '--desktop', desktop, '--'] + command
        self.started = time.monotonic()
        self.process = spawn(command, self.directory, self.log, self.messages)
        OWNED.append(self)

    def wait_for(self, needle, timeout):
        return await_line(self.messages, needle, [self.process], timeout)

    def lines(self, needle):
        text = re.sub(r'\x1b\[[0-9;]*m', '', self.log.read_text(encoding='utf-8', errors='replace'))
        return [line for line in text.splitlines() if needle in line]

    def stop(self, server=None, timeout=120):
        """A server stops by its own command; a client is told to quit by the lab's command on its server."""
        if self.process.poll() is not None:
            return
        try:
            if self.side == 'server':
                send(self.process, 'stop')
            elif server is not None and server.process.poll() is None:
                send(server.process, 'cubiclab quit')
            else:
                self.process.terminate()
            self.process.wait(timeout=timeout)
        except Exception:  # noqa: BLE001 - an owned process must not outlive the session
            self.process.kill()
            self.process.wait()


def limit(seconds):
    """Stops every process the stage owns once the seconds have passed: its waits then fail and it reports."""
    def expire():
        print(f'{MARK}_DRIVER the stage passed its limit of {seconds} s: stopping its processes', flush=True)
        for game in OWNED:
            if game.process.poll() is None:
                subprocess.run(['pkill', '-KILL', '-P', str(game.process.pid)], check=False)
                game.process.kill()
    timer = threading.Timer(seconds, expire)
    timer.daemon = True
    timer.start()


def logged(game, needle, timeout=30, count=1):
    """The lines of the game's log that hold the needle, once there are `count` of them. The log is read whole, so
    a line is found whenever it was written."""
    deadline = time.monotonic() + timeout
    while True:
        found = game.lines(needle)
        if len(found) >= count:
            return [line.strip() for line in found]
        if game.process.poll() is not None:
            raise RuntimeError(f'{game.name} exited before {count} line(s) with: {needle}')
        if time.monotonic() > deadline:
            raise TimeoutError(f'{game.name} logged {len(found)} of {count} line(s) with: {needle}')
        time.sleep(0.5)


class Checks:
    def __init__(self, stage, evidence):
        self.stage, self.evidence, self.rows = stage, evidence, []

    def check(self, name, passed, detail):
        self.rows.append({'check': name, 'passed': bool(passed), 'detail': detail})
        print(('PASS ' if passed else 'FAIL ') + name + ': ' + str(detail), flush=True)
        return passed

    def finish(self, extra=None):
        passed = bool(self.rows) and all(row['passed'] for row in self.rows)
        write_json(self.evidence / f'results-{self.stage}.json',
                   {'schema': 1, 'stage': self.stage, 'passed': passed, 'checks': self.rows, **(extra or {})})
        print(f'{MARK}_RESULT stage={self.stage} ' + ('PASS' if passed else 'FAIL'), flush=True)
        return 0 if passed else 1


def fields(line):
    return dict(re.findall(r'(\w+)=(\S+)', line.split(MARK, 1)[1]))


def load_order(classes):
    """The positions at which the connector and GameData were loaded, by line of the JVM's class-load log."""
    found = {}
    with classes.open(encoding='utf-8', errors='replace') as stream:
        for number, line in enumerate(stream, 1):
            for name in (CONNECTOR, GAME_DATA):
                if name not in found and re.search(r'\] ' + re.escape(name) + r' ', line):
                    found[name] = number
    return found


def registered(game, checks):
    """The filler's own account of the ids it was given, and where the JVM loaded GameData."""
    blocks, items = game.lines(MARK + ' side=' + game.side + ' blocks'), game.lines(MARK + ' side=' + game.side + ' items')
    if not checks.check(f'{game.name}: the filler registered', len(blocks) == 1 and len(items) == 1,
                        f'{len(blocks)} block line(s), {len(items)} item line(s)'):
        return
    block, item = fields(blocks[0]), fields(items[0])
    checks.check(f'{game.name}: a block id above the loader\'s cap of {LOADER_MAX_BLOCK}',
                 int(block['probeId']) > LOADER_MAX_BLOCK, blocks[0].split(MARK, 1)[1].strip())
    checks.check(f'{game.name}: an item id above {SIGNED_SHORT_MAX}, past the loader\'s cap of {LOADER_MAX_ITEM}',
                 int(item['probeId']) > SIGNED_SHORT_MAX, items[0].split(MARK, 1)[1].strip())
    order = load_order(game.classes)
    checks.check(f'{game.name}: the mixin connector was loaded before GameData',
                 CONNECTOR in order and GAME_DATA in order and order[CONNECTOR] < order[GAME_DATA],
                 f'class-load log lines: connector {order.get(CONNECTOR)}, GameData {order.get(GAME_DATA)}')
    refused = game.lines('maximum id range exceeded') + game.lines('was loaded too early') + game.lines('MixinTargetAlreadyLoaded')
    checks.check(f'{game.name}: no registry or mixin refusal', not refused, refused[:3] or 'none')


def gate(manifest, evidence):
    checks = Checks('gate', evidence)
    manifest['labProperties'] = dict(FILLERS)
    server = client = None
    try:
        server = Game(manifest, 'server', evidence, 'server')
        server.wait_for('Done (', WAITS['start'])
        registered(server, checks)
        client = Game(manifest, 'client', evidence, 'client')
        joined = server.wait_for(PLAYER + ' joined the game', WAITS['client'])
        checks.check('the remote client joined', True, joined.strip())
        registered(client, checks)
    except Exception as failure:  # noqa: BLE001 - a start that fails is the check's answer
        checks.check('the server and client started', False, repr(failure))
    finally:
        if client is not None:
            client.stop(server)
        if server is not None:
            server.stop()
    return checks.finish()


def configure(manifest, properties=(), cubature=()):
    """Sets keys in this session's own copy of the instance: the server's properties and Cubature's configuration. A
    key the file does not have yet is added: the game writes the rest of either file at its first start."""
    path = Path(manifest['server']) / 'server.properties'
    text = path.read_text(encoding='utf-8')
    for key, value in dict(properties).items():
        text, count = re.subn(r'^' + re.escape(key) + r'=.*$', f'{key}={value}', text, flags=re.M)
        if count == 0:
            text = text.rstrip('\n') + f'\n{key}={value}\n'
    path.write_text(text, encoding='utf-8')
    if cubature:
        path = Path(manifest['server']) / 'config/cubicchunks.cfg'
        if not path.is_file():
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('general {\n' + ''.join(f'    {key}={value}\n' for key, value in dict(cubature).items()) + '}\n',
                            encoding='utf-8')
            return
        text = path.read_text(encoding='utf-8')
        for key, value in dict(cubature).items():
            text, count = re.subn(r'^(\s*)' + re.escape(key) + r'=.*$', lambda found: f'{found.group(1)}{key}={value}', text, flags=re.M)
            if count != 1:
                raise RuntimeError(f'{path.name} has {count} lines for {key}')
        path.write_text(text, encoding='utf-8')


def connection_bytes(port):
    """What the server has sent and received on its client's connection so far, from the kernel's socket table."""
    try:
        out = subprocess.run(['ss', '-tinH', f'sport = :{port}'], capture_output=True, text=True, timeout=5).stdout
    except (OSError, subprocess.SubprocessError) as failure:
        return {'error': repr(failure)}
    sent, received = re.findall(r'bytes_sent:(\d+)', out), re.findall(r'bytes_received:(\d+)', out)
    if len(sent) != 1 or len(received) != 1:
        return {'error': f'{len(sent)} connection(s) with counters in the socket table'}
    return {'sent': int(sent[0]), 'received': int(received[0])}


def exclude(manifest, dimensions):
    """Names the dimensions Cubature's configuration excludes from cubic worlds, in this session's own copy."""
    path = Path(manifest['server']) / 'config/cubicchunks.cfg'
    entry = '    S:excludedDimensions <\n' + ''.join(f'        {dimension}\n' for dimension in dimensions) + '     >\n'
    if not path.is_file():
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text('general {\n' + entry + '}\n', encoding='utf-8')
        return
    text = path.read_text(encoding='utf-8')
    text, count = re.subn(r'^\s*S:excludedDimensions <\n(?:.*\n)*?\s*>\n', lambda found: entry, text, flags=re.M)
    if count == 0:
        text, count = re.subn(r'^general \{\n', lambda found: found.group(0) + entry, text, count=1, flags=re.M)
    if count != 1:
        raise RuntimeError(f'{path.name} has {count} places for excludedDimensions')
    path.write_text(text, encoding='utf-8')


def join(server, manifest, evidence, name, extra=()):
    """Starts a client and waits until the server has it in the game. The login is timed from the client opening its
    socket, and its bytes are the connection's when the server says the player joined: the handshake, the registry
    names the server sends, and the little of the world sent by then."""
    client = Game(manifest, 'client', evidence, name, extra)
    client.wait_for('Connecting to ', WAITS['client'])
    connecting = time.monotonic()
    server.wait_for(PLAYER + ' joined the game', WAITS['joined'])
    joined = time.monotonic()
    return client, {'clientStartToConnectSeconds': round(connecting - client.started, 2),
                    'connectToJoinedSeconds': round(joined - connecting, 2), 'bytesAtJoined': connection_bytes(manifest['port'])}


class Proof:
    """The lab's cubiclabids command on the server, and what it and the client it asks log under each call's tag."""

    def __init__(self, server, client, checks, first=1):
        self.server, self.client, self.checks, self.number = server, client, checks, first

    def send(self, action):
        tag = f't{self.number}'
        self.number += 1
        send(self.server.process, f'cubiclabids {tag} {action}')
        return tag

    def server_row(self, action, topic, timeout=60):
        tag = self.send(action)
        return fields(self.server.wait_for(f'side=server {topic} tag={tag} ', timeout))

    def both(self, action, topic, timeout=60):
        """One line from each side."""
        tag = self.send(action)
        return (fields(self.server.wait_for(f'side=server {topic} tag={tag} ', timeout)),
                fields(self.client.wait_for(f'side=client {topic} tag={tag} ', timeout)))

    def report(self, action, topic, key, timeout=60):
        """Every line of a report from each side, by the value of ``key``; a line whose key is done closes it."""
        tag = self.send(action)
        out = []
        for game in (self.server, self.client):
            game.wait_for(f'side={game.side} {topic} tag={tag} {key}=done', timeout)
            rows = [fields(line) for line in game.lines(f'side={game.side} {topic} tag={tag} ')]
            out.append({row[key]: row for row in rows})
        return out

    def client_does(self, action, topic, timeout=60):
        tag = self.send('ask ' + action)
        return fields(self.client.wait_for(f'side=client {topic} tag={tag} ', timeout))

    def same(self, name, action, topic, key, expected, timeout=60):
        """A value both sides read back, held to what it must be."""
        server, client = self.both(action, topic, timeout)
        return self.checks.check(name, server.get(key) == expected and client.get(key) == expected,
                                 f'expected {expected}; server {server.get(key)}, client {client.get(key)}')


def stack_is(row, item, count):
    return row is not None and row.get('item') == item and row.get('count') == str(count)


def cubes_alike(proof, checks, label, cube, digest=None):
    """A cube read back on both sides: the same blocks, held as numbers in bits enough for the highest id."""
    server, client = proof.both('cube {} {} {}'.format(*cube), 'cube')
    checks.check(f'{label}: the server holds it as state numbers of 17 bits or more',
                 server['section'] == 'CubeSection' and server['wide'] == 'true' and int(server['bits']) >= 17,
                 f'section {server["section"]}, wide {server["wide"]}, bits {server["bits"]}, {server["distinct"]} states')
    checks.check(f'{label}: the client holds the same blocks, the same way',
                 client['holder'] == 'Cube' and client['digest'] == server['digest'] and client['notAir'] == server['notAir']
                 and client['section'] == 'CubeSection' and client['wide'] == 'true' and client['bits'] == server['bits'],
                 f'server digest {server["digest"]} ({server["notAir"]} blocks), client digest {client["digest"]} '
                 f'({client["notAir"]} blocks), client section {client["section"]}, wide {client["wide"]}, bits {client["bits"]}')
    if digest is not None:
        checks.check(f'{label}: the blocks are the ones set before the restart', server['digest'] == digest,
                     f'digest {server["digest"]}, before {digest}')
    return server['digest']


def proof(manifest, evidence, stage='proof', fillers=None):
    checks = Checks(stage, evidence)
    manifest['labProperties'] = dict(fillers or FILLERS)
    # An enderman does not last on peaceful, and the server's properties set the difficulty at every start.
    configure(manifest, properties={'difficulty': '2', 'spawn-monsters': 'false'})
    measures = {}
    server = client = None
    probe, falling = 'cubiclabids:probe', 'cubiclabids:falling#0'
    item, big, out = 'cubiclabids:probe_item', 'cubiclabids:probe_big', 'cubiclabids:probe_out'
    try:
        # A new world.
        server = Game(manifest, 'server', evidence, 'server-1')
        server.wait_for('Done (', WAITS['start'])
        client, measures['login'] = join(server, manifest, evidence, 'client-1')
        registered(server, checks)
        registered(client, checks)
        time.sleep(10)  # the cubes around the player reach the client
        run = Proof(server, client, checks)
        where = run.server_row('where', 'where')
        checks.check('the world is cubic and the probes are above the caps',
                     where['cubic'] == 'true' and int(where['probe']) > LOADER_MAX_BLOCK and int(where['falling']) > LOADER_MAX_BLOCK
                     and min(int(where[key]) for key in ('item', 'big', 'out')) > SIGNED_SHORT_MAX,
                     {key: where[key] for key in ('pos', 'cube', 'cubic', 'gamemode', 'difficulty', 'probe', 'falling', 'item', 'big', 'out')})
        if stage == 'top':
            checks.check(f'the last block holds id {TOP_BLOCK} and the last item id {TOP_ITEM}, the caps themselves',
                         int(where['falling']) == TOP_BLOCK and int(where['out']) == TOP_ITEM,
                         f'blocks {where["probe"]} and {where["falling"]}, items {where["item"]}, {where["big"]} and {where["out"]}')
        cx, cy, cz = (int(value) for value in where['cube'].split(','))
        # Events reach players within 64 blocks, so the single blocks go two cubes above the player; the filled
        # cubes go above those.
        cube_a, cube_b = (cx, cy + 3, cz), (cx, cy + 4, cz)
        x, y, z = cx * 16, (cy + 2) * 16, cz * 16

        # More than 256 states in a cube, with high ids: A passes the palette first and then takes the high ids, B
        # holds the high ids in its palette first and then passes it.
        digests = {}
        for which, cube in (('A', cube_a), ('B', cube_b)):
            filled = run.server_row('fill {} {} {} {}'.format(which, *cube), 'filled', 180)
            checks.check(f'cube {which}: 316 blocks of 316 states set, a block at a time, in a cube that had no section',
                         filled['hadSection'] == 'false' and filled['notAir'] == '316' and filled['distinct'] == '317',
                         f'had a section {filled["hadSection"]}, {filled["notAir"]} blocks, {filled["distinct"]} states with air')
            time.sleep(2)
            digests[which] = cubes_alike(run, checks, f'cube {which}', cube)

        # One block: set, and read back on both sides.
        run.server_row(f'set {x + 8} {y + 4} {z + 8} {probe} 2', 'set')
        time.sleep(1)
        run.same('a high-id block set on the server is that block on the client', f'state {x + 8} {y + 4} {z + 8}', 'state', 'is', probe + '#2')

        # A block event: the packet names the block by id.
        run.send(f'event {x + 8} {y + 4} {z + 8} 7 42')
        on_server = fields(server.wait_for(f'side=server event block={probe}#2', 30))
        on_client = fields(client.wait_for(f'side=client event block={probe}#2', 30))
        checks.check('a block event reaches the high-id block on the client', (on_client['id'], on_client['param']) == ('7', '42'),
                     f'server: id {on_server["id"]} param {on_server["param"]}; client: block {on_client["block"]} id {on_client["id"]} '
                     f'param {on_client["param"]}')

        # Breaking: the client finds the sound and the particles from the event's number.
        run.server_row(f'set {x + 10} {y + 4} {z + 8} {probe} 11', 'set')
        time.sleep(1)
        broken = run.server_row(f'break {x + 10} {y + 4} {z + 8}', 'broken')
        sound = fields(client.wait_for('side=client sound state=', 30))
        particles = fields(client.wait_for('side=client particles block=', 30))
        checks.check('breaking a high-id block gives its own sound and particles on the client',
                     sound['state'] == probe + '#11' and particles['block'] == probe and int(broken['stateId']) > 0xFFFF,
                     f'event number {broken["stateId"]}; sound of {sound["state"]}, particles of {particles["block"]}')

        # A piston pushes it.
        run.server_row(f'piston {x + 4} {y + 4} {z + 4}', 'piston')
        time.sleep(4)
        run.same('a piston pushes a high-id block', f'state {x + 6} {y + 4} {z + 4}', 'state', 'is', probe + '#9')

        # It falls: the client makes the falling entity from a state number.
        fall = run.server_row(f'fall {x + 12} {y + 12} {z + 12}', 'fall')
        entity = fields(client.wait_for('side=client falling state=', 30))
        checks.check('a falling high-id block is that block on the client', entity['state'] == falling,
                     f'spawn number {fall["stateId"]}; the client\'s entity is {entity["state"]}')
        time.sleep(4)
        run.same('and it lands as that block', f'state {x + 12} {y + 7} {z + 12}', 'state', 'is', falling)

        # An enderman holds one.
        run.server_row(f'set {x + 2} {y + 7} {z + 12} minecraft:stone 0', 'set')
        run.server_row(f'enderman {x + 2} {y + 8} {z + 12} 5', 'enderman-spawned')
        time.sleep(2)
        held, held_client = run.report('enderman', 'enderman', 'held')
        checks.check('an enderman holds a high-id block, on both sides, and saves it by name',
                     set(held) == {probe + '#5', 'done'} and set(held_client) == {probe + '#5', 'done'}
                     and held[probe + '#5']['carried'] == 'name:' + probe,
                     f'server {sorted(held)}, saved as {held.get(probe + "#5", {}).get("carried")}; client {sorted(held_client)}')

        # Stacks to the client.
        run.server_row(f'give 36 {item} 5', 'given')
        run.server_row(f'give 37 {big} 200', 'given')
        time.sleep(1)
        slots, slots_client = run.report('inventory', 'inventory', 'slot')
        checks.check('a stack of a high-id item reaches the client', stack_is(slots.get('36'), item, 5) and stack_is(slots_client.get('36'), item, 5)
                     and slots_client['36']['id'] == where['item'], f'server {slots.get("36")}, client {slots_client.get("36")}')
        checks.check('a stack of 200 of a high-id item reaches the client whole (ModularUI writes the count)',
                     stack_is(slots.get('37'), big, 200) and stack_is(slots_client.get('37'), big, 200),
                     f'server {slots.get("37")}, client {slots_client.get("37")}')

        # Stacks from the client: a creative slot, and a click, which the server answers by comparing stacks.
        run.client_does(f'creative 38 {item} 7', 'creative')
        time.sleep(1)
        slots, slots_client = run.report('inventory', 'inventory', 'slot')
        checks.check('a stack of a high-id item reaches the server from a creative slot', stack_is(slots.get('38'), item, 7),
                     f'server {slots.get("38")}')
        run.client_does('click 37', 'click')
        answer = fields(client.wait_for('side=client transaction ', 30))
        time.sleep(1)
        slots, slots_client = run.report('inventory', 'inventory', 'slot')
        checks.check('a click on a stack of 200 of a high-id item is accepted by the server',
                     answer['accepted'] == 'true' and stack_is(slots.get('cursor'), big, 200),
                     f'accepted {answer["accepted"]}; server cursor {slots.get("cursor")}')

        # The recipe book places an ingredient it finds by item id.
        unlocked = run.server_row('unlock cubiclabids:probe_recipe', 'unlocked')
        run.client_does('recipe cubiclabids:probe_recipe', 'recipe')
        time.sleep(1)
        slots, slots_client = run.report('inventory', 'inventory', 'slot')
        grid = [slots.get(str(slot)) for slot in range(1, 5)]
        checks.check('the recipe book places a high-id ingredient and the server crafts from it',
                     unlocked['known'] == 'true' and any(stack_is(row, item, 1) for row in grid) and stack_is(slots.get('0'), out, 1),
                     f'grid {[row for row in grid if row]}, result {slots.get("0")}')

        # Saved, the server restarted, and the client joined again: the cubes come from the save and whole.
        client.stop(server)
        server.stop()
        checks.check('the first server stopped cleanly', server.process.returncode == 0, f'exit {server.process.returncode}')
        server = Game(manifest, 'server', evidence, 'server-2')
        server.wait_for('Done (', WAITS['start'])
        client, measures['secondLogin'] = join(server, manifest, evidence, 'client-2')
        time.sleep(10)
        run = Proof(server, client, checks, first=101)
        for which, cube in (('A', cube_a), ('B', cube_b)):
            cubes_alike(run, checks, f'after the restart, cube {which}', cube, digests[which])
        run.same('after the restart, the pushed block', f'state {x + 6} {y + 4} {z + 4}', 'state', 'is', probe + '#9')
        run.same('after the restart, the landed block', f'state {x + 12} {y + 7} {z + 12}', 'state', 'is', falling)
        held, held_client = run.report('enderman', 'enderman', 'held')
        checks.check('after the restart, the enderman still holds the high-id block',
                     set(held) == {probe + '#5', 'done'} and set(held_client) == {probe + '#5', 'done'},
                     f'server {sorted(held)}, client {sorted(held_client)}')
        slots, slots_client = run.report('inventory', 'inventory', 'slot')
        # Slot 36 gave one of its five to the crafting grid; whether the grid gave it back at the logout is the game's.
        checks.check('after the restart, the player still has the high-id stacks',
                     any(stack_is(slots.get('36'), item, count) and stack_is(slots_client.get('36'), item, count) for count in (4, 5))
                     and stack_is(slots.get('38'), item, 7) and stack_is(slots_client.get('38'), item, 7),
                     f'server 36 {slots.get("36")}, 38 {slots.get("38")}; client 36 {slots_client.get("36")}, 38 {slots_client.get("38")}')

        # A cube of numbers set back to air counts itself empty.
        cleared = run.server_row('clear {} {} {}'.format(*cube_a), 'cleared', 180)
        time.sleep(2)
        after, after_client = run.both('cube {} {} {}'.format(*cube_a), 'cube')
        checks.check('cube A set back to air is empty on both sides',
                     cleared['set'] == '316' and cleared['empty'] == 'true' and after['notAir'] == '0'
                     and after_client['notAir'] == '0' and after_client['digest'] == after['digest'],
                     f'{cleared["set"]} blocks set to air; server empty {cleared["empty"]}, {after["notAir"]} blocks; '
                     f'client {after_client["notAir"]} blocks')
        for game in (server, client):
            failed = game.lines('side=' + game.side + ' failed ') + game.lines('transaction tap=failed')
            checks.check(f'{game.name}: nothing the proof asked for failed', not failed, failed[:3] or 'none')
    except Exception as failure:  # noqa: BLE001 - a step that fails is the check's answer
        checks.check('the proof ran to its end', False, repr(failure))
    finally:
        if client is not None:
            client.stop(server)
        if server is not None:
            server.stop()
    return checks.finish({'measures': measures})


def world_files(manifest, level='world'):
    """Every file under the server's world folder, by its path in it."""
    world = Path(manifest['server']) / level
    return sorted(str(path.relative_to(world)) for path in world.rglob('*') if path.is_file()) if world.is_dir() else []


def refused_start(manifest, evidence, checks, said, wanted, name='server'):
    """Starts a server that should refuse to start; the refusal's line, and the server, which has stopped or is left
    to the stage to stop. `wanted` says whether the line is the one expected."""
    server = Game(manifest, 'server', evidence, name)
    line = ''
    try:
        line = server.wait_for('Cubature cannot start', WAITS['start'])
        checks.check(said, wanted(line), line.strip())
    except Exception as failure:  # noqa: BLE001
        checks.check(said, False, repr(failure))
    try:
        server.process.wait(timeout=180)
    except subprocess.TimeoutExpired:
        pass
    checks.check(f'the server stops by itself, and its process exits with code {EXIT_REFUSED}',
                 server.process.poll() == EXIT_REFUSED, f'exit code {server.process.poll()}, read from the process')
    done = server.lines('Done (')
    checks.check('the server never opens to players', not done, done[:1] or 'no Done line')
    return line, server


def refusal(manifest, evidence, stage='refusal'):
    """With a block id above 4,095 registered, a server whose world is not cubic does not start: the pass over the
    registered dimensions names every one of them, before anything is written."""
    checks = Checks(stage, evidence)
    manifest['labProperties'] = dict(FILLERS)
    # The lab's worlds are of the game's default type; they are cubic only because this setting makes new worlds so.
    configure(manifest, cubature={'S:forceLoadCubicChunks': 'NONE'})
    server = None
    try:
        _, server = refused_start(
            manifest, evidence, checks, 'the server refuses to start and names the three dimensions, none of them cubic',
            lambda line: all(f'dimension {dimension} (the world is not a cubic world: ' in line for dimension in (-1, 0, 1))
            and 'Nothing was written.' in line)
        kept = world_files(manifest)
        checks.check('nothing was written: the world folder holds only its lock', kept == ['session.lock'], kept or 'nothing')
    finally:
        if server is not None:
            server.stop()
    return checks.finish()


LATE, LATE_OTHER, QUIET = 77, 78, 79
# What the start's refusal says of a dimension the configuration excludes.
EXCLUDED_WHY = "Cubature's configuration excludes it: take it out of excludedDimensions"


def refusal_excluded(manifest, evidence):
    """The start's pass over every registered dimension: two are excluded and registered, the Nether and one a mod
    registered as the game loaded, which would open only after the overworld. A third is excluded and not
    registered. The start is refused at the first world, with both named, before the overworld is made."""
    checks = Checks('refusal-excluded', evidence)
    manifest['labProperties'] = dict(FILLERS, **{'cubiclab.ids.startDimension': str(LATE)})
    exclude(manifest, [-1, LATE, LATE_OTHER])
    server = None
    try:
        line, server = refused_start(
            manifest, evidence, checks,
            f'the server refuses to start and names dimensions -1 and {LATE}, which the configuration excludes',
            lambda line: f'dimension -1 ({EXCLUDED_WHY}), dimension {LATE} ({EXCLUDED_WHY}).' in line
            and 'Nothing was written.' in line)
        registered = server.lines(MARK + ' side=server dimension tag=start')
        checks.check(f'dimension {LATE} was registered as the game loaded, before the server started',
                     any(f'id={LATE} registered=true' in row for row in registered), registered[:1] or 'no line')
        checks.check(f'dimension {LATE_OTHER}, excluded and not registered, is not named, nor are the overworld and the End',
                     not any(f'dimension {dimension} (' in line for dimension in (LATE_OTHER, 0, 1)), 'named: '
                     + ', '.join(re.findall(r'dimension (-?\d+) \(', line)))
        passed, opened = server.lines('Refusing to start:'), server.lines('Refusing to open dimension')
        checks.check('the refusal is the pass at the first world: no dimension is refused as it opens',
                     len(passed) == 1 and not opened, [row[:100] for row in passed + opened])
        kept = world_files(manifest)
        checks.check('nothing was written: the world folder holds only its lock', kept == ['session.lock'], kept or 'nothing')
    finally:
        if server is not None:
            server.stop()
    return checks.finish()


def start_low(manifest, evidence):
    """The control: the same registered and excluded dimension with no block id above 4,095. The server starts."""
    checks = Checks('start-low', evidence)
    manifest['labProperties'] = {'cubiclab.ids.blocks': '8', 'cubiclab.ids.items': '8',
                                 'cubiclab.ids.startDimension': str(LATE)}
    exclude(manifest, [-1, LATE, LATE_OTHER])
    server = None
    try:
        server = Game(manifest, 'server', evidence, 'server')
        try:
            done = server.wait_for('Done (', WAITS['start'])
            checks.check('with no block id above 4,095 the server starts, excluded dimensions and all', True, done.strip())
        except Exception as failure:  # noqa: BLE001
            checks.check('with no block id above 4,095 the server starts, excluded dimensions and all', False, repr(failure))
        blocks = server.lines(MARK + ' side=server blocks')
        checks.check('no block id passes 4,095', bool(blocks) and int(fields(blocks[-1])['fallingId']) <= LOADER_MAX_BLOCK
                     and int(fields(blocks[-1])['probeId']) <= LOADER_MAX_BLOCK, blocks[-1:] or 'no line')
        registered = server.lines(MARK + ' side=server dimension tag=start')
        checks.check(f'dimension {LATE} was registered as the game loaded',
                     any(f'id={LATE} registered=true' in row for row in registered), registered[:1] or 'no line')
        refused = server.lines('cannot start') + server.lines('Refusing to open')
        checks.check('nothing is refused', not refused, refused[:2] or 'none')
    finally:
        if server is not None:
            server.stop()
    checks.check('the server stopped cleanly', server is not None and server.process.poll() == 0,
                 f'exit {server.process.poll() if server else None}')
    return checks.finish()


def refusal_late(manifest, evidence):
    """The second line, in a start: a dimension registered after the pass, while the overworld opens, is opened by
    the game later in the same start. It is excluded, so it refuses the start as it opens; the overworld, which is
    cubic and opened before it, is saved whole."""
    checks = Checks('refusal-late', evidence)
    manifest['labProperties'] = dict(FILLERS, **{'cubiclab.ids.lateDimension': str(LATE_OTHER)})
    exclude(manifest, [LATE_OTHER])
    server = None
    try:
        _, server = refused_start(
            manifest, evidence, checks, f'the server refuses to start as dimension {LATE_OTHER} opens, and names it',
            lambda line: f'Refusing to open dimension {LATE_OTHER}: Cubature cannot start without dimension {LATE_OTHER} '
                         'being cubic' in line and f'Nothing of dimension {LATE_OTHER} was written.' in line)
        registered = server.lines(MARK + ' side=server dimension tag=late')
        checks.check(f'dimension {LATE_OTHER} was registered while the overworld opened, after the pass',
                     any(f'id={LATE_OTHER} registered=true' in row for row in registered), registered[:1] or 'no line')
        passed = server.lines('Refusing to start:')
        checks.check('the pass at the first world refused nothing: the dimension was not registered yet', not passed,
                     passed[:1] or 'none')
        kept = world_files(manifest)
        folder = f'DIM{LATE_OTHER}'
        written = [name for name in kept if name.split('/')[0] == folder]
        checks.check(f'nothing of the refused dimension was written ({folder})', not written, written[:5] or 'none')
        checks.check('the overworld, which is cubic, was saved whole: its level.dat is there with its terrain',
                     'level.dat' in kept and any(name.startswith('cubes/') for name in kept),
                     [name for name in kept if '/' not in name or name.startswith(('region', 'cubes'))][:8])
        checks.check('what the refused start left in the world folder', True, kept or 'nothing')
    finally:
        if server is not None:
            server.stop()
    return checks.finish()


def digests(manifest, level='world'):
    """The SHA-256 of every file under the server's world folder but its lock, which the game writes as it takes the
    folder, before any world opens."""
    world = Path(manifest['server']) / level
    return {name: hashlib.sha256((world / name).read_bytes()).hexdigest() for name in world_files(manifest, level)
            if name != 'session.lock'}


def refusal_saved(manifest, evidence):
    """A dimension saved as not cubic stays so. First start: no block id above 4,095 and the Nether excluded, so it
    is saved as the game's own. Second start: block ids above 4,095 and the exclusion removed. The pass reads the
    Nether's saved state from its folder, without opening it, and refuses the start with the world as it was."""
    checks = Checks('refusal-saved', evidence)
    manifest['labProperties'] = {'cubiclab.ids.blocks': '8', 'cubiclab.ids.items': '8'}
    exclude(manifest, [-1])
    server = None
    try:
        server = Game(manifest, 'server', evidence, 'server-1')
        server.wait_for('Done (', WAITS['start'])
        time.sleep(5)
        server.stop()
        checks.check('first start, no block id above 4,095 and the Nether excluded: the server starts and stops cleanly',
                     server.process.poll() == 0, f'exit {server.process.poll()}')
        before = digests(manifest)
        saved = [name for name in before if name.startswith('DIM-1/')]
        checks.check("the Nether's saved state is in its own folder", 'DIM-1/data/cubicChunksData.dat' in before, saved[:6])
        manifest['labProperties'] = dict(FILLERS)
        exclude(manifest, [])
        _, server = refused_start(
            manifest, evidence, checks, 'second start, block ids above 4,095 and no exclusion: the server refuses to start '
            'and names the Nether as saved not cubic',
            lambda line: 'would not be cubic: dimension -1 (it was saved as a world that is not cubic, and stays so '
                         'until its folder is removed and it is made anew).' in line,
            name='server-2')
        passed, opened = server.lines('Refusing to start:'), server.lines('Refusing to open dimension')
        checks.check('the refusal is the pass at the first world: the Nether is not opened to learn it',
                     len(passed) == 1 and not opened, [row[:100] for row in passed + opened])
        after = digests(manifest)
        changed = sorted(name for name in set(before) | set(after) if before.get(name) != after.get(name))
        checks.check('the refused start changed no file of the world', not changed, changed[:8] or f'{len(after)} files, none changed')
    except Exception as failure:  # noqa: BLE001 - a step that fails is the check's answer
        checks.check('the stage ran to its end', False, repr(failure))
    finally:
        if server is not None:
            server.stop()
    return checks.finish()


def refusal_world(manifest, evidence):
    """A world that is not cubic, already saved. First start: no block id above 4,095 and a world that is not cubic,
    so every dimension is saved as the game's own. Second start: block ids above 4,095. Each dimension is named for
    the world and not for its saved state: with its folder removed it would be made not cubic again."""
    checks = Checks('refusal-world', evidence)
    manifest['labProperties'] = {'cubiclab.ids.blocks': '8', 'cubiclab.ids.items': '8'}
    configure(manifest, cubature={'S:forceLoadCubicChunks': 'NONE'})
    server = None
    try:
        server = Game(manifest, 'server', evidence, 'server-1')
        server.wait_for('Done (', WAITS['start'])
        time.sleep(5)
        server.stop()
        checks.check('first start, no block id above 4,095 and a world that is not cubic: the server starts and stops '
                     'cleanly', server.process.poll() == 0, f'exit {server.process.poll()}')
        before = digests(manifest)
        states = [name for name in ('data/cubicChunksData.dat', 'DIM-1/data/cubicChunksData.dat',
                                    'DIM1/data/cubicChunksData.dat') if name in before]
        checks.check('each of the three dimensions has a saved state', len(states) == 3, states)
        manifest['labProperties'] = dict(FILLERS)
        _, server = refused_start(
            manifest, evidence, checks, 'second start, block ids above 4,095: the server refuses to start and names the '
            'three dimensions for the world, none for its saved state',
            lambda line: all(f'dimension {dimension} (the world is not a cubic world: ' in line for dimension in (-1, 0, 1))
            and 'it was saved as' not in line and 'Nothing was written.' in line,
            name='server-2')
        passed, opened = server.lines('Refusing to start:'), server.lines('Refusing to open dimension')
        checks.check('the refusal is the pass at the first world', len(passed) == 1 and not opened,
                     [row[:100] for row in passed + opened])
        after = digests(manifest)
        changed = sorted(name for name in set(before) | set(after) if before.get(name) != after.get(name))
        checks.check('the refused start changed no file of the world', not changed, changed[:8] or f'{len(after)} files, none changed')
    except Exception as failure:  # noqa: BLE001 - a step that fails is the check's answer
        checks.check('the stage ran to its end', False, repr(failure))
    finally:
        if server is not None:
            server.stop()
    return checks.finish()


def started_worlds(server):
    """What each world the server held was when it had started, before its first tick: the lab's own lines."""
    return {row['id']: row['cubic'] for row in (fields(line) for line in server.lines(MARK + ' side=server world tag=started'))}


def refusal_started(manifest, evidence):
    """The pass again, once the server has started. A dimension the configuration excludes is registered at the
    server's starting event, after the worlds are loaded, so neither the pass at the first world nor any opening
    sees it. The server stops before its first tick, and its worlds, which are cubic, are saved whole: the same
    world starts again once the dimension is no longer registered."""
    checks = Checks('refusal-started', evidence)
    manifest['labProperties'] = dict(FILLERS, **{'cubiclab.ids.startingDimension': str(LATE_OTHER)})
    exclude(manifest, [LATE_OTHER])
    server = None
    try:
        server = Game(manifest, 'server', evidence, 'server-1')
        said = f'the server stops once it has started and names dimension {LATE_OTHER}, which the configuration excludes'
        try:
            line = server.wait_for('Cubature stops the server it has just started', WAITS['start'])
            checks.check(said, f'would not be cubic: dimension {LATE_OTHER} ({EXCLUDED_WHY}). Make them cubic' in line
                         and line.rstrip().endswith('The worlds that are open are saved as any stop saves them.'), line.strip())
        except Exception as failure:  # noqa: BLE001
            checks.check(said, False, repr(failure))
        try:
            server.process.wait(timeout=120)
        except subprocess.TimeoutExpired:
            pass
        checks.check(f'the server stops by itself, and its process exits with code {EXIT_REFUSED}',
                     server.process.poll() == EXIT_REFUSED, f'exit code {server.process.poll()}, read from the process')
        text = server.log.read_text(encoding='utf-8', errors='replace')
        at = [text.find(needle) for needle in ('Done (', MARK + ' side=server dimension tag=starting id=' + str(LATE_OTHER)
                                               + ' registered=true', 'Stopping the server: Cubature stops')]
        checks.check(f'in this order: the worlds are loaded (Done), dimension {LATE_OTHER} is registered at the starting '
                     'event, the server is stopped', -1 < at[0] < at[1] < at[2], f'log offsets {at}')
        earlier = server.lines('Refusing to start:') + server.lines('Refusing to open dimension')
        checks.check('neither the pass at the first world nor any opening refused anything', not earlier, earlier[:1] or 'none')
        worlds = started_worlds(server)
        checks.check(f'the three worlds the server held were cubic, and dimension {LATE_OTHER} was never opened',
                     worlds == {'0': 'true', '-1': 'true', '1': 'true'}, worlds)
        kept = world_files(manifest)
        states = [name for name in ('data/cubicChunksData.dat', 'DIM-1/data/cubicChunksData.dat',
                                    'DIM1/data/cubicChunksData.dat') if name in kept]
        terrain = [name for name in kept if name.startswith('cubes/')]
        checks.check('the stop saved the worlds: level.dat, each dimension\'s saved state and the overworld\'s terrain',
                     'level.dat' in kept and len(states) == 3 and bool(terrain),
                     f'level.dat {"level.dat" in kept}, saved states {states}, {len(terrain)} file(s) of terrain')
        folder = f'DIM{LATE_OTHER}'
        written = [name for name in kept if name.split('/')[0] == folder]
        checks.check(f'nothing of dimension {LATE_OTHER} was written ({folder})', not written, written[:5] or 'none')
        saving = [line.split(']: ', 1)[-1] for line in server.lines("[Server thread/INFO] [minecraft/MinecraftServer]: Saving chunks for level")]
        checks.check('the stop saved each of the three worlds, as any stop does', len(saving) == 3, saving)

        # The same world, started again without the dimension: it is whole.
        manifest['labProperties'] = dict(FILLERS)
        server = Game(manifest, 'server', evidence, 'server-2')
        server.wait_for('Done (', WAITS['start'])
        time.sleep(5)
        worlds = started_worlds(server)
        refused = server.lines('cannot start') + server.lines('Stopping the server:') + server.lines('Refusing to')
        checks.check('without the dimension, the same world starts: its three worlds are cubic and nothing is refused',
                     worlds == {'0': 'true', '-1': 'true', '1': 'true'} and not refused, {'worlds': worlds, 'refused': refused[:1] or 'none'})
        server.stop()
        checks.check('and stops cleanly', server.process.poll() == 0, f'exit {server.process.poll()}')
        again = world_files(manifest)
        lost = [name for name in kept if name not in again]
        errors = server.lines('/ERROR]') + server.lines('/FATAL]')
        checks.check('it is the world the stopped server saved: no file of it is gone, and it loaded without an error',
                     not lost and not errors, f'{len(kept)} file(s) before, {len(again)} after, lost {lost[:5] or "none"}, '
                     f'errors {errors[:2] or "none"}')
    except Exception as failure:  # noqa: BLE001 - a step that fails is the check's answer
        checks.check('the stage ran to its end', False, repr(failure))
    finally:
        if server is not None:
            server.stop()
    return checks.finish()


def refusal_quiet(manifest, evidence):
    """A world made while the server starts that never fires the capabilities event, where Cubature takes a world
    over and looks at it. It is checked as it loads instead: the start is refused, the world is not saved, and the
    overworld, which is cubic and was made before it, is."""
    checks = Checks('refusal-quiet', evidence)
    manifest['labProperties'] = dict(FILLERS, **{'cubiclab.ids.quietDimension': str(QUIET)})
    server = None
    try:
        _, server = refused_start(
            manifest, evidence, checks, f'the server refuses to start as dimension {QUIET} loads, and names it',
            lambda line: f'Refusing to open dimension {QUIET}: Cubature cannot start without dimension {QUIET} being cubic' in line
            and 'made without the event Cubature takes a world over at' in line
            and line.rstrip().endswith(f'Dimension {QUIET} is not saved by this stop.'))
        making = server.lines(MARK + ' side=server dimension tag=quiet')
        checks.check(f"dimension {QUIET}'s world was being made as the overworld loaded", any('making=true' in row for row in making),
                     [row.split(MARK, 1)[1].strip() for row in making])
        seen = server.lines(f'Refusing to open dimension {QUIET}:')
        passed = server.lines('Refusing to start:')
        checks.check('the refusal is the check at its load, the only one: the pass at the first world refused nothing',
                     len(seen) == 1 and not passed, f'{len(seen)} refusal(s) as it loaded, {len(passed)} by the pass')
        kept = world_files(manifest)
        folder = f'DIM{QUIET}'
        written = [name for name in kept if name.split('/')[0] == folder and not name.endswith('session.lock')]
        checks.check(f'nothing of the refused dimension was saved ({folder})', not written, written[:5] or 'none')
        checks.check('the overworld, which is cubic, was saved: its level.dat is there', 'level.dat' in kept,
                     [name for name in kept if '/' not in name][:8])
    finally:
        if server is not None:
            server.stop()
    return checks.finish()


def exclusion_cubic(manifest, evidence):
    """A dimension the configuration excludes that opens cubic all the same does not refuse the start. The Nether
    is excluded in each case and block ids pass 4,095; each case is a world of its own and is cubic by one clause
    of the rule only: forceLoadCubicChunks=ALWAYS; a save made cubic, with forceDimensionExcludes off; a cubic
    world type with a generator for it. The second and third each have a control that takes the clause away."""
    checks = Checks('exclusion-cubic', evidence)
    servers = []
    all_cubic = {'0': 'true', '-1': 'true', '1': 'true'}

    def starts(name, said):
        server = Game(manifest, 'server', evidence, name)
        servers.append(server)
        try:
            server.wait_for('Done (', WAITS['start'])
            time.sleep(5)
            worlds = started_worlds(server)
            refused = server.lines('cannot start') + server.lines('Stopping the server:') + server.lines('Refusing to')
            checks.check(said, worlds == all_cubic and not refused, {'worlds once started': worlds, 'refused': refused[:1] or 'nothing'})
        except Exception as failure:  # noqa: BLE001
            checks.check(said, False, repr(failure))
        server.stop()
        checks.check(f'{name}: the server stopped cleanly', server.process.poll() == 0, f'exit {server.process.poll()}')
        return server

    def refused(name, said, wanted):
        _, server = refused_start(manifest, evidence, checks, said, wanted, name=name)
        servers.append(server)
        server.stop()

    try:
        manifest['labProperties'] = dict(FILLERS)
        # 1. ALWAYS overrides the exclusion, in a new world.
        configure(manifest, properties={'level-name': 'always'}, cubature={'S:forceLoadCubicChunks': 'ALWAYS'})
        exclude(manifest, [-1])
        server = starts('always', 'forceLoadCubicChunks=ALWAYS, the Nether excluded, a new world: the server starts, the Nether cubic')
        checks.check('always: block ids pass 4,095', bool(server.lines(MARK + ' side=server blocks'))
                     and int(fields(server.lines(MARK + ' side=server blocks')[-1])['probeId']) > LOADER_MAX_BLOCK,
                     server.lines(MARK + ' side=server blocks')[-1:])

        # 2. A save made cubic stays cubic while exclusions are not forced on existing worlds.
        configure(manifest, properties={'level-name': 'saved'}, cubature={'S:forceLoadCubicChunks': 'NEW_WORLD'})
        exclude(manifest, [])
        starts('saved-1', 'a second world, nothing excluded: its Nether is made cubic and saved')
        state = Path(manifest['server']) / 'saved/DIM-1/data/cubicChunksData.dat'
        checks.check("saved-1: the Nether's saved state is in its folder", state.is_file(), str(state.relative_to(manifest['server'])))
        exclude(manifest, [-1])
        starts('saved-2', 'the Nether now excluded, forceDimensionExcludes off: the server starts, the Nether cubic as it was saved')
        configure(manifest, cubature={'B:forceDimensionExcludes': 'true'})
        refused('saved-3', 'the control, forceDimensionExcludes on: the same start is refused and names the Nether for its exclusion',
                lambda line: f'would not be cubic: dimension -1 ({EXCLUDED_WHY}). Make them cubic' in line)
        configure(manifest, cubature={'B:forceDimensionExcludes': 'false'})

        # 3. A cubic world type with a generator of its own for the dimension.
        manifest['labProperties'] = dict(FILLERS, **{'cubiclab.ids.worldType': 'true'})
        configure(manifest, properties={'level-name': 'generator', 'level-type': 'cubiclab_gen'})
        server = starts('generator', 'a cubic world type with a generator for it, the Nether excluded: the server starts, the Nether cubic')
        types = sorted({fields(line).get('type') for line in server.lines(MARK + ' side=server world tag=started')})
        checks.check("generator: the worlds are of the lab's cubic world type", types == ['cubiclab_gen'], types)
        manifest['labProperties'] = dict(FILLERS, **{'cubiclab.ids.worldType': 'true', 'cubiclab.ids.noGeneratorFor': '-1'})
        configure(manifest, properties={'level-name': 'no-generator'})
        refused('no-generator', 'the control, the same world type with no generator for the Nether: the pass leaves it to its '
                'opening, which refuses the start',
                lambda line: 'Refusing to open dimension -1: Cubature cannot start without dimension -1 being cubic' in line)
        passed = servers[-1].lines('Refusing to start:')
        kept = world_files(manifest, 'no-generator')
        checks.check('no-generator: the pass at the first world refused nothing, and the overworld, opened before the Nether, '
                     'was saved', not passed and 'level.dat' in kept and not any(name.startswith('DIM-1/') for name in kept),
                     {'pass': passed[:1] or 'none', 'files': len(kept), 'of the Nether': [n for n in kept if n.startswith('DIM-1/')][:3]})
    except Exception as failure:  # noqa: BLE001 - a step that fails is the check's answer
        checks.check('the stage ran to its end', False, repr(failure))
    finally:
        for server in servers:
            server.stop()
    return checks.finish()


def runtime(manifest, evidence):
    """What a running server does about a dimension that is not cubic, with block ids above 4,095. Operators are
    warned of one registered while it runs; one that opens is unloaded once nobody is in it, and travel into it is
    then refused without opening it again; a player who is in one all the same is moved to the overworld, after a
    move that asked no travel event, after a move that fired no event at all, after a respawn and at a login. The
    server goes on throughout."""
    checks = Checks('runtime', evidence)
    manifest['labProperties'] = dict(FILLERS)
    exclude(manifest, [LATE, LATE_OTHER, QUIET])
    server = client = None
    knows = [f'-Dcubiclab.ids.clientDimension={LATE}']  # the client knows the dimension, as with the mod that makes it
    moved, told_moved = f'Moved {PLAYER} out of dimension {LATE}, which is not cubic', 'so you were moved to the overworld'

    def moved_out(run, how, count, said):
        """The move out the server logs, by what brought the player there, and where the player is afterwards."""
        try:
            line = logged(server, moved, 30, count)[count - 1]
            time.sleep(2)
            where = run.server_row('where', 'where')
            checks.check(said, f'({how}), to the overworld' in line and where['dim'] == '0' and where['cubic'] == 'true',
                         {'log': line.split(']: ', 1)[-1], 'then': {key: where[key] for key in ('dim', 'pos', 'cubic')}})
        except Exception as failure:  # noqa: BLE001
            checks.check(said, False, repr(failure))

    try:
        server = Game(manifest, 'server', evidence, 'server')
        server.wait_for('Done (', WAITS['start'])
        client, _ = join(server, manifest, evidence, 'client-1', knows)
        send(server.process, f'op {PLAYER}')
        checks.check('the player is an operator', True, logged(server, f'Opped {PLAYER}')[0].split(']: ', 1)[-1])
        time.sleep(8)
        run = Proof(server, client, checks)
        where = run.server_row('where', 'where')
        checks.check("the overworld is cubic, and block ids pass the game's cap", where['cubic'] == 'true' and where['dim'] == '0'
                     and int(where['probe']) > LOADER_MAX_BLOCK, {key: where[key] for key in ('dim', 'pos', 'cubic', 'probe')})

        # A dimension registered while the server runs: the operators are warned.
        made = run.server_row(f'dimension {LATE_OTHER}', 'dimension')
        warned = logged(server, f'dimension {LATE_OTHER} was registered while the server runs and would not be cubic')
        checks.check(f'dimension {LATE_OTHER} is registered while the server runs: the log is warned, with what would make it cubic',
                     made['registeredNow'] == 'true' and made['open'] == 'false' and len(warned) == 1
                     and f'would not be cubic ({EXCLUDED_WHY})' in warned[0] and '/WARN]' in warned[0], warned[0])
        told = logged(client, f'Cubature: dimension {LATE_OTHER} was registered while the server runs')
        checks.check('the operator is told the same on the client', '[CHAT]' in told[0], told[0])

        # It opens with nobody travelling, and a chunk of it is loaded, so the game would keep it open: it is unloaded
        # once it is empty.
        opened = run.server_row(f'open {LATE_OTHER} chunk', 'opened')
        error = logged(server, f'Dimension {LATE_OTHER} opened while the server runs and is not cubic')
        told = logged(client, f'Cubature: Dimension {LATE_OTHER} opened while the server runs')
        checks.check(f"dimension {LATE_OTHER}, opened with nobody travelling, opens as the game's own and holds a chunk: the log "
                     'has the error and the operator is told', opened['open'] == 'true' and opened['cubic'] == 'false'
                     and int(opened['chunks']) > 0 and '/ERROR]' in error[0] and '[CHAT]' in told[0],
                     {'opened': opened, 'client': told[0][-160:]})
        asked = logged(server, f'Dimension {LATE_OTHER} is not cubic and nobody is in it: asked the game to unload it')
        state = {}
        for _ in range(20):
            state = run.server_row(f'loaded {LATE_OTHER}', 'loaded')
            if state['open'] == 'false':
                break
            time.sleep(1)
        unloading = server.lines(f'Unloading dimension {LATE_OTHER}')
        checks.check(f'dimension {LATE_OTHER} is unloaded once it is empty, and stays registered',
                     state.get('open') == 'false' and state.get('registered') == 'true',
                     {'asked': asked[0].split(']: ', 1)[-1], 'the game': [line.split(']: ', 1)[-1] for line in unloading[:1]], 'then': state})
        went = run.server_row(f'travel {LATE_OTHER}', 'travel')
        again = server.lines(f'Dimension {LATE_OTHER} opened while the server runs and is not cubic')
        checks.check(f'travel into dimension {LATE_OTHER} is refused without opening it again',
                     went['now'] == '0' and went['targetOpen'] == 'false' and len(again) == 1, went)
        told = logged(client, 'travel there is refused')
        checks.check('the player is told why, on the client', f'dimension {LATE_OTHER} is not a cubic world' in told[0], told[0])

        # A world a mod makes without the capabilities event, where Cubature takes a world over: its load is checked.
        quiet = run.server_row(f'quiet {QUIET}', 'quiet')
        error = logged(server, f'Dimension {QUIET} opened while the server runs and is not cubic')
        checks.check(f'dimension {QUIET}, whose world fires no capabilities event, is checked as it loads: the log has the error',
                     quiet['open'] == 'true' and quiet['cubic'] == 'false' and quiet['capabilityEvents'] == '0'
                     and len(error) == 1 and '/ERROR]' in error[0], {'lab': quiet, 'log': error[0].split(']: ', 1)[-1][:120]})
        # It holds no chunk, so the game unloads it by itself; travel into it is refused all the same.
        time.sleep(3)
        went = run.server_row(f'travel {QUIET}', 'travel')
        checks.check(f'and travel into dimension {QUIET} is refused', went['now'] == '0' and went['targetCubic'] == 'false', went)

        # The player list's own move, as a mod's teleport uses it: no travel event to refuse.
        run.server_row(f'dimension {LATE}', 'dimension')
        went = run.server_row(f'transfer {LATE}', 'transfer')
        event = logged(server, f'player-event kind=changed name={PLAYER} dim={LATE} ')
        checks.check(f"a mod's own move puts the player in dimension {LATE}, which is not cubic: no travel event is asked",
                     went['from'] == '0' and went['now'] == str(LATE) and went['cubic'] == 'false'
                     and fields(event[0])['cubic'] == 'false' and not server.lines(f'travel into dimension {LATE}:'),
                     {'lab': went, 'event': event[0].split(MARK, 1)[1].strip()})
        moved_out(run, 'after a change of dimension', 1, 'the player is moved to the overworld after the change of dimension')
        told = logged(client, told_moved)
        checks.check('and is told why, on the client', f'dimension {LATE} is not a cubic world' in told[0], told[0])

        # A move by hand that fires no event: the player is found there.
        time.sleep(3)
        went = run.server_row(f'transfer {LATE} quiet', 'transfer')
        events = server.lines(f'player-event kind=changed name={PLAYER} dim={LATE} ')
        checks.check(f'a move by hand puts the player in dimension {LATE} with no changed-dimension event',
                     went['now'] == str(LATE) and went['cubic'] == 'false' and went['quiet'] == 'true' and len(events) == 1, went)
        moved_out(run, 'found there', 2, 'the player is found there and moved to the overworld')

        # A death there, and the respawn the client asks for.
        time.sleep(3)
        died = run.server_row(f'die {LATE}', 'die')
        checks.check(f'the player is moved into dimension {LATE} and dies there in the same tick',
                     died['now'] == str(LATE) and died['alive'] == 'false' and died['cubic'] == 'false', died)
        time.sleep(3)
        still = len(server.lines(moved))
        asked = run.client_does('respawn', 'respawn')
        event = logged(server, f'player-event kind=respawn name={PLAYER} dim={LATE} ')
        checks.check(f'dead, the player is left there; the client respawns, and the game respawns them in dimension {LATE}',
                     still == 2 and asked['wasAlive'] == 'false' and fields(event[0])['cubic'] == 'false'
                     and fields(event[0])['alive'] == 'true', {'moves so far': still, 'client': asked, 'event': event[0].split(MARK, 1)[1].strip()})
        moved_out(run, 'after a respawn', 3, 'the player is moved to the overworld after the respawn')

        # A save that says the player is there: the next login is in it.
        time.sleep(3)
        run.server_row(f'strand {LATE}', 'strand')
        client.stop(server)
        stranded = logged(server, f'stranded name={PLAYER} was=0 saved={LATE}')
        client, _ = join(server, manifest, evidence, 'client-2', knows)
        event = logged(server, f'player-event kind=login name={PLAYER} dim={LATE} ')
        checks.check(f'saved as being in dimension {LATE}, the player logs in there',
                     fields(event[0])['cubic'] == 'false' and fields(event[0])['worldDim'] == str(LATE),
                     {'saved': stranded[0].split(MARK, 1)[1].strip(), 'event': event[0].split(MARK, 1)[1].strip()})
        run = Proof(server, client, checks, first=101)
        moved_out(run, 'at login', 4, 'the player is moved to the overworld at login')
        told = logged(client, told_moved)
        checks.check('and is told why, on the second client', f'dimension {LATE} is not a cubic world' in told[0], told[0])

        stopped = server.lines('cannot start') + server.lines('Stopping the server:')
        checks.check('the server went on throughout: nothing stopped it', not stopped and server.process.poll() is None,
                     stopped[:1] or 'running')
        for game in (server, client):
            failed = game.lines(MARK + ' side=' + game.side + ' failed')
            checks.check(f'{game.name}: nothing the stage asked for failed', not failed, failed[:3] or 'none')
        client.stop(server)
        server.stop()
        checks.check('the server stopped cleanly', server.process.returncode == 0, f'exit {server.process.returncode}')
    except Exception as failure:  # noqa: BLE001 - a step that fails is the check's answer
        checks.check('the stage ran to its end', False, repr(failure))
    finally:
        if client is not None:
            client.stop(server)
        if server is not None:
            server.stop()
    return checks.finish()


def settings_on_disk(manifest):
    """The three settings that decide which dimensions are cubic, as Cubature's configuration file holds them."""
    text = (Path(manifest['server']) / 'config/cubicchunks.cfg').read_text(encoding='utf-8')
    mode = re.search(r'^\s*S:forceLoadCubicChunks=(.*)$', text, flags=re.M)
    forced = re.search(r'^\s*B:forceDimensionExcludes=(.*)$', text, flags=re.M)
    listed = re.search(r'^\s*S:excludedDimensions <\n((?:.*\n)*?)\s*>\n', text, flags=re.M)
    return {'forceLoadCubicChunks': mode.group(1).strip() if mode else None,
            'forceDimensionExcludes': forced.group(1).strip() if forced else None,
            'excludedDimensions': '|'.join(line.strip() for line in listed.group(1).splitlines() if line.strip()) or 'none'
            if listed else None}


def option_on_disk(manifest, key):
    """One option of Cubature's configuration file, by its key with its type letter."""
    text = (Path(manifest['server']) / 'config/cubicchunks.cfg').read_text(encoding='utf-8')
    found = re.search(r'^\s*' + re.escape(key) + r'=(.*)$', text, flags=re.M)
    return found.group(1).strip() if found else None


def config_fixed(manifest, evidence):
    """The three settings that decide which dimensions are cubic are fixed from a server's start to its stop. On a
    dedicated server with block ids above 4,095 and one dimension excluded: the set command refuses each of the
    three and still sets another option; fields written as another mod could write them do not decide, and a reload
    puts them back and says so, while another option written the same way is kept; a reload reads nothing from a
    file edited under the running server, and writes it over. The next start holds what the file says then."""
    checks = Checks('config-fixed', evidence)
    manifest['labProperties'] = dict(FILLERS)
    exclude(manifest, [LATE_OTHER])
    three = ('forceLoadCubicChunks', 'forceDimensionExcludes', 'excludedDimensions')
    server = None

    def said(needle, count=1):
        return [line.split(']: ', 1)[-1] for line in logged(server, needle, 30, count)]

    try:
        server = Game(manifest, 'server', evidence, 'server-1')
        server.wait_for('Done (', WAITS['start'])
        time.sleep(3)
        run = Proof(server, None, checks)
        start = run.server_row(f'settings {LATE_OTHER}', 'settings')
        disk = settings_on_disk(manifest)
        held = {key: start[key] for key in three}
        checks.check(f'the server started with dimension {LATE_OTHER} excluded, and the file says the same',
                     start['excluded'] == 'true' and start['excludedDimensions'] == str(LATE_OTHER)
                     and disk == held, {'fields': held, 'file': disk})

        # The set command, from the console of a dedicated server.
        for option, value in (('excludedDimensions', '5'), ('forceDimensionExcludes', 'true' if held['forceDimensionExcludes'] == 'false' else 'false'),
                              ('forceLoadCubicChunks', 'NONE')):
            send(server.process, f'cubicchunks config set {option} {value}')
            answer = said(f'Config option {option} is fixed while the server runs')
            checks.check(f'config set {option} {value} is refused, and says why and what the value stays',
                         'the next start reads it' in answer[0] and not server.lines(f'Config option {option} has been set'),
                         answer[0])
        after = run.server_row(f'settings {LATE_OTHER}', 'settings')
        checks.check('after the three refusals the fields, the exclusion and the file are as the server started with them',
                     {key: after[key] for key in three} == held and after['excluded'] == 'true'
                     and settings_on_disk(manifest) == disk, {'fields': {key: after[key] for key in three}, 'file': settings_on_disk(manifest)})
        send(server.process, 'cubicchunks config set autosaveSnapshotsPerTick 48')
        answer = said('Config option autosaveSnapshotsPerTick has been set to')
        after = run.server_row(f'settings {LATE_OTHER}', 'settings')
        checks.check('the control: the same command still sets an option that is not one of the three',
                     start['autosaveSnapshotsPerTick'] != '48' and after['autosaveSnapshotsPerTick'] == '48',
                     {'answer': answer[0], 'was': start['autosaveSnapshotsPerTick'], 'is': after['autosaveSnapshotsPerTick']})

        # The fields written as another mod could write them, with no sync.
        run.server_row('poke', 'poke')
        poked = run.server_row(f'settings {LATE_OTHER}', 'settings')
        checks.check(f'fields written behind the configuration do not decide: dimension {LATE_OTHER} is still excluded',
                     all(poked[key] != held[key] for key in three) and poked['excluded'] == 'true',
                     {'fields now': {key: poked[key] for key in three}, 'excluded': poked['excluded']})
        made = run.server_row(f'dimension {LATE_OTHER}', 'dimension')
        warned = logged(server, f'dimension {LATE_OTHER} was registered while the server runs and would not be cubic')
        checks.check(f'and dimension {LATE_OTHER}, registered now, is warned of as excluded, as the server started',
                     made['registeredNow'] == 'true' and f'would not be cubic ({EXCLUDED_WHY})' in warned[0],
                     warned[0].split(']: ', 1)[-1][:200])

        # A reload puts them back and says so; another option written the same way is kept.
        send(server.process, 'cubicchunks config reload')
        answer = said('These are fixed while the server runs and keep the values it started with')
        put_back = said('are fixed while the server runs and stay as it started with them')
        back = run.server_row(f'settings {LATE_OTHER}', 'settings')
        checks.check('config reload leaves the three at their start values and says so',
                     {key: back[key] for key in three} == held and back['excluded'] == 'true'
                     and all(f'{key}=' in answer[0] for key in three),
                     {'fields': {key: back[key] for key in three}, 'answer': answer[0], 'log': put_back[0][:120]})
        checks.check('the control: an option that is not one of the three, written the same way, is kept by the reload',
                     poked['changeSettlingTicks'] == '321' and back['changeSettlingTicks'] == '321'
                     and start['changeSettlingTicks'] != '321',
                     {'at start': start['changeSettlingTicks'], 'written': poked['changeSettlingTicks'], 'after the reload': back['changeSettlingTicks']})

        # The file edited under the running server, then a reload. A reload reads no option from the file, fixed or
        # not: this row shows what a reload does with an edited file, and the rows above show the three held.
        exclude(manifest, [])
        configure(manifest, cubature={'B:forceDimensionExcludes': 'true' if held['forceDimensionExcludes'] == 'false' else 'false',
                                      'I:changeSettlingTicks': '77'})
        edited = dict(settings_on_disk(manifest), changeSettlingTicks=option_on_disk(manifest, 'I:changeSettlingTicks'))
        send(server.process, 'cubicchunks config reload')
        said('These are fixed while the server runs and keep the values it started with', 2)
        back = run.server_row(f'settings {LATE_OTHER}', 'settings')
        written = dict(settings_on_disk(manifest), changeSettlingTicks=option_on_disk(manifest, 'I:changeSettlingTicks'))
        checks.check('a reload reads nothing from a file edited under the running server: the three stay at their start values, '
                     'another option edited in the file stays as the server holds it, and the reload writes the file over',
                     {key: edited[key] for key in three} != disk and edited['changeSettlingTicks'] == '77'
                     and {key: back[key] for key in three} == held and back['excluded'] == 'true'
                     and back['changeSettlingTicks'] == '321'
                     and written == dict(held, changeSettlingTicks='321'),
                     {'file as edited': edited, 'fields after the reload': dict({key: back[key] for key in three},
                                                                                changeSettlingTicks=back['changeSettlingTicks']),
                      'file after the reload': written})
        refused = server.lines('cannot start') + server.lines('Stopping the server:')
        checks.check('the server went on throughout', not refused and server.process.poll() is None, refused[:1] or 'running')
        server.stop()
        checks.check('the server stopped cleanly', server.process.returncode == 0, f'exit {server.process.returncode}')

        # The next start holds what the file says then.
        exclude(manifest, [])
        configure(manifest, cubature={'B:forceDimensionExcludes': 'true' if held['forceDimensionExcludes'] == 'false' else 'false'})
        wanted = settings_on_disk(manifest)
        server = Game(manifest, 'server', evidence, 'server-2')
        server.wait_for('Done (', WAITS['start'])
        time.sleep(3)
        fresh = Proof(server, None, checks).server_row(f'settings {LATE_OTHER}', 'settings')
        checks.check(f'the next start reads the file afresh: nothing is excluded, dimension {LATE_OTHER} neither',
                     {key: fresh[key] for key in three} == wanted and wanted != disk and fresh['excluded'] == 'false',
                     {'file': wanted, 'fields': {key: fresh[key] for key in three}, 'excluded': fresh['excluded']})
        server.stop()
        checks.check('the second server stopped cleanly', server.process.returncode == 0, f'exit {server.process.returncode}')
    except Exception as failure:  # noqa: BLE001 - a step that fails is the check's answer
        checks.check('the stage ran to its end', False, repr(failure))
    finally:
        if server is not None:
            server.stop()
    return checks.finish()


def age(state, to=1):
    """Rewrites a dimension's saved Cubature data as another Cubature format: its cubatureFormat goes from 2 to an
    earlier 1, or to a newer 3, and nothing else changes. The file is gzipped NBT, and the tag is an int by that
    name."""
    current, other = (b'\x03\x00\x0ecubatureFormat' + number.to_bytes(4, 'big') for number in (2, to))
    data = gzip.decompress(state.read_bytes())
    if data.count(current) != 1:
        raise RuntimeError(f'{state} holds {data.count(current)} cubatureFormat tags of 2')
    state.write_bytes(gzip.compress(data.replace(current, other)))


def folder_digests(folder):
    """The SHA-256 of every file under a folder, by its path in it."""
    return {str(path.relative_to(folder)): hashlib.sha256(path.read_bytes()).hexdigest()
            for path in sorted(folder.rglob('*')) if path.is_file()}


FORMAT_WHY = 'This cubic world was saved by CubicChunks or an earlier Cubature (Cubature format 1).'
NEWER_WHY = 'This cubic world was saved by a newer Cubature (Cubature format 3); this build reads Cubature format 2.'
PLAYED_WHY = 'This world was played without Cubature.'
# How the refusal of a start for its dimensions' saves ends, for one dimension and for several.
NOTHING_WRITTEN = 'The start is refused before anything is written, to {} or to any other.'


def refused_for_saves(manifest, evidence, checks, name, said, wanted):
    """Starts a server that should refuse to start for the saves of its dimensions: the refusal's line is the pass
    at the first world, its process exits with the code of a stop Cubature asked for, and it never opens to players.
    Returns the server, which has stopped."""
    server = Game(manifest, 'server', evidence, name)
    try:
        line = server.wait_for('Refusing to ', WAITS['start'])
        checks.check(said, wanted(line), line.strip().split(']: ', 1)[-1])
    except Exception as failure:  # noqa: BLE001
        checks.check(said, False, repr(failure))
    try:
        server.process.wait(timeout=120)
    except subprocess.TimeoutExpired:
        pass
    done = server.lines('Done (')
    checks.check(f'{name}: the server stops by itself with exit code {EXIT_REFUSED}, and never opens to players',
                 server.process.poll() == EXIT_REFUSED and not done,
                 f'exit code {server.process.poll()}, read from the process; {len(done)} Done line(s)')
    return server


def refusal_format(manifest, evidence):
    """The refusal of a world saved in a format this build does not open, with no block id above 4,095. A first
    server makes a cubic Nether, End and dimension of a mod, and one more dimension as the game's own; their folders
    are then given the three reasons: an earlier Cubature format, a newer one, and the game's own terrain with no
    saved state of Cubature's.

    In a start the saves of every registered dimension are looked at as the first world opens, before anything is
    written. A new world whose Nether folder is the earlier one is refused there, and its folder holds no file it
    did not hold. The made world with all three reasons in its dimensions is refused there, each named with its own
    reason, and no file of it changes; with its dimensions put back it starts whole. A dimension registered after
    that look is still refused as it opens, and the overworld before it is saved whole. Each refused start exits
    with the code of a stop Cubature asked for.

    Under a running server, for the mod's dimension and for the one played without Cubature: the server goes on,
    travel into either is refused, each is unloaded once empty, a player moved into either is moved out, and when
    the server has stopped with one of them still open, every file of both folders is as it was: the game has added
    only empty region files, of a header and no chunk, where chunks were asked for."""
    checks = Checks('refusal-format', evidence)
    low = {'cubiclab.ids.blocks': '8', 'cubiclab.ids.items': '8'}
    manifest['labProperties'] = dict(low)
    root = Path(manifest['server'])
    server = client = None
    knows = [f'-Dcubiclab.ids.clientDimension={LATE},{LATE_OTHER}']
    try:
        # A world of this build: its Nether and End, opened by the start, and dimension 77, opened by hand with a
        # chunk. Dimension 78 is excluded, so the game's own world makes its terrain.
        exclude(manifest, [LATE_OTHER])
        server = Game(manifest, 'server', evidence, 'server-1')
        server.wait_for('Done (', WAITS['start'])
        run = Proof(server, None, checks)
        run.server_row(f'dimension {LATE}', 'dimension')
        opened = run.server_row(f'open {LATE} chunk', 'opened')
        run.server_row(f'dimension {LATE_OTHER}', 'dimension')
        plain = run.server_row(f'open {LATE_OTHER} chunk', 'opened')
        time.sleep(5)
        server.stop()
        exclude(manifest, [])
        states = [root / 'world' / folder / 'data/cubicChunksData.dat' for folder in ('DIM-1', f'DIM{LATE}', 'DIM1')]
        checks.check(f'a first server makes the Nether, the End and dimension {LATE} cubic and saves them, and stops with '
                     'exit code 0',
                     opened['cubic'] == 'true' and all(state.is_file() for state in states) and server.process.returncode == 0,
                     {'opened': {key: opened[key] for key in ('id', 'cubic', 'chunks')}, 'exit': server.process.returncode,
                      'saved': [str(state.relative_to(root)) for state in states if state.is_file()]})
        # Without the state Cubature saved there, dimension 78 is a folder of the game's own terrain and nothing
        # of Cubature's: what a dimension played without Cubature leaves.
        other = root / 'world' / f'DIM{LATE_OTHER}'
        (other / 'data/cubicChunksData.dat').unlink()
        left = sorted(folder_digests(other))
        checks.check(f"and dimension {LATE_OTHER}, excluded there, as the game's own: its folder then holds the game's own "
                     "terrain, and with the state Cubature saved removed, nothing of Cubature's",
                     plain['cubic'] == 'false' and any(name.startswith('region/') and (other / name).stat().st_size > 8192
                                                      for name in left)
                     and not any(name.split('/')[0] in ('region2d', 'region3d', 'cubes', 'columns', 'regions.manifest')
                                 or name.endswith('cubicChunksData.dat')
                                 for name in left),
                     {'opened': {key: plain[key] for key in ('id', 'cubic', 'chunks')},
                      'files': {name: (other / name).stat().st_size for name in left}})
        # The made world a second time, for the start with all three reasons, and a new world's Nether folder.
        shutil.copytree(root / 'world', root / 'upgrade')
        shutil.copytree(root / 'world/DIM-1', root / 'fresh/DIM-1')
        age(root / 'fresh/DIM-1/data/cubicChunksData.dat')
        age(states[1])

        # In a start, a new world whose Nether folder is of the earlier format.
        configure(manifest, properties={'level-name': 'fresh'})
        before = digests(manifest, 'fresh')
        server = refused_for_saves(
            manifest, evidence, checks, 'server-2',
            'a new world with a Nether folder of an earlier format: the start is refused at the first world, before the '
            'Nether opens, and says why',
            lambda line: 'Refusing to start: ' + FORMAT_WHY in line and 'That world is dimension -1. '
            + NOTHING_WRITTEN.format('that world') in line)
        after = digests(manifest, 'fresh')
        saving = server.lines('Saving chunks for level')
        checks.check('nothing was written: the new world holds the Nether folder as it was and its lock, with no level.dat '
                     'and no overworld, and the stop saved no world',
                     after == before and world_files(manifest, 'fresh') == sorted(list(before) + ['session.lock'])
                     and not saving,
                     {'files before': len(before), 'changed, added or removed': sorted(
                         name for name in set(before) | set(after) if before.get(name) != after.get(name)) or 'none',
                      'in the folder': world_files(manifest, 'fresh'), 'saved by the stop': saving or 'no world'})

        # In a start, the made world with a reason in each of three dimensions: the Nether an earlier format, the End
        # a newer one, and dimension 78, registered as the game loads, the game's own terrain with no saved state.
        upgrade = root / 'upgrade'
        kept = {folder: (upgrade / folder / 'data/cubicChunksData.dat').read_bytes() for folder in ('DIM-1', 'DIM1')}
        age(upgrade / 'DIM-1/data/cubicChunksData.dat')
        age(upgrade / 'DIM1/data/cubicChunksData.dat', 3)
        configure(manifest, properties={'level-name': 'upgrade'})
        manifest['labProperties'] = dict(low, **{'cubiclab.ids.startDimension': str(LATE_OTHER)})
        before = digests(manifest, 'upgrade')
        server = refused_for_saves(
            manifest, evidence, checks, 'server-3',
            'a made world whose Nether is of an earlier format, whose End is of a newer one and whose dimension '
            f'{LATE_OTHER} was played without Cubature: the start is refused at the first world, and each is named with '
            'its own reason',
            lambda line: 'Refusing to start: ' + FORMAT_WHY in line and line.index('That world is dimension -1. ')
            < line.index(NEWER_WHY) < line.index('That world is dimension 1. ') < line.index(PLAYED_WHY)
            < line.index(f'That world is dimension {LATE_OTHER}. ' + NOTHING_WRITTEN.format('those worlds')))
        after = digests(manifest, 'upgrade')
        differ = sorted(name for name in set(before) | set(after) if before.get(name) != after.get(name))
        opening = server.lines('Refusing to open dimension')
        saving = server.lines('Saving chunks for level')
        checks.check('the refused start wrote no file in any world folder: the overworld and every dimension are as they '
                     'were, file for file; no dimension was opened to learn it, and the stop saved no world',
                     'level.dat' in before and all(any(name.startswith(folder + '/') for name in before)
                                                   for folder in ('cubes', 'DIM-1', 'DIM1', f'DIM{LATE_OTHER}'))
                     and not differ and not opening and not saving,
                     {'files before': len(before), 'changed, added or removed': differ or 'none',
                      'folders': sorted({name.split('/')[0] for name in before if '/' in name}),
                      'refused as it opened': opening[:1] or 'none', 'saved by the stop': saving or 'no world'})
        # The same world with its Nether and End put back, and dimension 78 not registered: it is whole.
        for folder, data in kept.items():
            (upgrade / folder / 'data/cubicChunksData.dat').write_bytes(data)
        manifest['labProperties'] = dict(low)
        server = Game(manifest, 'server', evidence, 'server-4')
        server.wait_for('Done (', WAITS['start'])
        time.sleep(3)
        worlds = started_worlds(server)
        errors = server.lines('/ERROR]') + server.lines('/FATAL]')
        server.stop()
        again = digests(manifest, 'upgrade')
        lost = [name for name in before if name not in again]
        checks.check('no world was left half written: with the Nether and the End put back, the same world starts, its three '
                     'worlds are cubic, no file of it is gone, it loads without an error and stops with exit code 0',
                     worlds == {'0': 'true', '-1': 'true', '1': 'true'} and not lost and not errors and server.process.returncode == 0,
                     {'worlds': worlds, 'lost': lost[:5] or 'none', 'errors': errors[:2] or 'none', 'exit': server.process.returncode})

        # In a start, a dimension registered after that look, while the overworld opens: it is refused as it opens.
        manifest['labProperties'] = dict(low, **{'cubiclab.ids.lateDimension': str(LATE_OTHER)})
        late = folder_digests(upgrade / f'DIM{LATE_OTHER}')
        server = refused_for_saves(
            manifest, evidence, checks, 'server-5',
            f'dimension {LATE_OTHER}, registered while the overworld opens and after the look at the saves, is refused as '
            'it opens, and says what becomes of the worlds before it',
            lambda line: f'Refusing to open dimension {LATE_OTHER}: ' + PLAYED_WHY in line and line.rstrip().endswith(
                f'That world is dimension {LATE_OTHER}: nothing of it was written, and the worlds opened before it are '
                'saved as any stop saves them.'))
        registered = server.lines(MARK + ' side=server dimension tag=late')
        passed = server.lines('Refusing to start:')
        saving = [line.split(']: ', 1)[-1] for line in server.lines('Saving chunks for level')]
        checks.check(f'it was registered after the look, which refused nothing; its folder is as it was, and the stop saved '
                     'the overworld and not it',
                     any(f'id={LATE_OTHER} registered=true' in row for row in registered) and not passed
                     and folder_digests(upgrade / f'DIM{LATE_OTHER}') == late
                     and any(line.endswith('/overworld') for line in saving)
                     and not any('cubiclab' in line for line in saving),
                     {'registered': [row.split(MARK, 1)[1].strip() for row in registered][:1], 'by the look': passed[:1] or 'none',
                      'files of its folder': len(late), 'saved by the stop': saving})
        manifest['labProperties'] = dict(low)

        # Under a running server: dimension 77 of the first world, registered while the server runs.
        configure(manifest, properties={'level-name': 'world'})
        folder = root / 'world' / f'DIM{LATE}'
        before = folder_digests(folder)
        before_other = folder_digests(other)
        server = Game(manifest, 'server', evidence, 'server-6')
        server.wait_for('Done (', WAITS['start'])
        client, _ = join(server, manifest, evidence, 'client', knows)
        send(server.process, f'op {PLAYER}')
        logged(server, f'Opped {PLAYER}')
        time.sleep(8)
        run = Proof(server, client, checks)
        where = run.server_row('where', 'where')
        checks.check('a server starts on the first world, and no block id passes 4,095', where['dim'] == '0' and where['cubic'] == 'true'
                     and int(where['probe']) <= LOADER_MAX_BLOCK, {key: where[key] for key in ('dim', 'cubic', 'probe')})
        run.server_row(f'dimension {LATE}', 'dimension')
        opening = f'Dimension {LATE} opened while the server runs and Cubature cannot open it as a cubic world: '
        went = run.server_row(f'travel {LATE}', 'travel')
        error = logged(server, opening)
        checks.check(f'travel into dimension {LATE} opens it to ask, and is refused: the player stays in the overworld, and the '
                     'log has the error with why', went['now'] == '0' and went['targetCubic'] == 'false' and '/ERROR]' in error[0]
                     and FORMAT_WHY in error[0] and 'with its saving turned off' in error[0]
                     and error[0].rstrip().endswith('The server and its other worlds go on.'),
                     {'lab': went, 'log': error[0].split(']: ', 1)[-1]})
        told = logged(client, 'travel there is refused')
        operator = logged(client, 'Cubature: ' + opening)
        checks.check('the player is told why, and the operator is told of the dimension, on the client',
                     f'dimension {LATE} holds a save this build of Cubature does not open' in told[0] and '[CHAT]' in operator[0],
                     {'player': told[0][-150:], 'operator': operator[0][-150:]})

        # Opened by hand with a chunk, so that the game would keep it open: it is unloaded once it is empty.
        time.sleep(3)
        opened = run.server_row(f'open {LATE} chunk', 'opened')
        checks.check(f"dimension {LATE}, opened with nobody travelling, opens as the game's own and holds a chunk",
                     opened['open'] == 'true' and opened['cubic'] == 'false' and int(opened['chunks']) > 0, opened)
        asked = logged(server, f'Dimension {LATE} holds a save this build does not open and nobody is in it: asked the game to unload it')
        state = {}
        for _ in range(20):
            state = run.server_row(f'loaded {LATE}', 'loaded')
            if state['open'] == 'false':
                break
            time.sleep(1)
        checks.check(f'dimension {LATE} is unloaded once it is empty, and stays registered',
                     state.get('open') == 'false' and state.get('registered') == 'true',
                     {'asked': asked[0].split(']: ', 1)[-1], 'then': state})
        errors = len(server.lines(opening))
        went = run.server_row(f'travel {LATE}', 'travel')
        checks.check(f'travel into dimension {LATE} is then refused without opening it again',
                     went['now'] == '0' and went['targetOpen'] == 'false' and len(server.lines(opening)) == errors, went)
        checks.check('the operator was told once of the dimension, though it opened more than once',
                     errors >= 2 and len(client.lines('Cubature: ' + opening)) == 1,
                     f'{errors} opening(s) in the server log, {len(client.lines("Cubature: " + opening))} line(s) in the client chat')

        # The player list's own move asks no travel event: the player is moved out afterwards.
        time.sleep(3)
        went = run.server_row(f'transfer {LATE}', 'transfer')
        moved = logged(server, f'Moved {PLAYER} out of dimension {LATE}, which holds a save this build does not open')
        time.sleep(2)
        where = run.server_row('where', 'where')
        told = logged(client, 'so you were moved to the overworld')
        checks.check(f"a mod's own move puts the player in dimension {LATE}; they are moved to the overworld and told why",
                     went['now'] == str(LATE) and went['cubic'] == 'false' and '(after a change of dimension), to the overworld' in moved[0]
                     and where['dim'] == '0' and f'dimension {LATE} holds a save' in told[0],
                     {'lab': went, 'log': moved[0].split(']: ', 1)[-1], 'then': {key: where[key] for key in ('dim', 'cubic')}})

        # A dimension played without Cubature: the game's own terrain, and no saved state of Cubature's.
        time.sleep(3)
        opening = f'Dimension {LATE_OTHER} opened while the server runs and Cubature cannot open it as a cubic world: '
        run.server_row(f'dimension {LATE_OTHER}', 'dimension')
        opened = run.server_row(f'open {LATE_OTHER} chunk', 'opened')
        error = logged(server, opening)
        checks.check(f"dimension {LATE_OTHER}, played without Cubature, opens as the game's own with a chunk of its terrain, "
                     'and the log has the error with why',
                     opened['open'] == 'true' and opened['cubic'] == 'false' and int(opened['chunks']) > 0
                     and '/ERROR]' in error[0] and PLAYED_WHY in error[0] and 'with its saving turned off' in error[0],
                     {'lab': opened, 'log': error[0].split(']: ', 1)[-1]})
        went = run.server_row(f'travel {LATE_OTHER}', 'travel')
        told = logged(client, f'dimension {LATE_OTHER} holds a save this build of Cubature does not open')
        checks.check(f'travel into dimension {LATE_OTHER} is refused, and the player is told',
                     went['now'] == '0' and 'travel there is refused' in told[0], {'lab': went, 'player': told[0][-150:]})
        went = run.server_row(f'transfer {LATE_OTHER}', 'transfer')
        moved = logged(server, f'Moved {PLAYER} out of dimension {LATE_OTHER}, which holds a save this build does not open')
        time.sleep(2)
        where = run.server_row('where', 'where')
        checks.check(f"a mod's own move puts the player in dimension {LATE_OTHER}; they are moved to the overworld",
                     went['now'] == str(LATE_OTHER) and went['cubic'] == 'false' and where['dim'] == '0',
                     {'lab': went, 'log': moved[0].split(']: ', 1)[-1], 'then': {key: where[key] for key in ('dim', 'cubic')}})
        state = {}
        for _ in range(20):
            state = run.server_row(f'loaded {LATE_OTHER}', 'loaded')
            if state['open'] == 'false':
                break
            time.sleep(1)
        checks.check(f'dimension {LATE_OTHER} is unloaded once it is empty', state.get('open') == 'false', state)

        stopped = server.lines('cannot start') + server.lines('Stopping the server:') + server.lines('Refusing to')
        checks.check('the server went on throughout: nothing stopped it', not stopped and server.process.poll() is None,
                     stopped[:1] or 'running')
        client.stop(server)
        time.sleep(3)
        # The stop of a server saves every world it holds: dimension 77 is opened with a chunk and the stop asked
        # in the same breath, before the look that would unload it.
        closing = f'Dimension {LATE} holds a save this build does not open: closed without saving it'
        send(server.process, f'cubiclabids last open {LATE} chunk')
        send(server.process, 'stop')
        server.process.wait(timeout=120)
        last = server.lines('side=server opened tag=last ')
        closed = server.lines(closing)
        saving = [line.split(']: ', 1)[-1] for line in server.lines('[minecraft/MinecraftServer]: Saving chunks for level')]
        checks.check(f'the server stops with dimension {LATE} open: it is closed without being saved, the other worlds are '
                     'saved, and the server stops cleanly',
                     len(last) == 1 and 'open=true cubic=false' in last[0] and len(closed) == 1
                     and any(line.endswith('/overworld') for line in saving) and len(saving) == 3
                     and server.process.returncode == 0,
                     {'opened': last[0].split(MARK, 1)[1].strip() if last else 'no line',
                      'log': closed[0].split(']: ', 1)[-1] if closed else 'no line', 'saved by the stop': saving,
                      'exit': server.process.returncode})
        for dimension, place, was in ((LATE, folder, before), (LATE_OTHER, other, before_other)):
            now = folder_digests(place)
            differ = sorted(name for name in was if was[name] != now.get(name))
            added = sorted(name for name in now if name not in was)
            empty = [name for name in added if re.fullmatch(r'region/r\.-?\d+\.-?\d+\.mca', name)
                     and (place / name).read_bytes() == bytes(8192)]
            checks.check(f'every file of the folder of dimension {dimension} is as it was before the server started, and '
                         'the game added nothing but region files of 8,192 zero bytes, a header with no chunk',
                         bool(was) and not differ and added == empty,
                         {'files before': len(was), 'changed or removed': differ or 'none', 'added': added or 'none',
                          'of them empty region files': len(empty)})
    except Exception as failure:  # noqa: BLE001 - a step that fails is the check's answer
        checks.check('the stage ran to its end', False, repr(failure))
    finally:
        if client is not None:
            client.stop(server)
        if server is not None:
            server.stop()
    return checks.finish()


def retag(state, before, after):
    """Rewrites one tag of a world's saved Cubature data, given as its whole encoding before and after: the file is
    gzipped NBT, and nothing else in it changes."""
    data = gzip.decompress(state.read_bytes())
    if data.count(before) != 1:
        raise RuntimeError(f'{state} holds {data.count(before)} of {before!r}')
    state.write_bytes(gzip.compress(data.replace(before, after)))


def nbt_int(name, value):
    return b'\x03' + len(name).to_bytes(2, 'big') + name.encode() + value.to_bytes(4, 'big')


def nbt_string(name, value):
    return b'\x08' + len(name).to_bytes(2, 'big') + name.encode() + len(value).to_bytes(2, 'big') + value.encode()


CUBES_NEWER = 'this world holds cubes in format 3, newer than this build reads (2); open it with a newer build'
CUBES_STORAGE = 'unsupported storage format "cubiclab:nowhere"'
CUBES_REGIONLIB = ('this world is saved in the RegionLib layout (storage format cubicchunks:cubature, region2d/ and '
                   'region3d/), which this build no longer opens: Cubature saves worlds only as cubature:regions, and '
                   'nothing reads or converts the old layout. The world was left untouched; start a new world')
CUBES_LAYOUT = ('this world\'s folder holds cubes or columns in the RegionLib layout (region3d/) beside its '
                'cubature:regions record, which this build no longer opens: Cubature saves worlds only as '
                'cubature:regions, and nothing reads or converts the old layout. The world was left untouched; start a '
                'new world')
CUBES_LAYOUT_NETHER = (CUBES_LAYOUT + ' That world is dimension -1. The start is refused before anything is written, '
                       'to that world or to any other.')


def refusal_cubes(manifest, evidence):
    """The two stops for cubes this build cannot read, with no block id above 4,095: the overworld's saved data names
    a cube format newer than this build reads, or a storage format it does not know. Every cube provider takes both
    from the overworld's record, and once stopped a cubic world as it opened, after that record was written. They are
    now asked as the first world of a start opens, before anything is written.

    A first server makes a cubic world with its Nether and End. Two copies of it are given each reason in the
    overworld's record, and nothing else: its Cubature format stays this build's, so no other refusal comes first.
    Two more copies keep the record as it was and get a region3d/ file of the RegionLib layout, one in the overworld's
    folder and one in the Nether's: a restored or merged folder, which once got past this check, had its record
    rewritten and then crashed the start as the storage opened. Each start is refused at the first world with the
    stop's own text, exits with the code of a stop Cubature asked for, and leaves every file of every world folder as
    it was. With the record put back, the same world starts."""
    checks = Checks('refusal-cubes', evidence)
    manifest['labProperties'] = {'cubiclab.ids.blocks': '8', 'cubiclab.ids.items': '8'}
    root = Path(manifest['server'])
    server = None
    try:
        server = Game(manifest, 'server', evidence, 'server-1')
        server.wait_for('Done (', WAITS['start'])
        time.sleep(3)
        worlds = started_worlds(server)
        server.stop()
        record = root / 'world/data/cubicChunksData.dat'
        data = gzip.decompress(record.read_bytes()) if record.is_file() else b''
        checks.check('a first server makes a cubic world with its Nether and End, records cube format 2 and the storage '
                     'cubature:regions in the overworld, and stops with exit code 0',
                     worlds == {'0': 'true', '-1': 'true', '1': 'true'} and nbt_int('cubeFormat', 2) in data
                     and nbt_string('storageFormat', 'cubature:regions') in data
                     and nbt_int('cubatureFormat', 2) in data and server.process.returncode == 0,
                     {'worlds': worlds, 'exit': server.process.returncode, 'record': str(record.relative_to(root))})
        kept = record.read_bytes()
        cases = (('newer', 'server-2', nbt_int('cubeFormat', 2), nbt_int('cubeFormat', 3), CUBES_NEWER,
                  'a made world whose overworld records cube format 3, newer than this build reads'),
                 ('storage', 'server-3', nbt_string('storageFormat', 'cubature:regions'),
                  nbt_string('storageFormat', 'cubiclab:nowhere'), CUBES_STORAGE,
                  'a made world whose overworld records the storage format cubiclab:nowhere, which this build does not know'),
                 ('regionlib', 'server-3b', nbt_string('storageFormat', 'cubature:regions'),
                  nbt_string('storageFormat', 'cubicchunks:cubature'), CUBES_REGIONLIB,
                  'a made world whose overworld records the RegionLib layout, cubicchunks:cubature, which this build refuses'),
                 ('layout', 'server-3c', None, None, CUBES_LAYOUT,
                  'a made world whose overworld records cubature:regions but whose folder also holds region3d/ files'),
                 ('layout-nether', 'server-3d', None, None, CUBES_LAYOUT_NETHER,
                  'a made world whose Nether folder holds region3d/ files beside the cubature:regions storage'))
        planted = {'layout': 'region3d', 'layout-nether': 'DIM-1/region3d'}
        for level, name, was, now, text, what in cases:
            shutil.copytree(root / 'world', root / level)
            if was is not None:
                retag(root / level / 'data/cubicChunksData.dat', was, now)
            if level in planted:
                # A RegionLib file restored or merged over the regions world; the record is left as it was.
                (root / level / planted[level]).mkdir(parents=True)
                (root / level / planted[level] / '0.0.0.3dr').write_bytes(b'\0' * 4096)
            configure(manifest, properties={'level-name': level})
            before = digests(manifest, level)
            # The overworld's own folder is refused by the check the first world makes as it opens, as a world
            # played without Cubature is; the others by the start's pass over the registered dimensions.
            stop = 'Refusing to open dimension 0: ' if level == 'layout' else 'Refusing to start: '
            server = refused_for_saves(
                manifest, evidence, checks, name,
                f'{what}: the start is refused at the first world with the stop\'s own text',
                lambda line, text=text, stop=stop: line.rstrip().endswith(stop + text))
            after = digests(manifest, level)
            differ = sorted(key for key in set(before) | set(after) if before.get(key) != after.get(key))
            opening = [] if level == 'layout' else server.lines('Refusing to open dimension')
            saving = server.lines('Saving chunks for level')
            initialized = server.lines('Initializing world')
            checks.check(f'{name}: the refused start wrote no file in any world folder: level.dat, the overworld\'s record and '
                         'cubes, the Nether and the End are as they were, file for file; no cube provider was made, and the '
                         'stop saved no world',
                         'level.dat' in before and 'data/cubicChunksData.dat' in before
                         and all(any(key.startswith(folder + '/') for key in before) for folder in ('cubes', 'DIM-1', 'DIM1'))
                         and not differ and not opening and not saving and not initialized,
                         {'files before': len(before), 'changed, added or removed': differ or 'none',
                          'folders': sorted({key.split('/')[0] for key in before if '/' in key}),
                          'refused as it opened': opening[:1] or 'none', 'worlds made cubic': len(initialized),
                          'saved by the stop': saving or 'no world'})
        # The world of the newer cube format with its record put back: it starts whole.
        (root / 'newer/data/cubicChunksData.dat').write_bytes(kept)
        configure(manifest, properties={'level-name': 'newer'})
        before = digests(manifest, 'newer')
        server = Game(manifest, 'server', evidence, 'server-4')
        server.wait_for('Done (', WAITS['start'])
        time.sleep(3)
        worlds = started_worlds(server)
        errors = server.lines('/ERROR]') + server.lines('/FATAL]')
        server.stop()
        lost = [key for key in before if key not in digests(manifest, 'newer')]
        checks.check('with the record put back, the same world starts: its three worlds are cubic, no file of it is gone, it '
                     'loads without an error and stops with exit code 0',
                     worlds == {'0': 'true', '-1': 'true', '1': 'true'} and not lost and not errors
                     and server.process.returncode == 0,
                     {'worlds': worlds, 'lost': lost[:5] or 'none', 'errors': errors[:2] or 'none',
                      'exit': server.process.returncode})
    except Exception as failure:  # noqa: BLE001 - a step that fails is the check's answer
        checks.check('the stage ran to its end', False, repr(failure))
    finally:
        if server is not None:
            server.stop()
    return checks.finish()


# A cube above the 256 heights the game's own renderer draws.
HIGH_CUBE = 20


def travel(manifest, evidence, stage='travel', fillers=None):
    """A dimension the configuration excludes that is registered only once the server runs, so that it first opens
    under a running server. With a block id above 4,095 nothing travels into it and the server goes on; without
    one it is a dimension like any other."""
    checks = Checks(stage, evidence)
    high = fillers is None
    manifest['labProperties'] = dict(fillers or FILLERS)
    exclude(manifest, [LATE, LATE_OTHER])
    server = client = None
    probe = 'cubiclabids:probe'
    knows = [f'-Dcubiclab.ids.clientDimension={LATE}']  # the client knows the dimension, as with the mod that makes it
    try:
        server = Game(manifest, 'server', evidence, 'server-1')
        server.wait_for('Done (', WAITS['start'])
        client, _ = join(server, manifest, evidence, 'client-1', knows)
        if high:
            registered(server, checks)
        time.sleep(10)
        run = Proof(server, client, checks)
        where = run.server_row('where', 'where')
        checks.check('the overworld is cubic, and block ids ' + ('pass' if high else 'stay within') + " the game's cap",
                     where['cubic'] == 'true' and (int(where['probe']) > LOADER_MAX_BLOCK) == high,
                     {key: where[key] for key in ('pos', 'cube', 'cubic', 'probe', 'falling')})
        cx, cy, cz = (int(value) for value in where['cube'].split(','))
        x, y, z = cx * 16, (cy + 2) * 16, cz * 16

        made = run.server_row(f'dimension {LATE}', 'dimension')
        checks.check(f'dimension {LATE} is registered while the server runs, and is not open',
                     made['registeredNow'] == 'true' and made['open'] == 'false', made)
        # An edit nothing has saved yet, made just before the dimension opens.
        run.server_row(f'set {x + 8} {y + 4} {z + 8} {probe} 3', 'set')
        went = run.server_row(f'travel {LATE}', 'travel')
        if not high:
            checks.check(f'with no block id above {LOADER_MAX_BLOCK}, the player travels into the dimension that is not cubic',
                         went['now'] == str(LATE) and went['targetCubic'] == 'false', went)
            refused = server.lines('Refused ') + server.lines('opened while the server runs')
            checks.check('nothing is refused and nothing is logged against the dimension', not refused, refused[:2] or 'none')
            time.sleep(5)
            back = run.server_row('travel 0', 'travel')
            checks.check('and travels back from it, where they had stayed', back['now'] == '0' and back['from'] == str(LATE), back)
            # The other dimension, opened by a mod with a chunk loaded: the game keeps it open, and so does Cubature.
            run.server_row(f'dimension {LATE_OTHER}', 'dimension')
            opened = run.server_row(f'open {LATE_OTHER} chunk', 'opened')
            time.sleep(8)
            kept = run.server_row(f'loaded {LATE_OTHER}', 'loaded')
            checks.check(f'dimension {LATE_OTHER}, opened with a chunk loaded and nobody in it, stays open',
                         opened['cubic'] == 'false' and int(opened['chunks']) > 0 and kept['open'] == 'true', {'opened': opened, 'later': kept})
            acted = (server.lines(f'Moved {PLAYER} out of') + server.lines('registered while the server runs')
                     + server.lines('asked the game to unload it'))
            checks.check('nobody is moved out, no operator is warned and nothing is unloaded for it', not acted, acted[:2] or 'none')
        else:
            checks.check(f'travel into dimension {LATE} is refused: the player stays in the overworld',
                         went['now'] == '0' and went['from'] == '0' and went['targetOpen'] == 'true' and went['targetCubic'] == 'false',
                         went)
            told = client.wait_for('travel there is refused', 30)
            checks.check('the player is told why, on the client', f'dimension {LATE} is not a cubic world' in told, told.strip())
            logged = server.lines(f'Dimension {LATE} opened while the server runs and is not cubic')
            checks.check("the server logs that the dimension opened as the game's own, and goes on", len(logged) == 1
                         and not server.lines('cannot start without') and server.process.poll() is None,
                         (logged[:1] or ['no line'])[0].strip())
            after = run.server_row('where', 'where')
            checks.check('the server still answers, with the player where they were', after['cube'] == where['cube']
                         and after['cubic'] == 'true', {key: after[key] for key in ('pos', 'cube', 'cubic')})

            # The control: the same move into a cubic dimension is the game's own business.
            nether = run.server_row('travel -1', 'travel')
            checks.check('travel into the Nether, which is cubic, goes through', nether['now'] == '-1' and nether['targetCubic'] == 'true',
                         nether)
            time.sleep(8)
            home = run.server_row('travel 0', 'travel')
            checks.check('and back to the overworld', home['now'] == '0', home)
            time.sleep(8)

            # Opened some other way: nobody travels, a mod just asks the server for the world.
            run.server_row(f'dimension {LATE_OTHER}', 'dimension')
            run.server_row(f'set {x + 10} {y + 4} {z + 8} {probe} 5', 'set')
            opened = run.server_row(f'open {LATE_OTHER}', 'opened')
            checks.check(f"dimension {LATE_OTHER}, opened with nobody travelling, opens as the game's own and the other worlds stay",
                         opened['open'] == 'true' and opened['cubic'] == 'false' and opened['overworld'] == 'true'
                         and len(server.lines(f'Dimension {LATE_OTHER} opened while the server runs and is not cubic')) == 1
                         and server.process.poll() is None, opened)
            run.same('the overworld still holds the edit made before the first dimension opened',
                     f'state {x + 8} {y + 4} {z + 8}', 'state', 'is', probe + '#3')

            # What the other worlds held unsaved is saved by the server's own stop.
            client.stop(server)
            server.stop()
            checks.check('the server stopped cleanly', server.process.returncode == 0, f'exit {server.process.returncode}')
            server = Game(manifest, 'server', evidence, 'server-2')
            server.wait_for('Done (', WAITS['start'])
            client, _ = join(server, manifest, evidence, 'client-2', knows)
            time.sleep(10)
            run = Proof(server, client, checks, first=101)
            run.same('after a restart, the edit made before the first dimension opened is there',
                     f'state {x + 8} {y + 4} {z + 8}', 'state', 'is', probe + '#3')
            run.same('after a restart, the edit made before the second dimension opened is there',
                     f'state {x + 10} {y + 4} {z + 8}', 'state', 'is', probe + '#5')
        for game in (server, client):
            failed = game.lines(MARK + ' side=' + game.side + ' failed')
            checks.check(f'{game.name}: nothing the stage asked for failed', not failed, failed[:3] or 'none')
    except Exception as failure:  # noqa: BLE001 - a step that fails is the check's answer
        checks.check('the stage ran to its end', False, repr(failure))
    finally:
        if client is not None:
            client.stop(server)
        if server is not None:
            server.stop()
    return checks.finish()


def travel_low(manifest, evidence):
    return travel(manifest, evidence, 'travel-low', {'cubiclab.ids.blocks': '8', 'cubiclab.ids.items': '8'})


def draw(manifest, evidence, stage='draw', fillers=None):
    """The probe's 16 states as wool of 16 colours, the falling block as gold and every filler as cobblestone, so a
    picture shows whether a renderer read a state number whole: a number cut to 16 or 12 bits is a filler's."""
    checks = Checks(stage, evidence)
    manifest['labProperties'] = dict(fillers or FILLERS, **{'cubiclab.ids.probeLast': 'true'})
    server = client = None
    probe, falling = 'cubiclabids:probe', 'cubiclabids:falling#0'
    shots = []
    try:
        server = Game(manifest, 'server', evidence, 'server')
        server.wait_for('Done (', WAITS['start'])
        client, _ = join(server, manifest, evidence, 'client')
        registered(server, checks)
        registered(client, checks)
        time.sleep(10)
        run = Proof(server, client, checks)
        where = run.server_row('where', 'where')
        checks.check('the world is cubic and the probe is above the cap' + (', the last block of a full registry' if stage == 'draw-top' else ''),
                     where['cubic'] == 'true' and int(where['probe']) > LOADER_MAX_BLOCK
                     and (stage != 'draw-top' or int(where['probe']) == TOP_BLOCK),
                     {key: where[key] for key in ('pos', 'cube', 'cubic', 'probe', 'falling')})
        for line in ('gamerule doDaylightCycle false', 'time set 6000', 'weather clear 1000000'):
            send(server.process, line)
        cx, cy, cz = (int(value) for value in where['cube'].split(','))
        expected = [f'{probe}#{meta}' for meta in range(16)]
        # Once among the heights the game's own renderer draws, and once above them, where only a renderer of cubes draws:
        # what the high pictures show tells which renderer drew the low ones.
        for level, cube_y in (('', cy + 3), ('high ', HIGH_CUBE)):
            # The row: 16 states and the falling block in a cube of few states, which a palette holds.
            rx, ry, rz = cx * 16, cube_y * 16 + 8, (cz + 2) * 16 + 8
            # The player goes there first: the client holds only the cubes in its view.
            run.server_row(f'pose {rx + 9} {ry - 1.12} {rz - 10.5} 0 0', 'pose')
            time.sleep(8)
            row = run.server_row(f'row {rx} {ry} {rz}', 'row', 120)
            checks.check(f"{level}row: its cube holds its states in a palette",
                         row['section'] == 'CubeSection' and row['wide'] == 'false', row)
            # The cube of more than 256 states, which holds numbers.
            cube_a = (cx, cube_y, cz + 5)
            run.server_row('fill A {} {} {}'.format(*cube_a), 'filled', 180)
            time.sleep(3)
            cubes_alike(run, checks, f'{level}cube of 317 states', cube_a)
            ax, ay, az = cube_a[0] * 16, cube_a[1] * 16 + 6, cube_a[2] * 16
            views = ((level + 'row', (rx + 9, ry - 1.12, rz - 10.5, 0, 0), (rx, ry, rz, 18), expected + ['minecraft:air#0', falling]),
                     (level + 'wide', (ax + 8, ay + 1.4, az - 10.5, 0, 12), (ax, ay, az, 16), expected))
            for name, pose, read, states in views:
                run.server_row('pose {} {} {} {} {}'.format(*pose), 'pose')
                time.sleep(6)
                file = name.replace(' ', '-')
                shot = run.client_does('shot {}-{} {} {} {} {}'.format(stage, file, *read), 'shot', 90)
                source = Path(shot['file'])
                kept = evidence / source.name
                if source.is_file():
                    kept.write_bytes(source.read_bytes())
                shots.append({'view': name, 'file': str(kept), 'height': read[1], 'settled': shot['settled'],
                              'attached': shot['attached'], 'waited': shot['waited'], 'pose': shot['pose'], 'held': shot['held']})
                checks.check(f'view {name}: the screenshot was taken with the view settled',
                             kept.is_file() and shot['settled'] == 'true',
                             f'{kept} ({shot["size"]}), height {read[1]}, settled {shot["settled"]} after {shot["waited"]} ticks, '
                             f'a renderer attached to the cube source: {shot["attached"]}, pose {shot["pose"]}')
                checks.check(f'view {name}: the client holds the states the picture should show', shot['held'].split(',') == states,
                             shot['held'])
        distant = client.lines('Distant terrain') + client.lines('terrain preview')
        checks.check('what the client says of distant terrain', True, [line.split(']: ', 1)[-1] for line in distant[:4]] or 'nothing')
        for game in (server, client):
            failed = game.lines(MARK + ' side=' + game.side + ' failed')
            checks.check(f'{game.name}: nothing the stage asked for failed', not failed, failed[:3] or 'none')
    except Exception as failure:  # noqa: BLE001 - a step that fails is the check's answer
        checks.check('the stage ran to its end', False, repr(failure))
    finally:
        if client is not None:
            client.stop(server)
        if server is not None:
            server.stop()
    return checks.finish({'shots': shots})


def draw_top(manifest, evidence):
    return draw(manifest, evidence, 'draw-top', TOP_FILLERS)


def baseline(manifest, evidence):
    """The same server and client with the filler idle: what a login costs without tens of thousands of names."""
    checks = Checks('baseline', evidence)
    measures = {}
    server = client = None
    try:
        server = Game(manifest, 'server', evidence, 'server')
        server.wait_for('Done (', WAITS['start'])
        client, measures['login'] = join(server, manifest, evidence, 'client')
        checks.check('the remote client joined without the filler', not server.lines(MARK + ' side=server blocks'), measures['login'])
    except Exception as failure:  # noqa: BLE001
        checks.check('the server and client started', False, repr(failure))
    finally:
        if client is not None:
            client.stop(server)
        if server is not None:
            server.stop()
    return checks.finish({'measures': measures})


def top(manifest, evidence):
    return proof(manifest, evidence, 'top', TOP_FILLERS)


STAGES = {'gate': gate, 'proof': proof, 'refusal': refusal, 'refusal-excluded': refusal_excluded,
          'refusal-late': refusal_late, 'refusal-saved': refusal_saved, 'refusal-world': refusal_world,
          'refusal-started': refusal_started, 'refusal-quiet': refusal_quiet, 'exclusion-cubic': exclusion_cubic,
          'runtime': runtime, 'config-fixed': config_fixed, 'refusal-format': refusal_format, 'refusal-cubes': refusal_cubes,
          'start-low': start_low, 'baseline': baseline,
          'top': top, 'travel': travel, 'travel-low': travel_low, 'draw': draw, 'draw-top': draw_top}


def main(arguments=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('stage', choices=sorted(STAGES))
    arguments = list(sys.argv[1:] if arguments is None else arguments) + shlex.split(os.environ.get(DRIVER_ARGS_ENV, ''))
    args = parser.parse_args(arguments)
    session = lab_session.Session.from_environment().copy()
    manifest = session.manifest()
    evidence = session.folder / args.stage
    evidence.mkdir(parents=True, exist_ok=False)
    started = time.monotonic()
    if args.stage in SLOW_STAGES:
        WAITS.update({key: seconds * 4 for key, seconds in WAITS.items()})
    limit(STAGE_LIMIT)
    code = STAGES[args.stage](manifest, evidence)
    print(f'{MARK}_DRIVER stage={args.stage} seconds={time.monotonic() - started:.0f} evidence={evidence}', flush=True)
    raise SystemExit(code)


if __name__ == '__main__':
    main()
