# Xtream TV

Player de IPTV para Android TV e celular, com a nova interface (menu Ao Vivo, Filmes e Séries).
Aceita lista Xtream Codes, link M3U/M3U8 e arquivo M3U.

## Gerar o APK e atualizar pelo próprio app
1. Crie um repositório **público** no GitHub e envie todos os arquivos desta pasta, inclusive `.github`.
2. Em **Settings > Actions > General > Workflow permissions**, marque *Read and write permissions*.
3. A cada envio na branch `main` o workflow **Build APK** compila e publica uma **Release** com o `XtreamTV.apk`.
4. **Primeira instalação:** baixe o `XtreamTV.apk` da Release e instale. Como a chave de assinatura mudou
   (agora é fixa), desinstale o app antigo **só desta vez**.
5. **Daqui em diante:** o app avisa sozinho ao abrir quando há versão nova ("Atualizar" baixa e instala por cima,
   mantendo perfis e listas). Para procurar na hora, segure o OK no botão **+** da barra lateral.
   Na primeira atualização o Android pede para liberar "Instalar apps desconhecidos" para o Xtream TV.

A chave (`app/xtreamtv-release.jks`) está no repositório de propósito, para o build funcionar sem configuração.
Se o repositório for público, qualquer pessoa poderia assinar um APK com ela; para uso pessoal tudo bem.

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
