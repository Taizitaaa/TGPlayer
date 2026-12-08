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

### Assinatura (keystore fora do repositório)
A keystore **não** fica no repositório. O workflow a restaura dos *secrets* do GitHub
(**Settings > Secrets and variables > Actions**):

| Secret | Valor |
|---|---|
| `KEYSTORE_BASE64` | `base64 -w0 xtreamtv-release.jks` (macOS: `base64 -i xtreamtv-release.jks`) |
| `KEYSTORE_PASSWORD` | senha da keystore |
| `KEY_ALIAS` | alias da chave (`xtreamtv`) |
| `KEY_PASSWORD` | senha da chave |

Sem esses secrets o release sai sem assinatura. Para testar localmente use `assembleDebug`.
Guarde o `.jks` e as senhas fora do repositório. Se mudar a chave, é preciso desinstalar e reinstalar o app uma vez.

## Estrutura
- `app/src/main/java/com/xtreamtv/home/`: telas e lógica (HomeActivity, SourceActivity,
  EpisodesActivity, VodPlayerActivity, XtreamApi, M3uParser, ContentRepository).
- `app/src/main/res/`: layouts, drawables e cores do novo visual.
- `.github/workflows/build-apk.yml`: compilação do APK.

## Observações
- Este projeto foi escrito sem o código-fonte do app original e ainda não foi compilado.
  Se o primeiro build falhar, o log da execução em Actions mostra a linha do erro.
- **Players ao vivo:** ExoPlayer abre rápido (buffer inicial pequeno); se um canal falhar, o app tenta o **mpv** sozinho e, se o mpv resolver, memoriza o canal. Segure o OK em um canal da lista para escolher o player só dele (Automático, ExoPlayer ou mpv). O mpv exige Android 8+.
- **Decodificação em degraus:** o mpv começa pelo decodificador de hardware (`hwdec=mediacodec`, quase sem CPU), desce para `mediacodec-copy` se o primeiro não entregar quadros e só então usa software (com ajustes de baixo custo). O degrau que funcionou fica memorizado por canal; a tela do canal mostra qual está em uso ("hardware", "hardware (cópia)" ou "software"). Sem mpv (e em filmes e séries), o ExoPlayer tenta hardware com troca de decodificador e, por último, recria o player uma vez com decodificador de software, na mesma posição.
- Ao Vivo (aba Canais) fica na própria página principal: lista de canais à esquerda, vídeo, canal atual e programação à direita (`LivePanel`). OK no canal que está tocando abre em tela cheia.
- A lista (servidor, usuário, senha, link ou arquivo) fica salva no aparelho em `SourceStore`.
- A lista é opcional: o app abre sem ela e mostra "Adicionar lista"; também dá para adicionar depois pelo botão **+** da barra lateral.
