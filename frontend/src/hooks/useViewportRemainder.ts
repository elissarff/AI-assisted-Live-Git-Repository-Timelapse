import { useLayoutEffect, type RefObject } from "react";

/** Fill the viewport below a workspace, independently of any floating overlay. */
export function useViewportRemainder(ref: RefObject<HTMLElement | null>, enabled: boolean) {
  useLayoutEffect(() => {
    const workspace = ref.current;
    if (!enabled || !workspace) return;
    const update = () => {
      const top = workspace.getBoundingClientRect().top + window.scrollY;
      const height = Math.max(260, Math.floor(window.innerHeight - top - 12));
      const value = `${height}px`;
      if (workspace.style.getPropertyValue("--workspace-height") !== value) workspace.style.setProperty("--workspace-height", value);
    };
    const observer = new ResizeObserver(update);
    const container = workspace.closest(".extraction-card");
    if (container) observer.observe(container);
    window.addEventListener("resize", update);
    update();
    return () => { observer.disconnect(); window.removeEventListener("resize", update); workspace.style.removeProperty("--workspace-height"); };
  }, [ref, enabled]);
}
