export type LiveState = "connecting" | "live" | "reconnecting";
export type LiveSocket = Pick<WebSocket, "onopen" | "onclose" | "onerror" | "onmessage" | "close">;

export function repositorySocketUrl(apiBase: string, pageUrl: string, repository: string): string {
  const url = new URL(`/api/repositories/${encodeURIComponent(repository)}/live`, apiBase || pageUrl);
  url.protocol = url.protocol === "https:" ? "wss:" : "ws:";
  return url.toString();
}

/** Coalesced refreshes, bounded reconnect delay, and no updates after navigation. */
export function connectRepositoryLive(options: {
  repository: string;
  url: string;
  refresh: () => Promise<void>;
  state: (state: LiveState) => void;
  socket?: (url: string) => LiveSocket;
  schedule?: (callback: () => void, delay: number) => ReturnType<typeof setTimeout>;
  cancel?: (timer: ReturnType<typeof setTimeout>) => void;
  random?: () => number;
}) {
  const schedule = options.schedule ?? setTimeout;
  const cancel = options.cancel ?? clearTimeout;
  const create = options.socket ?? (url => new WebSocket(url));
  let stopped = false, failures = 0, refreshFailures = 0, refreshing = false, pending = false;
  let socket: LiveSocket | undefined;
  let retry: ReturnType<typeof setTimeout> | undefined;
  let refreshTimer: ReturnType<typeof setTimeout> | undefined;
  const drain = async () => {
    if (stopped || refreshing) return;
    refreshing = true;
    try {
      while (pending && !stopped) {
        pending = false;
        try { await options.refresh(); refreshFailures = 0; }
        catch {
          // A socket can remain healthy while a REST refresh briefly fails or races
          // a branch switch. Retry current state without losing that invalidation.
          if (!stopped) refreshTimer = schedule(() => {
            refreshTimer = undefined; pending = true; void drain();
          }, Math.min(30000, 2000 * 2 ** Math.min(refreshFailures++, 4)));
          break;
        }
      }
    } finally { refreshing = false; }
  };
  const refresh = () => {
    if (stopped) return;
    pending = true;
    if (refreshing || refreshTimer !== undefined) return;
    refreshTimer = schedule(() => { refreshTimer = undefined; void drain(); }, 300);
  };
  const reconnect = () => {
    if (stopped || retry !== undefined) return;
    options.state("reconnecting");
    const delay = Math.min(30000, 1000 * 2 ** Math.min(failures++, 5)) + Math.floor((options.random ?? Math.random)() * 500);
    retry = schedule(() => { retry = undefined; open(); }, delay);
  };
  const open = () => {
    if (stopped) return;
    options.state(failures ? "reconnecting" : "connecting");
    let current: LiveSocket;
    try { current = create(options.url); socket = current; }
    catch { reconnect(); return; }
    current.onopen = () => {
      if (stopped || current !== socket) return;
      failures = 0; options.state("live");
      refresh(); // A restart/disconnection may have hidden any number of notifications.
    };
    current.onmessage = event => {
      if (stopped || current !== socket || typeof event.data !== "string" || event.data.length > 4096) return;
      try {
        const message = JSON.parse(event.data);
        if (message?.type === "repository.updated" && message.repositoryId === options.repository) refresh();
      } catch { /* Ignore malformed/unrelated frames. */ }
    };
    current.onclose = event => {
      if (current !== socket) return;
      if (event.code === 1013) failures = Math.max(failures, 5);
      reconnect();
    };
    current.onerror = () => { if (current === socket) { current.close(); reconnect(); } };
  };
  open();
  return {
    refresh,
    stop() {
      stopped = true; pending = false;
      if (retry !== undefined) cancel(retry);
      if (refreshTimer !== undefined) cancel(refreshTimer);
      if (socket) { socket.onopen = socket.onmessage = socket.onclose = socket.onerror = null; socket.close(); }
    },
  };
}

export function liveSelection(history: readonly { sha: string }[], selected: string | undefined,
    previousHead: string | undefined, playing: boolean): number {
  if (!history.length) return 0;
  if (!playing && selected === previousHead) return history.length - 1;
  const index = history.findIndex(commit => commit.sha === selected);
  return index >= 0 ? index : history.length - 1;
}
