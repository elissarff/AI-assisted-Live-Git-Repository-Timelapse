import { useEffect, useMemo, useState } from "react";
import { getFile } from "../api/commits";
import type { EvolutionLink, EvolutionNode } from "../types/evolution";
import { changedLines } from "./sourceComparison";

export default function EvolutionComparison({repoKey, link, before, after, onNavigate}: {
  repoKey: string; link: EvolutionLink; before?: EvolutionNode; after?: EvolutionNode; onNavigate: (node: EvolutionNode) => void;
}) {
  const [sources, setSources] = useState<(string[] | null)[] | null>(null);
  const [retry, setRetry] = useState(0);
  useEffect(() => {
    let active = true; setSources(null);
    void Promise.all([before, after].map(async node => {
      if (!node) return null;
      try {
        const file = await getFile(repoKey, node.sha, node.filePath);
        if (file.binary || file.content == null) return null;
        const lines = file.content.split(/\r?\n/);
        if (node.endLine > lines.length) return null;
        return lines.slice(node.startLine - 1, node.endLine);
      } catch { return null; }
    })).then(value => { if (active) setSources(value); });
    return () => { active = false; };
  }, [repoKey, before?.id, after?.id, retry]);
  const changed = useMemo(() => sources?.[0] && sources[1] ? changedLines(sources[0], sources[1]) : [new Set<number>(), new Set<number>()], [sources]);
  return <div className={`evolution-preview ${link.confidence === "INFERRED" ? "is-inferred" : ""}`}>
    <p className="element-evolution-note"><mark>Yellow</mark> = changed source lines · {link.confidence === "INFERRED" ? "Inferred relationship · inspect both versions" : "Detector-confirmed relationship"}</p>
    <div className="evolution-preview-columns">{[before, after].map((node, side) => <section key={side} aria-label={side ? "After source" : "Before source"}>
      <header><strong>{side ? "After" : "Before"}</strong><span>{node?.sha.slice(0, 8)}</span>{node && <button type="button" onClick={() => onNavigate(node)}>Open file ↗</button>}</header>
      <p><code>{node?.filePath ?? "Location unavailable"}</code><br/>{node?.signature}</p>
      <div className="evolution-source">{!sources ? <p role="status">Loading source…</p> : sources[side] === null ? <p>Source unavailable. <button type="button" onClick={() => setRetry(v => v + 1)}>Retry</button></p> : sources[side]?.map((line, i) => <div key={i} className={changed[side].has(i) ? "source-changed" : ""}><span>{(node?.startLine ?? 1) + i}</span><code>{line || " "}</code></div>)}</div>
    </section>)}</div>
    {sources?.[0] && sources[1] && !changed[0].size && !changed[1].size && <p className="element-evolution-note">Source is unchanged between these observations.</p>}
  </div>;
}
