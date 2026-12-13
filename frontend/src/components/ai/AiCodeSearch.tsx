import { useEffect, useRef, useState } from "react";
import type { Commit } from "../../types/git";
import { ApiError } from "../../api/api";
import { searchCode, type CodeSearchHit, type CodeSearchResult, type CodeSearchRange } from "../../api/codeSearch";
import { relevanceColor, relevanceLabel, validRelevance } from "../../api/searchHighlights";
import "./AiCodeSearch.scss";
import { useAiConsent } from "./AiConsentProvider";

type Props = {repoKey: string; sha: string; head: string; commits: Commit[]; onStart: () => void; onResults: (result: CodeSearchResult | null) => void; onNavigate: (hit: CodeSearchHit) => void};
export default function AiCodeSearch({repoKey, sha, head, commits, onResults, onNavigate, onStart}: Props) {
  const { allowed, reason } = useAiConsent();
  const [scope, setScope] = useState<"COMMIT" | "HISTORY">("COMMIT");
  const [rangeType, setRangeType] = useState("dates");
  const [from, setFrom] = useState(""), [to, setTo] = useState("");
  const [fromSha, setFromSha] = useState(""), [toSha, setToSha] = useState("");
  const [query, setQuery] = useState("");
  const [result, setResult] = useState<CodeSearchResult | null>(null);
  const [busy, setBusy] = useState(false), [error, setError] = useState("");
  const [activeHit, setActiveHit] = useState(-1);
  const version = useRef(0);
  const pending = useRef<{sha: string; query: string; range?: CodeSearchRange; retrievalQuery?: string; judgePending: boolean} | null>(null);
  const opened = useRef(false);
  const selectedHit = useRef("");
  const hitKey = (hit: CodeSearchHit, fallback: string) => `${hit.sha ?? fallback}:${hit.path}:${hit.startLine}:${hit.endLine}:${hit.changeSha ?? ""}:${hit.side ?? ""}`;
  const accept = (response: CodeSearchResult) => {
    if (response.status !== "COMPLETED") throw new Error(response.error || "Search could not complete. Try again.");
    setResult(response); onResults(response.method === "AI_REVIEWED" ? response : null);
    if (pending.current && (response.method === "AI_REVIEWED" || response.aiError || !response.indexing)) pending.current.judgePending = false;
    if (pending.current && response.searchQuery) pending.current.retrievalQuery = response.searchQuery;
    if (!opened.current && response.method === "AI_REVIEWED" && response.hits.length) {
      opened.current = true; selectedHit.current = hitKey(response.hits[0], response.sha); setActiveHit(0);
      onNavigate({...response.hits[0], sha: response.hits[0].sha ?? response.sha});
    } else setActiveHit(response.hits.findIndex(hit => hitKey(hit, response.sha) === selectedHit.current));
  };
  useEffect(() => () => { ++version.current; }, []);
  const clear = () => { ++version.current; setBusy(false); setError(""); setResult(null); setActiveHit(-1); pending.current = null; opened.current = false; selectedHit.current = ""; onResults(null); };
  // A history result survives its own revision jumps. A snapshot request never follows a moving target.
  const snapshotIdentity = scope === "COMMIT" ? sha : "history";
  useEffect(() => { clear(); }, [snapshotIdentity, allowed]);
  const complete = scope === "COMMIT" || (rangeType === "dates" ? !!from && !!to && from <= to : !!fromSha && !!toSha);
  const run = async (retryIndex = false) => {
    if (!allowed || !query.trim() || busy || !complete) return;
    onStart();
    const current = ++version.current;
    const range: CodeSearchRange | undefined = scope === "HISTORY" ? {scope: "HISTORY", head, ...(rangeType === "dates" ? {from, to} : {fromSha, toSha})} : undefined;
    const searchQuery = query.trim();
    pending.current = {sha, query: searchQuery, range, judgePending: true};
    setBusy(true); setError("");
    setResult(null); onResults(null); setActiveHit(-1); opened.current = false; selectedHit.current = "";
    try {
      const response = await searchCode(repoKey, sha, searchQuery, range, "JUDGE", retryIndex);
      if (version.current !== current) return;
      accept(response);
    } catch (err) {
      if (version.current !== current) return;
      const details = err instanceof ApiError ? err.data as {message?: string} : undefined;
      setError(details?.message ?? (err instanceof Error ? err.message : "Search unavailable"));
    } finally { if (version.current === current) setBusy(false); }
  };
  useEffect(() => {
    if (!allowed || !result?.indexing || result.method === "AI_REVIEWED" || result.aiError || busy || !pending.current) return;
    const current = version.current;
    const timer = window.setTimeout(() => {
      const request = pending.current;
      if (!request || current !== version.current) return;
      // Poll local retrieval only. Progress refresh never generates AI work or moves an opened result.
      void searchCode(repoKey, request.sha, request.retrievalQuery ?? request.query, request.range, "SEARCH").then(async response => {
        if (current !== version.current) return;
        if (request.judgePending && response.hits.length) {
          request.judgePending = false; setBusy(true);
          try {
            const reviewed = await searchCode(repoKey, request.sha, request.query, request.range, "JUDGE");
            if (current === version.current) accept(reviewed);
          } finally { if (current === version.current) setBusy(false); }
        } else accept(response);
      }).catch(() => { if (current === version.current) setError("Could not refresh index progress. Run search again to retry."); });
    }, 4000);
    return () => window.clearTimeout(timer);
  }, [result, busy, repoKey, allowed]);
  return <section className="ai-code-search" aria-label="AI code search" aria-busy={busy}>
    <div className="ai-search-title"><strong>✦ Find the code behind an idea</strong><span>{scope === "COMMIT" ? `Current revision · ${sha.slice(0,8)}` : `Evolution through branch head · ${head.slice(0,8)}`}</span></div>
    <div className="ai-search-scope" role="group" aria-label="Search scope">
      <button type="button" aria-pressed={scope === "COMMIT"} onClick={() => { clear(); setScope("COMMIT"); }}>Current commit</button>
      <button type="button" aria-pressed={scope === "HISTORY"} onClick={() => { clear(); setScope("HISTORY"); }}>Evolution across commits</button>
    </div>
    {scope === "HISTORY" && <div className="ai-search-range">
      <label>Range by<select value={rangeType} onChange={event => { clear(); setRangeType(event.target.value); }}><option value="dates">Dates (UTC)</option><option value="commits">Commit IDs</option></select></label>
      {rangeType === "dates" ? <>
        <label>From date<input type="date" value={from} max={to || undefined} onChange={event => { clear(); setFrom(event.target.value); }}/></label>
        <label>To date<input type="date" value={to} min={from || undefined} onChange={event => { clear(); setTo(event.target.value); }}/></label>
      </> : <>
        <label>From commit<select value={fromSha} onChange={event => { clear(); setFromSha(event.target.value); }}><option value="">Choose start commit</option>{commits.map(commit => <option key={commit.sha} value={commit.sha}>{commit.sha.slice(0,8)} · {commit.message.slice(0,60)}</option>)}</select></label>
        <label>To commit<select value={toSha} onChange={event => { clear(); setToSha(event.target.value); }}><option value="">Choose end commit</option>{commits.map(commit => <option key={commit.sha} value={commit.sha}>{commit.sha.slice(0,8)} · {commit.message.slice(0,60)}</option>)}</select></label>
      </>}
      <p>Search changes along this branch’s main history, including both endpoints. Choose an earlier start and a later end.</p>
    </div>}
    <form onSubmit={event => { event.preventDefault(); void run(); }}><input aria-label="Describe the code to find" placeholder="e.g. Where do we stop someone from accessing another user’s data?" maxLength={600} value={query} onChange={event => setQuery(event.target.value)}/><button type="submit" disabled={!allowed || busy || !query.trim() || !complete} title={!allowed ? reason : undefined}>{busy ? "Reviewing…" : "Find code"}</button>{(busy || result || error) && <button type="button" className="ai-search-clear" onClick={clear}>Clear</button>}</form>
    {!result && !busy && !error && <p>Describe a behavior, feature, or concept. AI interprets your question, finds related code, and highlights the ranges that matter most.</p>}
    {busy && <p role="status">{scope === "HISTORY" ? "Retrieving and reviewing history code…" : "Retrieving and reviewing code…"}</p>}
    {error && <p role="alert">{error} <button type="button" onClick={() => void run()}>Retry</button></p>}
    {result && <div className="ai-search-results">{result.method === "AI_REVIEWED" && <p>{result.summary}</p>}
      {result.aiError && <p role="alert">{result.aiError} AI search did not finish. <button type="button" disabled={busy} onClick={() => void run()}>Retry AI search</button></p>}
      {result.method === "AI_REVIEWED" && <div className="ai-relevance-legend"><span aria-hidden="true"/><span>Lighter purple: weaker relevance → stronger purple: more important. AI estimates; no score cutoff.</span></div>}
      {result.method === "AI_REVIEWED" && <div className="ai-search-result-meta">{result.hits.length} code ranges · {result.scope === "HISTORY" ? `${result.coverage?.commitsIndexed ?? result.commitsRead} / ${result.coverage?.commitsTotal ?? result.commitsInRange} commits indexed · ` : ""}{result.coverage?.filesIndexed ?? result.filesRead} file observations indexed · {result.method === "AI_REVIEWED" ? `${result.reviewedCount} AI-reviewed candidates · ranked by relevance` : "Preparing AI review"}{result.partial ? " · Partial coverage" : ""}</div>}
      {result.indexing && <p role="status">Building the shared local index in the background. {result.method === "AI_REVIEWED" ? "Run search again to review newly indexed code." : "Preparing relevant code for AI review…"}</p>}
      {result.indexFailed && <p role="status">Some indexing could not finish. <button type="button" disabled={busy} onClick={() => void run(true)}>Retry indexing</button></p>}
      {(result.coverage?.skippedFiles ?? 0) > 0 && <p className="ai-search-result-meta">{result.coverage?.skippedFiles} file observations skipped, including binary or unsupported source.</p>}
      {!result.indexing && !result.aiError && result.method !== "AI_REVIEWED" && <p>No matching source was found for this request. Try rephrasing the question.</p>}
      {result.method === "AI_REVIEWED" && result.scope === "HISTORY" && !result.hits.some(hit => hit.sha === sha) && result.hits.length > 0 && <p>Choose a result to open a revision with matching code. Highlights follow that revision.</p>}
      {result.method === "AI_REVIEWED" && <ol>{result.hits.map((hit, i) => <li className={validRelevance(hit.relevance) ? "ai-reviewed" : ""} style={{"--ai-highlight": relevanceColor(hit.relevance)} as React.CSSProperties} key={`${hit.sha ?? result.sha}:${hit.path}:${hit.startLine}:${hit.endLine}:${hit.changeSha ?? ""}:${hit.side ?? ""}`}><button type="button" className={i === activeHit ? "is-active" : ""} aria-pressed={i === activeHit} onClick={() => { opened.current = true; selectedHit.current = hitKey(hit, result.sha); setActiveHit(i); onNavigate({...hit, sha: hit.sha ?? result.sha}); }}><span className="ai-search-rank">{i + 1}</span><span><span className="ai-search-revision">{(hit.sha ?? result.sha).slice(0,8)}{hit.side === "BEFORE" && hit.changeSha ? ` · before change ${hit.changeSha.slice(0,8)}` : ""}{hit.date ? ` · change date ${hit.date}` : ""}{hit.commitMessage ? ` · ${hit.commitMessage}` : ""}</span><code>{hit.path}:{hit.startLine}–{hit.endLine}</code><span className="ai-search-reason">{validRelevance(hit.relevance) && <strong className="ai-relevance-score">{relevanceLabel(hit.relevance)} · </strong>}{hit.reason}</span></span><span aria-hidden="true">↗</span></button></li>)}</ol>}
    </div>}
  </section>;
}
