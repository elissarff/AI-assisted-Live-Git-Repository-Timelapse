import ErrorMessage from "../ErrorMessage";
import { runCategorization } from "../../api/categorizationRun";
import { useEffect, useRef, useState } from "react";
import { categorize, getCategories, type Categories, type Classification } from "../../api/explicitAi";
import "./ExplicitAi.scss";
import { useAiConsent } from "./AiConsentProvider";
import { FilterSelect } from "../filters/FilterInput";
import modes from "../filters/filterModes.json";

type Props = {
  repoKey: string;
  branch: string;
  onUpdate: (value: Record<string, Classification>) => void;
  category: string;
  tag: string;
  onCategory: (value: string) => void;
  onTag: (value: string) => void
};

export default function AiCategories({ repoKey, branch, onUpdate, category, tag, onCategory, onTag }: Props) {
  const { allowed, reason } = useAiConsent();
  const [state, setState] = useState<Categories>();
  const [busy, setBusy] = useState(false);
  const [retryIn, setRetryIn] = useState(0);
  const [error, setError] = useState("");
  const version = useRef(0);
  const [failedAction, setFailedAction] = useState<"load" | "categorize">("load");
  useEffect(() => {
    const current = ++version.current;
    setState(undefined); setError(""); setFailedAction("load"); setBusy(false); setRetryIn(0); onUpdate({}); onCategory(""); onTag("");
    if (!allowed) return () => { ++version.current; };
    void getCategories(repoKey, branch).then(value => { if (version.current === current) { setState(value); onUpdate(value.commits); } })
      .catch(() => { if (version.current === current) setError("Couldn't load tags"); });
    return () => { ++version.current; };
  }, [repoKey, branch, allowed]);
  const run = async () => {
    if (!allowed) return;
    const current = ++version.current;
    setBusy(true); setError(""); setRetryIn(0); setFailedAction("categorize");
    try {
      await runCategorization({
        requestBatch: () => categorize(repoKey, branch),
        isActive: () => version.current === current,
        onProgress: next => { setState(next); onUpdate(next.commits); },
        onWait: seconds => { if (version.current === current) setRetryIn(seconds); },
      });
    } catch (e) { if (version.current === current) setError(e instanceof Error ? e.message : "Try again"); }
    finally { if (version.current === current) { setBusy(false); setRetryIn(0); } }
  };
  const values = Object.values(state?.commits ?? {});
  return <div className="ai-categories">
    <div className="ai-category-line">
      <FilterSelect label={modes.category.label} value={category} onChange={onCategory} placeholder={modes.category.placeholder} options={[...new Set(values.map(v=>v.category))].sort().map(v=>({value:v,label:v}))}/>
    <button type="button" className="ai-action" disabled={!allowed || busy || (!!state && state.total === state.classified)} onClick={() => void run()} title={!allowed ? reason : state && state.total === state.classified ? "All commits are categorized. Use the category and tag filters." : "Categorize commits to filter by category and tag"}>{busy ? `Tagging ${state?.classified ?? 0}/${state?.total ?? "…"}${retryIn > 0 ? ` · resuming in ${retryIn}s` : ""}` : state && state.total === state.classified ? "✓ Categorized" : "✦ Categorize"}</button>
    {busy && <button type="button" className="ai-action" aria-label="Stop after current batch" onClick={() => { ++version.current; setBusy(false); setRetryIn(0); }}>
      ×</button>}
    </div>
    <FilterSelect label={modes.tag.label} value={tag} onChange={onTag} placeholder={modes.tag.placeholder} options={[...new Set(values.flatMap(v=>v.tags))].sort().map(v=>({value:v,label:v}))}/>
    {error && <ErrorMessage message={failedAction === "load" ? "Tags couldn't load" : "Categorization stopped"} details={error} busy={busy} onAction={() => {
      if (failedAction === "categorize") { void run(); return; }
      const current = ++version.current;
      setBusy(true); setError("");
      void getCategories(repoKey, branch).then(value => { if (version.current === current) { setState(value); onUpdate(value.commits); } })
        .catch(() => { if (version.current === current) setError("Couldn't load tags"); })
        .finally(() => { if (version.current === current) setBusy(false); });
    }} />}

  </div>;
}
