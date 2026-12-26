"""The kinds proof in single player: the client alone, on its own integrated server.

Two Workbench drivers, one game each, played one after the other on the same named instance:

    wb play cubature:kinds --driver single-place --desktop hidden --name <instance>
    wb play cubature:kinds --driver single-verify --desktop hidden --name <instance>

The launch's tours play the proof's steps on a dedicated server through the server's console; a game with no server
to join has none, so the lab's client runs them itself from a plan (-Dcubiclab.single=<plan>, lab/.../LabSingle.java),
and this driver writes the plans from the same tour files:

1. place: a game makes a new world, plays lab/tours/kinds-place.json, saves and quits to the title screen, opens the
   world again in the same game, runs the rejoin step and closes.
2. verify: a second game, a new JVM, opens that world and plays lab/tours/kinds-verify.json, without the views a
   dedicated server alone can play (spawn protection).

The world is the client's own (saves/kinds), so the driver works on the instance itself and not on a copy: the second
game finds what the first saved. The first game removes a world an earlier run left there. Each game is a session of
its own because a session must end well inside ten minutes. The driver starts the receipt's client command line
without its --server and --port, on the session's hidden desktop when it has one, and keeps the game's console
(single-<game>-client.log), its plan and a summary (single-<game>.json) in the session folder. It fails when the game
does not print the plan's end, prints a FAIL line or passes its deadline.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

from lab_files import write_json
from lab_session import Session, SessionError

ROOT = Path(__file__).resolve().parent.parent
PROPERTY = 'cubiclab.single'
WORLD = 'kinds'
END = 'CUBICLAB_SINGLE done'
FAILED = 'CUBICLAB_SINGLE FAIL'
LINE = re.compile(r'CUBICLAB_KINDS (\S+) (PASS|FAIL|FINDING|NOTE) ')
# Views by label that need a dedicated server: an integrated server protects no position around the spawn.
DEDICATED = frozenset({'spawn'})
# Arguments of a client that joins a server; each takes one value.
JOINS = ('--server', '--port')


def views(tour):
    """A tour file's views: a list of them, or {views: [...]}."""
    data = json.loads(Path(tour).read_text(encoding='utf-8'))
    return data['views'] if isinstance(data, dict) else data


def played(view, player):
    """A view as plan lines: the player moved there, the view's commands, and a wait for the steps to end."""
    lines = ['server tp {} {} {} {} {} {}'.format(player, view['x'], view['y'], view['z'], view['yaw'], view['pitch'])]
    lines += ['server ' + command.replace('{player}', player) for command in view.get('commands', ())]
    return lines + ['settle']


def plans(place, verify, player, setup=()):
    """The two games' plans, {place, verify}, from the views of the place and the verify tour."""
    prepare = ['server ' + command for command in setup]
    kept = [view for view in verify if view['label'] not in DEDICATED]
    first = ['open ' + WORLD] + prepare
    for view in place:
        first += played(view, player)
    first += ['close', 'open ' + WORLD] + prepare + played(kept[0], player) + ['close', 'exit']
    second = ['open ' + WORLD] + prepare
    for view in kept:
        second += played(view, player)
    return {'place': first, 'verify': second + ['close', 'exit']}


def alone(argv, at, plan):
    """A client's command line without the server it would join, with the plan as a JVM property at ``at``."""
    out, skip = [], False
    for token in argv:
        if skip:
            skip = False
        elif token in JOINS:
            skip = True
        else:
            out.append(token)
    out[at:at] = ['-D{}={}'.format(PROPERTY, plan)]
    return out


def summary(log):
    """What a game's console says of the proof: whether the plan ended, and the proof's lines by result."""
    counts = {'PASS': 0, 'FAIL': 0, 'FINDING': 0, 'NOTE': 0}
    failed, done, broke = [], False, []
    for line in Path(log).read_text(encoding='utf-8', errors='replace').splitlines():
        found = LINE.search(line)
        if found:
            counts[found.group(2)] += 1
            if found.group(2) in ('FAIL', 'FINDING'):
                failed.append(line.strip())
        done = done or END in line
        if FAILED in line:
            broke.append(line.strip())
    return {'done': done, 'counts': counts, 'failed': failed, 'plan_failed': broke}


def play(session, number, plan, deadline, environ=os.environ):
    """One game, ``number`` its name, on the plan; its summary."""
    plan_file = session.folder / 'single-{}.plan'.format(number)
    plan_file.write_text('\n'.join(plan) + '\n', encoding='utf-8')
    argv, at, cwd = session.command('client')
    command = alone(argv, at, plan_file)
    launcher, desktop = environ.get('WB_DESKTOP_LAUNCHER'), environ.get('WB_DESKTOP')
    if launcher and desktop:
        command = [sys.executable, '-I', launcher, '--desktop', desktop, '--'] + command
    (cwd / 'java-tmp').mkdir(parents=True, exist_ok=True)
    log = session.folder / 'single-{}-client.log'.format(number)
    started = time.monotonic()
    with log.open('w', encoding='utf-8') as stream:
        process = subprocess.Popen(command, cwd=cwd, stdin=subprocess.DEVNULL, stdout=stream, stderr=subprocess.STDOUT)
        try:
            code = process.wait(timeout=deadline)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()
            code = None
    result = summary(log)
    result.update(game=number, plan=str(plan_file), log=str(log), exit=code, timed_out=code is None,
                  seconds=round(time.monotonic() - started, 1), desktop=desktop or None)
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('game', choices=['place', 'verify'])
    parser.add_argument('--place', type=Path, default=ROOT / 'lab/tours/kinds-place.json')
    parser.add_argument('--verify', type=Path, default=ROOT / 'lab/tours/kinds-verify.json')
    parser.add_argument('--deadline', type=int, default=420, help='seconds the game may take')
    args = parser.parse_args(argv)
    try:
        session = Session.from_environment()
        world = session.command('client')[2] / 'saves' / WORLD
        if args.game == 'place' and world.exists():
            shutil.rmtree(world)
        if args.game == 'verify' and not world.is_dir():
            raise SessionError('the instance has no world {}: play the place game on it first'.format(world))
    except SessionError as error:
        print('kinds_single: ' + str(error), file=sys.stderr)
        return 2
    setup = (session.launch.get('tour') or {}).get('setup') or ()
    plan = plans(views(args.place), views(args.verify), session.receipt['player']['name'], setup)[args.game]
    game = play(session, args.game, plan, args.deadline)
    ok = game['done'] and not game['failed'] and not game['plan_failed']
    write_json(session.folder / 'single-{}.json'.format(args.game),
               {'schema': 'cubature.lab.kinds-single/2', 'ok': ok, 'world': str(world), **game})
    print('{game}: done={done} exit={exit} {counts} in {seconds} s'.format(**game), flush=True)
    for line in game['failed'] + game['plan_failed']:
        print(line, flush=True)
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())
