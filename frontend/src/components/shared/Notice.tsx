import type { ReactNode } from "react";
import "./shared.scss";

export default function Notice({ id, title, children, appearance = "inset" }: { id?: string; title: string; children: ReactNode; appearance?: "inset" | "plain" | "disclaimer" }) {
  return <aside id={id} className={`shared-notice shared-notice--${appearance}`} aria-label={title}>
    <strong className="shared-notice__title">{title}</strong><div>{children}</div>
  </aside>;
}
