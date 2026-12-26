"""Preserve diagnostic shutdown evidence and validate complete storage span exports.

Run as a program, it checks finished runs for codec 2 fallbacks: python3 tools/lab_storage_evidence.py codec2
<run folder or result.json> ... prints each scenario's and shutdown's codec 2 counters and exits 1 when any fell back."""
import csv
import hashlib
import json
import sys
from pathlib import Path
import shutil


def validate_complete_ticks(manifest, server):
    if manifest.get('labProperties',{}).get('cubiclab.tickTimer')!='complete-v1':return
    summary=server.get('completeServerTicks',{})
    if not server.get('completeServerTickScope') or summary.get('count',0)<=0 or summary.get('count')!=server.get('serverTicks',{}).get('count') or summary.get('droppedCount',0):
        raise RuntimeError('Complete server tick observer missing, truncated or inconsistent')


def lifecycle_names(server):return {p.name for p in (Path(server)/'cubiclab-lifecycle').glob('*') if p.is_file()}


def retain_lifecycle(server, before, evidence):
    source=Path(server)/'cubiclab-lifecycle';rows=[]
    for path in sorted(source.glob('*')):
        if path.name in before or not path.is_file():continue
        target=Path(evidence)/'storage-lifecycle'/path.name;target.parent.mkdir(exist_ok=True)
        shutil.copy2(path,target);rows.append({'file':str(target.relative_to(evidence)),'sha256':hashlib.sha256(target.read_bytes()).hexdigest(),'bytes':target.stat().st_size})
    return rows


def validate_trace(summary, directory):
    trace=summary['trace'];name=trace['chronologicalCsv']
    if not isinstance(name,str) or Path(name).name!=name or '/' in name or '\\' in name:raise ValueError('Unsafe trace path')
    if trace['droppedCount'] or trace['totalCount']!=trace['storedCount']:raise ValueError('Storage trace was truncated')
    with (Path(directory)/name).open(newline='') as stream:rows=list(csv.DictReader(stream))
    if len(rows)!=trace['storedCount']:raise ValueError('Storage trace count mismatch')
    operations={value:key for key,value in trace['operations'].items()};counts={};failures={};durations={}
    if len(operations)!=len(trace['operations']) or set(operations.values())!=set(summary['timings']):
        raise ValueError('Storage operation catalog mismatch')
    for row in rows:
        operation=operations[int(row['operation'])];start=int(row['startOffsetNanos']);end=int(row['endOffsetNanos']);success=int(row['success'])
        if start<0 or end<start or success not in (0,1):raise ValueError('Invalid span')
        counts[operation]=counts.get(operation,0)+1;durations[operation]=durations.get(operation,0)+end-start
        if not success:failures[operation]=failures.get(operation,0)+1
    for op,timing in summary['timings'].items():
        if timing['count']!=counts.get(op,0):raise ValueError('Storage operation count mismatch: '+op)
        if timing['totalNanos']!=durations.get(op,0):raise ValueError('Storage duration mismatch: '+op)
    if failures!=summary['failures']:raise ValueError('Storage failure count mismatch')
    return {'spanCount':len(rows),'counts':counts,'inclusiveNanos':durations,'failures':failures,'unfinished':summary.get('unfinishedSpansByOperation',{}),
            'scope':'Completed inclusive spans only; do not add nested operations into exclusive time.'}


CODEC2_COUNTERS=('regionsCodec2Frames','regionsCodec2Fallbacks','regionsCodec2NotSmaller','regionsCodec2SmallFrames')


def codec2_summary(diagnostics):
    """The codec 2 counters and notes of one storage trace summary (a scenario's or a shutdown's), or None without them."""
    counters=(diagnostics or {}).get('counters') or {};notes=(diagnostics or {}).get('notes') or {}
    if not any(k in counters for k in CODEC2_COUNTERS):return None
    row={k:int(counters.get(k,0)) for k in CODEC2_COUNTERS}
    row['writeCodec']=notes.get('regionsWriteCodec');row['firstFallback']=notes.get('regionsCodec2FirstFallback')
    return row


def validate_codec2(server):
    """A codec 2 frame that failed its decode check, or an encoder error, must never happen: the value was written as
    codec 1 or 0, so nothing is lost, but the run is a finding. Raises with the first cause."""
    row=codec2_summary(server.get('storageDiagnostics'))
    if row and row['regionsCodec2Fallbacks']:
        raise RuntimeError('Region storage fell back from codec 2 %d time(s); first cause: %s'%(row['regionsCodec2Fallbacks'],row['firstFallback']))
    return row


def codec2_report(paths):
    """Rows of (where, summary) for every scenario and shutdown of the given runs, and whether any fell back."""
    rows=[];fell=False
    for given in paths:
        path=Path(given);result=path if path.is_file() else path/'result.json'
        data=json.loads(result.read_text())
        for scenario in data.get('scenarios',[]):
            row=codec2_summary(scenario.get('server',{}).get('storageDiagnostics'))
            if row is not None:rows.append(('%s %s'%(result,scenario.get('scenario')),row))
        for shutdown in sorted((result.parent/'storage-lifecycle').glob('shutdown-*.json')):
            row=codec2_summary(json.loads(shutdown.read_text()).get('storageDiagnostics'))
            if row is not None:rows.append((str(shutdown),row))
    for _,row in rows:fell|=row['regionsCodec2Fallbacks']>0
    return rows,fell


def main(argv):
    if len(argv)<2 or argv[0]!='codec2':
        print('usage: lab_storage_evidence.py codec2 <run folder or result.json> ...',file=sys.stderr);return 2
    rows,fell=codec2_report(argv[1:])
    for where,row in rows:
        print('%s: %s frames, %s fallbacks, %s not smaller, %s small frames to codec 1, writes %s%s'%(where,row['regionsCodec2Frames'],
            row['regionsCodec2Fallbacks'],row['regionsCodec2NotSmaller'],row['regionsCodec2SmallFrames'],row['writeCodec'],
            '; first fallback: %s'%row['firstFallback'] if row['firstFallback'] else ''))
    if not rows:print('no codec 2 counters found (storage diagnostics off, or a build before them)')
    if fell:print('FINDING: codec 2 fell back');return 1
    return 0


if __name__=='__main__':sys.exit(main(sys.argv[1:]))
