import type { CodeSearchResult, CodeSearchHit } from "./codeSearch";

// Same path can point to different source ranges at different revisions.
export function searchHitsAtRevision(result: CodeSearchResult | null, sha: string | undefined): CodeSearchHit[] {
  return result?.hits.filter(hit => (hit.sha ?? result.sha) === sha) ?? [];
}

export type AiEvolutionMarker = {count: number; relevance: number};
export function aiEvolutionMarkers(result: CodeSearchResult | null): Map<string, AiEvolutionMarker> {
  const markers = new Map<string, AiEvolutionMarker>();
  if (result?.scope !== "HISTORY" || result.method !== "AI_REVIEWED") return markers;
  for (const hit of result.hits) {
    if (typeof hit.relevance !== "number" || !Number.isFinite(hit.relevance) || hit.relevance < 0 || hit.relevance > 1) continue;
    // Match the source revision opened by the result, including before/deleted code in a parent.
    const sha = hit.sha ?? result.sha;
    const previous = markers.get(sha);
    markers.set(sha, {count: (previous?.count ?? 0) + 1, relevance: Math.max(previous?.relevance ?? 0, hit.relevance)});
  }
  return markers;
}
