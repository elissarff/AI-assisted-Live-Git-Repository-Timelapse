import test from 'node:test';
import assert from 'node:assert/strict';
import { runCategorization } from '../src/api/categorizationRun.ts';

const progress = classified => ({ status: 'COMPLETED', total: 119, classified, commits: {} });
const throttled = { status: 'FAILED', code: 'AI_RATE_LIMITED', retryAfterMs: 61000,
  error: "You're requesting AI too quickly. Try again later." };

function fixture(responses) {
  let time = 0;
  const output = { calls: 0, slept: 0, progress: [], waits: [], active: true };
  output.options = {
    requestBatch: async () => {
      output.calls++;
      assert.ok(responses.length, 'unexpected extra request');
      return responses.shift();
    },
    onProgress: result => output.progress.push(result.classified),
    onWait: seconds => output.waits.push(seconds),
    isActive: () => output.active,
    now: () => time,
    sleep: async ms => { output.slept += ms; time += ms; },
  };
  return output;
}

test('119 commits resume at 72 after a minute allowance wait', async () => {
  const f = fixture([progress(24), progress(48), progress(72), throttled, progress(96), progress(119)]);
  await runCategorization(f.options);
  assert.deepEqual(f.progress, [24, 48, 72, 96, 119]);
  assert.equal(f.calls, 6);
  assert.equal(f.slept, 61000);
  assert.equal(f.waits[0], 61);
  assert.equal(f.waits.at(-1), 0);
});

test('daily, provider and ordinary capacity failures remain manual retries', async () => {
  for (const error of ['Your daily AI allowance is used up.', 'AI is busy. Try again later.', 'AI returned an invalid response.']) {
    const f = fixture([progress(24), { status: 'FAILED', error }]);
    await assert.rejects(runCategorization(f.options), { message: error });
    assert.deepEqual(f.progress, [24]);
    assert.equal(f.calls, 2);
    assert.equal(f.slept, 0);
  }
});

test('stopping or changing repositories during a wait prevents another request', async () => {
  const f = fixture([progress(72), throttled]);
  f.options.sleep = async () => { f.active = false; };
  await runCategorization(f.options);
  assert.equal(f.calls, 2);
  assert.deepEqual(f.progress, [72]);
});

test('responses from cancelled in-flight requests do not change progress', async () => {
  const f = fixture([]);
  f.options.requestBatch = async () => { f.active = false; return progress(24); };
  await runCategorization(f.options);
  assert.deepEqual(f.progress, []);
});

test('repeated quota waits are bounded and keep saved progress', async () => {
  const f = fixture([progress(72), throttled, throttled, throttled, throttled]);
  await assert.rejects(runCategorization(f.options), /Your progress is saved/);
  assert.equal(f.calls, 5);
  assert.equal(f.slept, 3 * 61000);
  assert.deepEqual(f.progress, [72]);
});

test('delayed browser timers use elapsed time rather than counting ticks', async () => {
  const f = fixture([throttled, progress(119)]);
  let time = 0;
  f.options.now = () => time;
  f.options.sleep = async () => { time += 70000; f.slept++; };
  await runCategorization(f.options);
  assert.equal(f.slept, 1);
  assert.equal(f.calls, 2);
});
