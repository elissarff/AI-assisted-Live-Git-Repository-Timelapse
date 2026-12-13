import { Link } from "react-router-dom";
import type { ReactNode } from "react";
import "./shared.scss";

export type NavigationItem = { label: string; href: string };

export default function SiteHeader({ navigation = [], actions }: { navigation?: NavigationItem[]; actions?: ReactNode }) {
  return <header className="site-header">
    <div className="site-container site-header__inner">
    <Link className="site-wordmark" to="/home" aria-label="GitLapse home">git<span>lapse</span></Link>
    {navigation.length > 0 && <nav className="site-header__nav" aria-label="Main navigation">
      {navigation.map(item => <a key={item.href} href={item.href}>{item.label}</a>)}
    </nav>}
    {actions}
    </div>
  </header>;
}
