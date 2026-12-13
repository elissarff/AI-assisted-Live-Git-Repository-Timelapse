import type { ReactNode } from "react";
import SiteHeader, { type NavigationItem } from "./SiteHeader";
import SiteFooter from "./SiteFooter";
import "./shared.scss";

export default function PageLayout({ children, navigation, afterHeader }: { children: ReactNode; navigation?: NavigationItem[]; afterHeader?: ReactNode }) {
  return <div className="site-shell">
    <a className="site-skip-link" href="#main-content">Skip to content</a>
    <SiteHeader navigation={navigation} />
    {afterHeader}
    <main id="main-content" className="site-main">{children}</main>
    <SiteFooter />
  </div>;
}
