"""The Linux process reads against a /proc tree written here: identity, memory, Java inventory, exits mid-read."""
import os
from pathlib import Path
import tempfile
import unittest

from native_process_lifecycle import LinuxProcessApi
from native_workload_guard import LinuxJavaInventory


def stat_line(pid, name, utime, stime, start):
    # pid (comm) state, then fields 4..22 of proc(5): utime is field 14, stime 15, starttime 22
    rest = ['S', '1', '1', '1', '0', '-1', '0', '0', '0', '0', '0', str(utime), str(stime), '0', '0', '20', '0', '1',
            '0', str(start), '0', '0']
    return f'{pid} ({name}) ' + ' '.join(rest) + '\n'


class LinuxProcessFiles(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        (self.root / 'self').mkdir()
        (self.root / 'stat').write_text('cpu  1 2 3\nbtime 1700000000\n', encoding='ascii')
        self.ticks = os.sysconf('SC_CLK_TCK')

    def process(self, pid, name, cmdline='', utime=0, stime=0, start=500, status=None):
        folder = self.root / str(pid)
        folder.mkdir()
        (folder / 'stat').write_text(stat_line(pid, name, utime, stime, start), encoding='utf-8')
        (folder / 'comm').write_text(name + '\n', encoding='utf-8')
        (folder / 'cmdline').write_text(cmdline.replace(' ', '\0') + '\0', encoding='utf-8')
        (folder / 'status').write_text(status if status is not None else
                                       'Name:\tjava\nVmHWM:\t  2048 kB\nVmRSS:\t  1024 kB\nRssAnon:\t   512 kB\n'
                                       'VmSwap:\t     4 kB\n', encoding='utf-8')

    def test_identity_is_the_start_since_the_epoch_and_the_cpu_in_nanoseconds(self):
        self.process(42, 'java with (spaces)', utime=3 * self.ticks, stime=self.ticks, start=2 * self.ticks)
        api = LinuxProcessApi(str(self.root))
        identity = api.identity(api.open(42))
        self.assertEqual(identity['pid'], 42)
        self.assertEqual(identity['creationFileTime100ns'], str((1700000000 + 2) * 10_000_000))
        self.assertEqual((identity['userCpuNanos'], identity['kernelCpuNanos']), (3_000_000_000, 1_000_000_000))

    def test_memory_is_the_resident_counters_in_bytes(self):
        self.process(42, 'java')
        api = LinuxProcessApi(str(self.root))
        self.assertEqual(api.memory(42), {'residentBytes': 1024 * 1024, 'peakResidentBytes': 2048 * 1024,
                                          'privateResidentBytes': 512 * 1024, 'swapBytes': 4 * 1024})

    def test_a_process_without_memory_is_refused(self):
        self.process(42, 'kthreadd', status='Name:\tkthreadd\n')
        with self.assertRaisesRegex(OSError, 'no memory'):
            LinuxProcessApi(str(self.root)).memory(42)

    def test_a_process_that_is_gone_raises_an_os_error(self):
        with self.assertRaises(OSError):
            LinuxProcessApi(str(self.root)).open(99)

    def test_the_inventory_lists_java_alone_and_finds_the_resident_tools(self):
        self.process(10, 'java', 'java -cp x org.gradle.launcher.daemon.bootstrap.GradleDaemon 8.10')
        self.process(11, 'java', 'java -jar server.jar')
        self.process(12, 'bash', 'bash')
        self.process(13, 'java', 'java -Declipse.application=org.eclipse.jdt.ls.core.id1 -jar launcher.jar')
        inventory = LinuxJavaInventory(str(self.root))
        self.assertEqual(sorted(row['pid'] for row in inventory.snapshot()), [10, 11, 13])
        daemons = {row['pid']: row['kind'] for row in inventory.idle_daemon_candidates()}
        self.assertEqual(daemons, {10: 'pre-existing-gradle-daemon', 13: 'pre-existing-java-language-server'})

    def test_a_java_process_that_exits_during_the_listing_is_left_out(self):
        self.process(10, 'java')
        self.process(11, 'java')
        (self.root / '11' / 'stat').unlink()  # listed, then gone before its identity was read
        self.assertEqual([row['pid'] for row in LinuxJavaInventory(str(self.root)).snapshot()], [10])

    def test_the_live_machine_answers_for_this_process(self):
        if not os.path.isdir('/proc/self'):
            self.skipTest('needs /proc')
        api = LinuxProcessApi()
        identity = api.identity(api.open(os.getpid()))
        self.assertGreater(int(identity['creationFileTime100ns']), 0)
        self.assertGreater(api.memory(os.getpid())['residentBytes'], 0)


if __name__ == '__main__':
    unittest.main()
