import type { ReactNode } from "react";
import type { Commit, CommitDetail } from "../types/git";
import "./CommitSummary.scss";

type Props = { commit: Commit | null; detail: CommitDetail | null; flag?: ReactNode; action?: ReactNode; category?: string };
export default function CommitSummary({ commit, detail, flag, action, category }: Props) {
  if (!commit) return null;
  return <div className="commit-bottom-details">
    <div className="commit-bottom-message"><span className="timelapse-kicker">COMMIT</span><div className="commit-bottom-title"><strong title={commit.message}>{commit.message}</strong>{action}</div></div>
    {category && <span className="ai-commit-category" title="AI category">{category}</span>}
    {flag}
    <code title={commit.sha}>{commit.sha.slice(0, 12)}</code>
    <span>{commit.author}</span><span>{new Date(commit.timestamp).toLocaleString()}</span>
    {detail && <span className="commit-stats">{detail.filesChanged} files · <b>+{detail.additions}</b> / <b>-{detail.deletions}</b></span>}
  </div>;
}
