"""Summarize the DB5 records printed by DatabaseBenchmarkTest. No dependencies."""
import re
import sys
from collections import defaultdict
from pathlib import Path
from statistics import median

def summarize(file):
    queries, pools = {}, defaultdict(list)
    for raw in file.read_text().splitlines():
        if 'DB5 ' not in raw:
            continue
        line = raw.split('DB5 ', 1)[1]
        values = dict(re.findall(r'(\w+)=([^ ]+)', line))
        if line.startswith('plan '):
            _, version, query = line.split()[:3]
            queries[query, version] = float(values['median_ms']), int(values['blocks'])
        if line.startswith('pool='):
            key = values['pool'], values['hot'], values['pair']
            pools[key].append([float(values[k]) for k in ('ops_s','p50_ms','p95_ms','wait95_ms')])
    if len(queries) != 10 or len(pools) != 12 or any(len(v)!=6 for v in pools.values()):
        raise ValueError(f'Incomplete DB5 run in {file}')
    print(f'### {file.stem}\n')
    print('| SQL | V5 ms | V6 ms | Elapsed change | V5 blocks | V6 blocks |')
    print('|---|---:|---:|---:|---:|---:|')
    for name in ['holds','history','audit','poll','insert']:
        (x, a), (y, b) = queries[name,'V5'], queries[name,'V6']
        print(f'| {name} | {x:.3f} | {y:.3f} | {(y/x-1):+.1%} | {a} | {b} |')
    print('\n| Accounts | Pool | Queries | Lock transactions/s | p50 ms | p95 ms | Borrow p95 ms |')
    print('|---|---:|---:|---:|---:|---:|---:|')
    for hot in ['false','true']:
        for size in ['4','6','10']:
            for pair in ['false','true']:
                rate,p50,p95,wait = map(median,zip(*pools[size,hot,pair]))
                label = 'Shared' if hot=='true' else 'Independent'
                count = 1 if pair=='true' else 2
                print(f'| {label} | {size} | {count} | {rate:.1f} | {p50:.4f} | {p95:.4f} | {wait:.4f} |')
    print()

if __name__ == '__main__':
    for filename in sys.argv[1:]:
        summarize(Path(filename))
