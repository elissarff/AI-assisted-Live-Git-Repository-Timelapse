import { getMetric, getMetricSummary, type MetricName } from "./commits";
import { MemoryRequestCache, metricsCacheKey } from "./memoryRequestCache";
import type { Commit } from "../types/git";
import type { Repository } from "../types/repository";

export type MetricsContext = { repository: Repository; branch: string; commits: Commit[] };
const contexts = new Map<string, MetricsContext>();
const requests = new MemoryRequestCache();
export const metricNames: MetricName[] = ["activityOverTime", "contributors", "files", "directories", "filesChangedTogether"];
const contextKey = (repo: string, branch: string) => JSON.stringify([repo, branch]);
const key = (context: MetricsContext, resource: string) => metricsCacheKey(context.repository.id, context.branch, context.commits.at(-1)?.sha ?? "empty", context.commits.length, resource);

export function rememberMetricsContext(repository: Repository, branch: string, commits: Commit[]) {
  const context = { repository, branch, commits };
  contexts.set(contextKey(repository.id, branch), context);
  return context;
}
export const getMetricsContext = (repo: string, branch: string) => contexts.get(contextKey(repo, branch));
export const loadMetricsSummary = (context: MetricsContext) => requests.get(key(context, "summary"), () => getMetricSummary(context.repository.id, context.branch || undefined));
export const loadMetricDetail = <K extends MetricName>(context: MetricsContext, name: K) => requests.get(key(context, name), () => getMetric(context.repository.id, name, context.branch || undefined));
export function invalidateRepositoryMetrics(repo: string) {
  requests.invalidate(value => JSON.parse(value)[0] === repo);
}
