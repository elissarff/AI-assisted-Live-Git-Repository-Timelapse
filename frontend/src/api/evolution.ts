import { api } from "./api";
import type { EvolutionCoverage, EvolutionGraph } from "../types/evolution";
const base = (repo: string) => `/api/repositories/${encodeURIComponent(repo)}/evolution`;
export const getElementEvolution = (repo: string, head: string, path: string, elementId?: string) => {
  const query = new URLSearchParams({ head, path }); if (elementId) query.set("elementId", elementId);
  return api.get<EvolutionGraph>(`${base(repo)}?${query}`);
};
export const loadElementEvolution = (repo: string, head: string) => api.post<EvolutionCoverage & { indexedThisRequest: number }>(`${base(repo)}/index?${new URLSearchParams({ head })}`);
