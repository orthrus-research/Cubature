import argparse
from contextlib import ExitStack
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import lab_input_snapshot
import lab_instance
import lab_process
import lab_unit_mismatch


class Process:
    def __init__(self, pid): self.pid = pid; self.returncode = None; self.killed = False
    def poll(self): return self.returncode
    def kill(self): self.killed = True; self.returncode = -9
    def wait(self, timeout=None):
        if self.returncode is None: self.returncode = 0
        return self.returncode


def site(name, change, saved, harmed, change_tick=10, split=False):
    """A site harmed in its light only, or with a height map apart from its blocks too (split)."""
    return {'name': name, 'change': change, 'saved': saved, 'changeTick': change_tick,
            'after': {'harmed': harmed, 'heightMapWrongCells': 3 if harmed and split else 0,
                      'interiorSkyLightWrong': 9 if harmed else 0, 'interiorRainWrong': 0}}


class UnitMismatchControllerTest(unittest.TestCase):
    def exercise(self, root, natural_trials=1, split=False, heals=0, inspect_only=None, fixture=None):
        server = root / 'server'; server.mkdir(); target = root / 'lab'; target.mkdir()
        processes, commands = [], []
        manifest = {'server': str(server)}
        args = argparse.Namespace(crash_id='t', unit_skip_forced=False, unit_natural_trials=natural_trials,
                                  unit_seed=5, unit_window=40, unit_sites=2, unit_inspect_only=inspect_only,
                                  unit_label='heal', unit_from=fixture)
        if inspect_only and fixture is None:
            # Left by an earlier run, perhaps of another build.
            fixture = server / 'cubiclab-unit-mismatch' / inspect_only; fixture.mkdir(parents=True)
            (fixture / 'ready.json').write_text(json.dumps({'readyAtTick': 100}))
        last = {}

        def spawn(*a, **k):
            p = Process(100 + len(processes)); processes.append(p); return p

        def send(process, command):
            commands.append(command)
            words = command.split()
            if words[:2] == ['cubiclab', 'unit-mismatch']:
                fixture = server / 'cubiclab-unit-mismatch' / words[2]; fixture.mkdir(parents=True)
                (fixture / 'ready.json').write_text(json.dumps({'readyAtTick': 100}))
                last['line'] = 'CUBICLAB_UNIT_READY id=' + words[2]
            elif words[:2] == ['cubiclab', 'unit-inspect']:
                fixture = server / 'cubiclab-unit-mismatch' / words[2]
                rows = ([site('build-cube-only', 'BUILD', 'cubes', True), site('build-control', 'BUILD', 'both', False)]
                        if 'forced' in words[2] else [site('n0', 'BUILD', 'autosave', True, 30, split),
                                                      site('n1', 'DIG', 'autosave', False, 90)])
                (fixture / f'inspect-{words[3]}.json').write_text(json.dumps(
                    {'sites': rows, 'harmedSites': sum(r['after']['harmed'] for r in rows), 'surfaceHeals': heals}))
                last['line'] = f'CUBICLAB_UNIT_INSPECTED id={words[2]} label={words[3]} PASS'

        def await_line(messages, needle, procs, timeout, workload_guard=None):
            return 'Done (' if needle == 'Done (' else last['line']

        with ExitStack() as stack:
            stack.enter_context(patch.object(lab_instance, 'record_inputs', lambda m: {}))
            stack.enter_context(patch.object(lab_input_snapshot, 'retain_prelaunch_inputs', lambda *a: {}))
            for name, value in {'argv': lambda *a: ['owned-java'], 'spawn': spawn, 'write_process_receipt': lambda *a: None,
                                'await_line': await_line, 'send': send, 'capture_process_endpoint': lambda *a: None,
                                'retain_process_lifecycles': lambda *a: None}.items():
                stack.enter_context(patch.object(lab_process, name, value))
            if split or (heals and not inspect_only):
                with self.assertRaises(RuntimeError): lab_unit_mismatch.run(args, load=lambda a: (target, manifest))
            else:
                self.assertEqual(0, lab_unit_mismatch.run(args, load=lambda a: (target, manifest)))
        return processes, commands, json.loads((target / 'runs/unit-mismatch-t/result.json').read_text())

    def test_each_trial_is_killed_once_and_the_forced_one_is_inspected_twice(self):
        with tempfile.TemporaryDirectory() as temp:
            processes, commands, result = self.exercise(Path(temp))
        # forced: crash, reload, restart; natural: crash, reload
        self.assertEqual(5, len(processes))
        self.assertEqual([True, False, False, True, False], [p.killed for p in processes])
        self.assertIn('cubiclab unit-mismatch t-forced forced 5 40 2 0', commands)
        self.assertIn('cubiclab unit-mismatch t-natural-0 natural 5 40 2 0', commands)
        self.assertTrue(result['passed'])
        cases = result['cases']
        self.assertEqual(1, cases['build-cube-only']['reload']['harmed'])
        self.assertEqual(1, cases['build-cube-only']['restart']['harmed'])
        self.assertEqual(0, cases['build-control']['reload']['harmed'])
        self.assertEqual([70], cases['natural-build']['harmedAgesTicks'])
        self.assertEqual([10], cases['natural-dig']['cleanAgesTicks'])

    def test_an_earlier_runs_trial_is_inspected_alone(self):
        with tempfile.TemporaryDirectory() as temp:
            processes, commands, result = self.exercise(Path(temp), inspect_only='old-forced')
        self.assertEqual(1, len(processes))
        self.assertFalse(processes[0].killed)
        self.assertEqual(['cubiclab unit-inspect old-forced heal', 'save-all flush', 'stop'], commands)
        self.assertTrue(result['passed'])
        self.assertEqual(1, result['cases']['build-cube-only']['heal']['harmed'])

    def test_an_earlier_runs_world_and_trial_are_brought_from_its_own_server_folder(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            old = root / 'old'; (old / 'cubiclab-unit-mismatch/old-forced').mkdir(parents=True)
            (old / 'server.properties').write_text('level-name=world\n')
            (old / 'world/cubes').mkdir(parents=True); (old / 'world/level.dat').write_text('old')
            (old / 'world/cubes/0.0.0.region').write_text('split'); (old / 'world/regions.lock').write_text('')
            (old / 'cubiclab-unit-mismatch/old-forced/ready.json').write_text(json.dumps({'readyAtTick': 7}))
            server = root / 'server'; server.mkdir()
            (server / 'server.properties').write_text('level-name=world\n')
            (server / 'world').mkdir(); (server / 'world/level.dat').write_text('fresh')
            lab_unit_mismatch.bring_trial(old, server, 'old-forced')
            self.assertEqual('old', (server / 'world/level.dat').read_text())
            self.assertEqual('split', (server / 'world/cubes/0.0.0.region').read_text())
            self.assertFalse((server / 'world/regions.lock').exists())
            self.assertEqual(7, json.loads((server / 'cubiclab-unit-mismatch/old-forced/ready.json').read_text())['readyAtTick'])
            with self.assertRaises(ValueError):
                lab_unit_mismatch.bring_trial(old, server, 'old-forced')

    def test_a_site_whose_records_came_apart_fails_the_probe(self):
        with tempfile.TemporaryDirectory() as temp:
            processes, commands, result = self.exercise(Path(temp), split=True)
        self.assertFalse(result['passed'])
        self.assertEqual(['t-natural-0/reload/n0'], result['gate']['splitSites'])
        self.assertIn('t-natural-0/reload/n0', result['failure'])
        self.assertEqual(1, result['cases']['natural-build']['reload']['harmed'], 'the measurement is kept')

    def test_a_heal_on_a_fresh_world_fails_the_probe(self):
        with tempfile.TemporaryDirectory() as temp:
            processes, commands, result = self.exercise(Path(temp), heals=3)
        self.assertFalse(result['passed'])
        self.assertIn('t-forced/reload (3 cubes)', result['gate']['healedOnFreshWorld'])
        self.assertIn('healed on load', result['failure'])

    def test_an_earlier_worlds_heal_is_expected(self):
        with tempfile.TemporaryDirectory() as temp:
            processes, commands, result = self.exercise(Path(temp), inspect_only='old-forced', heals=8380)
        self.assertTrue(result['passed'])
        self.assertEqual([], result['gate']['healedOnFreshWorld'])

    def test_light_only_harm_is_listed_but_does_not_fail_the_probe(self):
        with tempfile.TemporaryDirectory() as temp:
            processes, commands, result = self.exercise(Path(temp))
        self.assertTrue(result['passed'])
        self.assertEqual([], result['gate']['splitSites'])
        self.assertIn('t-natural-0/reload/n0', result['gate']['lightOnlySites'])

    def test_the_forced_trial_can_be_skipped(self):
        args = argparse.Namespace(crash_id='x', unit_skip_forced=True, unit_natural_trials=2, unit_unload_trials=1)
        self.assertEqual([('x-natural-0', 'natural', 0), ('x-natural-1', 'natural', 1),
                          ('x-unload-0', 'unload', 0)],
                         lab_unit_mismatch.trial_plan(args))


if __name__ == '__main__':
    unittest.main()
