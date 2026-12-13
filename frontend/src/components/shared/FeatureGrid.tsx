import "./shared.scss";

export type Feature = { title: string; description: string };

export default function FeatureGrid({ features }: { features: readonly Feature[] }) {
  return <ul className="shared-feature-grid">
    {features.map(feature => <li key={feature.title}>
      <h3>{feature.title}</h3>
      <p>{feature.description}</p>
    </li>)}
  </ul>;
}
