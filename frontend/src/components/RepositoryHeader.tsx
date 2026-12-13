import type { ReactNode } from "react";
import { Link } from "react-router-dom";
import type { Repository } from "../types/repository";
import { repositoryNavigation } from "../api/repositoryNavigation";
import SiteHeader from "./shared/SiteHeader";
import Button from "./shared/Button";
import "./RepositoryHeader.scss";

type Props = {
  repository: Repository | null;
  branches: string[];
  branch: string;
  switchingBranch: boolean;
  onBranchChange: (branch: string) => void;
  syncing: boolean;
  liveState: "connecting" | "live" | "reconnecting";
  onSync: () => void;
  aiControl?: ReactNode;
  privacyControl?: ReactNode;
};

export default function RepositoryHeader({ repository, branches, branch, switchingBranch, onBranchChange, syncing, liveState, onSync, aiControl, privacyControl }: Props) {
  const back = repositoryNavigation(sessionStorage.getItem("githubInstallationId"));
  return <>
    <SiteHeader actions={<Link className="repository-back-link" to={back.href}><span aria-hidden="true">←</span> {back.label}</Link>} />
    <header className="repository-header">
      <div className="repository-heading">
        <div className="repository-title-row"><h1><span className="repository-icon" aria-hidden="true">⑂</span>{repository?.name ?? "Loading repository…"}</h1>
        {repository && (<span className={`repository-live-status ${liveState}`} role="status" title="Repository changes arrive automatically. Historical selections stay in place.">
          <span aria-hidden="true">●</span> {liveState === "live" ? "Live on" : liveState === "connecting" ? "Connecting…" : "Reconnecting…"}
        </span>)}
        </div>
      </div>

      {repository && <div className="repository-actions">
        <div className="repository-branch-group">
        <div className="branch-control">
          <label htmlFor="repository-branch">Branch</label>
          <select id="repository-branch" aria-label="Choose branch" value={branch} disabled={switchingBranch || branches.length === 0} onChange={event => onBranchChange(event.target.value)}>
            {branches.map(name => <option key={name} value={name}>{name}</option>)}
          </select>
        </div>
        <div className="repository-head"><span>HEAD</span><code title={repository.headSha}>{repository.headSha || "—"}</code></div>
        </div>

        {privacyControl}
        {aiControl}

        <Button variant="secondary" onClick={onSync} disabled={syncing}>{syncing ? "Syncing…" : "Sync repository"}</Button>
      </div>}
    </header>

  </>;
}
