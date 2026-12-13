import type { ReactNode } from "react";
import "./shared.scss";

export default function Section({ id, title, caption, children, actions, surface = "default", compact = false }: { id: string; title: string; caption?: string; children: ReactNode; actions?: ReactNode; surface?: "default" | "muted"; compact?: boolean }) {
  return <section className={`shared-section shared-section--${surface}${compact ? " shared-section--compact" : ""}`} id={id} aria-labelledby={`${id}-title`}>
    <div className="site-container">
    <div className="shared-section__heading"><h2 id={`${id}-title`}>{title}</h2>{caption && <span>{caption}</span>}{actions}</div>
    {children}
    </div>
  </section>;
}
