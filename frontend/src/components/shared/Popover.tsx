import { useEffect, useId, useRef, type ReactNode } from "react";
import "./shared.scss";

type Props = { label: string; children: ReactNode };

/** Compact native disclosure with outside-click and Escape dismissal. */
export default function Popover({ label, children }: Props) {
  const element = useRef<HTMLDetailsElement>(null);
  const id = useId();
  useEffect(() => {
    const outside = (event: PointerEvent) => {
      if (event.target instanceof Node && !element.current?.contains(event.target) && element.current) element.current.open = false;
    };
    const escape = (event: KeyboardEvent) => {
      if (event.key === "Escape" && element.current?.open) {
        element.current.open = false;
        element.current.querySelector("summary")?.focus();
      }
    };
    document.addEventListener("pointerdown", outside);
    document.addEventListener("keydown", escape);
    return () => { document.removeEventListener("pointerdown", outside); document.removeEventListener("keydown", escape); };
  }, []);
  return <details ref={element} className="shared-popover">
    <summary aria-controls={id}>{label}</summary>
    <div id={id} className="shared-popover__body">{children}</div>
  </details>;
}
