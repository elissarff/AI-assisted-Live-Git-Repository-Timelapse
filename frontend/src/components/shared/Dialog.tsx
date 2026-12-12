import { useEffect, useId, useRef, type ReactNode } from "react";
import { createPortal } from "react-dom";
import "./shared.scss";

type Props = { title: string; children: ReactNode; onClose: () => void; busy?: boolean };

/** Native modal supplies focus trapping, Escape handling, and focus restoration. */
export default function Dialog({ title, children, onClose, busy = false }: Props) {
  const dialog = useRef<HTMLDialogElement>(null);
  const titleId = useId();
  useEffect(() => {
    const element = dialog.current;
    element?.showModal();
    return () => element?.close();
  }, []);
  return createPortal(<dialog ref={dialog} className="shared-dialog" aria-labelledby={titleId} aria-busy={busy}
    onCancel={event => { event.preventDefault(); if (!busy) onClose(); }}>
    <h2 id={titleId}>{title}</h2>{children}
  </dialog>, document.body);
}
