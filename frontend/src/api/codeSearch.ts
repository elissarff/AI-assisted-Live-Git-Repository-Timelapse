import { api } from "./api";
export type CodeSearchHit = { sha?: string; path: string; startLine: number; endLine: number; reason: string; relevance?: number; date?: string; commitMessage?: string; changeSha?: string; kind?: string; side?: string };
export type CodeSearchResult = { status: string; scope?: "COMMIT" | "HISTORY"; sha: string; summary: string; hits: CodeSearchHit[]; partial: boolean; filesRead: number; filesAvailable: number; commitsInRange?: number; commitsRead?: number; historyTruncated?: boolean; searchedShas?: string[]; error?: string;
  method?: "LOCAL" | "AI_INTERPRETED" | "AI_REVIEWED"; searchQuery?: string; indexing?: boolean; indexFailed?: boolean; aiError?: string; reviewPending?: boolean; reviewedCount?: number; meaningReady?: boolean;
  coverage?: {indexing: boolean; failed: boolean; commitsIndexed: number; commitsTotal: number; filesIndexed: number; skippedFiles: number; partial: boolean; version: string};
};
export type CodeSearchRange = {scope: "HISTORY"; head: string; from?: string; to?: string; fromSha?: string; toSha?: string};
export type CodeSearchAction = "SEARCH" | "JUDGE";
export function searchCode(repoKey: string, sha: string, query: string, range?: CodeSearchRange, action: CodeSearchAction = "JUDGE", retryIndex = false) {
  return api.post<CodeSearchResult>(`/api/repositories/${encodeURIComponent(repoKey)}/ai/search`, {sha, query, ...(range ?? {scope: "COMMIT"}), action, retryIndex});
}
