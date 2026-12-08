// Cloudflare Worker: intermediário do Xtream TV para o TMDB.
// A chave fica só aqui, como Secret chamado TMDB_KEY (chave v3 ou token v4). Nunca escreva a chave neste arquivo.

// só o que o app usa; o resto é recusado
const ALLOWED = /^\/3\/(search\/(movie|tv)|(movie|tv)\/\d+|trending\/(movie|tv)\/week)$/;

export default {
  async fetch(request, env) {
    const incoming = new URL(request.url);
    if (request.method !== "GET" || !ALLOWED.test(incoming.pathname)) return reply(404, "não encontrado");
    const key = (env.TMDB_KEY || "").trim();
    if (!key) return reply(500, "falta o Secret TMDB_KEY");

    const target = new URL("https://api.themoviedb.org" + incoming.pathname);
    target.search = incoming.search;
    target.searchParams.delete("api_key");
    if (incoming.pathname.startsWith("/3/search/")) target.searchParams.set("include_adult", "false");

    const headers = { accept: "application/json" };
    if (key.startsWith("eyJ")) headers.authorization = "Bearer " + key;
    else target.searchParams.set("api_key", key);

    try {
      // guarda a resposta por 6 horas: menos consultas ao TMDB
      const r = await fetch(target.toString(), { headers, cf: { cacheTtlByStatus: { "200-299": 21600 }, cacheEverything: true } });
      return new Response(r.body, {
        status: r.status,
        headers: { "content-type": "application/json; charset=utf-8", "cache-control": "public, max-age=21600" },
      });
    } catch (e) {
      return reply(502, "TMDB indisponível"); // sem detalhes: o endereço interno contém a chave
    }
  },
};

function reply(status, message) {
  return new Response(JSON.stringify({ error: message }), {
    status,
    headers: { "content-type": "application/json; charset=utf-8" },
  });
}
