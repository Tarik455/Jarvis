export type WebSource = { title: string; extract: string; url: string; provider: 'WEB' | 'WIKIPEDIA' };

type WikiSearchResponse = { query?: { search?: Array<{ title: string; snippet: string }> } };
type WikiSummary = { title?: string; extract?: string; content_urls?: { desktop?: { page?: string } } };

function decodeHtml(value: string): string {
  return value
    .replace(/&amp;/g, '&').replace(/&quot;/g, '"').replace(/&#39;|&apos;/g, "'")
    .replace(/&lt;/g, '<').replace(/&gt;/g, '>')
    .replace(/&#(\d+);/g, (_, n: string) => String.fromCodePoint(Number(n)))
    .replace(/&#x([\da-f]+);/gi, (_, n: string) => String.fromCodePoint(parseInt(n, 16)));
}
function cleanHtml(value: string): string {
  return decodeHtml(value.replace(/<[^>]*>/g, ' ').replace(/\s+/g, ' ')).trim();
}
function safeHttpUrl(raw: string): string | null {
  try {
    const url = new URL(raw.startsWith('//') ? `https:${raw}` : raw);
    if (url.protocol !== 'https:' && url.protocol !== 'http:') return null;
    if (url.username || url.password) return null;
    if (url.hostname.includes('duckduckgo.com') && url.pathname === '/l/') {
      const target = url.searchParams.get('uddg');
      return target ? safeHttpUrl(target) : null;
    }
    return url.href;
  } catch { return null; }
}

/** Keyless HTML search results. The public HTML endpoint may rate-limit mobile clients. */
async function searchDuckDuckGo(query: string): Promise<WebSource[]> {
  const endpoint = `https://html.duckduckgo.com/html/?q=${encodeURIComponent(query)}`;
  const response = await fetch(endpoint, {
    headers: { Accept: 'text/html', 'User-Agent': 'Mozilla/5.0 (compatible; ULTRONMobile/0.1)' }
  });
  if (!response.ok) throw new Error(`Web search failed: ${response.status}`);
  const html = await response.text();
  if (/anomaly-modal|bot challenge|select all squares/i.test(html)) throw new Error('Search provider challenged the request');
  const matches = [...html.matchAll(/<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>([\\s\\S]*?)<\\/a>/gi)];
  const snippets = [...html.matchAll(/<a[^>]*class="result__snippet"[^>]*>([\\s\\S]*?)<\\/a>|<td[^>]*class="result__snippet"[^>]*>([\\s\\S]*?)<\\/td>/gi)];
  const results: WebSource[] = [];
  for (let i = 0; i < matches.length && results.length < 5; i++) {
    const url = safeHttpUrl(decodeHtml(matches[i][1]));
    const title = cleanHtml(matches[i][2]);
    const extract = cleanHtml(snippets[i]?.[1] ?? snippets[i]?.[2] ?? '');
    if (url && title && !results.some(item => item.url === url)) {
      results.push({ title, extract: extract || 'Açıklama için kaynağı aç.', url, provider: 'WEB' });
    }
  }
  return results;
}

async function searchWikipedia(query: string): Promise<WebSource[]> {
  const languages = ['tr', 'en'];
  for (const language of languages) {
    const endpoint = `https://${language}.wikipedia.org/w/api.php?action=query&list=search&srsearch=${encodeURIComponent(query)}&srlimit=3&format=json&origin=*`;
    const response = await fetch(endpoint, { headers: { Accept: 'application/json' } });
    if (!response.ok) throw new Error(`Wikipedia search failed: ${response.status}`);
    const data = await response.json() as WikiSearchResponse;
    const hits = data.query?.search ?? [];
    if (!hits.length) continue;
    return Promise.all(hits.map(async hit => {
      const fallback = `https://${language}.wikipedia.org/wiki/${encodeURIComponent(hit.title.replace(/ /g, '_'))}`;
      try {
        const summaryResponse = await fetch(`https://${language}.wikipedia.org/api/rest_v1/page/summary/${encodeURIComponent(hit.title.replace(/ /g, '_'))}`);
        if (!summaryResponse.ok) throw new Error('Summary unavailable');
        const summary = await summaryResponse.json() as WikiSummary;
        return {
          title: summary.title ?? hit.title,
          extract: summary.extract ?? cleanHtml(hit.snippet),
          url: summary.content_urls?.desktop?.page ?? fallback,
          provider: 'WIKIPEDIA' as const
        };
      } catch {
        return { title: hit.title, extract: cleanHtml(hit.snippet), url: fallback, provider: 'WIKIPEDIA' as const };
      }
    }));
  }
  return [];
}

/** General web search first, with Wikipedia as a fallback source. */
export async function searchWeb(query: string): Promise<WebSource[]> {
  const q = query.trim();
  if (!q) return [];
  try {
    const results = await searchDuckDuckGo(q);
    if (results.length) return results;
  } catch {
    // A blocked or unavailable HTML endpoint falls through to the public encyclopedia API.
  }
  return searchWikipedia(q);
}
