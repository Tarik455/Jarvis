export type WebSource = { title: string; extract: string; url: string };

type WikiSearchResponse = {
  query?: { search?: Array<{ title: string; snippet: string }> };
};

type WikiSummary = { title?: string; extract?: string; content_urls?: { desktop?: { page?: string } } };

function cleanSnippet(value: string): string {
  return value.replace(/<[^>]*>/g, '').replace(/&quot;/g, '"').replace(/&#39;/g, "'")
    .replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>').trim();
}

/**
 * Public, keyless Wikipedia search. This is an initial online research source,
 * not a general-purpose search engine. Never place private API keys in the app.
 */
export async function searchWikipedia(query: string): Promise<WebSource[]> {
  const q = query.trim();
  if (!q) return [];
  const languages = ['tr', 'en'];
  for (const language of languages) {
    const endpoint = `https://${language}.wikipedia.org/w/api.php?action=query&list=search&srsearch=${encodeURIComponent(q)}&srlimit=3&format=json&origin=*`;
    const response = await fetch(endpoint, { headers: { Accept: 'application/json' } });
    if (!response.ok) throw new Error(`Search failed: ${response.status}`);
    const data = await response.json() as WikiSearchResponse;
    const hits = data.query?.search ?? [];
    if (!hits.length) continue;
    const summaries = await Promise.all(hits.map(async hit => {
      try {
        const url = `https://${language}.wikipedia.org/api/rest_v1/page/summary/${encodeURIComponent(hit.title.replace(/ /g, '_'))}`;
        const summaryResponse = await fetch(url, { headers: { Accept: 'application/json' } });
        if (!summaryResponse.ok) return {
          title: hit.title, extract: cleanSnippet(hit.snippet), url: `https://${language}.wikipedia.org/wiki/${encodeURIComponent(hit.title.replace(/ /g, '_'))}`
        };
        const summary = await summaryResponse.json() as WikiSummary;
        return {
          title: summary.title ?? hit.title,
          extract: summary.extract || cleanSnippet(hit.snippet),
          url: summary.content_urls?.desktop?.page ?? `https://${language}.wikipedia.org/wiki/${encodeURIComponent(hit.title.replace(/ /g, '_'))}`
        };
      } catch {
        return { title: hit.title, extract: cleanSnippet(hit.snippet), url: `https://${language}.wikipedia.org/wiki/${encodeURIComponent(hit.title.replace(/ /g, '_'))}` };
      }
    }));
    return summaries.filter(item => item.extract).slice(0, 3);
  }
  return [];
}
