import { useId, useLayoutEffect, useRef, useState, type ReactNode } from "react";
import type { Commit } from "../types/git";

type Props = { commit: Commit | null; details: ReactNode; children: ReactNode };

/** The original timeline and commit details remain mounted inside this dock. */
export default function FloatingTimeline({ commit, details, children }: Props) {
  const element = useRef<HTMLElement>(null);
  const id = useId();
  const [expanded, setExpanded] = useState(false);
  useLayoutEffect(() => {
    const dock = element.current;
    const page = dock?.closest<HTMLElement>(".repository-workspace");
    if (!dock || !page) return;
    const update = () => page.style.setProperty("--timeline-dock-height", `${Math.ceil(dock.getBoundingClientRect().height)}px`);
    const observer = new ResizeObserver(update);
    observer.observe(dock);
    update();
    return () => { observer.disconnect(); page.style.removeProperty("--timeline-dock-height"); };
  }, []);
  return <section ref={element} className="floating-timeline" aria-label="Floating repository timeline">
    <div className="floating-timeline__context">
      <div><strong title={commit?.message}>{commit?.message ?? "Repository history"}</strong>{commit && <code title={commit.sha}>{commit.sha.slice(0, 12)}</code>}</div>
      <button className="floating-timeline__details-button" type="button" aria-expanded={expanded} aria-controls={id} disabled={!commit} onClick={() => setExpanded(value => !value)}>{expanded ? "Hide commit details" : "Commit details"}</button>
    </div>
    {children}
    <div id={id} className="floating-timeline__details" hidden={!expanded}>{details}</div>
  </section>;
}
