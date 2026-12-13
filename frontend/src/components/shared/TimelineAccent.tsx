import "./shared.scss";

/** Decorative repository-history motif; does not represent commit data. */
export default function TimelineAccent() {
  return <div className="timeline-accent" aria-hidden="true">
    {[0, 1, 2, 3, 4].map(index => <span key={index} />)}
  </div>;
}
