import type { Categories } from "./explicitAi";

type Options = {
  requestBatch: () => Promise<Categories>;
  onProgress: (value: Categories) => void;
  isActive: () => boolean;
  onWait: (seconds: number) => void;
  sleep?: (milliseconds: number) => Promise<void>;
  now?: () => number;
};

/** Pace a user-started bulk action; ordinary busy/provider/daily failures remain manual retries. */
export async function runCategorization({ requestBatch, onProgress, isActive, onWait,
  sleep = milliseconds => new Promise(resolve => setTimeout(resolve, milliseconds)),
  now = () => performance.now(),
}: Options): Promise<void> {
  let consecutiveWaits = 0;
  while (isActive()) {
    const next = await requestBatch();
    if (!isActive()) return;
    if (next.status === "FAILED") {
      if (next.code !== "AI_RATE_LIMITED") throw new Error(next.error ?? "Categorization unavailable");
      if (++consecutiveWaits > 3) {
        throw new Error("Categorization is still busy. Your progress is saved; try again later.");
      }
      const suppliedDelay = next.retryAfterMs;
      const delay = typeof suppliedDelay === "number" && Number.isFinite(suppliedDelay)
        ? Math.min(61000, Math.max(1000, suppliedDelay)) : 61000;
      const deadline = now() + delay;
      let remaining = delay;
      while (remaining > 0 && isActive()) {
        onWait(Math.ceil(remaining / 1000));
        const tick = Math.min(1000, remaining);
        await sleep(tick);
        remaining = deadline - now();
      }
      onWait(0);
      continue;
    }
    consecutiveWaits = 0;
    onProgress(next);
    if (next.classified >= next.total) return;
  }
}
