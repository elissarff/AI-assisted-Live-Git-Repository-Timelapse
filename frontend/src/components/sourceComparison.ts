// LCS keeps unchanged lines unmarked when code is inserted or removed.
export function changedLines(before: string[], after: string[]): [Set<number>, Set<number>] {
  const left = new Set(before.map((_, i) => i)), right = new Set(after.map((_, i) => i));
  if (before.length * after.length > 2_000_000) {
    let start = 0, a = before.length - 1, b = after.length - 1;
    while (start <= a && start <= b && before[start] === after[start]) { left.delete(start); right.delete(start++); }
    while (a >= start && b >= start && before[a] === after[b]) { left.delete(a--); right.delete(b--); }
    return [left, right];
  }
  const rows = Array.from({length: before.length + 1}, () => new Uint32Array(after.length + 1));
  for (let a = before.length - 1; a >= 0; a--) for (let b = after.length - 1; b >= 0; b--)
    rows[a][b] = before[a] === after[b] ? rows[a + 1][b + 1] + 1 : Math.max(rows[a + 1][b], rows[a][b + 1]);
  let a = 0, b = 0;
  while (a < before.length && b < after.length) {
    if (before[a] === after[b]) { left.delete(a++); right.delete(b++); }
    else if (rows[a + 1][b] >= rows[a][b + 1]) a++; else b++;
  }
  return [left, right];
}
