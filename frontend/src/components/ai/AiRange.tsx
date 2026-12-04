import { useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import type { Commit } from "../../types/git";
import { FilterDate, FilterSelect } from "../filters/FilterInput";
import modes from "../filters/filterModes.json";
import AiExplanation from "./AiExplanation";
type Props = { repoKey: string; head: string; commits: Commit[]; from: string; to: string; onFromChange: (value: string) => void; onToChange: (value: string) => void; panelTarget: HTMLElement | null; actionTarget: HTMLElement | null };
export default function AiRange({repoKey, head, commits, from, to, onFromChange, onToChange, panelTarget, actionTarget}: Props) {
  const [mode, setMode] = useState("dates");
  const [first, setFirst] = useState("");
  const [last, setLast] = useState("");
  const [highlight, setHighlight] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const complete = mode === "dates" ? !!from && !!to : !!first && !!last;
  useEffect(() => { setFirst(""); setLast(""); setHighlight(false); }, [repoKey, head]);
  useEffect(() => { if (complete) setHighlight(false); }, [complete]);
  useEffect(() => {
    if (!highlight) return;
    const outside = (e: PointerEvent) => { if (!root.current?.contains(e.target as Node)) setHighlight(false); };
    document.addEventListener("pointerdown", outside);
    return () => document.removeEventListener("pointerdown", outside);
  }, [highlight]);
  return <div ref={root} className={`ai-range-toolbar${highlight ? " needs-range" : ""}`}>
    <FilterSelect label={modes.range.label} value={mode} onChange={value => { setMode(value); setHighlight(false); }} options={modes.range.options}/>
    {mode === "dates" ? <>
      <FilterDate label={modes.dates.from} value={from} max={to || undefined} onChange={onFromChange} invalid={highlight}/>
      <FilterDate label={modes.dates.to} value={to} min={from || undefined} onChange={onToChange} invalid={highlight}/>
    </> : <>
      <FilterSelect label={modes.commits.from} value={first} onChange={setFirst} invalid={highlight} placeholder={modes.commits.placeholder} options={commits.map(c=>({value:c.sha,label:`${c.sha.slice(0,8)} · ${c.message.slice(0,40)}`}))}/>
      <FilterSelect label={modes.commits.to} value={last} onChange={setLast} invalid={highlight} placeholder={modes.commits.placeholder} options={commits.map(c=>({value:c.sha,label:`${c.sha.slice(0,8)} · ${c.message.slice(0,40)}`}))}/>
    </>}
    {actionTarget && createPortal(<AiExplanation repoKey={repoKey} sha={head} type="PERIOD" from={mode === "dates" ? from : undefined} to={mode === "dates" ? to : undefined} fromSha={mode === "commits" ? first : undefined} toSha={mode === "commits" ? last : undefined} label="Explain range" panelTarget={panelTarget} beforeRequest={() => { setHighlight(!complete); if (!complete) { window.dispatchEvent(new Event("ai-request-range")); requestAnimationFrame(() => root.current?.querySelector<HTMLInputElement | HTMLSelectElement>('label input, label select')?.focus()); } return complete; }} />, actionTarget)}
    {highlight && <span className="ai-range-hint" role="status">Choose a start and end</span>}
  </div>;
}
