# Wave Cove para navegador e Windows

[![Wave Cove · Da conversa a dois à chamada em grupo. Clique para assistir ao vídeo.](https://jvickz.github.io/wave-cove/media/capa.png)](https://jvickz.github.io/wave-cove/media/wave-cove.mp4)

[**Conheça o Wave Cove**](https://jvickz.github.io/wave-cove/) · [Assistir à apresentação (1 min 06 s)](https://jvickz.github.io/wave-cove/media/wave-cove.mp4) · [Legendas em português](https://github.com/jvickz/wave-cove/blob/gh-pages/media/legendas.vtt) · [Baixar para Windows x64](https://github.com/jvickz/wave-cove/releases/latest/download/Wave-Cove-Windows-x64.zip)

Na **Sala da Cachoeira**, duas pessoas conversam por convite, sem criar conta. Mensagens, fotos e vídeos nessa sala têm criptografia de ponta a ponta. Com uma conta, você pode criar grupos, conversar por voz, compartilhar a tela e enviar fotos de visualização única no privado.

Abra o [Wave Cove Web](https://wavecove.onrender.com/) para entrar com a mesma conta, conversar nos canais e acessar mensagens privadas. O servidor entrega a página e a API na mesma origem. Para executar localmente e consultar a análise de arquitetura, privacidade e operação, veja o [guia do cliente web](docs/WEB-E-ANALISE.md).

Aplicativo JavaFX em português com grupos privados e canais em tempo real e conversas privadas com texto e imagens. As mensagens privadas ficam no servidor para que o destinatário possa lê-las depois de entrar.

A identidade visual do Wave Cove é pixel art. Nos canais, o veleiro navega sob a lua entre falésias e reflexos no mar. Nas privadas, a vista de dentro do bote acompanha uma caverna escura, com tochas e reflexos animados. Os títulos usam VT323 e as mensagens usam Segoe UI. O cadastro tem uma animação própria. Os fundos respeitam a preferência por movimento reduzido.

![Tela de entrada do Wave Cove](docs/previews/wavecove-login.png)

[Cadastro ao amanhecer](docs/previews/wavecove-registration.png) · [Conversa em um canal](docs/previews/wavecove-conversation.png) · [Conversa privada](docs/previews/wavecove-private.png)

## Abrir o aplicativo

Neste computador, clique duas vezes no atalho **Abrir Wave Cove** na pasta do projeto. Dentro da pasta **Wave Cove**, o arquivo **Abrir Wave Cove.cmd** inicia o aplicativo com o Java que o acompanha. Você pode mover a pasta inteira e abri-lo de lá. Os pacotes para compartilhar ficam em `dist/<data-hora>/`.

- `Wave Cove-1.17.9.msi` é o instalador opcional para Windows x64, gerado com a opção `-Installer`.
- [Baixar Wave Cove para Windows x64](https://github.com/jvickz/wave-cove/releases/latest/download/Wave-Cove-Windows-x64.zip). Extraia **toda** a pasta do ZIP e abra **Abrir Wave Cove.cmd**.

Java está incluído no pacote. O servidor roda separadamente. `localhost` funciona somente no mesmo computador.

## Conectar ao servidor publicado

O servidor desta instalação está em **https://wavecove.onrender.com**, no plano gratuito do workspace My Workspace.

1. Abra o Wave Cove e selecione **Criar conta**. Escolha um usuário de 3 a 24 caracteres (letras sem acento, números e sublinhado) e uma senha de 12 a 128 caracteres. Nas próximas vezes, escolha **Entrar**.
2. Cada conta começa no próprio espaço privado. Para conversar com outras pessoas, crie um grupo e adicione as contas pelo nome de usuário.
3. Os membros podem selecionar o grupo e conversar nos canais dele. O responsável pelo grupo pode criar canais para assuntos diferentes.

O acesso por conta está disponível desde a versão 1.7. Apelidos das versões anteriores eram temporários. A primeira pessoa a cadastrar um nome passa a usá-lo com a própria senha.

## Foto de perfil

Para escolher sua foto, clique em **Foto de perfil** abaixo do seu nome na lateral, abra um JPG ou PNG de até 8 MB e clique em **Salvar**. A foto fica na conta e aparece ao lado das suas mensagens nos canais e nos privados. Para voltar à inicial, use **Remover** e **Salvar**. [Ver o editor de foto](docs/previews/wavecove-profile.png)

## Sala da Cachoeira

Na tela de entrada, escolha **Sala anônima** para conversar sem criar conta. A sala aceita duas pessoas ao mesmo tempo, no navegador ou no Wave Cove para Windows. As duas precisam usar o mesmo servidor.

1. Escolha **Criar sala** e mantenha a sala aberta. No navegador, use **Copiar link** para convidar alguém pela web ou **Copiar código para o aplicativo** para enviar o código `WC1`. No Windows, **Copiar convite** fornece um código que também funciona no navegador.
2. Compartilhe o convite por um canal de confiança. Quem tiver o link ou o código pode ocupar a segunda vaga. Quem receber um link deve abri-lo e clicar em **Entrar na sala**. Quem receber um código deve escolher **Sala anônima → Entrar com convite**, colá-lo e confirmar.
3. Quando aparecer **2 de 2 na sala**, a conversa está pronta e as mensagens usam criptografia de ponta a ponta. **Encerrar sala**, fechar a janela da sala ou recarregar a página encerra a sessão. Ao sair normalmente, o cliente avisa a outra pessoa antes de fechar a conexão. Se a rede cair, o aviso pode demorar. Para conversar de novo, crie outro convite.
4. Com os dois clientes e o servidor atualizados, use o botão de anexo para enviar JPG ou PNG de até 5 MB e 8 megapixels, ou MP4 de até 15 MB. No navegador, reproduza o vídeo na sala. No Windows, salve o MP4 e abra-o no player.

O link carrega a chave no trecho após `#`. O navegador retira esse trecho da barra de endereço ao abrir o convite. A chave fica nos dispositivos participantes. O servidor recebe o identificador da sala e encaminha mensagens e anexos criptografados. O histórico fica em memória durante a sessão. O servidor e a hospedagem podem observar IPs e horários de conexão, e cada participante pode guardar uma cópia do que recebeu.

[Ver a sala](docs/previews/sala-da-cachoeira.png) · [Ver a conversa](docs/previews/conversa-na-cachoeira.png)

## Conversas privadas e entrega offline

1. As duas pessoas criam suas contas no mesmo servidor. Cada pessoa usa sua própria conta.
2. Seu nome de login também é o ID da conta, no formato `@usuario`. Na tela de conversa, abra **Adicionar amigo**, digite o ID da outra pessoa e clique em **Buscar**. Use **Adicionar** para salvar a conta em **Amigos**, ou **Conversar** para abrir o privado. No Windows, você também pode abrir o privado por **Membros do grupo**.
3. Escreva a mensagem e clique em **Enviar** ou pressione **Enter**. Use **Shift+Enter** para mudar de linha. Quando aparecer **✓ Salva**, a mensagem estará no histórico da outra conta, inclusive se a pessoa estiver desconectada. No próximo acesso, **Conversas privadas** mostra quantas conversas têm novidades.
4. Use **Anexar imagem** para enviar JPG ou PNG de até 5 MB e 8 megapixels. Se marcar **Visualização única**, apenas o destinatário pode abrir a imagem e o servidor remove os dados da imagem ao autorizar a primeira abertura. A foto fica guardada até lá, sem expiração automática. O destinatário pode cancelar antes de confirmar. Após a confirmação, uma falha de rede pode consumir a abertura sem exibir a imagem. A função não impede capturas de tela.
5. Abra a conversa para ler e responder. **Carregar anteriores** recupera as mensagens mais antigas. O histórico continua disponível ao fechar o aplicativo, trocar de computador ou reiniciar o servidor.

Desde a versão 1.17.6, o servidor envia o texto salvo pela conexão do destinatário. Com a conversa aberta e em dia, o texto aparece sem uma nova consulta ao histórico. Se faltar uma mensagem ou a conexão cair, o aplicativo sincroniza o histórico. As imagens continuam a ser obtidas separadamente, com autenticação. Atualize o aplicativo Windows ou recarregue o site para receber os textos dessa forma.

O recurso usa o banco de contas e requer o servidor 1.11 ou posterior. O servidor recebe o texto via HTTPS e só fornece o histórico às duas contas envolvidas. Quem envia precisa de conexão com o servidor. Fotos, vídeos e chamadas seguem disponíveis nos canais.

## Criar canais e testar uma conversa

Cada grupo começa com **#geral**, um canal de texto. Para criar outro, o dono abre **Configurações do canal → Criar canal** no Windows ou **Canais → Criar canal** no navegador e escolhe **Texto** ou **Voz**. O canal de voz é dedicado à chamada e ao compartilhamento de tela. Nas configurações, o dono pode alterar o nome e a imagem do grupo e renomear os canais.

Na lateral esquerda, passe o mouse sobre uma imagem para ver o nome do grupo ou selecione-a para abrir os canais. A lista **Membros do grupo** mostra cada conta com a foto ou inicial e indica quem está online no Wave Cove, inclusive em outro canal. Só os membros têm acesso a essa lista. Ao entrar na chamada, você vê os cartões das pessoas que estão nela. [Ver os controles no Windows](docs/previews/grupo-configuracoes-e-presenca.png)

![Painel da chamada com três pessoas, os grupos à esquerda e os membros à direita](docs/previews/web-chamada.png)

Para testar com duas contas, crie um grupo compartilhado, adicione a segunda conta e abra o mesmo canal nas duas sessões. O grupo, seus canais e a associação dos membros ficam no banco. O histórico de mensagens de canal e os rascunhos ficam na sessão.

Na chamada do canal, até seis membros podem participar por voz. Você já pode usar **Compartilhar tela** ao entrar sozinho. Escolha a fonte e confira a prévia. Quem entrar depois poderá ver a transmissão. Se os demais saírem, você continua compartilhando até parar ou sair da chamada. Trocar de canal ou perder a conexão encerra a participação. As mensagens diretas e a Sala da Cachoeira abrem dentro da própria janela.

Na versão 1.10, use **⋯ → Responder** para incluir uma citação. Cancelar a citação preserva o texto digitado. Para mencionar alguém, selecione a pessoa em **Membros do grupo** e clique em **Mencionar**. A mensagem aparece no canal para todos que estiverem nele.

Use **Buscar** ou **Ctrl+F** para localizar mensagens por trecho, autor ou nome de arquivo no histórico recebido daquele canal. **Anterior** e **Próxima** percorrem os resultados, e **Esc** fecha a busca.

Para apagar um texto, uma foto ou um vídeo que você enviou, abra **⋯ → Apagar mensagem…** e confirme em **Apagar**. O servidor verifica a autoria e remove o envio para quem usa a versão 1.8 no canal. A exclusão está disponível para os últimos 500 envios por canal. Quem já salvou um arquivo continua com sua cópia.

## Fotos e vídeos

Clique em **Anexar** no canal e selecione uma foto JPG ou PNG de até 5 MB (até 8 megapixels) ou um vídeo MP4 de até 15 MB. A outra pessoa pode usar **Ver foto**, **Salvar foto** ou **Baixar vídeo**. O vídeo abre no player do Windows depois de salvo.

Os arquivos ficam disponíveis para participantes autenticados no mesmo canal por até 30 minutos. Reiniciar o servidor apaga os arquivos. Salve no computador os anexos que quiser guardar.

## Chamadas privadas de voz

O Wave Cove permite selecionar alguém no mesmo canal e ligar. O app toca enquanto a chamada aguarda resposta e emite um som curto quando ela termina. O microfone abre após o aceite. Há controles de silenciar e encerrar, indicação de conexão e duração. Sair, trocar de canal ou perder a conexão encerra a chamada. Use fones e os dispositivos padrão de áudio do Windows.

O servidor deste projeto já está com TURN configurado. Em 17/11/2026, o diagnóstico nativo confirmou áudio sintético nos dois sentidos usando relay da Cloudflare. Falta a verificação humana com microfones e computadores em redes diferentes. Veja [ativação e diagnóstico](docs/VOICE-SETUP.md), [instruções de uso](docs/CHAMADAS-DE-VOZ.txt) e [evidências de validação](docs/VALIDACAO-1.4.md). Chamadas de até 55 minutos, uma por pessoa, sem gravação. Instale o Wave Cove nos dois computadores. Instalações próprias sem TURN configurado mantêm o texto funcionando e informam voz indisponível.

O WebRTC nativo é fornecido por [webrtc-java 1.0.1](https://github.com/devopvoid/webrtc-java). Os JARs distribuídos mantêm `META-INF/LICENSE`, `META-INF/NOTICE` e as licenças dos componentes nativos em `META-INF/licenses/`.

## Compartilhar tela

Quando alguém começa a assistir, o navegador pede atualizações mais frequentes durante três segundos para que até uma aba parada apareça logo. No Windows, se a primeira imagem demorar, o aplicativo pede um novo quadro ao transmissor. O navegador prioriza os detalhes do texto e pode reduzir o ritmo dos quadros se faltar banda. A fluidez ainda depende da conexão e do equipamento.

Em caso de falha temporária na chamada, o aplicativo e o navegador dão tempo para as rotas alternativas responderem. Se a conexão continuar indisponível, cada cliente pode iniciar até duas tentativas de reconexão sem pedir que você selecione a tela de novo.

Usem a versão 1.8 ou posterior nos dois computadores. Durante uma chamada conectada, escolha **Compartilhar tela**, selecione o monitor e confirme em **Compartilhar**. A outra pessoa pode abrir **Ver tela de…**, usar **Tamanho original** para ler texto pequeno ou pressionar **F11** para tela cheia.

Desde o Wave Cove 1.8.1 para Windows 11, quem compartilha pode marcar **Incluir áudio do computador** antes de confirmar. A opção transmite o som de outros aplicativos e exclui o áudio reproduzido pelo Wave Cove. A partir da versão 1.9, quem assiste escolhe **Ouvir áudio da tela** dentro da janela **Ver tela de…**. O botão começa desligado a cada abertura. Fechar a janela silencia o áudio da tela. **Silenciar** controla o microfone. **Parar compartilhamento** encerra a imagem e o som do computador e mantém a chamada.

A captura prioriza a legibilidade de texto e está configurada para até 3840 × 2160 a 30 quadros por segundo, com limite de envio de 24 Mb/s. A qualidade recebida depende da resolução do monitor, dos computadores e da conexão.

## Desenvolvimento no Windows

Requer acesso à internet no primeiro preparo. No PowerShell, na pasta do projeto:

```powershell
.\scripts\bootstrap.ps1
.\scripts\maven.ps1 -B -ntp test
.\scripts\maven.ps1 -B -ntp package
.\scripts\start-server.ps1
```

O script inicia um banco de contas local em `%LOCALAPPDATA%\Wavecove\server`. Para usar PostgreSQL, configure `DATABASE_URL` no ambiente do servidor. Em outro terminal, abra o cliente:

```powershell
$env:WAVECOVE_SERVER = "http://localhost:8080"
.\scripts\start-client.ps1
```

Cadastre uma conta diferente em cada janela para testar o servidor local. Para fechar o servidor iniciado no terminal, use Ctrl+C. Nenhum script muda a política de execução do Windows.

As ferramentas ficam no cache do usuário `%LOCALAPPDATA%\WaveCove\build-tools`, sem alteração global do PATH ou JAVA_HOME. O bootstrap verifica SHA-256 do JDK e SHA-512 do Maven. Dependências são resolvidas pelo Maven Central.

Para verificar a chamada coletiva, execute o teste abaixo após gerar os JARs. Ele usa Edge, Python com Playwright e um banco temporário. Microfones e monitores sintéticos permitem verificar o áudio e as telas em ambos os sentidos entre os navegadores e o Windows, inclusive quando alguém entra durante o compartilhamento.

```powershell
python scripts/test-group-voice.py --desktop-jar client/target/client-1.0.0.jar
```

## Gerar distribuição

```powershell
.\scripts\package-windows.ps1
# Com WiX 3 no PATH ou em %LOCALAPPDATA%\WaveCove\build-tools\wix:
.\scripts\package-windows.ps1 -Installer
```

O script executa os testes antes de empacotar. `-SkipTests` serve para empacotar novamente um código que já foi verificado. Cada execução gera uma pasta nova e `SHA256SUMS.txt`. Não há assinatura digital comercial.

## Publicar na internet com Render

Cada atualização de produção é integrada à `main` no GitHub. Publique esse mesmo commit no Render e confira o site após o deploy. Distribua o pacote do Windows e seu SHA-256 na release correspondente do GitHub.

O projeto inclui `Dockerfile` e `render.yaml`. O servidor escuta `0.0.0.0:$PORT`, oferece `/health` e atende WebSocket em `/chat`. Use **uma única instância**.

1. Crie um projeto PostgreSQL dedicado. No Supabase, reserve um schema privado chamado `wavecove` e um usuário de banco exclusivo para o servidor, com permissão de criar tabelas apenas nesse schema. O cadastro e a autenticação rodam no servidor Java.
2. No Supabase, abra **Connect → Session pooler**. Use o host e a porta exibidos e o usuário no formato `role.project-ref`. Configure a URI PostgreSQL com TLS em `DATABASE_URL` nas variáveis privadas do serviço Render. No projeto só devem entrar arquivos de código.
3. Publique a imagem a partir deste repositório. Confira `/health`, cadastre duas contas de teste e verifique a troca de mensagens via WSS. O servidor cria as tabelas de contas no primeiro início. O endereço do banco e sua senha ficam no Render.
4. Distribua o ZIP do cliente para quem for conversar. O Blueprint usa publicação manual. A atualização de um servidor antigo requer o banco configurado antes do deploy.

O plano gratuito do Render suspende o serviço após 15 minutos sem tráfego e a primeira conexão após inatividade pode levar aproximadamente um minuto. Há cotas compartilhadas de uso, incluindo horas, builds e tráfego. Consulte o painel antes de publicar; a configuração deste projeto não contrata um plano pago. [Limitações oficiais](https://render.com/docs/free).

Para outro provedor, execute a imagem Docker atrás de um proxy HTTPS que aceite upgrade WebSocket. O TLS termina no provedor; o cliente verifica certificados normalmente. O aplicativo recusa `ws://` fora de loopback.

## Funcionamento e limites

- Até 64 conexões simultâneas no servidor, incluindo conexões ainda não autenticadas.
- Usuários de 3 a 24 caracteres. Cada nome é único, independentemente de maiúsculas e minúsculas. Uma conexão de chat por conta.
- Mensagens de até 2000 caracteres Unicode; 5 mensagens por segundo por cliente.
- Quadros JSON de até 16 KiB, filas limitadas e autenticação em até 10 segundos.
- Heartbeat e reconexão com espera crescente de até 30 segundos.
- Mensagens pendentes expiram após 15 segundos sem confirmação. Não são reenviadas automaticamente.
- “Confirmada pelo servidor” não significa lida nem recebida por alguém que estava offline.
- Nos canais de grupo, o histórico fica na memória do cliente, até 500 itens por canal e 20 canais. Sair ou fechar limpa esse histórico.
- O banco guarda as contas, os verificadores de senha com sal individual, as mensagens privadas e a posição de leitura de cada participante. O histórico privado é consultado em páginas de 50 mensagens.

## Organização

| Caminho | Responsabilidade |
| --- | --- |
| `protocol` | Eventos JSON, validação e URLs seguras |
| `server` | Autenticação, canais, presença, filas e distribuição |
| `client` | Conexão assíncrona, reconexão e interface JavaFX |
| `scripts` | Ferramentas, execução e empacotamento Windows |
| `docs/VALIDACAO.md` | Evidências e limites da validação realizada |
| `docs/OCEAN-VALIDACAO.md` | Testes e conversa online da versão 1.3.0 |

JDK 21.0.13, JavaFX 21.0.13, Javalin 7.2.4, Jackson 2.23.0 e Maven 3.10.1. A imagem de build usa Maven 3.9.11 com JDK 21; o POM é compatível com ambos. O teste da interface roda somente no Windows; os demais testes também rodam no contêiner Linux.

## Diagnóstico

- **Reconectando:** confira URL, conexão e estado do serviço; aguarde a inicialização de uma instância gratuita.
- **Usuário ou senha incorretos:** confira o usuário, a senha e o endereço do servidor em que fez o cadastro.
- **Usuário já cadastrado:** use Entrar se a conta é sua, ou escolha outro usuário. Se já estiver conectado em outro computador, saia da sessão anterior.
- **Não abre ao copiar o EXE:** use o instalador ou mantenha as pastas `app` e `runtime` junto do EXE.
- **Entrega não confirmada:** a mensagem pode ter chegado; decida antes de reenviá-la manualmente.

Referências: [JavaFX](https://openjfx.io/), [WebSocket Java](https://docs.oracle.com/en/java/javase/21/docs/api/java.net.http/java/net/http/WebSocket.html), [Javalin](https://javalin.io/documentation), [jpackage](https://docs.oracle.com/en/java/javase/21/jpackage/packaging-overview.html), [Render WebSocket](https://render.com/docs/websocket).

Análise das melhorias e limites: [ANALISE-1.3.md](docs/ANALISE-1.3.md).
