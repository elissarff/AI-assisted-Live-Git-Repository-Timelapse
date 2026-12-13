import "./TimeLine.scss";
import type { ReactNode } from "react";
import { relevanceColor, relevanceLabel } from "../api/searchHighlights";
import type { AiEvolutionMarker } from "../api/searchNavigation";
import type { Commit } from "../types/git";

type Props = {
  commits: Commit[];
  filters?: ReactNode; actions?: ReactNode;
  refactoringControl?: ReactNode;
  failedRefactoringCommits?: Set<string>;
  refactoringMarkers?: Map<string,number>;
  aiMarkers?: Map<string,AiEvolutionMarker>;
  onAiMarkerSelect?: (sha: string) => void;
  refactoringProgress?: {total:number;completed:number;failed:number;pending:number};
  currentIndex: number; playing: boolean; speed: number;
  onIndexChange: (index: number) => void;
  onPlayingChange: (playing: boolean) => void;
  onSpeedChange: (speed: number) => void;
};
const SPEEDS = [0.5, 1, 2, 4];
export default function TimeLine({ actions, filters, refactoringControl, failedRefactoringCommits, refactoringMarkers, aiMarkers, onAiMarkerSelect, refactoringProgress, commits, currentIndex, playing, speed, onIndexChange, onPlayingChange, onSpeedChange }: Props) {
  const lastIndex = Math.max(0, commits.length - 1);

  const seek = (next: number) => { onPlayingChange(false); onIndexChange(Math.max(0, Math.min(lastIndex, next))); };
  const togglePlayback = () => {
    if (!playing && currentIndex >= lastIndex && commits.length > 1) { onIndexChange(0); onPlayingChange(true); }
    else onPlayingChange(!playing);
  };
  return <section className="timelapse-player" aria-label="Repository history timelapse">
    <div className="timelapse-now"><div><span className="timelapse-kicker">TIMELAPSE</span><strong>Repository history</strong></div><div className="timelapse-header-actions">{filters}{actions}{refactoringControl}<span className="timelapse-count">{commits.length ? currentIndex + 1 : 0} / {commits.length}</span></div></div>
    {commits.length === 0 ? <p className="muted" role="status">No commits match these filters. Adjust or clear them to continue.</p> : <><div className="timeline-track" style={{ "--progress": `${lastIndex ? (currentIndex / lastIndex) * 100 : 0}%` } as React.CSSProperties}><input className="timeline-range" aria-label="Commit timeline" type="range" min={0} max={lastIndex} value={currentIndex}
      style={{ "--progress": `${lastIndex ? (currentIndex / lastIndex) * 100 : 0}%` } as React.CSSProperties}
      onChange={e => seek(Number(e.target.value))} />
      {refactoringProgress && refactoringProgress.pending > 0 && <div className="refactoring-analysis-track" role="progressbar" aria-label="Refactoring history analysis" aria-valuemin={0} aria-valuemax={refactoringProgress.total} aria-valuenow={refactoringProgress.completed + refactoringProgress.failed} title={`${refactoringProgress.completed} analyzed, ${refactoringProgress.failed} failed, ${refactoringProgress.pending} pending`}>
        <div className="refactoring-analysis-fill" style={{width:`${refactoringProgress.total ? 100*(refactoringProgress.completed + refactoringProgress.failed)/refactoringProgress.total : 0}%`}} />
      </div>}
      </div>
      {refactoringMarkers && <div className="refactoring-timeline-markers" aria-label="Commits with detected refactorings">{commits.map((commit,i)=>(refactoringMarkers.has(commit.sha) || failedRefactoringCommits?.has(commit.sha)) ? <button className={failedRefactoringCommits?.has(commit.sha) ? "refactoring-marker-failed" : undefined} key={commit.sha} type="button" aria-label={failedRefactoringCommits?.has(commit.sha) ? "Refactoring analysis incomplete. Jump to commit" : undefined} title={failedRefactoringCommits?.has(commit.sha) ? "Refactoring analysis incomplete. Jump to commit" : `${refactoringMarkers.get(commit.sha)} refactoring(s) at ${commit.sha.slice(0,8)}. Jump to commit`} style={{left:`${lastIndex ? i / lastIndex * 100 : 0}%`}} onClick={()=>seek(i)} /> : null)}</div>}
      {aiMarkers && commits.some(commit=>aiMarkers.has(commit.sha)) && <>
        <div className="ai-timeline-markers" aria-label="Revisions with AI-reviewed code">{commits.map((commit,i)=>{
          const marker=aiMarkers.get(commit.sha);if(!marker)return null;
          const label=`AI code at ${commit.sha.slice(0,8)} · ${marker.count} code range${marker.count===1?"":"s"} · ${relevanceLabel(marker.relevance)}. Open highlighted code at this revision`;
          return <button key={commit.sha} type="button" aria-label={label} aria-pressed={i===currentIndex} title={label} style={{left:`${lastIndex ? i/lastIndex*100 : 0}%`,"--ai-highlight":relevanceColor(marker.relevance)} as React.CSSProperties} onClick={()=>{seek(i);onAiMarkerSelect?.(commit.sha);}}><span aria-hidden="true"/></button>;
        })}</div>
        <p className="ai-timeline-legend"><span aria-hidden="true">✦</span> AI code · stronger purple = higher relevance · yellow dots = refactoring</p>
      </>}
      <div className="timelapse-controls">
        <div className="player-transport">
          <button type="button" className="player-button secondary" onClick={() => seek(0)} disabled={currentIndex === 0} aria-label="First commit">|‹</button>
          <button type="button" className="player-button secondary" onClick={() => seek(currentIndex - 1)} disabled={currentIndex === 0} aria-label="Previous commit">‹</button>
          <button type="button" className="player-button play" onClick={togglePlayback} disabled={commits.length < 2} aria-label={playing ? "Pause" : "Play"}>{playing ? "Ⅱ" : "▶"}</button>
          <button type="button" className="player-button secondary" onClick={() => seek(currentIndex + 1)} disabled={currentIndex >= lastIndex} aria-label="Next commit">›</button>
          <button type="button" className="player-button secondary" onClick={() => seek(lastIndex)} disabled={currentIndex >= lastIndex} aria-label="Latest commit">›|</button>
        </div>
        <div className="speed-controls" aria-label="Playback speed">{SPEEDS.map(value => <button type="button" key={value} aria-pressed={speed === value} className={`speed-button ${speed === value ? "active" : ""}`} onClick={() => onSpeedChange(value)}>{value}×</button>)}</div>
      </div></>}
  </section>;
}
