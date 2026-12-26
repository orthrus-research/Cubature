"""Phase 6.0's unit-mismatch probe: a cube saved apart from its column, the server killed, and the world inspected.

Each trial starts an owned server that runs the lab's LabUnitMismatch (cubiclab unit-mismatch), kills it as soon as the
probe reports ready, then starts a new server that inspects the same world (cubiclab unit-inspect). The forced trial
saves, per site, exactly the records its case names, and is inspected twice: after the reload, and after a clean save
and a second start, to see whether the harm lasts. The natural trials leave saving to the ordinary autosave and kill
at the end of a window in which every site changed once, to see how often a kill finds a site's records apart; the unload trials also let each site go once it changed, so
that its cubes and then its column save as they unload.
An owned-process kill: the OS and its page cache stay alive, so this is no power-loss test.

The probe fails when a site's records came apart (split_gate): a build that saves a cube and its column apart fails
it, and its result.json still holds the measurement."""
import json
from pathlib import Path
import queue
import re
import shutil
import time

READY_TIMEOUT = 900
INSPECT_TIMEOUT = 600


def await_unit(lab_process, messages, server, marker, timeout):
    """The probe's next line with marker, or a RuntimeError on its FAIL line."""
    deadline = time.monotonic() + timeout
    while True:
        line = lab_process.await_line(messages, 'CUBICLAB_UNIT_', [server], max(1, deadline - time.monotonic()))
        if 'CUBICLAB_UNIT_RESULT' in line and ' FAIL' in line: raise RuntimeError(line.strip())
        if marker in line: return line.strip()


def trial_plan(args):
    """The (trial id, mode, trial number) of each trial: the forced one first, then the natural and unload ones."""
    plan = [] if args.unit_skip_forced else [(args.crash_id + '-forced', 'forced', 0)]
    plan += [(f'{args.crash_id}-natural-{n}', 'natural', n) for n in range(args.unit_natural_trials)]
    plan += [(f'{args.crash_id}-unload-{n}', 'unload', n) for n in range(getattr(args, 'unit_unload_trials', 0))]
    return plan


def summarize(trials):
    """Per case, how many sites were harmed after the reload (and after the restart, where inspected)."""
    cases = {}
    for trial in trials:
        for label, inspection in trial.get('inspections', {}).items():
            for site in inspection.get('sites', []):
                key = site['name'] if trial['mode'] == 'forced' else trial['mode'] + '-' + site['change'].lower()
                row = cases.setdefault(key, {'mode': trial['mode'], 'change': site['change'], 'saved': site['saved']})
                after = site['after']
                bucket = row.setdefault(label, {'sites': 0, 'harmed': 0, 'heightMapWrongCells': 0,
                                                'interiorSkyLightWrong': 0, 'interiorRainWrong': 0})
                bucket['sites'] += 1
                bucket['harmed'] += 1 if after.get('harmed') else 0
                for field in ('heightMapWrongCells', 'interiorSkyLightWrong', 'interiorRainWrong'):
                    bucket[field] += int(after.get(field, 0))
                if trial['mode'] != 'forced' and label == 'reload':
                    ages = row.setdefault('harmedAgesTicks', []), row.setdefault('cleanAgesTicks', [])
                    ready = trial['ready']['readyAtTick']
                    (ages[0] if after.get('harmed') else ages[1]).append(ready - site['changeTick'])
    return cases


def split_gate(trials):
    """What fails the probe: a site whose height map or precipitation height disagrees with its blocks after the
    reload, which is a cube and its column on disk apart (the height map is the column's, the blocks are the cubes').
    A site harmed only in its light, with heights that agree, is listed apart and does not fail it.

    With design F a build heals such a pair as it loads, and the sites then look whole; so a trial this build ran on a
    fresh world also fails on any heal (surfaceHeals), which only a cube and column saved apart cause there. A world an
    earlier run or another build left (--unit-inspect-only) is expected to heal."""
    split, light, heals = [], [], []
    for trial in trials:
        for label, inspection in trial.get('inspections', {}).items():
            if not trial.get('inspectOnly') and inspection.get('surfaceHeals', 0):
                heals.append(f"{trial['id']}/{label} ({inspection['surfaceHeals']} cubes)")
            for site in inspection.get('sites', []):
                after, where = site.get('after', {}), f"{trial['id']}/{label}/{site['name']}"
                if after.get('heightMapWrongCells', 0) or after.get('precipitationWrongCells', 0): split.append(where)
                elif after.get('harmed'): light.append(where)
    return {'splitSites': split, 'lightOnlySites': light, 'healedOnFreshWorld': heals, 'passed': not split and not heals}


def level_name(server_dir):
    """The world folder a server folder plays, by its server.properties."""
    for line in (server_dir / 'server.properties').read_text(encoding='utf-8').splitlines():
        if line.startswith('level-name='):
            name = line.split('=', 1)[1].strip()
            if not re.fullmatch('[A-Za-z0-9_-]{1,64}', name): raise ValueError('Unexpected level-name: ' + name)
            return name
    return 'world'


def bring_trial(source, server_dir, trial_id):
    """Copies the world of an earlier run's server folder over this session's world, and the trial's ready.json:
    the files another build left, opened here by this one. Only this session's own server folder is written."""
    name = level_name(server_dir)
    world, old_world = server_dir / name, source / level_name(source)
    record = source / 'cubiclab-unit-mismatch' / trial_id / 'ready.json'
    if not (old_world / 'level.dat').is_file() or not record.is_file():
        raise ValueError('No world or no ready.json for ' + trial_id + ' in ' + str(source))
    fixture = server_dir / 'cubiclab-unit-mismatch' / trial_id
    if fixture.exists(): raise ValueError('The trial is already in this server folder: ' + str(fixture))
    if world.exists(): shutil.rmtree(world)
    shutil.copytree(old_world, world, ignore=shutil.ignore_patterns('session.lock', 'regions.lock'))
    fixture.mkdir(parents=True)
    shutil.copy2(record, fixture / 'ready.json')


def run(args, *, load):
    import lab_files
    import lab_input_snapshot
    import lab_instance
    import lab_process
    if not args.crash_id or not re.fullmatch('[a-z0-9-]{1,32}', args.crash_id):
        raise ValueError('unit-mismatch requires a --crash-id of up to 32 of [a-z0-9-]')
    target, manifest = load(args)
    server_dir = Path(manifest['server'])
    evidence = target / 'runs' / ('unit-mismatch-' + args.crash_id)
    evidence.mkdir(parents=True, exist_ok=False)
    result = {'schema': 1, 'passed': False, 'trials': [], 'inputHashesBeforeLaunch': lab_instance.record_inputs(manifest),
              'scope': 'Owned-process kill after the probe chose what reached the disk; OS and page cache stay alive. '
                       'Server only: no client or renderer.'}
    result['preLaunchInputSnapshots'] = lab_input_snapshot.retain_prelaunch_inputs(
        manifest, result['inputHashesBeforeLaunch'], evidence)

    def phase(directory, command, marker, timeout, *, kill):
        directory.mkdir()
        messages = queue.Queue(); server = None; row = {'command': command, 'passed': False}
        try:
            _, current = load(args)
            server = lab_process.spawn(lab_process.argv(current, False), server_dir, directory / 'server.log', messages,
                                       lifecycle_role='server')
            lab_process.write_process_receipt(directory, server)
            lab_process.await_line(messages, 'Done (', [server], 300)
            lab_process.capture_process_endpoint(directory, server, 'ready')
            lab_process.send(server, command)
            row['receipt'] = await_unit(lab_process, messages, server, marker, timeout)
            lab_process.capture_process_endpoint(directory, server, 'endBeforeQuit')
            if kill:
                if server.poll() is not None: raise RuntimeError('Server exited before the controller killed it')
                row['controllerKilledPid'] = server.pid
                row['lifecycleEndReason'] = 'Intentional owned-process kill once the probe reported ready'
                server.kill(); server.wait(timeout=20)
                row['passed'] = server.returncode != 0
            else:
                lab_process.send(server, 'save-all flush'); lab_process.send(server, 'stop'); server.wait(timeout=120)
                row['passed'] = server.returncode == 0
        finally:
            if server is not None:
                if server.poll() is None:
                    try: lab_process.send(server, 'stop'); server.wait(timeout=30)
                    except Exception: server.kill(); server.wait(timeout=20)
                row['exitCode'] = server.returncode
                lab_process.retain_process_lifecycles(directory, [server], row)
                lab_files.write_json(directory / 'result.json', row)
        if not row['passed']: raise RuntimeError('Phase failed: ' + command)
        return row

    inspect_only = getattr(args, 'unit_inspect_only', None)
    try:
        if inspect_only:
            # A trial an earlier run left: its ready.json is in the world's server folder; only a new inspection runs.
            if not re.fullmatch('[a-z0-9-]{1,48}', inspect_only) or not re.fullmatch('[a-z0-9-]{1,24}', args.unit_label):
                raise ValueError('--unit-inspect-only takes a trial id, --unit-label a label, of [a-z0-9-]')
            fixture = server_dir / 'cubiclab-unit-mismatch' / inspect_only
            source = getattr(args, 'unit_from', None)
            if source is not None:
                bring_trial(Path(source), server_dir, inspect_only)
            ready = json.loads((fixture / 'ready.json').read_text(encoding='utf-8'))
            folder = evidence / inspect_only; folder.mkdir()
            mode = 'forced' if inspect_only.endswith('-forced') else 'natural'
            trial = {'id': inspect_only, 'mode': mode, 'phases': {}, 'inspections': {}, 'ready': ready, 'inspectOnly': True}
            result['trials'].append(trial)
            label = args.unit_label
            trial['phases'][label] = phase(folder / label, f'cubiclab unit-inspect {inspect_only} {label}',
                                           f'CUBICLAB_UNIT_INSPECTED id={inspect_only} label={label}', INSPECT_TIMEOUT,
                                           kill=False)
            path = fixture / f'inspect-{label}.json'
            trial['inspections'][label] = json.loads(path.read_text(encoding='utf-8'))
            shutil.copy2(path, folder / path.name)
            print(f"UNIT_MISMATCH {inspect_only}: {label} harmed={trial['inspections'][label]['harmedSites']}", flush=True)
        for trial_id, mode, number in ([] if inspect_only else trial_plan(args)):
            folder = evidence / trial_id; folder.mkdir()
            fixture = server_dir / 'cubiclab-unit-mismatch' / trial_id
            trial = {'id': trial_id, 'mode': mode, 'phases': {}, 'inspections': {}}
            result['trials'].append(trial)
            command = (f'cubiclab unit-mismatch {trial_id} {mode} {args.unit_seed + number} '
                       f'{args.unit_window} {args.unit_sites} {number}')
            trial['phases']['crash'] = phase(folder / 'crash', command, 'CUBICLAB_UNIT_READY id=' + trial_id,
                                             READY_TIMEOUT, kill=True)
            trial['ready'] = json.loads((fixture / 'ready.json').read_text(encoding='utf-8'))
            shutil.copy2(fixture / 'ready.json', folder / 'ready.json')
            labels = ['reload', 'restart'] if mode == 'forced' else ['reload']
            for label in labels:
                trial['phases'][label] = phase(folder / label, f'cubiclab unit-inspect {trial_id} {label}',
                                               f'CUBICLAB_UNIT_INSPECTED id={trial_id} label={label}', INSPECT_TIMEOUT,
                                               kill=False)
                path = fixture / f'inspect-{label}.json'
                trial['inspections'][label] = json.loads(path.read_text(encoding='utf-8'))
                shutil.copy2(path, folder / path.name)
            print(f'UNIT_MISMATCH {trial_id}: ' + ', '.join(
                f"{label} harmed={trial['inspections'][label]['harmedSites']}" for label in labels), flush=True)
        result['cases'] = summarize(result['trials'])
        result['gate'] = gate = split_gate(result['trials'])
        if gate['lightOnlySites']:
            print('UNIT_MISMATCH light only, heights agree: ' + ', '.join(gate['lightOnlySites']), flush=True)
        if gate['splitSites']:
            raise RuntimeError('A cube and its column came apart at ' + ', '.join(gate['splitSites']))
        if gate['healedOnFreshWorld']:
            raise RuntimeError('Cubes saved apart from their column were healed on load in a fresh world: '
                               + ', '.join(gate['healedOnFreshWorld']))
        result['passed'] = True
    except Exception as error:
        result['failure'] = str(error); raise
    finally:
        lab_files.write_json(evidence / 'result.json', result)
    print(evidence / 'result.json', flush=True)
    print('UNIT_MISMATCH_RESULT PASS', flush=True)
    return 0
