// SPDX-License-Identifier: MPL-2.0

// Read Gecko's own list manager and database. Never return a provider URL or the key it contains.
export async function safeBrowsingStatus(safeBrowsing, listManager, database, prefs) {
  const provider = "google4";
  if (!safeBrowsing.initialized) return "waiting";
  if (!safeBrowsing.checkGoogleSafeBrowsingKey(provider)) return "missing-key";

  const groups = ["phishing", "malware"].map(name =>
    (safeBrowsing.features.find(feature => feature.name === name)?.list ?? [])
      .filter(table => safeBrowsing.listToProvider[table] === provider && listManager.getUpdateUrl(table))
  );
  if (groups.some(tables => tables.length === 0)) return "no-provider";
  if (!prefs.getBoolPref("browser.safebrowsing.update.enabled", true)) return "updates-off";

  const lastUpdate = Number(prefs.getCharPref(`browser.safebrowsing.provider.${provider}.lastupdatetime`, ""));
  if (!Number.isSafeInteger(lastUpdate) || lastUpdate <= 0) return "waiting";

  const metadata = await new Promise(resolve => database.getTables(resolve));
  const downloaded = new Set(metadata.split("\n").filter(line => /;[^;\s]/.test(line))
    .map(line => line.split(";", 1)[0]));
  return groups.every(tables => tables.some(table => downloaded.has(table))) ? "google4" : "waiting";
}
