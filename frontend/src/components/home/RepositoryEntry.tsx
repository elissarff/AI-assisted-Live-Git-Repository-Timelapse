import { useState, type FormEvent } from "react";
import { useNavigate } from "react-router-dom";
import { registerRepository } from "../../api/repositories";
import ConnectGitHubButton from "../ConnectGitHubButton";
import ErrorMessage from "../ErrorMessage";
import Button from "../shared/Button";
import InputActionField from "../shared/InputActionField";

export default function RepositoryEntry() {
  const navigate = useNavigate();
  const [url, setUrl] = useState("");
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  async function submitPublicRepository(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (loading) return;
    setError(null);
    const match = url.trim().match(/^https:\/\/github\.com\/([A-Za-z0-9_.-]+)\/([A-Za-z0-9_.-]+?)(?:\.git)?\/?$/i);
    if (!match || match[1] === "." || match[1] === ".." || match[2] === "." || match[2] === "..") {
      setError("Enter a public GitHub repository URL, such as https://github.com/owner/repo");
      return;
    }
    setLoading(true);
    try {
      const remoteUrl = `https://github.com/${match[1]}/${match[2]}.git`;
      const repository = await registerRepository({ remoteUrl, monitoringType: "POLLING", visibility: "PUBLIC" });
      navigate(`/repositories/${repository.id}`);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not import repository. Make sure it is public.");
    } finally {
      setLoading(false);
    }
  }

  return <section className="repository-entry" aria-labelledby="repository-entry-title">
    <h2 id="repository-entry-title">Explore a repository</h2>
    <form className="repository-entry__form" onSubmit={submitPublicRepository} aria-busy={loading}>
      <InputActionField layout="stacked" id="public-repo-url" label="Public GitHub repository URL" type="url" required
        value={url} onChange={event => { setUrl(event.target.value); if (error) setError(null); }}
        placeholder="https://github.com/owner/repo" disabled={loading} autoComplete="off" spellCheck={false}
        aria-invalid={!!error} aria-describedby={error ? "public-repo-error public-repo-hint" : "public-repo-hint"}
        action={<Button type="submit" size="large" disabled={loading}>{loading ? "Importing repository…" : "View timeline"}</Button>} />
      <p className="repository-entry__hint" id="public-repo-hint">Any public GitHub repository. No connection required.</p>
      {loading && <p className="repository-entry__status" role="status">Cloning and processing repository history. Large repositories may take a while.</p>}
      {error && <div id="public-repo-error"><ErrorMessage message={error} /></div>}
    </form>
    <div className="repository-entry__private">
      <h3>Your GitHub repositories</h3>
      <p id="github-connect-help">Connect to GitHub to access your repositories, including private ones. You choose which repositories GitLapse can access.</p>
      <ConnectGitHubButton label="Connect to GitHub" variant="secondary" size="large" disabled={loading} aria-describedby="github-connect-help" />
    </div>
  </section>;
}
