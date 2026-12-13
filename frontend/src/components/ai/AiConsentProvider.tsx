import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from "react";
import { getAiConsent, updateAiConsent, type AiConsent } from "../../api/aiConsent";
import { ApiError } from "../../api/api";
import Button from "../shared/Button";
import Dialog from "../shared/Dialog";
import ErrorMessage from "../ErrorMessage";
import "./AiConsent.scss";

type Context = { allowed: boolean; reason: string; consent?: AiConsent; error: string; saving: boolean; refresh: () => void; save: (allowed: boolean) => Promise<boolean> };
const AiConsentContext = createContext<Context>({ allowed: false, reason: "AI access is being checked", error: "", saving: false, refresh: () => {}, save: async () => false });
export const useAiConsent = () => useContext(AiConsentContext);

export function AiConsentProvider({ repoKey, children }: { repoKey: string; children: ReactNode }) {
  const [consent, setConsent] = useState<AiConsent>();
  const [error, setError] = useState("");
  const [saving, setSaving] = useState(false);
  const version = useRef(0);
  const mutating = useRef(false);
  async function refresh() {
    if (mutating.current) return;
    const current = ++version.current;
    try {
      const response = await getAiConsent(repoKey);
      if (current === version.current) { setConsent(response); setError(""); }
    } catch {
      if (current === version.current) { setConsent(undefined); setError("Could not check AI sharing preferences. AI is paused until they can be checked."); }
    }
  }
  useEffect(() => {
    void refresh();
    const onFocus = () => { void refresh(); };
    window.addEventListener("focus", onFocus);
    const timer = window.setInterval(onFocus, 30000);
    return () => { ++version.current; window.removeEventListener("focus", onFocus); window.clearInterval(timer); };
  }, [repoKey]);
  async function save(allowed: boolean) {
    if (!consent || mutating.current) return false;
    mutating.current = true;
    const current = ++version.current;
    setSaving(true); setError("");
    // Pause immediately on revocation, including client-side follow-up batches.
    if (!allowed) setConsent({ ...consent, allowed: false });
    try {
      const response = await updateAiConsent(repoKey, consent, allowed);
      if (current === version.current) setConsent(response);
      return true;
    } catch (err) {
      if (current === version.current) {
        setConsent(undefined);
        const details = err instanceof ApiError ? err.data as { message?: string } : undefined;
        setError(details?.message ?? "Could not save AI sharing preferences. Reload the preference and try again.");
      }
      return false;
    } finally { mutating.current = false; if (current === version.current) setSaving(false); }
  }
  const allowed = !!consent?.allowed && !error;
  const reason = error || (!consent ? "Checking AI access" : "AI is disabled. Review the private repository sharing notice to enable it.");
  return <AiConsentContext.Provider value={{ allowed, reason, consent, error, saving, refresh: () => void refresh(), save }}>{children}</AiConsentContext.Provider>;
}

export function AiConsentControl({ compact = false }: { compact?: boolean }) {
  const { consent, error, saving, refresh, save } = useAiConsent();
  const [open, setOpen] = useState(false);
  const [acknowledged, setAcknowledged] = useState(false);
  if (error) return <div className="ai-consent-control"><ErrorMessage message={error} onAction={refresh} actionLabel="Reload preference" /></div>;
  if (!consent?.required) return null;
  return <div className={`ai-consent-control${compact ? " ai-consent-control--compact" : ""}`}>
    <div><strong>Private repository · AI {consent.allowed ? "enabled" : "disabled"}</strong>{!compact && <p>{consent.allowed ? "Selected code and context can be sent to Google Gemini when AI is requested." : "Review the data-sharing notice before using AI. Timeline, diffs, and RefactoringMiner remain available."}</p>}</div>
    <Button variant="secondary" size={compact ? "small" : "default"} disabled={saving} onClick={() => { setAcknowledged(false); setOpen(true); }}>{saving ? "Saving…" : consent.allowed ? "Manage AI sharing" : "Review AI sharing"}</Button>
    {open && <Dialog title={consent.allowed ? "AI sharing for this private repository" : "Enable AI for this private repository?"} onClose={() => setOpen(false)} busy={saving}>
      <div className="ai-consent-disclosure">
        <p>AI features send your questions, selected source code, diffs, commit information, and related repository context to <strong>Google Gemini</strong> for analysis. This may include confidential information.</p>
        <p><strong>This deployment uses Gemini’s unpaid API.</strong> Google uses submitted content and responses to improve its products; human reviewers may review them. Google advises against submitting sensitive, confidential, or personal information to unpaid services.</p>
        <p><a href="https://ai.google.dev/gemini-api/terms" target="_blank" rel="noreferrer">Read Google’s data-use and retention terms</a>. GitLapse also stores AI results for reuse. Enabling AI does not automatically analyze the repository.</p>
        <p>This preference applies to <strong>the whole repository</strong>, for everyone using it in GitLapse. Disabling it stops new AI requests; it cannot recall data already sent or delete existing results.</p>
        {!consent.allowed && <label className="ai-consent-ack"><input type="checkbox" checked={acknowledged} onChange={event => setAcknowledged(event.target.checked)} disabled={saving} /><span>I’m authorized to share this repository’s code and understand that AI sends selected information to Google.</span></label>}
      </div>
      <div className="ai-consent-actions">
        <Button variant="secondary" disabled={saving} onClick={() => { if (consent.allowed) setOpen(false); else void save(false).then(ok => { if (ok) setOpen(false); }); }}>{consent.allowed ? "Close" : "Keep AI disabled"}</Button>
        <Button disabled={saving || (!consent.allowed && !acknowledged) || consent.provider !== "gemini"} onClick={() => void save(!consent.allowed).then(ok => { if (ok) setOpen(false); })}>{saving ? "Saving…" : consent.allowed ? "Disable AI" : "Enable AI"}</Button>
      </div>
    </Dialog>}
  </div>;
}
