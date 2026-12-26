from pathlib import Path
import tempfile
import unittest
import json
from lab_storage_evidence import retain_lifecycle,lifecycle_names,validate_trace,validate_complete_ticks,validate_codec2,codec2_report,main

class StorageEvidenceTest(unittest.TestCase):
    def test_current_runs_require_complete_outer_ticks_without_relabeling_history(self):
        manifest={'labProperties':{'cubiclab.tickTimer':'complete-v1'}}
        with self.assertRaises(RuntimeError):validate_complete_ticks(manifest,{'serverTicks':{'count':10}})
        validate_complete_ticks({}, {'serverTicks':{'count':10}})
        server={'completeServerTickScope':'test','serverTicks':{'count':10},'completeServerTicks':{'count':10,'droppedCount':0}}
        validate_complete_ticks(manifest,server);server['completeServerTicks']['count']=9
        with self.assertRaises(RuntimeError):validate_complete_ticks(manifest,server)
    def test_trace_reconciles_counts_failures_and_censoring_without_summing_nested_time(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);(root/'trace.csv').write_text('operation,owner,thread,startOffsetNanos,endOffsetNanos,bytes,success\n0,0,1,10,30,0,1\n1,0,1,12,24,0,0\n')
            value={'trace':{'chronologicalCsv':'trace.csv','totalCount':2,'storedCount':2,'droppedCount':0,'operations':{'batch':0,'force':1}},'timings':{'batch':{'count':1,'totalNanos':20},'force':{'count':1,'totalNanos':12}},'failures':{'force':1},'unfinishedSpansByOperation':{'completeServerTick':1}}
            result=validate_trace(value,root);self.assertEqual({'batch':20,'force':12},result['inclusiveNanos']);self.assertEqual({'completeServerTick':1},result['unfinished'])
            force=value['timings'].pop('force')
            with self.assertRaises(ValueError):validate_trace(value,root)
            value['timings']['force']=force;force['totalNanos']=13
            with self.assertRaises(ValueError):validate_trace(value,root)
            force['totalNanos']=12;value['trace']['operations']['force']=0
            with self.assertRaises(ValueError):validate_trace(value,root)
            value['trace']['operations']['force']=1
            value['trace']['droppedCount']=1
            with self.assertRaises(ValueError):validate_trace(value,root)
            value['trace']['droppedCount']=0;value['trace']['chronologicalCsv']='../trace.csv'
            with self.assertRaises(ValueError):validate_trace(value,root)

    def test_shutdown_evidence_only_copies_new_files_with_hashes(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);source=root/'cubiclab-lifecycle';source.mkdir();(source/'old.json').write_text('{}');before=lifecycle_names(root)
            (source/'new.json').write_text('{"normalReturn":true}');(source/'new.csv').write_text('sample\n1\n');evidence=root/'evidence';evidence.mkdir()
            rows=retain_lifecycle(root,before,evidence);self.assertEqual(2,len(rows));self.assertTrue(all(len(r['sha256'])==64 for r in rows));self.assertFalse((evidence/'storage-lifecycle/old.json').exists())

    def test_a_codec_2_fallback_is_a_finding_and_clean_runs_pass(self):
        clean={'storageDiagnostics':{'counters':{'regionsCodec2Frames':5,'regionsCodec2Fallbacks':0,'regionsCodec2NotSmaller':1,'regionsCodec2SmallFrames':2},'notes':{'regionsWriteCodec':'codec2'}}}
        self.assertEqual(5,validate_codec2(clean)['regionsCodec2Frames'])
        self.assertIsNone(validate_codec2({'storageDiagnostics':{'counters':{'regionsRounds':1}}}),'a build before the counters')
        self.assertIsNone(validate_codec2({}))
        fell={'storageDiagnostics':{'counters':{'regionsCodec2Frames':5,'regionsCodec2Fallbacks':2},'notes':{'regionsCodec2FirstFallback':'the check failed'}}}
        with self.assertRaisesRegex(RuntimeError,'2 time.*the check failed'):validate_codec2(fell)
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);(root/'storage-lifecycle').mkdir()
            (root/'result.json').write_text(json.dumps({'scenarios':[{'scenario':'flight','server':clean}]}))
            (root/'storage-lifecycle'/'shutdown-1.json').write_text(json.dumps(clean))
            rows,found=codec2_report([root]);self.assertEqual(2,len(rows));self.assertFalse(found)
            self.assertEqual(0,main(['codec2',str(root)]))
            (root/'storage-lifecycle'/'shutdown-1.json').write_text(json.dumps(fell))
            rows,found=codec2_report([root/'result.json']);self.assertTrue(found)
            self.assertEqual(1,main(['codec2',str(root)]))
        self.assertEqual(2,main([]))

if __name__=='__main__':unittest.main()
