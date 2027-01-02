const api = "https://api.github.com/repos/droid2299/Distortion-Android";
const repo = "https://github.com/droid2299/Distortion-Android";

function count(n) {
  if (!Number.isSafeInteger(n) || n < 0) throw new Error("Invalid GitHub count");
  return n;
}

export async function githubMetrics(fetchPage = fetch) {
  async function json(path) {
    const response = await fetchPage(api + path, {
      signal: AbortSignal.timeout(12000),
      credentials: "omit",
      referrerPolicy: "no-referrer",
    });
    if (!response.ok) throw new Error("GitHub unavailable");
    return response.json();
  }
  const project = await json("");
  const releases = new Map();
  for (let page = 1; ; page++) {
    const batch = await json(`/releases?per_page=100&page=${page}`);
    if (!Array.isArray(batch)) throw new Error("Invalid releases");
    for (const release of batch) {
      if (release.draft || release.prerelease) continue;
      const {tag_name: tag, published_at: published, assets} = release;
      if (!tag || typeof tag !== "string" || !Array.isArray(assets) ||
          !Number.isFinite(Date.parse(published))) throw new Error("Invalid release");
      const downloads = assets.filter(a => /\.apk$/i.test(a.name))
        .reduce((total, a) => total + count(a.download_count), 0);
      releases.set(tag, {tag, published, downloads, url: repo + "/releases/tag/" + encodeURIComponent(tag)});
    }
    if (batch.length < 100) break;
    if (page >= 50) throw new Error("Incomplete release list");
  }
  const timeline = [...releases.values()].sort((a, b) => Date.parse(b.published) - Date.parse(a.published));
  return {
    timeline, stars: count(project.stargazers_count), forks: count(project.forks_count),
    downloads: timeline.reduce((sum, item) => sum + item.downloads, 0),
  };
}

// Compare adjacent closed calendar months only. Retained daily data can be partial.
export function monthlyChange(mau, selected, today) {
  if (selected >= today.slice(0, 7)) return null;
  const [year, month] = selected.split("-").map(Number);
  const previous = new Date(Date.UTC(year, month - 2, 1)).toISOString().slice(0, 7);
  if (!mau[previous] || mau[selected] == null) return null;
  return 100 * (mau[selected] - mau[previous]) / mau[previous];
}
