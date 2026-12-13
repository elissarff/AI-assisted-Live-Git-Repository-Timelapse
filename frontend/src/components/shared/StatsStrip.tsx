import type { ReactNode } from "react";
import "./shared.scss";

type Stat = { label: string; value: ReactNode; tone?: "blue" | "green" | "red" };
type Props = { title: string; items: Stat[]; action?: ReactNode; compact?: boolean; inline?: boolean };

/** A visible summary that keeps detailed analytics one click away. */
export default function StatsStrip({ title, items, action, compact = false, inline = false }: Props) {
  return <section className={`shared-stats${compact ? " shared-stats--compact" : ""}${inline ? " shared-stats--inline" : ""}`} aria-label={title}>
    {compact ? <h2 className="shared-stats__label">{title}</h2> : <div className="shared-stats__heading"><h2>{title}</h2>{action}</div>}
    <dl className="shared-stats__items">{items.map(item => <div key={item.label} className={`shared-stat shared-stat--${item.tone ?? "blue"}`}>
      <dt>{item.label}</dt><dd>{item.value}</dd>
    </div>)}</dl>
    {compact && action}
  </section>;
}
