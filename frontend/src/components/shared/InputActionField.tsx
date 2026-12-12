import type { ReactNode } from "react";
import TextField, { type TextFieldProps } from "./TextField";
import "./shared.scss";

/** A labeled field with an adjacent action; stacks on narrow screens. */
export default function InputActionField({ action, layout = "inline", ...field }: Omit<TextFieldProps, "hint"> & { action: ReactNode; layout?: "inline" | "stacked" }) {
  return <div className={`shared-input-action shared-input-action--${layout}`}><TextField {...field} />{action}</div>;
}
