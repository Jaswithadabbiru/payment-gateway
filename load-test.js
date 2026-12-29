import http from 'k6/http';
import { check, sleep } from 'k6';

export let options = {
  vus: 1,
  duration: '3s',
};

export default function () {
  if (!__ENV.ACCESS_TOKEN || !__ENV.FROM_ID || !__ENV.TO_ID) throw new Error("Set ACCESS_TOKEN, FROM_ID and TO_ID");

  const uniqueKey =
    `${Date.now()}-${Math.random()}-${__VU}-${__ITER}`;

  const payload = JSON.stringify({
    fromAccountId: Number(__ENV.FROM_ID),
    toAccountId: Number(__ENV.TO_ID),
    amount: 10,
    idempotencyKey: uniqueKey
  });

  const params = {
    headers: {
      Authorization: 'Bearer ' + __ENV.ACCESS_TOKEN,
      'Content-Type': 'application/json',
    },
  };

  let response = http.post(
    'http://localhost:8080/accounts/transfer',
    payload,
    params
  );
  console.log(`Status: ${response.status}`);
  console.log(response.body);

  check(response, {
  'status is 200': (r) => r.status === 200,
});

  sleep(1);
}