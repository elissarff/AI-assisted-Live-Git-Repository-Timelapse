import { useId, type InputHTMLAttributes, type ReactNode } from "react";
import "./shared.scss";

export type TextFieldProps = InputHTMLAttributes<HTMLInputElement> & { label: string; hint?: ReactNode };

export default function TextField({ label, hint, id, className = "", "aria-describedby": describedBy, ...props }: TextFieldProps) {
  const generatedId = useId();
  const inputId = id ?? generatedId;
  const hintId = hint ? `${inputId}-hint` : undefined;
  return <div className="shared-field">
    <label className="shared-field__label" htmlFor={inputId}>{label}</label>
    <input id={inputId} className={`shared-field__input ${className}`} aria-describedby={[describedBy, hintId].filter(Boolean).join(" ") || undefined} {...props} />
    {hint && <p className="shared-field__hint" id={hintId}>{hint}</p>}
  </div>;
}
