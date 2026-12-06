# Xtream TV

Player de IPTV para Android TV e celular, com a nova interface (menu Ao Vivo, Filmes e Séries).
Aceita lista Xtream Codes, link M3U/M3U8 e arquivo M3U.

## Gerar o APK pelo GitHub
1. Crie um repositório no GitHub e envie todos os arquivos desta pasta, inclusive `.github`.
2. Abra a aba **Actions**. O workflow **Build APK** roda sozinho a cada envio na branch `main`
   (ou clique em **Run workflow**).
3. Quando terminar (uns 5 a 8 minutos na primeira vez), abra a execução e baixe
   **XtreamTV-debug-apk** em *Artifacts*. Dentro do zip está o `app-debug.apk`.
4. Instale no aparelho. O APK antigo (`com.xtreamtv`) foi assinado com outra chave de debug:
   desinstale o app antigo antes, senão o Android recusa a atualização.

## Estrutura
- `app/src/main/java/com/xtreamtv/home/`: telas e lógica (HomeActivity, SourceActivity,
  EpisodesActivity, VodPlayerActivity, XtreamApi, M3uParser, ContentRepository).
- `app/src/main/res/`: layouts, drawables e cores do novo visual.
- `.github/workflows/build-apk.yml`: compilação do APK.

## Observações
- Este projeto foi escrito sem o código-fonte do app original e ainda não foi compilado.
  Se o primeiro build falhar, o log da execução em Actions mostra a linha do erro.
- Ao Vivo usa o mesmo player dos filmes. A troca de canais por lista lateral do app antigo não foi recriada.
- A lista (servidor, usuário, senha, link ou arquivo) fica salva no aparelho em `SourceStore`.
