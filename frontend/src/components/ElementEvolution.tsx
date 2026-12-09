import { useEffect, useState } from "react";
import { ApiError } from "../api/api";
import { getElementEvolution, loadElementEvolution } from "../api/evolution";
import type { EvolutionGraph, EvolutionNode } from "../types/evolution";
import EvolutionComparison from "./EvolutionComparison";
import ErrorMessage from "./ErrorMessage";
import "./ElementEvolution.scss";

type Props = { repoKey:string; head:string; path:string; onNavigate:(node:EvolutionNode)=>void };
const labels:Record<string,string> = { CHANGE:"Declaration changed", RENAME:"Renamed", MOVE:"Moved", MOVE_RENAME:"Moved and renamed", EXTRACT:"Extraction branch", CONTINUE:"Source continued after extraction", CONTINUITY:"Inferred continuity", CANDIDATE:"Possible relationship" };
export default function ElementEvolution({repoKey,head,path,onNavigate}:Props) {
  const [step,setStep] = useState(0);
  const [open,setOpen] = useState(false);
  const [selectedId,setSelectedId] = useState("");
  const [graph,setGraph] = useState<EvolutionGraph>();
  const [busy,setBusy] = useState(false);
  const [error,setError] = useState("");
  const [refresh,setRefresh] = useState(0);
  useEffect(()=>{
    if (!open) return;
    let active=true; setBusy(true); setError(""); setGraph(undefined);
    void (async()=>{
      try {
        let value=await getElementEvolution(repoKey,head,path,selectedId || undefined);
        if (!active) return;
        // Bounded materialization of existing evidence; never starts a detector or AI call.
        for(let batch=0; batch<10 && value.coverage.unindexedRefactorings>0 && active; batch++) {
          const progress=await loadElementEvolution(repoKey,head);
          if(!active)return;
          value=await getElementEvolution(repoKey,head,path,selectedId || undefined);
          if(progress.indexedThisRequest===0)break;
        }
        if(active) { setGraph(value); setStep(0); }
      } catch(err) {
        if(!active)return;
        // A detector retry may replace the saved identities while this panel is open.
        if(err instanceof ApiError && err.status===404 && selectedId) {
          setSelectedId("");
          return;
        }
        const details=err instanceof ApiError ? err.data as {message?:string} : undefined;
        setError(details?.message ?? (err instanceof Error ? err.message : "Element history could not load"));
      } finally { if(active)setBusy(false); }
    })();
    return()=>{active=false;};
  },[repoKey,head,path,selectedId,open,refresh]);
  const nodes=new Map((graph?.nodes ?? []).map(node=>[node.id,node]));
  const options=[...(graph?.elements ?? [])];
  const pinned=nodes.get(selectedId);
  if(pinned && !options.some(node=>node.id===selectedId))options.unshift(pinned);
  return <section className="element-evolution" aria-label="Code-element evolution">
    <div className="element-evolution-heading"><button type="button" className="element-evolution-toggle" aria-expanded={open} onClick={()=>setOpen(value=>!value)}>{open?"▾":"▸"} Method and class evolution</button>{open && <span>Through branch head {head.slice(0,8)}</span>}</div>
    {open && <div className="element-evolution-body" aria-busy={busy}>
      <p className="element-evolution-note">Follow methods and classes observed in structural refactorings. Extractions branch into new elements; dotted links are inferred.</p>
      {busy && <p role="status">Loading element history…</p>}
      {error && <ErrorMessage message="Element history could not load" details={error} onAction={()=>setRefresh(value=>value+1)} />}
      {!busy && graph && <>
        <div className="element-evolution-controls"><label>Element <select value={selectedId} onChange={event=>setSelectedId(event.target.value)}><option value="">Choose a method or class</option>{options.map(node=><option key={node.id} value={node.id}>{node.kind==="METHOD"?"Method":"Class"}: {node.signature} · L{node.startLine} · {node.sha.slice(0,8)}</option>)}</select></label><button type="button" onClick={()=>setRefresh(value=>value+1)}>{graph.coverage.unindexedRefactorings>0?"Load more history":"Refresh history"}</button></div>
        <p className="element-evolution-coverage">{graph.coverage.completed}/{graph.coverage.commits} commits analyzed{graph.coverage.pending+graph.coverage.notAnalyzed>0?` · ${graph.coverage.pending+graph.coverage.notAnalyzed} awaiting analysis`:""}{graph.coverage.failed>0?` · ${graph.coverage.failed} failed analyses`:""}{graph.coverage.unindexedRefactorings>0?" · more saved history available":""}</p>
        {graph.partial && <p className="element-evolution-note">This history is bounded and may be incomplete.</p>}
        {!options.length && <p>No method or class relationships have been observed for this file in the analyzed first-parent history. Pending or failed analyses can leave gaps.</p>}
        {selectedId && graph.links.length>0 && (() => {
          const link = graph.links[Math.min(step, graph.links.length - 1)];
          const before = nodes.get(link.fromId), after = nodes.get(link.toId);
          return <details className="evolution-comparison-addon"><summary>Compare source across evolution</summary><div className="evolution-player">
            <div className="evolution-player-heading"><strong>Evolution playback</strong><span>{step + 1} / {graph.links.length} relationships</span></div>
            <div className="evolution-slider"><button type="button" disabled={step === 0} onClick={() => setStep(v => v - 1)} aria-label="Previous evolution">←</button><input type="range" aria-label="Evolution history" min={0} max={graph.links.length - 1} value={step} onChange={event => setStep(Number(event.target.value))}/><button type="button" disabled={step === graph.links.length - 1} onClick={() => setStep(v => v + 1)} aria-label="Next evolution">→</button></div>
            <div className="evolution-stops" aria-label="Evolution relationships">{graph.links.map((item, i) => <button type="button" key={item.id} aria-pressed={i === step} className={`${i === step ? "is-active" : ""} ${item.confidence === "INFERRED" ? "is-inferred" : ""}`} onClick={() => setStep(i)} title={item.description}>{i + 1} · {labels[item.relation] ?? item.relation}</button>)}</div>
            <div className="element-evolution-event"><strong>{labels[link.relation] ?? link.relation}</strong><span className="element-confidence">{link.confidence === "INFERRED" ? "Inferred · inspect source" : "Detector-confirmed"}</span><code>{link.commitSha.slice(0,8)}</code></div>
            {link.commitMessage && <p>{link.commitMessage}</p>}
            <EvolutionComparison key={link.id} repoKey={repoKey} link={link} before={before} after={after} onNavigate={onNavigate}/>
            <details><summary>Relationship evidence</summary><p>{link.description}</p><p>{link.reason}</p></details>
          </div></details>;
        })()}
        {selectedId && graph.links.length>0 && <ol className="element-evolution-timeline">{graph.links.map(link=>{
          const before=nodes.get(link.fromId),after=nodes.get(link.toId);
          return <li key={link.id} className={link.confidence==="INFERRED"?"is-inferred":"is-confirmed"}>
            <div className="element-evolution-event"><strong>{labels[link.relation] ?? link.relation}</strong><span className="element-confidence">{link.confidence==="CONFIRMED"?"Detector-confirmed":"Inferred · inspect source"}</span>{after && <button type="button" onClick={()=>onNavigate(after)} title={link.commitMessage || link.description}>{link.commitSha.slice(0,8)}</button>}</div>
            {link.commitMessage && <p>{link.commitMessage}</p>}
            <div className="element-evolution-locations">{([before,after] as const).map((node,side)=>node && <button type="button" key={`${side}-${node.id}`} onClick={()=>onNavigate(node)}><small>{side===0?"Before":"After"} · {node.sha.slice(0,8)}</small><span>{node.signature}</span><code>{node.filePath}:{node.startLine}–{node.endLine}</code></button>)}</div>
            <details><summary>Relationship evidence</summary><p>{link.description}</p><p>{link.reason}</p></details>
          </li>;
        })}</ol>}
        {selectedId && !graph.links.length && <p>No connected evolution links were found in this history window.</p>}
      </>}
    </div>}
  </section>;
}
