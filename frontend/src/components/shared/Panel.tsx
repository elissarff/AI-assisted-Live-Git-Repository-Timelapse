import { useId, type ReactNode } from "react";
import "./shared.scss";

export default function Panel({ title, children, appearance = "default", className = "" }: { title: string; children: ReactNode; appearance?: "default" | "soft"; className?: string }) {
  const titleId = useId();
  return <section className={`shared-panel shared-panel--${appearance} ${className}`} aria-labelledby={titleId}>
    <h2 className="shared-panel__title" id={titleId}>{title}</h2>
    <div className="shared-panel__body">{children}</div>
  </section>;
}
