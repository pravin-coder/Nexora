import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter } from 'k6/metrics';

const throttledResponses = new Counter('nexora_throttled_429_503');

export const options = {
  stages: [
    { duration: '30s', target: 10 },
    { duration: '60s', target: 30 },
    { duration: '30s', target: 0 },
  ],
  thresholds: {
    http_req_duration: ['p(95)<1200'],
    http_req_failed: ['rate<0.05'],
  },
};

const BASE_URL = __ENV.BASE_URL || 'http://127.0.0.1:8080';
const TEST_EMAIL = __ENV.TEST_EMAIL || 'loadtest@nexora.local';
const TEST_PASSWORD = __ENV.TEST_PASSWORD || 'LoadTestPassword123!';

export function setup() {
  // Attempt registration (409 is fine if account already exists)
  http.post(
    `${BASE_URL}/api/v1/auth/register`,
    JSON.stringify({ email: TEST_EMAIL, password: TEST_PASSWORD, displayName: 'Load Tester' }),
    { headers: { 'Content-Type': 'application/json' } }
  );

  const loginRes = http.post(
    `${BASE_URL}/api/v1/auth/login`,
    JSON.stringify({ email: TEST_EMAIL, password: TEST_PASSWORD }),
    { headers: { 'Content-Type': 'application/json' } }
  );
  check(loginRes, { 'login 200': (r) => r.status === 200 });
  return { token: loginRes.json('accessToken') };
}

export default function (data) {
  const headers = { Authorization: `Bearer ${data.token}` };

  const listRes = http.get(`${BASE_URL}/api/v1/files`, { headers });
  if (listRes.status === 429 || listRes.status === 503) {
    throttledResponses.add(1);
    check(listRes, { 'has Retry-After': (r) => Boolean(r.headers['Retry-After']) });
  } else {
    check(listRes, { 'list files 200': (r) => r.status === 200 });
  }

  const photosRes = http.get(`${BASE_URL}/api/v1/photos?page=0&size=20`, { headers });
  if (photosRes.status === 429 || photosRes.status === 503) {
    throttledResponses.add(1);
  } else {
    check(photosRes, { 'list photos 200': (r) => r.status === 200 });
  }

  sleep(1);
}
