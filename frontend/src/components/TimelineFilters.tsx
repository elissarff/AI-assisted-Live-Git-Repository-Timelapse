import { useEffect, type ReactNode } from "react";
import { createPortal } from "react-dom";
import type { Commit } from "../types/git";
import { FilterCheck, FilterMultiSelect, FilterSearch } from "./filters/FilterInput";
import modes from "./filters/filterModes.json";
import "./TimeLine.scss";

type Props = {
  children?: ReactNode; panelTarget: HTMLElement | null; panelOpen: boolean; onPanelOpenChange: (open: boolean) => void; extraActiveCount?: number; onClearExtra?: () => void;
  allCommits: Commit[]; matchedCount: number;
  authors: string[]; onAuthorsChange: (authors: string[]) => void;
  fromDate: string; onFromDateChange: (date: string) => void;
  toDate: string; onToDateChange: (date: string) => void;
  messageQuery: string; onMessageQueryChange: (query: string) => void;
  refactoringEnabled: boolean;
  onlyRefactoringCommits: boolean; onOnlyRefactoringCommitsChange: (value: boolean) => void;
  availableRefactoringTypes: string[];
  selectedRefactoringTypes: string[]; onSelectedRefactoringTypesChange: (types: string[]) => void;
  analysisIncomplete: boolean;
};

export default function TimelineFilters({children, panelTarget, panelOpen, onPanelOpenChange, extraActiveCount = 0, onClearExtra, allCommits, authors, onAuthorsChange, fromDate, onFromDateChange, toDate, onToDateChange, messageQuery, onMessageQueryChange, refactoringEnabled, onlyRefactoringCommits, onOnlyRefactoringCommitsChange, availableRefactoringTypes, selectedRefactoringTypes, onSelectedRefactoringTypesChange}: Props) {
  const contributors = [...new Set(allCommits.map(c=>c.author))].sort();
  const activeCount = extraActiveCount + Number(authors.length > 0) + Number(!!fromDate || !!toDate) + Number(!!messageQuery.trim()) + Number(onlyRefactoringCommits) + Number(selectedRefactoringTypes.length > 0);
  const clear = () => { onClearExtra?.(); onAuthorsChange([]); onFromDateChange(""); onToDateChange(""); onMessageQueryChange(""); onOnlyRefactoringCommitsChange(false); onSelectedRefactoringTypesChange([]); };
  useEffect(() => {
    const show = () => onPanelOpenChange(true);
    window.addEventListener("ai-request-range", show);
    return () => window.removeEventListener("ai-request-range", show);
  }, [onPanelOpenChange]);
  return <>
    <div className="timeline-primary-filters">
      <FilterSearch label={modes.message.label} placeholder={modes.message.placeholder} value={messageQuery} onChange={onMessageQueryChange}/>
      <button className="ai-action" type="button" aria-expanded={panelOpen} onClick={()=>onPanelOpenChange(!panelOpen)}>☷ Filters{activeCount > 0 ? ` · ${activeCount}` : ""}</button>
    </div>
    {panelTarget && createPortal(<div className="timeline-filter-panel">
      <header className="timeline-filter-panel-heading"><h2>Filters</h2><button className="ai-action" type="button" aria-label="Close filters" onClick={()=>onPanelOpenChange(false)}>→</button></header>
      <div className="timeline-filter-panel-fields">
    {children}
    <FilterMultiSelect label={modes.contributors.label} placeholder={modes.contributors.placeholder} options={contributors.map(value=>({value,label:value}))} value={authors} onChange={onAuthorsChange}/>
    <FilterCheck label="Only refactorings" checked={refactoringEnabled && onlyRefactoringCommits} disabled={!refactoringEnabled} onChange={onOnlyRefactoringCommitsChange}/>
    <FilterMultiSelect label={modes.refactoringTypes.label} placeholder={modes.refactoringTypes.placeholder} options={availableRefactoringTypes.map(value=>({value,label:value.replaceAll("_"," ").toLowerCase()}))} value={selectedRefactoringTypes} onChange={onSelectedRefactoringTypesChange} disabled={!refactoringEnabled}/>
      </div>
      <footer><button className="ai-action" type="button" disabled={!activeCount} onClick={clear}>Clear filters</button></footer>
    </div>,panelTarget)}
  </>;
}
