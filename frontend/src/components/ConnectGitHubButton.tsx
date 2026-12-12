import { GITHUB_APP_INSTALL_URL } from "../config";
import Button, { type ButtonProps } from "./shared/Button";

export default function ConnectGitHubButton({ label = "Connect GitHub", ...props }: Omit<ButtonProps, "onClick" | "children"> & { label?: string }) {
  const connectGitHub = () => {
    window.location.assign(GITHUB_APP_INSTALL_URL);
  };

  return (
    <Button {...props} type="button" onClick={connectGitHub}>
      {label}
    </Button>
  );
}
