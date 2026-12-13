import RepositoryEntry from "../components/home/RepositoryEntry";
import Notice from "../components/shared/Notice";
import PageLayout from "../components/shared/PageLayout";
import TimelineAccent from "../components/shared/TimelineAccent";
import type { Feature } from "../components/shared/FeatureGrid";
import FeatureRail from "../components/shared/FeatureRail";
import "./HomePage.scss";

const features: readonly Feature[] = [
  { title: "Timeline playback", description: "Play, pause, or revisit any commit." },
  { title: "File diffs", description: "See exactly which lines changed." },
  { title: "History filters", description: "Focus by branch, author, or date." },
  { title: "Repository metrics", description: "Explore activity and code churn." },
  { title: "AI analysis", description: "Ask questions and explain code." },
  { title: "RefactoringMiner", description: "Trace structural code changes." },
];

export default function HomePage() {
  return <PageLayout>
    <section className="site-container home-hero" aria-labelledby="home-title">
      <div>
        <p className="home-hero__eyebrow">Git repository timelapse</p>
        <h1 id="home-title">Every repository<br />has a <span>story.</span></h1>
        <TimelineAccent />
        <p className="home-hero__intro">Explore how code evolves, commit by commit.<br /> Enhanced with AI analysis and RefactoringMiner.</p>
      </div>
      <div className="home-entry">
        <RepositoryEntry />
      </div>
    </section>
    <FeatureRail id="features" title="GitLapse offers" features={features}>
      <Notice id="analysis-notes" title="Analysis disclaimer" appearance="disclaimer">
        <p><b>AI may be incomplete or incorrect.</b> Context and usage are limited. Check the source. Private repositories require consent before sharing code with the AI provider.</p>
        <p><b>RefactoringMiner may be slow</b> on large histories; some analyses may time out or need a retry.</p>
      </Notice>
    </FeatureRail>
  </PageLayout>;
}
