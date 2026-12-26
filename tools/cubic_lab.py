#!/usr/bin/env python3
"""Run the optional cube lab's native scenarios and bulk jobs in a Workbench driver session. Python 3.11+.

Workbench builds the instance, holds the GPU lease and runs the launch's driver (wb play cubature:lab --driver run,
from [launch.lab] in project.toml); this runner owns the native server and client it starts from the instance's
receipt (lab_session) and keeps every result in the session folder. run measures on a fresh copy of the instance. A
caller that prepares its own instance, as Riven's drivers do, passes its preparation boundary to run and survey.

Options a launch's fixed driver command cannot carry go in LAB_DRIVER_ARGS, split like a shell line."""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import queue
import re
import shutil
import subprocess
import sys
import time
import uuid
from native_workload_guard import JavaWorkloadGuard
from lab_files import sha, write_json
from lab_storage_crash import BOUNDARIES as CRASH_BOUNDARIES
from lab_input_snapshot import retain_prelaunch_inputs
from lab_instance import record_inputs
from lab_process import (PLAYER, argv, await_line, capture_process_endpoint, retain_process_lifecycles, send, spawn,
                         write_process_receipt)
from lab_profiles import (tracks_native_memory, validate_jvm_capture, validate_view_distance_capture,
                          validate_view_distance_inputs)
import lab_workload

# Input hashes a pregeneration compares before and after its native work.
PREGENERATION_INPUTS = ('mods', 'controllerSources', 'generationInputsSha256')


DRIVER_ARGS_ENV = 'LAB_DRIVER_ARGS'


def native_memory_summaries(manifest, evidence, scenario, processes):
    """Once a scenario has reported, each process's memory as the JVM and Windows see it: the NMT
    summary, the JVM's tagged address-space map, VMMap's CSV where Sysinternals VMMap is on PATH, and
    the account joining them (lab_memory). Diagnostics only: a failed step never fails the capture."""
    tool = Path(manifest['java']).with_name('jcmd.exe' if os.name == 'nt' else 'jcmd')
    vmmap = shutil.which('vmmap.exe' if os.name == 'nt' else 'vmmap')
    for side, process in processes.items():
        stem = evidence / f'{scenario}-{side}'
        steps = [(f'{stem}-native-memory.txt', [str(tool), str(process.pid), 'VM.native_memory', 'summary', 'scale=MB']),
                 (f'{stem}-system-map.txt', [str(tool), str(process.pid), 'System.map'])]
        for path, command in steps:
            try:
                with open(path, 'w', encoding='utf-8') as log:
                    subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, timeout=60, check=False)
            except (OSError, subprocess.TimeoutExpired): pass
        if not vmmap: continue
        try:
            subprocess.run([vmmap, '-accepteula', '-p', str(process.pid), f'{stem}-vmmap.csv'],
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=120, check=False)
            lab_memory_account(stem)
        except (OSError, ValueError, subprocess.TimeoutExpired): pass


def lab_memory_account(stem):
    import lab_memory
    result = lab_memory.account_files(f'{stem}-native-memory.txt', f'{stem}-system-map.txt', f'{stem}-vmmap.csv')
    Path(f'{stem}-memory-account.json').write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')


def selected_scenarios(args, manifest):
    workload = manifest.get('benchmarkWorkload', {}).get('value')
    scenarios = args.scenarios.split(',') if args.scenarios else (workload['scenarios'].get(args.phase, []) if workload else (
        ['idle','generate','lighting-snapshot','resident','save','horizontal','vertical'] if args.phase == 'write' else ['idle','load-sync','load-async','resident']))
    if not scenarios or any(not lab_workload.scenario_valid(n) for n in scenarios): raise ValueError('No valid scenarios selected for this phase')
    if any(n in {'storage-fault-matrix','storage-content-write','storage-content-read','storage-two-worlds'} for n in scenarios) and manifest.get('labProperties',{}).get('cubiclab.storageDiagnostics')!='true':
        raise ValueError('Storage fault/content fixtures require a fresh --storage-diagnostics preparation')
    if 'route' in scenarios and (not workload or 'route' not in workload): raise ValueError('route requires a prepared workload')
    return scenarios


def run(args, *, load, prime_lab=None, select=None, record=None, retain=None, validate=None):
    """Run the selected scenarios natively and retain their evidence. The caller passes its preparation
    boundary: load returns (target, manifest), the session folder evidence goes under and the lab's
    record of the instance (lab_session); prime_lab primes the instance, select names the scenarios,
    record hashes the inputs before launch, retain keeps their proofs and validate checks each capture.
    All but load default to this lab's own."""
    prime_lab, select = prime_lab or (lambda unused: None), select or selected_scenarios
    record, retain = record or record_inputs, retain or retain_prelaunch_inputs
    validate = validate or lab_workload.validate_capture
    from lab_storage_evidence import lifecycle_names, retain_lifecycle
    target, prepared = load(args)
    scenarios = select(args, prepared)
    guard = JavaWorkloadGuard()
    guard.observe()
    preflight = target / 'runs' / ('java-workload-preflight-' + uuid.uuid4().hex + '.json')
    write_json(preflight, guard.report())
    guard.require_clean()
    prime_lab(args)
    target, manifest = load(args)
    server_dir, client_dir = Path(manifest['server']), Path(manifest['client'])
    lifecycle_before = lifecycle_names(server_dir)
    phase = args.phase
    if phase == 'write' and (server_dir / 'riven-dev/level.dat').exists(): raise RuntimeError('Write requires a fresh world')
    if phase == 'read' and not (server_dir / 'riven-dev/level.dat').exists(): raise RuntimeError('Read requires a saved fixture')
    evidence = target / 'runs' / phase
    evidence.mkdir(parents=True, exist_ok=False)
    server_messages, client_messages = queue.Queue(), queue.Queue()
    processes = []; result = {'schema': 1, 'phase': phase, 'passed': False, 'scenarios': [], 'jfr': args.jfr,
        'inputHashesBeforeLaunch': record(manifest)}
    result['scenarioSequence'] = scenarios
    result['javaWorkloadPreflight'] = {'path':str(preflight), 'sha256':sha(preflight)}
    if manifest.get('benchmarkWorkload'):
        result['benchmarkWorkload'] = {k: manifest['benchmarkWorkload'][k] for k in ['schema','id','seed','sha256']}
    result['preLaunchInputSnapshots'] = retain(manifest, result['inputHashesBeforeLaunch'], evidence)
    server_jfr_settings = None
    if getattr(args, 'server_jfr_settings', None):
        server_jfr_settings = evidence / 'server-settings.jfc'
        shutil.copy2(args.server_jfr_settings, server_jfr_settings)
        result['serverJfrSettings'] = {'source': str(args.server_jfr_settings.resolve()),
            'retained': str(server_jfr_settings), 'sha256': sha(server_jfr_settings),
            'scope': 'Diagnostic method tracing can change timings; not performance acceptance'}
    client_jfr_settings = None
    if getattr(args, 'client_jfr_settings', None):
        client_jfr_settings = evidence / 'client-settings.jfc'
        shutil.copy2(args.client_jfr_settings, client_jfr_settings)
        result['clientJfrSettings'] = {'source': str(args.client_jfr_settings.resolve()),
            'retained': str(client_jfr_settings), 'sha256': sha(client_jfr_settings),
            'scope': 'Diagnostic method tracing can change timings; not performance acceptance'}
    try:
        guard.start()
        server_command = argv(manifest, False, evidence / 'server.jfr' if args.jfr else None, server_jfr_settings)
        server = spawn(server_command, server_dir, evidence / 'server.log', server_messages, lifecycle_role='server', workload_guard=guard); processes.append(server)
        write_process_receipt(evidence, server)
        await_line(server_messages, 'Done (', processes, 240, workload_guard=guard)
        capture_process_endpoint(evidence, server, 'ready')
        client_command = argv(manifest, True, evidence / 'client.jfr' if args.jfr else None, client_jfr_settings)
        client = spawn(client_command, client_dir, evidence / 'client.log', client_messages, lifecycle_role='client', workload_guard=guard); processes.append(client)
        write_process_receipt(evidence, client)
        await_line(server_messages, PLAYER + ' joined the game', processes, 240, workload_guard=guard)
        await_line(client_messages, 'CUBICLAB_CLIENT_VIEW screen=none', processes, 45, workload_guard=guard)
        capture_process_endpoint(evidence, client, 'ready')
        print('Real native client joined the loopback server.', flush=True)
        for scenario in scenarios:
            start_request = {'scenario': scenario, 'requestedUtc': datetime.now(timezone.utc).isoformat(),
                             'timeoutSeconds': args.scenario_start_timeout, 'acknowledged': False}
            result.setdefault('scenarioStartRequests', []).append(start_request)
            request_started = time.monotonic()
            try:
                send(server, 'cubiclab run ' + scenario)
                started = await_line(server_messages, 'CUBICLAB_STARTED', processes,
                                     args.scenario_start_timeout, workload_guard=guard)
                if 'scenario=' + scenario not in started.split():
                    raise RuntimeError('Unexpected scenario acknowledgement: ' + started.strip())
                start_request.update(acknowledged=True, receipt=started.strip(),
                                     acknowledgedUtc=datetime.now(timezone.utc).isoformat())
            finally:
                start_request['waitSeconds'] = time.monotonic() - request_started
            run_id = re.search(r'runId=([0-9a-f-]{36})', started)[1]
            start_request['runId'] = run_id
            view_timeout = int(manifest.get('labProperties', {}).get('cubiclab.fullViewTimeoutSeconds', '840'))
            ended = await_line(server_messages, 'CUBICLAB_SERVER_RESULT runId=' + run_id, processes,
                               manifest['benchmarkWorkload']['value'].get('timeoutSeconds',840)+90 if manifest.get('benchmarkWorkload') else
                               view_timeout + 90 if scenario == 'full-view' else
                               int(manifest.get('labProperties',{}).get('cubiclab.streamTicks','240')) * .15 + 90 if scenario in ('horizontal','vertical') else
                               210, workload_guard=guard)
            if ' PASS' not in ended: raise RuntimeError('Scenario failed: ' + ended.strip())
            client_wait_started=time.monotonic()
            try:
                await_line(server_messages, 'CUBICLAB_CLIENT_RESULT runId=' + run_id, processes, args.client_report_timeout, workload_guard=guard)
            except TimeoutError:
                diagnostic_tool=Path(manifest['java']).with_name('jcmd.exe' if os.name=='nt' else 'jcmd')
                for name,arguments in [('client-timeout-threads.txt',['Thread.print']),('client-timeout-jfr.txt',['JFR.dump','filename='+str(evidence/'client-timeout.jfr')])]:
                    try:
                        with (evidence/name).open('w',encoding='utf-8') as diagnostic_log:
                            subprocess.run([str(diagnostic_tool),str(client.pid),*arguments],stdout=diagnostic_log,stderr=subprocess.STDOUT,timeout=20,check=False)
                    except (OSError,subprocess.TimeoutExpired):pass
                raise
            if tracks_native_memory(manifest):
                native_memory_summaries(manifest, evidence, scenario, {'server': server, 'client': client})
            server_data = json.loads((server_dir / 'cubiclab-results' / run_id / 'server.json').read_text())
            client_data = json.loads((client_dir / 'cubiclab-results' / run_id / 'client.json').read_text())
            validate_view_distance_capture(manifest, server_data, client_data)
            validate_jvm_capture(server_data, client_data, manifest)
            from lab_storage_evidence import validate_complete_ticks, validate_codec2
            validate_complete_ticks(manifest,server_data)
            validate_codec2(server_data)
            validate(manifest, server_data, client_data)
            if 'seed' in manifest and server_data.get('worldSeed') != manifest['seed']:
                raise RuntimeError('Native world seed differs from preparation')
            if not client_data['frameIntervals']['count']: raise RuntimeError('No real rendered frames captured')
            if client_data['framesWithGui']: raise RuntimeError('A GUI covered the world during measurement; preserve this run and resolve first-use setup')
            if client_data.get('framesWithOverlay',0) or client_data.get('overlayProbeFailure'):
                raise RuntimeError('A known title/arrival overlay covered measurement or could not be observed; retain this failed capture')
            if scenario in ('horizontal', 'vertical') and not client_data['packets']['cubeCount']:
                raise RuntimeError('Streaming test received no cubes')
            row = {'scenario': scenario, 'runId': run_id, 'server': server_data, 'client': client_data,
                   'scenarioStartRequest': dict(start_request),
                   'clientReportTimeoutSeconds':args.client_report_timeout,'clientReportWaitSeconds':time.monotonic()-client_wait_started}
            result['scenarios'].append(row)
            # Retain raw chronology from both JVMs, without moving timed writes into the capture.
            for side, directory in [('server', server_dir), ('client', client_dir)]:
                source = directory / 'cubiclab-results' / run_id
                for path in [*source.glob('*.csv'), *source.glob('*-route-camera.json')]:
                    destination = evidence / 'raw' / run_id / side / path.name
                    destination.parent.mkdir(parents=True, exist_ok=True)
                    shutil.copy2(path, destination)
            print(f'{scenario}: PASS; {"complete server tick" if "completeServerTicks" in server_data else "Forge-event tick"} p95={server_data.get("completeServerTicks",server_data["serverTicks"])["p95Ms"]:.2f} ms, '
                  f'frame p95={client_data["frameIntervals"]["p95Ms"]:.2f} ms, cubes={client_data["packets"]["cubeCount"]}', flush=True)
        for process in processes: capture_process_endpoint(evidence, process, 'endBeforeQuit')
        send(server, 'tp ' + PLAYER + ' 0 80 0'); time.sleep(2)
        send(server, 'cubiclab quit'); client.wait(timeout=45)
        send(server, 'save-all'); send(server, 'stop'); server.wait(timeout=90)
        result['clientExitCode'] = client.returncode; result['serverExitCode'] = server.returncode
        result['passed'] = client.returncode == 0 and server.returncode == 0
    except Exception as error:
        result['failure'] = str(error)
        raise
    finally:
        try: guard.close()
        except Exception as error: guard.issue('observer-close-failed', str(error))
        result['hostWorkloadGuard'] = guard.report()
        if not result['hostWorkloadGuard']['passed']:
            result['passed'] = False
            result.setdefault('failure', 'Java workload guard excluded the native timing run')
        for process in processes: capture_process_endpoint(evidence, process, 'endBeforeQuit')
        if processes and processes[0].poll() is None:
            try:
                send(processes[0], 'cubiclab cancel'); time.sleep(.15)
                send(processes[0], 'cubiclab quit'); send(processes[0], 'save-all'); send(processes[0], 'stop')
                processes[0].wait(timeout=45)
            except (OSError, subprocess.TimeoutExpired): pass
        for process in reversed(processes):
            if process.poll() is None:
                process.terminate()
                try: process.wait(timeout=15)
                except subprocess.TimeoutExpired: process.kill(); process.wait()
        retain_process_lifecycles(evidence, processes, result)
        retain_incomplete_scenarios(result, server_dir, client_dir, evidence)
        result['storageLifecycleFiles'] = retain_lifecycle(server_dir, lifecycle_before, evidence)
        write_json(evidence / 'result.json', result)
    print(evidence / 'result.json')
    return 0 if result['passed'] else 1


def retain_incomplete_scenarios(result, server_dir, client_dir, evidence):
    """Keep failed/partial reports without adding them to validated scenarios."""
    completed_ids = {row['runId'] for row in result['scenarios']}
    incomplete = []
    for request in result.get('scenarioStartRequests', []):
        run_id = request.get('runId')
        if not run_id or run_id in completed_ids:
            continue
        row = {'scenario': request['scenario'], 'runId': run_id,
               'validationStatus': 'incomplete-or-failed', 'readErrors': []}
        for side, directory in [('server', server_dir), ('client', client_dir)]:
            source = directory / 'cubiclab-results' / run_id
            try:
                path = source / (side + '.json')
                if path.is_file():
                    row[side] = json.loads(path.read_text(encoding='utf-8'))
                for path in [*source.glob('*.json'), *source.glob('*.csv')]:
                    destination = evidence / 'raw' / run_id / side / path.name
                    destination.parent.mkdir(parents=True, exist_ok=True)
                    shutil.copy2(path, destination)
            except (OSError, ValueError) as error:
                row['readErrors'].append(side + ': ' + str(error))
        incomplete.append(row)
    result['incompleteScenarios'] = incomplete


def survey(args, *, load, prime_lab=None, record=None, retain=None):
    """Resume an explicitly bounded native pregeneration job on a session's instance. The caller passes
    load, prime_lab, record and retain, as for run."""
    prime_lab = prime_lab or (lambda unused: None)
    record, retain = record or record_inputs, retain or retain_prelaunch_inputs
    operation = getattr(args, 'native_operation', 'pregenerate')
    if operation != 'pregenerate': raise ValueError('Unsupported native bulk operation')
    terrain = operation == 'pregenerate'
    prefix = 'CUBICLAB_PREGEN_' if terrain else 'CUBICLAB_SURVEY_'
    prime_lab(args)
    target, manifest = load(args)
    evidence = target / 'runs' / (operation + '-' + args.survey_id + '-' + uuid.uuid4().hex[:8])
    evidence.mkdir(parents=True, exist_ok=False)
    messages = queue.Queue(); processes = []
    result = {'passed': False, 'inputHashesBeforeLaunch': record(manifest),
              'scope': ('Native LIGHT/save/unload job; independent saved coverage and client inspection remain separate.' if terrain else 'Native generated and saved cubes; population/lighting and settled gameplay costs are separate.')}
    if terrain:
        missing = [key for key in PREGENERATION_INPUTS if key not in result['inputHashesBeforeLaunch']]
        if missing: raise ValueError('Pregeneration input record lacks ' + ', '.join(missing) + '; nothing was launched')
        result['preLaunchInputSnapshots'] = retain(manifest, result['inputHashesBeforeLaunch'], evidence)
    try:
        command = argv(manifest, False, evidence / 'server.jfr' if args.jfr else None)
        server = spawn(command, Path(manifest['server']), evidence / 'server.log', messages); processes.append(server)
        write_json(evidence / 'server-process.json', {'pid': server.pid, 'command': command})
        await_line(messages, 'Done (', processes, 300)
        send(server, f'cubiclab {operation} {args.survey_id} {args.survey_origin_x} {args.survey_origin_z} {args.survey_width} {args.survey_height} {args.survey_max_columns}')
        await_line(messages, prefix + 'STARTED', processes, 30)
        started = time.monotonic(); last_progress = started
        while True:
            try: line = messages.get(timeout=1)
            except queue.Empty:
                if server.poll() is not None: raise RuntimeError('Native survey server exited')
                if time.monotonic()-last_progress > 900: raise TimeoutError('No durable survey progress for 15 minutes')
                continue
            if line is None: continue
            plain = re.sub(r'\x1b\[[0-9;]*m', '', line)
            if prefix + 'PROGRESS' in plain:
                last_progress=time.monotonic(); print(plain.strip(),flush=True)
            if prefix + 'RESULT' in plain:
                result['receipt']=plain.strip()
                if ' PASS ' not in plain: raise RuntimeError(plain.strip())
                break
        result['seconds']=time.monotonic()-started
        if terrain:
            result['inputHashesAfterWork'] = record(manifest)
            for key in PREGENERATION_INPUTS:
                if result['inputHashesBeforeLaunch'][key] != result['inputHashesAfterWork'][key]:
                    raise RuntimeError('Pregeneration inputs changed during native work: ' + key)
        send(server,'save-all');send(server,'stop');server.wait(timeout=180)
        result['serverExitCode']=server.returncode;result['passed']=server.returncode==0
        result['surveyDirectory']=str(Path(manifest['server'])/('cubiclab-pregeneration' if terrain else 'cubiclab-surveys')/args.survey_id)
        if terrain:
            checkpoint = json.loads((Path(result['surveyDirectory'])/'checkpoint.json').read_text())
            result['mapComplete'] = checkpoint['complete']
            result['committedColumns'] = checkpoint['committedColumns']
    except Exception as error:
        result['failure']=str(error);raise
    finally:
        if processes and processes[0].poll() is None:
            try:
                send(processes[0],'cubiclab cancel');send(processes[0],'stop');processes[0].wait(timeout=180)
            except (OSError,subprocess.TimeoutExpired):pass
        for process in processes:
            if process.poll() is None: process.terminate();process.wait(timeout=20)
        write_json(evidence/'result.json',result)
    print(evidence/'result.json',flush=True)
    return 0 if result['passed'] else 1


def session_lab(args):
    """A fresh copy of the session's instance and the lab's record of it, with the options' workload and lab
    properties set up: what run and storage-crash work on."""
    import lab_session
    session = lab_session.Session.from_environment().copy()
    manifest = session.manifest()
    validate_view_distance_inputs(manifest)
    properties = {}
    if args.workload:
        workload = lab_workload.validate(json.loads(args.workload.read_text(encoding='utf-8')))
        if manifest.get('seed') != workload['seed']:
            raise ValueError(f"The workload's seed {workload['seed']} is not the instance's {manifest.get('seed')}")
        for side in ['server', 'client']:
            identity = lab_workload.install(workload, manifest[side])
        manifest['benchmarkWorkload'] = identity
        properties.update({'cubiclab.workload': lab_workload.RELATIVE_PATH, 'cubiclab.tickTimer': 'complete-v1'})
    if args.storage_diagnostics:
        properties['cubiclab.storageDiagnostics'] = 'true'
    for item in args.property or []:
        name, separator, value = item.partition('=')
        if not separator or not re.fullmatch(r'[A-Za-z0-9_.]+', name):
            raise ValueError('--property takes name=value: ' + item)
        properties[name] = value
    manifest['labProperties'] = properties
    manifest['modHashes'] = session.mod_hashes()
    lab_session.write_record(session, 'lab.json', manifest)
    return session, manifest


def main(argv=None):
    import shlex
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('command', choices=['run', 'storage-crash', 'unit-mismatch'])
    parser.add_argument('--crash-id', help='storage-crash: a new bounded identity for the fixture (default: the session id)')
    parser.add_argument('--crash-boundary', choices=list(CRASH_BOUNDARIES))
    parser.add_argument('--unit-natural-trials', type=int, default=3, choices=range(0, 17), metavar='0..16',
                        help='unit-mismatch: natural trials after the forced one')
    parser.add_argument('--unit-unload-trials', type=int, default=3, choices=range(0, 17), metavar='0..16',
                        help='unit-mismatch: unload trials after the natural ones')
    parser.add_argument('--unit-window', type=int, default=1200, choices=range(20, 72001), metavar='20..72000',
                        help='unit-mismatch: ticks in which each natural site changes once before the kill')
    parser.add_argument('--unit-sites', type=int, default=16, choices=range(1, 65), metavar='1..64',
                        help='unit-mismatch: sites per natural or unload trial')
    parser.add_argument('--unit-seed', type=int, default=20261220, help='unit-mismatch: seed of the change ticks')
    parser.add_argument('--unit-skip-forced', action='store_true', help='unit-mismatch: natural trials only')
    parser.add_argument('--unit-inspect-only', metavar='TRIAL',
                        help='unit-mismatch: inspect a trial an earlier run (perhaps another build) left in this world, '
                             'and run no trial')
    parser.add_argument('--unit-label', default='heal', help='unit-mismatch: the label of an --unit-inspect-only inspection')
    parser.add_argument('--unit-from', type=Path,
                        help='unit-mismatch: with --unit-inspect-only, the server folder of the run that left the trial '
                             '(perhaps of another build): its world and the trial\'s ready.json are copied in first')
    parser.add_argument('--phase', choices=['write', 'read'], default='write')
    parser.add_argument('--scenarios', help='Comma-separated scenario override; prerequisites still apply')
    parser.add_argument('--workload', type=Path, help='A workload file (lab_workload), installed on both sides')
    parser.add_argument('--storage-diagnostics', action='store_true', help='Storage spans; storage-crash needs them')
    parser.add_argument('--property', action='append', help='A lab JVM property name=value for both sides')
    parser.add_argument('--jfr', action='store_true')
    parser.add_argument('--server-jfr-settings', type=Path,
                        help='Opt-in server diagnostic JFC for run --jfr; retained and hashed.')
    parser.add_argument('--client-jfr-settings', type=Path,
                        help='Opt-in client diagnostic JFC for run --jfr; retained and hashed.')
    parser.add_argument('--client-report-timeout',type=int,default=30,choices=range(30,181),metavar='30..180',help='Bounded client report deadline; timeout retains owned-client thread/JFR diagnostics. Does not relax frame, GUI or view-distance checks.')
    parser.add_argument('--scenario-start-timeout',type=int,default=10,choices=range(10,181),metavar='10..180',help='Bounded command acknowledgement wait; default 10 seconds. Retains request/wait receipts, including failure. Does not change the native job deadline; startup latency remains separate evidence.')
    argv = list(sys.argv[1:] if argv is None else argv) + shlex.split(os.environ.get(DRIVER_ARGS_ENV, ''))
    args = parser.parse_args(argv)
    for field in ['server_jfr_settings', 'client_jfr_settings']:
        selected = getattr(args, field)
        if selected:
            selected = selected.resolve()
            setattr(args, field, selected)
            if args.command != 'run' or not args.jfr:
                parser.error('--' + field.replace('_', '-') + ' requires run --jfr')
            if not selected.is_file() or any(c in str(selected) for c in ',\r\n'):
                parser.error('JFC must be an existing file with no comma/newline in its path')
    if args.scenarios and any(not lab_workload.scenario_valid(s) for s in args.scenarios.split(',')):
        parser.error('Unknown scenario in --scenarios')
    if args.command == 'storage-crash' and not args.storage_diagnostics:
        parser.error('storage-crash needs --storage-diagnostics')
    session, manifest = session_lab(args)
    load = lambda unused: (session.folder, manifest)
    if args.command == 'unit-mismatch':
        from lab_unit_mismatch import run as unit_mismatch
        args.crash_id = args.crash_id or 'unit'
        raise SystemExit(unit_mismatch(args, load=load))
    if args.command == 'storage-crash':
        from lab_storage_crash import run as storage_crash
        args.crash_id = args.crash_id or session.id
        raise SystemExit(storage_crash(args, load=load))
    raise SystemExit(run(args, load=load))


if __name__ == '__main__': main()
