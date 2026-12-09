export type ScoredRange = {startLine: number; endLine: number; relevance?: number};
export function lineRelevance(ranges: ScoredRange[], line?: number): number | undefined {
  const values = ranges.filter(range => line != null && line >= range.startLine && line <= range.endLine && validRelevance(range.relevance)).map(range => range.relevance!);
  return values.length ? Math.max(...values) : undefined;
}
export function validRelevance(value: unknown): value is number { return typeof value === "number" && Number.isFinite(value) && value >= 0 && value <= 1; }
export function relevanceLabel(value: number): string {
  return Math.round(value * 100) === 0 ? "Low relevance" : `AI relevance ${Math.round(value * 100)}%`;
}
export function relevanceColor(value?: number): string | undefined {
  return validRelevance(value) ? `rgba(139, 92, 246, ${(0.08 + 0.30 * value).toFixed(4)})` : undefined;
}
export function pathRelevance(scores: Record<string, number>, path: string, directory: boolean): number | undefined {
  const values = Object.entries(scores).filter(([key, value]) => validRelevance(value) && (directory ? !path || key.startsWith(`${path}/`) : key === path)).map(([, value]) => value);
  return values.length ? Math.max(...values) : undefined;
}
