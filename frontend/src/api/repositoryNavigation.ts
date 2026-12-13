/** A GitHub App installation is the app's existing connected-session signal. */
export function repositoryNavigation(installationId: string | null) {
  const value = installationId?.trim();
  if (!value || !/^[1-9]\d*$/.test(value) || !Number.isSafeInteger(Number(value))) {
    return { href: "/home", label: "Back to home" };
  }
  return { href: `/repositories?installationId=${encodeURIComponent(value)}`, label: "All repositories" };
}
