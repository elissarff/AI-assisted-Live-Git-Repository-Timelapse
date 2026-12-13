import test from 'node:test';
import assert from 'node:assert/strict';
import { MemoryRequestCache, metricsCacheKey } from '../src/api/memoryRequestCache.ts';

test('reopening a resource reuses its value and concurrent readers share one request', async () => {
  const cache = new MemoryRequestCache();
  let calls = 0;
  const load = async () => { calls++; return { commits: 3 }; };
  const [first, second] = await Promise.all([cache.get('summary', load), cache.get('summary', load)]);
  assert.equal(first, second);
  assert.equal(await cache.get('summary', load), first);
  assert.equal(calls, 1);
});
test('failed requests can be retried', async () => {
  const cache = new MemoryRequestCache();
  await assert.rejects(cache.get('files', async () => { throw new Error('temporary'); }));
  assert.deepEqual(await cache.get('files', async () => ['source.java']), ['source.java']);
});
test('repository, branch, revision, history size, and metric have isolated cache keys', () => {
  const key = (...args) => metricsCacheKey(...args);
  const variants = [
    ['repo', 'main', 'head', 3, 'files'], ['other', 'main', 'head', 3, 'files'],
    ['repo', 'feature/one', 'head', 3, 'files'], ['repo', 'main', 'new-head', 3, 'files'],
    ['repo', 'main', 'head', 4, 'files'], ['repo', 'main', 'head', 3, 'summary'],
  ];
  assert.equal(new Set(variants.map(args => key(...args))).size, variants.length);
});
test('sync invalidation cannot let an obsolete failed request remove a newer request', async () => {
  const cache = new MemoryRequestCache();
  let rejectOld;
  const old = cache.get('summary', () => new Promise((resolve, reject) => { rejectOld = reject; }));
  await Promise.resolve();
  cache.invalidate(key => key === 'summary');
  const fresh = cache.get('summary', async () => 'fresh');
  rejectOld(new Error('old failure'));
  await assert.rejects(old);
  assert.equal(await fresh, 'fresh');
  assert.equal(await cache.get('summary', async () => 'unexpected request'), 'fresh');
});
test('a new page runtime starts empty without persistent storage', async () => {
  let calls = 0;
  const load = async () => ++calls;
  await new MemoryRequestCache().get('summary', load);
  await new MemoryRequestCache().get('summary', load);
  assert.equal(calls, 2);
});
