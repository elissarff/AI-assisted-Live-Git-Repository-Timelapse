import type { ButtonHTMLAttributes } from "react";
import "./shared.scss";

export type ButtonProps = ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: "primary" | "secondary";
  fullWidth?: boolean;
  size?: "default" | "small" | "large";
};

export default function Button({ variant = "primary", size = "default", fullWidth = false, className = "", type = "button", ...props }: ButtonProps) {
  return <button type={type} className={`shared-button shared-button--${variant} shared-button--${size}${fullWidth ? " shared-button--full" : ""} ${className}`} {...props} />;
}
