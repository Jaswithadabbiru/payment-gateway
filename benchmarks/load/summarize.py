"""Read only reconciled records from a successful PaymentLoadTest runner log."""
import json
import math
import sys
from pathlib import Path

ORDER = ('warmup quota single independent parallel merchant retry stress64 stress128 '
         'rate50 rate100 rate200 rate400 spike recovery sustained').split()

def read_run(path):
    lines = path.read_text(encoding='utf-8').splitlines()
    records = [json.loads(s.split('LOAD6 verified ', 1)[1]) for s in lines if 'LOAD6 verified ' in s]
    capacity = any('LOAD6 capacity suite verified' in line for line in lines)
    if not capacity and not any('LOAD6 full suite verified' in line for line in lines):
        raise ValueError('Missing final suite marker')
    expected = 'warmup quota baseline hold200 hold400 rate600 rate800'.split() if capacity else ORDER
    if [r['name'] for r in records] != expected:
        raise ValueError('Missing or duplicate stages')
    for r in records:
        n = r['verifiedSettlements']
        if not (n == r['completed'] == r['started']-r['limited'] == r['immediate']+r['pending']
                and r['iterations'] == r['started'] and not r['errors']
                and r['limited'] == (5 if r['name']=='quota' else 0)
                and r['replays'] == (math.ceil(n/5) if r['name']=='retry' else 0)
                and math.isclose(r['tps'], n*1000/r['elapsedMs'])):
            raise ValueError('Counts or throughput disagree in '+r['name'])
        for kind in ('settlement','post'):
            times = [r[kind+str(p)] for p in [50,95,99]]
            if not all(math.isfinite(x) and x>=0 for x in times) or times != sorted(times):
                raise ValueError('Invalid percentiles')
    return records

def report(records):
    print('## Client-observed settlement\n')
    print('All latency figures are milliseconds. Wall time includes the final in-flight iterations. '
          'Dropped iterations never reached the gateway. VUs are a ceiling in arrival-rate stages.\n')
    print('| Stage | VUs | Target/s | Wall s | Settled | Dropped | TPS | P50 | P95 | P99 |')
    print('|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|')
    for r in records[2:]:
        print('| {name} | {vus} | {target} | {wall:.3f} | {completed} | {dropped} | {tps:.2f} | '
              '{settlement50:.2f} | {settlement95:.2f} | {settlement99:.2f} |'.format(
                  **r,target=r['rate'] or '–',wall=r['elapsedMs']/1000))
    print('\n## First transfer POST only\n')
    print('k6 request duration for HTTP 200 and 202 responses excludes connection setup, subsequent '
          'polls and replays. The last two columns are sampled maxima during the k6 process.\n')
    print('| Stage | P50 ms | P95 ms | P99 ms | 202 | Polls | Replays | Active connections | Waiting threads |')
    print('|---|---:|---:|---:|---:|---:|---:|---:|---:|')
    for r in records[2:]:
        print('| {name} | {post50:.2f} | {post95:.2f} | {post99:.2f} | {pending} | {polls} | '
              '{replays} | {maxActive} | {maxWaiting} |'.format(**r))
    n = sum(r['completed'] for r in records[2:])
    all_n = sum(r['completed'] for r in records)
    print(f'\nThe measured stages settled {n:,} unique transfers. Including warmup and quota '
          f'checks, PostgreSQL recorded {all_n:,} settlements and {2*all_n:,} ledger entries. '
          'Five quota requests returned 429. No other HTTP failures or outstanding payments remained.')

if __name__ == '__main__':
    report(read_run(Path(sys.argv[1])))
