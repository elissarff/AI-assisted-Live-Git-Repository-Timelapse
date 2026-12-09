import { memo, useEffect, useMemo, useRef, useState } from "react";
import "./FileDiff.scss";
import { lineRelevance, relevanceColor, validRelevance } from "../api/searchHighlights";
import { changedLines } from "./sourceComparison";
import type { DetectedRefactoring } from "../types/refactoring";
import type { DiffHunk, DiffLine, FileChange } from "../types/git";

type Props = {
  aiRanges?: {startLine: number; endLine: number; reason: string; relevance?: number}[];
  change?: FileChange | null;
  content?: string | null;
  beforeContent?: string | null;
  afterContent?: string | null;
  binary?: boolean;
  path?: string;
  refactorings?: DetectedRefactoring[];
  highlights?: Array<{startLine: number; endLine: number; side: "before" | "after"}>;
  focusLine?: number;
  focusEndLine?: number;
  focusSide?: "before" | "after";
};
type Mark = "add" | "delete" | "context";
type Row = { kind: Mark; text: string; oldNo?: number; newNo?: number };

function kindOf(value?: string): Mark {
  const v = (value ?? "").toUpperCase();
  if (v.includes("ADD") || v === "+") return "add";
  if (v.includes("DEL") || v.includes("REMOVE") || v === "-") return "delete";
  return "context";
}
function parseHunk(hunk: DiffHunk) {
  const raw = Array.isArray(hunk.lines) ? hunk.lines : typeof hunk.content === "string" ? hunk.content.split("\n") : [];
  let oldCursor = hunk.oldStart ?? 1;
  let newCursor = hunk.newStart ?? 1;
  return raw.map(item => {
    const line = typeof item === "string" ? null : item as DiffLine;
    const text = typeof item === "string" ? item : line?.content ?? line?.line ?? "";
    const kind = line ? kindOf(line.type) : text.startsWith("+") ? "add" : text.startsWith("-") ? "delete" : "context";
    const oldNo = line?.oldLineNumber ?? line?.oldLine ?? (kind !== "add" ? oldCursor : undefined);
    const newNo = line?.newLineNumber ?? line?.newLine ?? (kind !== "delete" ? newCursor : undefined);
    if (kind !== "add") oldCursor = (oldNo ?? oldCursor) + 1;
    if (kind !== "delete") newCursor = (newNo ?? newCursor) + 1;
    return { kind, text, oldNo, newNo };
  });
}
function splitLines(value?: string | null) {
  if (!value) return [];
  const result = value.replace(/\r\n/g, "\n").split("\n");
  if (result[result.length - 1] === "") result.pop();
  return result;
}
function evolution(change: FileChange, beforeContent?: string | null, afterContent?: string | null): Row[] {
  const before = splitLines(beforeContent);
  const after = splitLines(afterContent);
  if (change.changeType === "DELETE") return before.map((text, i) => ({ kind: "delete", text, oldNo: i + 1 }));
  const added = new Set<number>();
  const deleted = new Map<number, Row[]>();
  for (const hunk of change.hunks ?? []) {
    const parsed = parseHunk(hunk);
    for (let i = 0; i < parsed.length; i++) {
      const line = parsed[i];
      if (line.kind === "add" && line.newNo) added.add(line.newNo);
      if (line.kind === "delete" && line.oldNo) {
        let position = hunk.newStart ?? 1;
        for (const preceding of parsed.slice(0, i)) if (preceding.kind !== "delete") position = (preceding.newNo ?? position) + 1;
        deleted.set(position, [...(deleted.get(position) ?? []), { kind: "delete", text: before[line.oldNo - 1] ?? "", oldNo: line.oldNo }]);
      }
    }
  }
  const rows: Row[] = [];
  for (let i = 1; i <= after.length; i++) {
    rows.push(...(deleted.get(i) ?? []));
    rows.push({ kind: added.has(i) ? "add" : "context", text: after[i - 1], newNo: i });
  }
  rows.push(...(deleted.get(after.length + 1) ?? []));
  return rows.length ? rows : before.map((text, i) => ({ kind: "context", text, oldNo: i + 1 }));
}


function friendlyRefactoring(r: DetectedRefactoring) {
  const type = r.type.replaceAll("_", " ").toLowerCase();
  const title = type.charAt(0).toUpperCase() + type.slice(1);
  const description = r.description ?? "";
  const annotation = description.match(/(?:Add|Remove|Modify) (?:Attribute|Method|Class|Parameter) Annotation\s+(@[\w.]+)/i);
  const target = description.match(/\b(?:attribute|method|class|parameter)\s+(.+?)\s+(?:from|in|to)\s+(?:class|method|attribute)\b/i);
  const name = target?.[1]?.trim().split(/\s*:\s*/)[0]?.replace(/^(?:private|public|protected|static|final|abstract|volatile|transient|synchronized|native|default|\s)+/g, "").trim();
  const shortName = name?.split(/\s+/).pop();
  const verb = r.type.startsWith("ADD_") ? "Added" : r.type.startsWith("REMOVE_") ? "Removed" : "Changed";
  const summary = annotation ? `${verb} ${annotation[1]}${shortName ? ` on ${shortName}` : ""}` : "";
  return { title, summary };
}
function sourceRange(source: string | undefined | null, start?: number, end?: number): string[] | null {
  if (source == null || !start || start < 1) return null;
  const lines = splitLines(source);
  if ((end ?? start) > lines.length) return null;
  return lines.slice(start - 1, end ?? start);
}

function FileDiff({ aiRanges = [], change, content, beforeContent, afterContent, binary, path, highlights = [], refactorings = [], focusLine, focusEndLine, focusSide = "after" }: Props) {
  const [mode, setMode] = useState<"code" | "diff">("diff");
  const [expandedRefactoring, setExpandedRefactoring] = useState<number | null>(null);
  const [copied, setCopied] = useState(false);
  const isBinary = binary ?? change?.binary ?? false;
  const raw = content ?? afterContent ?? (change?.changeType === "DELETE" ? beforeContent : afterContent) ?? "";
  const canDiff = Boolean(change && (change.hunks?.length || change.changeType === "DELETE"));
  const viewingDiff = mode === "diff" && canDiff;
  const rows = useMemo(() => {
    if (viewingDiff && canDiff && change) return evolution(change, beforeContent, afterContent ?? content);
    return splitLines(raw).map((text, i): Row => ({ kind: "context", text, newNo: i + 1 }));
  }, [viewingDiff, canDiff, change, beforeContent, afterContent, content, raw]);
  const scrollRef = useRef<HTMLDivElement>(null);
  useEffect(() => { if (focusLine != null) setMode("code"); }, [focusLine, focusSide, path]);
  useEffect(() => {
    if (focusLine == null) return;
    scrollRef.current?.querySelector(`[data-${focusSide}-line="${focusLine}"]`)?.scrollIntoView({ behavior: "smooth", block: "center" });
  }, [focusLine, focusSide, rows]);
  const focusedRow = (row: Row) => {
    const line = focusSide === "before" ? row.oldNo : row.newNo;
    return focusLine != null && line != null && line >= focusLine && line <= (focusEndLine ?? focusLine);
  };
  const rawLines = splitLines(raw);
  const loc = rawLines.filter(line => line.trim()).length;
  const size = new TextEncoder().encode(raw).length;
  const displayPath = path ?? change?.newPath ?? change?.oldPath ?? "File content";
  const fileName = displayPath.split("/").pop() ?? displayPath;
  const extension = fileName.includes(".") ? fileName.split(".").pop()?.toUpperCase() : "FILE";
  const download = () => {
    const url = URL.createObjectURL(new Blob([raw], { type: "text/plain;charset=utf-8" }));
    const link = document.createElement("a"); link.href = url; link.download = fileName; link.click();
    URL.revokeObjectURL(url);
  };
  const copy = async () => {
    try { await navigator.clipboard.writeText(raw); setCopied(true); }
    catch { setCopied(false); }
  };
  return <div className="code-viewer">
    <div className="code-viewer-toolbar">
      <div className="code-viewer-info">
        <span className="code-viewer-file-icon" aria-hidden="true">▤</span>
        <span className="code-viewer-filename" title={displayPath}>{fileName}</span>
        <span className="code-viewer-language">{extension}</span>
        <span className="code-viewer-meta">{rawLines.length} lines · {loc} loc · {(size / 1024).toFixed(1)} KB</span>
      </div>
      <div className="code-viewer-actions">
        <div className="code-viewer-tabs" role="group" aria-label="File viewing mode">
          <button type="button" className={!viewingDiff ? "active" : ""} aria-pressed={!viewingDiff} onClick={() => setMode("code")}>Code</button>
          <button type="button" className={viewingDiff ? "active" : ""} aria-pressed={viewingDiff} onClick={() => setMode("diff")} disabled={!canDiff}>Diff</button>
        </div>
        <button type="button" className="code-viewer-action" title="Copy file contents" onClick={copy}>{copied ? "Copied" : "Copy"}</button>
        <button type="button" className="code-viewer-action" title="Download file" onClick={download}>Download</button>
      </div>
    </div>
    {refactorings.length > 0 && <section className="refactoring-discovery" aria-label="Detected structural refactorings">
      <span className="refactoring-discovery-label">Structural changes <span className="refactoring-count">{refactorings.length}</span></span>
      <div className="refactoring-action-list">
        {refactorings.map(r => <button key={r.id} type="button" className={`refactoring-action ${expandedRefactoring === r.id ? "is-open" : ""}`} onClick={() => setExpandedRefactoring(expandedRefactoring === r.id ? null : r.id)} aria-expanded={expandedRefactoring === r.id}>
          {friendlyRefactoring(r).title}<span className="refactoring-action-chevron" aria-hidden="true">{expandedRefactoring === r.id ? "⌃" : "⌄"}</span>
        </button>)}
      </div>
    </section>}
    {expandedRefactoring !== null && (() => {
      const r = refactorings.find(item => item.id === expandedRefactoring);
      if (!r) return null;
      const before = r.before_locations.find(l => l.filePath === change?.oldPath || l.filePath === displayPath) ?? r.before_locations[0];
      const after = r.after_locations.find(l => l.filePath === displayPath) ?? r.after_locations[0];
      const beforeCode = before?.filePath === (change?.oldPath ?? displayPath) ? sourceRange(beforeContent, before?.startLine, before?.endLine) : null;
      const afterCode = after?.filePath === displayPath ? sourceRange(afterContent ?? content, after?.startLine, after?.endLine) : null;
      const changed = beforeCode && afterCode ? changedLines(beforeCode, afterCode) : [new Set<number>(), new Set<number>()];
      const { title, summary } = friendlyRefactoring(r);
      const moved = r.type.includes("MOVE") || r.type.includes("RENAME"); // change to only when before and after location change
      const sameCode = Boolean(beforeCode && afterCode && !changed[0].size && !changed[1].size);
      return <section className="refactoring-inline-compare" aria-label={`${title} comparison`}>
        <div className="refactoring-compare-heading">
          <span className="refactoring-detail-badge">{title}</span>
          <span className="refactoring-detail-context" title={r.description}>{summary || "Detected structural change"}</span>
          <button type="button" className="refactoring-dismiss" aria-label="Close refactoring details" onClick={() => setExpandedRefactoring(null)}>×</button>
        </div>
        {moved && (before?.filePath || after?.filePath) && <div className="refactoring-move-summary">
          <div><small>From</small><code>{before?.filePath ?? "Unknown location"}</code></div>
          <span className="refactoring-move-arrow" aria-hidden="true">→</span>
          <div><small>To</small><code>{after?.filePath ?? "Unknown location"}</code></div>
        </div>}
        <p className="refactoring-compare-legend"><mark>Purple</mark> highlights changed lines. Full observed source ranges are shown.</p>
        <div className="refactoring-compare-columns">
          {([beforeCode, afterCode] as const).map((lines, side) => {
            const location = side ? after : before;
            return <section key={side} className="refactoring-source-panel" aria-label={`${side ? "After" : "Before"} refactoring source`}>
              <div className="refactoring-column-heading"><strong>{side ? "After" : "Before"}</strong><span>{location?.startLine ? `L${location.startLine}–${location.endLine ?? location.startLine}` : ""}</span></div>
              <div className="refactoring-source-path"><code>{location?.filePath ?? "Location unavailable"}</code></div>
              <div className="refactoring-source-scroll">{lines ? lines.map((line, i) => <div className={`refactoring-source-line ${changed[side].has(i) ? "source-changed" : ""}`} key={i}><span>{(location?.startLine ?? 1) + i}</span><code>{line || " "}</code></div>) : <p className="refactoring-source-unavailable">Source unavailable in this file. Use the evolution comparison to inspect another location.</p>}</div>
            </section>;
          })}
        </div>
        {sameCode && <p className="refactoring-evidence-note">The affected source lines are unchanged. The structural change may involve related code elsewhere in this commit.</p>}
        {!summary && <details className="refactoring-technical"><summary>Detector description</summary><p>{r.description}</p></details>}
      </section>;
    })()}
    {aiRanges.length > 0 && <div className="code-viewer-ai-legend">✦ Stronger purple marks higher AI relevance; lighter purple marks weaker relevance. Unreviewed candidates have no relevance color.</div>}
    {viewingDiff && canDiff && <div className="code-viewer-legend"><span><b className="legend-add">+</b> Added</span><span><b className="legend-delete">−</b> Removed</span></div>}
    {isBinary ? <div className="code-viewer-empty">Binary file preview is unavailable.</div> :
      <div ref={scrollRef} className="code-viewer-scroll" role="table" aria-label={viewingDiff && canDiff ? "File changes" : "File source code"}>
        {rows.length ? rows.map((row, i) => <div onClick={() => { const match=refactorings.find(r=>[...r.before_locations.map(l=>({...l,side:"before"})),...r.after_locations.map(l=>({...l,side:"after"}))].some(l=>{const no=l.side==="before"?row.oldNo:row.newNo;return no!=null && no>=(l.startLine??Infinity) && no<=(l.endLine??l.startLine??-1) && (l.filePath===displayPath || l.filePath===change?.oldPath);}));if(match)setExpandedRefactoring(expandedRefactoring===match.id?null:match.id);}} role="row" title={highlights.some(h => (h.side === "before" ? row.oldNo : row.newNo) != null && (h.side === "before" ? row.oldNo! : row.newNo!) >= h.startLine && (h.side === "before" ? row.oldNo! : row.newNo!) <= h.endLine) ? "Highlighted source range" : undefined} style={{"--ai-highlight": relevanceColor(lineRelevance(aiRanges, row.newNo))} as React.CSSProperties} className={`code-viewer-line ${validRelevance(lineRelevance(aiRanges, row.newNo)) ? "code-viewer-ai-match" : ""} code-viewer-${row.kind} ${focusedRow(row) ? "code-viewer-focused-element" : ""} ${highlights.some(h => (h.side === "before" ? row.oldNo : row.newNo) != null && (h.side === "before" ? row.oldNo! : row.newNo!) >= h.startLine && (h.side === "before" ? row.oldNo! : row.newNo!) <= h.endLine) ? "code-viewer-refactored" : ""}`} data-before-line={row.oldNo} data-after-line={row.newNo} key={i}>
          <span className="code-viewer-line-number">{row.oldNo ?? row.newNo ?? ""}</span>
          <span className="code-viewer-line-marker">{viewingDiff ? row.kind === "add" ? "+" : row.kind === "delete" ? "−" : "" : ""}</span>
          <code>{row.text || " "}</code>
        </div>) : <div className="code-viewer-empty">This file is empty.</div>}
      </div>}
    <div className="code-viewer-footer"><span>UTF-8 · {extension}</span><span>{rawLines.length} lines</span></div>
  </div>;
}
export default memo(FileDiff);
