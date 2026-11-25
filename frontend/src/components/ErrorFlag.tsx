import ErrorMessage from "./ErrorMessage";

type Props = { message: string; onRetry?: () => void; busy?: boolean };
export default function ErrorFlag({ message, onRetry, busy = false }: Props) {
  return <ErrorMessage message="Refactoring failed" details={message} onAction={onRetry} actionLabel="Retry refactoring analysis" busy={busy} />;
}
