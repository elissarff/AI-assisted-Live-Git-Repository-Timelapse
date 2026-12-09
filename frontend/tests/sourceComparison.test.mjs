import test from 'node:test';
import assert from 'node:assert/strict';
import { changedLines } from '../src/components/sourceComparison.ts';

test('insertions and deletions leave unchanged neighboring lines unmarked', () => {
  const [before, after] = changedLines(['start', 'removed', 'end'], ['start', 'added', 'extra', 'end']);
  assert.deepEqual([...before], [1]); assert.deepEqual([...after], [1, 2]);
});
test('inferred continuity with identical source has no yellow highlights', () => {
  const [before, after] = changedLines(['class A {', '}'], ['class A {', '}']);
  assert.equal(before.size + after.size, 0);
});
test('large declarations retain unchanged prefix and suffix within bounded memory', () => {
  const before = Array.from({length: 1600}, (_, i) => `line ${i}`), after = [...before]; after[800] = 'changed';
  const [a, b] = changedLines(before, after);
  assert.deepEqual([...a], [800]); assert.deepEqual([...b], [800]);
});
