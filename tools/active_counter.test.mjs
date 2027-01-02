import { test } from 'node:test';
import assert from 'node:assert/strict';
import { DatabaseSync } from 'node:sqlite';
import worker, { ActiveCounter } from '../docs/anon_counter_worker.js';

function fixture() {
  const db = new DatabaseSync(':memory:');
  const storage = {
    sql: { exec(query, ...args) {
      if (/^\s*select/i.test(query)) return db.prepare(query).all(...args);
      db.prepare(query).run(...args);
      return [];
    } },
    transactionSync(callback) {
      db.exec('BEGIN');
      try { const result = callback(); db.exec('COMMIT'); return result; }
      catch (error) { db.exec('ROLLBACK'); throw error; }
    },
  };
  const object = new ActiveCounter({ storage });
  const binding = { idFromName: name => name, get: () => ({
    fetch: (url, init) => object.fetch(new Request(url, init)),
  }) };
  return { ACTIVE_COUNTER: binding };
}

test('simultaneous pings all contribute to daily and monthly counts', async () => {
  const env = fixture();
  const requests = Array.from({ length: 100 }, () => worker.fetch(new Request('https://example.test/ping', {
    method: 'POST', body: JSON.stringify({ d: true, m: true, v: '1.3' }),
  }), env));
  assert.ok((await Promise.all(requests)).every(response => response.status === 204));
  const response = await worker.fetch(new Request('https://example.test/public-stats'), env);
  const data = await response.json();
  assert.equal(Object.values(data.dau)[0], 100);
  assert.equal(Object.values(data.mau)[0], 100);
  assert.equal(Object.values(data.versions)[0], 100);
});

test('includes historic KV totals without rewriting them', async () => {
  const env = fixture();
  const today = new Date().toISOString().slice(0, 10);
  env.COUNTER_KV = {
    list: async () => ({ keys: [{ name: `dau:${today}` }], list_complete: true }),
    get: async () => '7',
  };
  await worker.fetch(new Request('https://example.test/ping', { method: 'POST', body: '{"d":true}' }), env);
  const data = await (await worker.fetch(new Request('https://example.test/public-stats'), env)).json();
  assert.equal(data.dau[today], 8);
});

test('fails closed when atomic storage is not configured', async () => {
  const response = await worker.fetch(new Request('https://example.test/ping', { method: 'POST', body: '{"d":true}' }), {});
  assert.equal(response.status, 500);
});

test('invalid reports never modify aggregates', async () => {
  const env = fixture();
  for (const report of [{}, {d: true, id: "x"}, {m: 1}, {d: "true"}, {d:true, v:"1.3.1"}, null]) {
    const response = await worker.fetch(new Request("https://example.test/ping", {
      method: "POST", body: JSON.stringify(report),
    }), env);
    assert.equal(response.status, 400);
  }
  const data = await (await worker.fetch(new Request("https://example.test/public-stats"), env)).json();
  assert.deepEqual(data.dau, {});
  assert.deepEqual(data.mau, {});
});

test('the 90-day read window includes today and hides expired legacy rows', async () => {
  const env = fixture();
  const day = n => new Date(Date.now() - n * 86400000).toISOString().slice(0, 10);
  env.COUNTER_KV = {
    list: async () => ({ keys: [89,90].map(n => ({name:"dau:" + day(n)})), list_complete: true }),
    get: async () => "2",
  };
  const data = await (await worker.fetch(new Request("https://example.test/public-stats"), env)).json();
  assert.deepEqual(data.dau, {[day(89)]:2});
});
