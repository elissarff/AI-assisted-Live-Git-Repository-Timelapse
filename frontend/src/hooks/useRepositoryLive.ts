import { useEffect, useRef, useState } from "react";
import { API_BASE_URL } from "../config";
import { connectRepositoryLive, repositorySocketUrl, type LiveState } from "../api/repositoryLive";

export function useRepositoryLive(repository: string | undefined, enabled: boolean, refresh: () => Promise<void>) {
  const latest = useRef(refresh); latest.current = refresh;
  const [state, setState] = useState<LiveState>("connecting");
  useEffect(() => {
    if (!repository || !enabled) return;
    const connection = connectRepositoryLive({repository,
      url: repositorySocketUrl(API_BASE_URL, window.location.href, repository),
      refresh: () => latest.current(), state: setState});
    const catchUp = () => { if (!document.hidden) connection.refresh(); };
    window.addEventListener("online", catchUp);
    document.addEventListener("visibilitychange", catchUp);
    return () => {
      connection.stop();
      window.removeEventListener("online", catchUp);
      document.removeEventListener("visibilitychange", catchUp);
    };
  }, [repository, enabled]);
  return state;
}
