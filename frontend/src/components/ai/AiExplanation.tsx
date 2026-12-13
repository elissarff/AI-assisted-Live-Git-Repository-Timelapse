import ErrorMessage from "../ErrorMessage";
import { useEffect, useId, useRef, useState } from "react";
import { explain } from "../../api/explicitAi";
import type { AiCommitStatus } from "../../api/aiAnalysis";
import { ApiError } from "../../api/api";
import "./ExplicitAi.scss";
import { useAiConsent } from "./AiConsentProvider";
import { createPortal } from "react-dom";
type Props = { repoKey: string; sha: string; type: "COMMIT" | "FILE_SNAPSHOT" | "REPOSITORY" | "PERIOD" | "FILE_CHANGE" | "FILE_EVOLUTION"; fromSha?: string; toSha?: string; from?: string; to?: string; path?: string; label?: string; panelTarget?: HTMLElement | null; beforeRequest?: () => boolean; active?: boolean; onActiveChange?: (open: boolean) => void };
export default function AiExplanation({ repoKey, sha, type, path, from, to, fromSha, toSha, label = "Explain", active, onActiveChange, panelTarget, beforeRequest }: Props) {
  const { allowed, reason } = useAiConsent();
  const [state, setState] = useState<AiCommitStatus>();
  const [busy, setBusy] = useState(false);
  const [localOpen, setLocalOpen] = useState(false);
  const open = allowed && (active ?? localOpen);
  const setOpen = (value: boolean) => { setLocalOpen(value); onActiveChange?.(value); };
  const isFile = type.startsWith("FILE_");
  const version = useRef(0);
  const panelId = useId();
  useEffect(() => {
    ++version.current; setState(undefined); setBusy(false); setLocalOpen(false);
    return () => { ++version.current; };
  }, [repoKey, sha, type, path, from, to, fromSha, toSha, allowed]);
  useEffect(() => {
    if (!panelTarget) return;
    const close = () => setLocalOpen(false);
    window.addEventListener("ai-close-explanations", close);
    return () => window.removeEventListener("ai-close-explanations", close);
  }, [panelTarget]);
  const run = async () => {
    if (!allowed) return;
    if (state?.analysis) { setOpen(!open); return; }
    const current = ++version.current;
    setBusy(true); setOpen(true);
    try {
      const response = await explain(repoKey, type, sha, path, from, to, fromSha, toSha);
      if (version.current === current) setState(response);
    } catch (error) {
      if (version.current === current) {
        const data = error instanceof ApiError ? error.data as { message?: string } : undefined;
        setState({ status: "FAILED", error: data?.message ?? "Unable to explain. Try again." });
      }
    } finally { if (version.current === current) setBusy(false); }
  };
  const a = state?.analysis;
  const headings = { COMMIT: "Commit explanation", FILE_SNAPSHOT: "File overview", FILE_CHANGE: "File changes", FILE_EVOLUTION: "File evolution", REPOSITORY: "Repository overview", PERIOD: "Range summary" };
  const docked = !!panelTarget;
  const panel = <section id={panelId} className="ai-explanation-panel" aria-label={headings[type]} aria-busy={busy}>
      {!isFile && <div className="ai-panel-heading"><h3><span aria-hidden="true">✦</span> {headings[type]}</h3><button type="button" className="ai-close" aria-label="Collapse explanation" title="Collapse explanation" onClick={() => setOpen(false)}>→</button></div>}
      {type === "PERIOD" && <p className="ai-context">{fromSha ? `${fromSha.slice(0, 8)} → ${toSha?.slice(0, 8)}` : `${from || "Start"} – ${to || "Latest"} · UTC`}</p>}
      {busy && <p className="ai-loading" role="status">Reading the changes…</p>}
      {!busy && state?.error && <ErrorMessage message={state.error} onAction={() => void run()} actionLabel="Retry explanation" busy={busy} />}
      {!busy && a && <>
        <p className="ai-summary">{a.summary}</p>
        <details className="ai-more"><summary>More detail</summary>
        {a.purpose && <div className="ai-purpose"><h4>Likely purpose</h4><p>{a.purpose}</p></div>}
        <dl className="ai-metadata">
          {a.category && <div><dt>Category</dt><dd><span className="ai-chip">{a.category}</span></dd></div>}
          {a.significance && <div><dt>Impact</dt><dd>{a.significance}</dd></div>}
          {!isFile && a.affectedComponents.length > 0 && <div><dt>Components</dt><dd>{a.affectedComponents.map(item => <code key={item}>{item}</code>)}</dd></div>}
          {a.tags.length > 0 && <div><dt>Tags</dt><dd>{a.tags.map(tag => <span className="ai-chip" key={tag}>{tag}</span>)}</dd></div>}
        </dl>
        </details>
        <p className="ai-footnote">AI interpretation · Check against the code</p>
      </>}
    </section>;
  return <div className={`ai-explanation${open && !docked ? " is-open" : ""}`}>
    <button type="button" className={`ai-action${isFile ? " ai-file-tab" : ""}${open ? " is-active" : ""}`} disabled={busy || !allowed} title={!allowed ? reason : undefined} onClick={() => { if (beforeRequest && !beforeRequest()) return; if (open) setOpen(false); else if (a) setOpen(true); else void run(); }} aria-expanded={open} aria-controls={panelId}>{busy ? "Explaining…" : isFile ? label : `✦ ${label}`}</button>
    {open && (panelTarget ? createPortal(panel, panelTarget) : panel)}
  </div>;
}
