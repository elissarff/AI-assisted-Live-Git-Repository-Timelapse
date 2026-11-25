import "./ErrorMessage.scss";
type Props = {
  message: string;
  details?: string;
  onAction?: () => void;
  actionLabel?: string;
  busy?: boolean;
};
/** A shared error surface. Providing onAction makes the whole message actionable. */
export default function ErrorMessage({ message, details, onAction, actionLabel = "Retry", busy = false }: Props) {
  const content = <>{message}{onAction && <span aria-hidden="true"> {busy ? "…" : "↻"}</span>}</>;
  return <span className="error-message" role="alert">
    {onAction ? <button type="button" className="error-message-surface" title={details} onClick={onAction} disabled={busy} aria-label={`${message}. ${busy ? "Retrying" : actionLabel}`} aria-busy={busy}>{content}</button>
      : <span className="error-message-surface" title={details}>{content}</span>}
  </span>;
}
