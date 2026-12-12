import { useParams } from "react-router-dom";
import { AiConsentProvider } from "../components/ai/AiConsentProvider";
import RepositoryPage from "./RepositoryPage";

export default function RepositoryRoute() {
  const { repoKey } = useParams();
  return <AiConsentProvider key={repoKey} repoKey={repoKey!}><RepositoryPage /></AiConsentProvider>;
}
