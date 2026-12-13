import { useEffect, useRef, useState, type ReactNode } from "react";
import type { Feature } from "./FeatureGrid";
import "./FeatureRail.scss";

type Props = { id: string; title: string; features: readonly Feature[]; children?: ReactNode };

/** Static feature strip; native horizontal scrolling is available only when needed. */
export default function FeatureRail({ id, title, features, children }: Props) {
  const viewport = useRef<HTMLDivElement>(null);
  const [overflowing, setOverflowing] = useState(false);

  useEffect(() => {
    const element = viewport.current;
    if (!element) return;
    const update = () => setOverflowing(element.scrollWidth > element.clientWidth + 1);
    const observer = new ResizeObserver(update);
    observer.observe(element);
    if (element.firstElementChild) observer.observe(element.firstElementChild);
    update();
    return () => observer.disconnect();
  }, [features.length]);

  return <section className="feature-rail" id={id} aria-labelledby={`${id}-title`}>
    <div className="site-container">
      <h2 className="feature-rail__title" id={`${id}-title`}>{title}</h2>
      <div ref={viewport} id={`${id}-rail`} className="feature-rail__viewport" role="region"
        aria-label={overflowing ? "GitLapse features. Scroll horizontally to read more." : "GitLapse features"}
        tabIndex={overflowing ? 0 : undefined}>
        <ul className="feature-rail__list">
          {features.map(feature => <li key={feature.title}><h3>{feature.title}</h3><p>{feature.description}</p></li>)}
        </ul>
      </div>
      {children && <div className="feature-rail__notes">{children}</div>}
    </div>
  </section>;
}
