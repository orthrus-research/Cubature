"""The single-player driver's plans and command line (kinds_single): the tours' views as the lab client's plan lines,
and a client started without a server to join."""
import json
from pathlib import Path
import tempfile
import tomllib
import unittest

import kinds_single

ROOT = Path(__file__).resolve().parent.parent
PLACE = [{'label': 'wall', 'x': 64.5, 'y': 200, 'z': 56.5, 'yaw': 0.0, 'pitch': 5,
          'commands': ['gamemode 1 {player}', 'cubiclabkinds wall']}]
VERIFY = [{'label': 'rejoin', 'x': 64.5, 'y': 200, 'z': 56.5, 'yaw': 0.0, 'pitch': 5, 'commands': ['cubiclabkinds rejoin']},
          {'label': 'spawn', 'x': 288.5, 'y': 200, 'z': 62.5, 'yaw': 0.0, 'pitch': 15, 'commands': ['cubiclabkinds spawn']},
          {'label': 'dig', 'x': 256.5, 'y': 200, 'z': 62.5, 'yaw': 0.0, 'pitch': 15, 'commands': ['cubiclabkinds dig']}]


class KindsSingleTest(unittest.TestCase):
    def test_a_view_is_the_player_moved_there_its_commands_and_a_wait(self):
        self.assertEqual(kinds_single.played(PLACE[0], 'CubicLab'),
                         ['server tp CubicLab 64.5 200 56.5 0.0 5', 'server gamemode 1 CubicLab',
                          'server cubiclabkinds wall', 'settle'])

    def test_the_first_game_places_then_reopens_the_world_and_the_second_verifies(self):
        both = kinds_single.plans(PLACE, VERIFY, 'CubicLab', ['time set 6000'])
        first, second = both['place'], both['verify']
        self.assertEqual(first[:2], ['open kinds', 'server time set 6000'])
        self.assertEqual([line for line in first if line in ('open kinds', 'close', 'exit')],
                         ['open kinds', 'close', 'open kinds', 'close', 'exit'])
        self.assertLess(first.index('server cubiclabkinds wall'), first.index('close'))
        self.assertGreater(first.index('server cubiclabkinds rejoin'), first.index('close'))
        self.assertEqual(second[0], 'open kinds')
        self.assertEqual(second[-2:], ['close', 'exit'])
        self.assertIn('server cubiclabkinds rejoin', second)
        self.assertIn('server cubiclabkinds dig', second)

    def test_a_view_only_a_dedicated_server_can_play_is_left_out(self):
        for plan in kinds_single.plans(PLACE, VERIFY, 'CubicLab').values():
            self.assertNotIn('server cubiclabkinds spawn', plan)

    def test_the_client_starts_without_a_server_and_with_the_plan(self):
        argv = ['java', '-Xmx8G', '-cp', 'x', 'Main', '--username', 'CubicLab', '--width', '1280', '--server', '127.0.0.1',
                '--port', '25565']
        self.assertEqual(kinds_single.alone(argv, 1, '/s/single-1.plan'),
                         ['java', '-Dcubiclab.single=/s/single-1.plan', '-Xmx8G', '-cp', 'x', 'Main', '--username',
                          'CubicLab', '--width', '1280'])

    def test_a_console_is_read_for_the_plans_end_and_the_proofs_lines(self):
        with tempfile.TemporaryDirectory() as folder:
            log = Path(folder) / 'client.log'
            log.write_text('[x] [cubiclab]: CUBICLAB_KINDS wall PASS placed=64\n'
                           '[x] [cubiclab]: CUBICLAB_KINDS wall NOTE something\n'
                           '[x] [cubiclab]: CUBICLAB_KINDS dig FAIL the kind is gone\n'
                           '[x] [cubiclab]: CUBICLAB_KINDS client wall {"words":[]}\n'
                           '[x] [cubiclab]: CUBICLAB_SINGLE done lines=9\n', encoding='utf-8')
            result = kinds_single.summary(log)
            self.assertTrue(result['done'])
            self.assertEqual(result['counts'], {'PASS': 1, 'FAIL': 1, 'FINDING': 0, 'NOTE': 1})
            self.assertEqual(len(result['failed']), 1)
            log.write_text('[x] [cubiclab]: CUBICLAB_SINGLE FAIL line 3 (settle) did not end\n', encoding='utf-8')
            result = kinds_single.summary(log)
            self.assertFalse(result['done'])
            self.assertEqual(len(result['plan_failed']), 1)

    def test_the_tours_and_the_launch_are_what_the_driver_and_the_lab_client_expect(self):
        for tour in ('kinds-place.json', 'kinds-verify.json'):
            for view in kinds_single.views(ROOT / 'lab/tours' / tour):
                self.assertEqual(set(view) - {'commands'}, {'label', 'x', 'y', 'z', 'yaw', 'pitch'}, tour)
        launch = tomllib.loads((ROOT / 'project.toml').read_text(encoding='utf-8'))['launch']['kinds']
        for game in ('place', 'verify'):
            self.assertEqual(launch['drivers']['single-' + game]['command'],
                             ['{python}', '{root}/tools/kinds_single.py', game])
        source = (ROOT / 'lab/src/main/java/io/github/opencubicchunks/cubicchunks/lab/LabSingle.java').read_text(
            encoding='utf-8')
        self.assertIn('PROPERTY = "{}"'.format(kinds_single.PROPERTY), source)
        self.assertIn(kinds_single.END, source)
        self.assertIn(kinds_single.FAILED, source)
        labels = {view['label'] for view in kinds_single.views(ROOT / 'lab/tours/kinds-verify.json')}
        self.assertTrue(kinds_single.DEDICATED <= labels, 'a dedicated-only view is not in the verify tour')

    def test_views_in_a_row_are_far_enough_apart_for_the_tour_client_to_take_each(self):
        # The tour client takes a view only more than 8 blocks from the one it took before. A view closer than
        # that is never taken, and the tour waits for it without end.
        for tour in ('kinds-place.json', 'kinds-verify.json'):
            views = kinds_single.views(ROOT / 'lab/tours' / tour)
            for before, view in zip(views, views[1:]):
                apart = sum((view[axis] - before[axis]) ** 2 for axis in 'xyz') ** 0.5
                self.assertGreater(apart, 8, '{}: {} after {}'.format(tour, view['label'], before['label']))


if __name__ == '__main__':
    unittest.main()
