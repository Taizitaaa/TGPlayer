# Worker do TMDB

1. Crie a conta em dash.cloudflare.com e, em **Workers & Pages**, crie um Worker (modelo "Hello World") e publique.
2. Abra **Edit code**, apague tudo, cole o conteúdo de `tmdb-worker.js` e publique (**Deploy**).
3. No Worker, em **Settings > Variables and Secrets**, adicione um item do tipo **Secret**,
   nome `TMDB_KEY`, com a sua chave do TMDB.
4. Copie o endereço do Worker (algo como `https://nome.sua-conta.workers.dev`).
5. No GitHub, em **Settings > Secrets and variables > Actions > Variables**, crie a variável
   `TMDB_PROXY` com esse endereço.
6. Rode o **Build APK** de novo.

Para desligar o acesso, apague o Worker ou troque a chave no TMDB e no Secret.
