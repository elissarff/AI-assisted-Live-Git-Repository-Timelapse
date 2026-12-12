import type { ReactNode } from "react";
import "./shared.scss";

export default function Badge({ children }: { children: ReactNode }) {
  return <span className="shared-badge">{children}</span>;
}
