import { useState } from "react";
import AiExplanation from "./AiExplanation";
type Props = { repoKey: string; sha: string; path: string };
function FileExplanations({ repoKey, sha, path }: Props) {
  const [active, setActive] = useState<string>();
  return <div className="ai-file-menu" aria-label="AI file explanations">
    <span className="ai-file-label">✦ AI</span>
    {([ ["FILE_SNAPSHOT", "Overview"], ["FILE_CHANGE", "Changes"], ["FILE_EVOLUTION", "History"] ] as const).map(([type, label]) =>
      <AiExplanation key={type} repoKey={repoKey} sha={sha} path={path} type={type} label={label}
        active={active === type} onActiveChange={open => setActive(open ? type : undefined)} />)}
  </div>;
}
export default function AiFileMenu(props: Props) {
  return <FileExplanations key={`${props.repoKey}:${props.sha}:${props.path}`} {...props} />;
}
