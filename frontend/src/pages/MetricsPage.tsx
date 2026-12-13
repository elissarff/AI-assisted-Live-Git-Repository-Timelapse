import { useEffect, useState } from "react";
import { Link, useParams, useSearchParams } from "react-router-dom";
import SiteHeader from "../components/shared/SiteHeader";
import MetricsExplorer from "../components/MetricsExplorer";
import ErrorMessage from "../components/ErrorMessage";
import { getRepository } from "../api/repositories";
import { getCommits, type MetricName, type MetricSummary } from "../api/commits";
import { getMetricsContext, rememberMetricsContext, loadMetricsSummary, loadMetricDetail, metricNames, type MetricsContext } from "../api/metricsData";
import type { RepositoryMetrics } from "../types/git";
import "./MetricsPage.scss";

export default function MetricsPage() {
  const { repoKey = "" } = useParams();
  const [query] = useSearchParams();
  const branch = query.get("branch") ?? "";
  const [context, setContext] = useState<MetricsContext | null>(null);
  const [metrics, setMetrics] = useState<MetricSummary | null>(null);
  const [details, setDetails] = useState<Partial<RepositoryMetrics>>({});
  const [errors, setErrors] = useState<Partial<Record<MetricName, string>>>({});
  const [error, setError] = useState("");
  const [retry, setRetry] = useState(0);
  const timeline = `/repositories/${encodeURIComponent(repoKey)}?${new URLSearchParams({ branch: context?.branch ?? branch })}`;

  useEffect(() => {
    let active = true;
    setContext(null); setMetrics(null); setDetails({}); setErrors({}); setError("");
    const load = async () => {
      let snapshot = getMetricsContext(repoKey, branch);
      if (!snapshot) {
        const repository = await getRepository(repoKey);
        const selectedBranch = branch || repository.branch;
        snapshot = getMetricsContext(repoKey, selectedBranch) ?? rememberMetricsContext(repository, selectedBranch, await getCommits(repoKey, selectedBranch || undefined));
      }
      if (!active) return;
      setContext(snapshot);
      void loadMetricsSummary(snapshot).then(value => { if (active) setMetrics(value); }).catch(err => { if (active) setError(err instanceof Error ? err.message : "Could not load metrics summary."); });
      for (const name of metricNames) {
        void loadMetricDetail(snapshot, name).then(value => {
          if (active) setDetails(previous => ({ ...previous, [name]: value }));
        }).catch(err => { if (active) setErrors(previous => ({ ...previous, [name]: err instanceof Error ? err.message : "Could not load metric." })); });
      }
    };
    void load().catch(err => { if (active) setError(err instanceof Error ? err.message : "Could not load repository."); });
    return () => { active = false; };
  }, [repoKey, branch, retry]);

  return <div className="site-shell metrics-page">
    <SiteHeader actions={<Link className="metrics-page__back" to={timeline}>← Back to timeline</Link>} />
    <main className="metrics-page__main">
      <div className="metrics-page__identity"><h1>{context?.repository.name ?? "Repository metrics"}</h1>{context && <span>Branch <strong>{context.branch || "default"}</strong></span>}</div>
      {error && <ErrorMessage message={error} onAction={() => setRetry(value => value + 1)} />}
      {Object.keys(errors).length > 0 && <button className="shared-button shared-button--secondary shared-button--small" type="button" onClick={() => setRetry(value => value + 1)}>Retry unavailable metrics</button>}
      {!context && !error && <p role="status">Loading repository metrics…</p>}
      {context && <MetricsExplorer metrics={metrics} details={details} errors={errors} commits={context.commits} />}
    </main>
  </div>;
}
