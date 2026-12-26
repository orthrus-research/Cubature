import argparse
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import lab_input_snapshot
import lab_instance
import lab_process
import re
import lab_storage_crash
from lab_storage_crash import run,inspect_crash_files


class Process:
    def __init__(self,pid):self.pid=pid;self.returncode=None;self.killed=False
    def poll(self):return self.returncode
    def kill(self):self.killed=True;self.returncode=-9
    def wait(self,timeout=None):
        if self.returncode is None:self.returncode=0
        return self.returncode


class CrashControllerTest(unittest.TestCase):
    def test_only_the_regions_boundaries_are_inspected(self):
        # The regions boundaries' inspection is tested in test_lab_regions_decode; the RegionLib ones are gone.
        with tempfile.TemporaryDirectory() as temp:
            for boundary in ('payloadForce','headerForce','overflow-rename','after-barrier'):
                with self.assertRaises(ValueError):inspect_crash_files(Path(temp),boundary)

    def exercise(self,root,wrong_boundary=False):
        server=root/'server';server.mkdir();target=root/'lab';target.mkdir()
        fixture=server/'cubiclab-crashes/fixture';processes=[]
        manifest={'server':str(server),'labProperties':{'cubiclab.storageDiagnostics':'true'}}
        args=argparse.Namespace(crash_id='fixture',crash_boundary='regions-commitForce')
        def spawn(*a,**k):
            p=Process(120+len(processes));processes.append(p);return p
        def send(process,command):
            if command.startswith('cubiclab storage-crash'):
                fixture.mkdir(parents=True);(fixture/'boundary-ready.json').write_text(json.dumps({'boundary':'regions-rootWrite' if wrong_boundary else 'regions-commitForce'}))
            elif command.startswith('cubiclab storage-recover'):(fixture/'recovery.json').write_text('{"passed":true}')
        def endpoint(evidence,process,name):
            # Keep the real lifecycle API's supported endpoints; do not hide an integration mismatch.
            self.assertIn(name,('ready','endBeforeQuit'))
        patches={'record_inputs':lambda m:{}}
        load=lambda a:(target,manifest)
        process_patches={'argv':lambda *a:['owned-java'],
                 'spawn':spawn,'write_process_receipt':lambda *a:None,'await_line':lambda *a:'CUBICLAB_CRASH_RECOVERED id=fixture PASS',
                 'send':send,'capture_process_endpoint':endpoint,'retain_process_lifecycles':lambda *a:None}
        from contextlib import ExitStack
        with ExitStack() as stack:
            stack.enter_context(patch('lab_storage_crash.inspect_crash_files',return_value={'passed':True}))
            for name,value in patches.items():stack.enter_context(patch.object(lab_instance,name,value))
            stack.enter_context(patch.object(lab_input_snapshot,'retain_prelaunch_inputs',lambda *a:{}))
            for name,value in process_patches.items():stack.enter_context(patch.object(lab_process,name,value))
            if wrong_boundary:
                with self.assertRaisesRegex(RuntimeError,'Wrong storage boundary'):run(args,load=load)
            else:self.assertEqual(0,run(args,load=load))
        return processes,json.loads((target/'runs/crash-fixture/result.json').read_text())

    def test_only_owned_crash_process_is_killed_and_recovery_must_pass(self):
        with tempfile.TemporaryDirectory() as temp:
            processes,result=self.exercise(Path(temp));self.assertTrue(result['passed']);self.assertEqual([True,False],[p.killed for p in processes])
            self.assertEqual(120,result['phases'][0]['controllerTerminatedPid'])

    def test_wrong_boundary_prevents_intentional_termination_and_retains_failure(self):
        with tempfile.TemporaryDirectory() as temp:
            processes,result=self.exercise(Path(temp),True);self.assertFalse(result['passed']);self.assertFalse(processes[0].killed)
            self.assertIn('Wrong storage boundary',result['failure'])

    def test_boundary_names_match_the_lab_fixtures(self):
        # The controller compares the receipt with the name it asked for; the fixtures must accept exactly these names.
        java=Path(__file__).resolve().parent.parent/'lab/src/main/java/io/github/opencubicchunks/cubicchunks/core/server/chunkio'
        regions=re.search(r'CRASH\s*=\s*Arrays\.asList\(([^)]*)\)',(java/'LabRegionsFixtures.java').read_text())
        names=lambda match:tuple(re.findall(r'"([^"]+)"',match.group(1)))
        self.assertEqual(lab_storage_crash.REGIONS_BOUNDARIES,names(regions))
        self.assertEqual(lab_storage_crash.BOUNDARIES,lab_storage_crash.REGIONS_BOUNDARIES)
        self.assertNotIn('payloadForce',(java/'LabStorageCrash.java').read_text())

if __name__=='__main__':unittest.main()
