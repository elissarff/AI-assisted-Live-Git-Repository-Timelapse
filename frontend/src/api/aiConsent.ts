import { api, request } from "./api";

export type AiConsent = { required: boolean; allowed: boolean; provider: string; noticeVersion: string; csrfToken: string };
const endpoint = (repoKey: string) => `/api/repositories/${encodeURIComponent(repoKey)}/ai/consent`;
export const getAiConsent = (repoKey: string) => api.get<AiConsent>(endpoint(repoKey));
export const updateAiConsent = (repoKey: string, consent: AiConsent, allowed: boolean) => request<AiConsent>(endpoint(repoKey), {
  method: "PUT", headers: { "X-AI-Consent-Token": consent.csrfToken }, body: { allowed, noticeVersion: consent.noticeVersion },
});
