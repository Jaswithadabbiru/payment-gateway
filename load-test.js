// The JUnit harness sends fixture credentials through stdin to a local k6 container.
// This script has no remote target or production credential inputs.
import http from 'k6/http';
import exec from 'k6/execution';
import { sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';

const cfg = __FIXTURE__;
const base = 'http://127.0.0.1:' + cfg.port + '/accounts/';
const count = {};
for (const key of ['started','immediate','pending','completed','replays','limited','errors','polls']) {
    count[key] = new Counter('pg_' + key);
}
const post = new Trend('pg_post_ms', true);
const settlement = new Trend('pg_settlement_ms', true);

function scenario() {
    const common = { gracefulStop: '60s' };
    if (cfg.name === 'quota') {
        return { ...common, executor:'per-vu-iterations', vus:1, iterations:65, maxDuration:'60s' };
    }
    if (cfg.rate > 0) {
        return { ...common, executor:'constant-arrival-rate', rate:cfg.rate, timeUnit:'1s',
            duration: cfg.seconds + 's', preAllocatedVUs:cfg.vus, maxVUs:cfg.vus };
    }
    return { ...common, executor:'constant-vus', vus:cfg.vus, duration:cfg.seconds + 's' };
}

export const options = {
    scenarios: { payments: scenario() },
    summaryTrendStats: ['p(50)','p(95)','p(99)'],
    maxRedirects: 0,
    systemTags: ['status','method','name','scenario']
};

export default function () {
    const i = exec.scenario.iterationInTest;
    const customer = cfg.customers[i % cfg.customers.length];
    const body = JSON.stringify({fromAccountId:customer.from, toAccountId:customer.to,
        amount:1, idempotencyKey:cfg.name + '-' + i});
    const params = { headers: { Authorization: customer.auth, 'Content-Type':'application/json' },
        timeout: '20s', tags:{ name:'transfer' } };
    count.started.add(1);
    const start = Date.now();
    let r = http.post(base+'transfer',body,params);
    if (r.status === 429) {
        count.limited.add(1);
        return;
    }
    if (r.status !== 200 && r.status !== 202) {
        count.errors.add(1);
        return;
    }
    post.add(r.timings.duration);
    count[r.status === 200 ? 'immediate' : 'pending'].add(1);
    const id = r.json('paymentId');
    if (!id) { count.errors.add(1); return; }
    let state = r.json('status');
    while (state === 'PENDING' && Date.now()-start < 35000) {
        sleep(Date.now()-start < 2000 ? 0.1 : 0.25);
        count.polls.add(1);
        r = http.get(base+'payments/'+id, {headers:params.headers, timeout:'10s', tags:{name:'status'}});
        if (r.status !== 200 || r.json('paymentId') !== id) { count.errors.add(1); return; }
        state = r.json('status');
    }
    if (state !== 'SUCCEEDED') { count.errors.add(1); return; }
    settlement.add(Date.now()-start);
    count.completed.add(1);
    if (cfg.name === 'retry' && i%5 === 0) {
        const replay = http.post(base+'transfer',body,params);
        if (replay.status !== 200 || replay.json('paymentId') !== id ||
                replay.json('status') !== 'SUCCEEDED') {
            count.errors.add(1);
        } else {
            count.replays.add(1);
        }
    }
}

export function handleSummary(data) {
    const result = { name:cfg.name, vus:cfg.vus, seconds:cfg.seconds, rate:cfg.rate,
        elapsedMs:data.state.testRunDurationMs };
    function value(name,field) {
        const m = data.metrics[name];
        return m ? m.values[field] : 0;
    }
    for (const key of Object.keys(count)) result[key] = value('pg_'+key,'count');
    result.dropped = value('dropped_iterations','count');
    result.iterations = value('iterations','count');
    for (const key of ['post','settlement']) {
        for (const p of [50,95,99]) result[key+p] = value('pg_'+key+'_ms','p('+p+')');
    }
    return { stdout:'K6_RESULT '+JSON.stringify(result)+'\n' };
}
