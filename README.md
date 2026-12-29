# Branch Control

<img src="frontend/public/branch-control.svg" alt="Ícone do Branch Control" width="64" height="64"/>

Aplicação web para preparar, simular e aplicar commits entre branches Git, com usuários, ambientes, permissões e histórico em PostgreSQL. Código público: [brenno182021/branch-control](https://github.com/brenno182021/branch-control), licença [MIT](LICENSE).

A comparação remove commits já presentes ou com patch equivalente no destino, inclusive quando o cherry-pick já faz parte do histórico comum das duas branches. Consulte [como a comparação funciona](docs/commit-comparison.md).

Após aplicar parte da seleção, os commits restantes continuam na tela. Uma aplicação bem-sucedida oferece a opção de enviar a branch ao remoto, com confirmação explícita. Consulte [aplicação e push](docs/commit-comparison.md#aplicação-parcial-e-push).

Na aba Relatórios, exporte PDFs com os nomes e hashes dos commits realmente aplicados, usando os filtros atuais ou uma execução específica. Consulte [os relatórios em PDF e suas permissões](docs/reports.md).

## Requisitos do servidor

Git, Java 17 ou superior, Maven 3.6 ou superior, Node.js 18 ou superior compatível com esbuild e PostgreSQL instalado no servidor ou executado via Docker. PostgreSQL 18 é a versão validada.

Os comandos Git utilizam os clones e as credenciais do servidor. Os computadores da rede acessam apenas a interface web.

## Instalação com PostgreSQL instalado

Instale e inicie o serviço PostgreSQL normalmente. O banco da aplicação ficará na mesma instância e no diretório de dados dos demais bancos.

No terminal CMD do Windows:

```bat
git clone https://github.com/brenno182021/branch-control.git
cd branch-control
set "PG_BIN=C:\Program Files\PostgreSQL\18\bin"
set "PGHOST=127.0.0.1"
set "PGPORT=5432"
preparar-banco.bat
```

Ajuste o caminho e a porta para sua instalação. O preparador solicita a senha administrativa, cria o usuário limitado e o banco, e executa `database/schema.sql` como o usuário da aplicação. A senha desse usuário é solicitada também para criar as tabelas. Não há senha padrão.

O SQL é destinado à **primeira instalação em um banco vazio**. Ele não apaga nem atualiza tabelas existentes. O aplicativo não cria clusters PostgreSQL, não executa migrações e não modifica automaticamente a estrutura do banco.

No Linux, use `./preparar-banco.sh` com as mesmas variáveis e requisitos.

## Configurar application.properties

O preparador copia o exemplo para `config/application.properties`. Edite esse arquivo com as propriedades padrão do Spring Boot:

```properties
spring.datasource.url=jdbc:postgresql://127.0.0.1:5432/branch_control
spring.datasource.username=branch_control
spring.datasource.password=SUA_SENHA
```

Use a porta da instância PostgreSQL e a senha definida na preparação. O ADM pode cadastrar repositórios em qualquer pasta acessível no servidor, inclusive em outros discos. Informe o caminho completo na tela Ambientes, por exemplo `C:/projetos/gpi` ou `D:/repositorios/sistema`. Não é necessário mover ou copiar o clone para dentro do Branch Control. Use barras `/` em caminhos Windows.

A aplicação não cria uma pasta para armazenar clones nem sugere diretórios. O caminho é informado diretamente pelo ADM. A conta que executa a aplicação precisa ter acesso ao clone cadastrado.

Mesmo que a interface seja acessada por outro computador da rede, os caminhos e os comandos Git sempre pertencem ao servidor onde o Branch Control está executando. O sistema não usa arquivos ou pastas do computador do navegador.

O Spring Boot carrega `config/application.properties` automaticamente ao iniciar na raiz do projeto. Também é possível ajustar `backend/src/main/resources/application.properties` antes de compilar. O arquivo externo evita recompilar para trocar a conexão e fica fora do Git. As variáveis padrão `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` e `SPRING_DATASOURCE_PASSWORD` podem substituir esses valores.

## PostgreSQL via Docker

Como alternativa ao serviço instalado, copie `.env.example` para `.env` e informe senhas próprias para `PG_ADMIN_PASSWORD` e `DB_PASSWORD`. Confira `DB_NAME`, `DB_USER` e `DB_PORT`.

```bat
docker compose up -d postgres
```

Em volume vazio, o container cria o usuário, o banco e as tabelas usando o mesmo `database/schema.sql`. Não execute o preparador novamente nesse banco. Os dados ficam em volume nomeado do Docker.

Copie `config/application.properties.example` para `config/application.properties` e configure a conexão com a porta publicada e as credenciais da aplicação. `.env` configura apenas o Compose; o Spring Boot utiliza `application.properties`. Alterar `.env` não altera senhas de um volume existente.

## Compilar e iniciar

No Windows:

```bat
compilar.bat
iniciar.bat
```

No Linux:

```bash
./compilar.sh
./iniciar.sh
```

A execução usa diretamente o banco configurado, sem perfil de teste. As tabelas precisam estar criadas antes de iniciar. Alterações futuras de estrutura são responsabilidade do programador e devem ser aplicadas manualmente no banco, com backup.

Os scripts de inicialização verificam se o JAR está ausente ou se os fontes foram alterados após a compilação. Nesse caso, recompilam antes de iniciar, incluindo a interface. Após atualizar uma versão que já estava aberta, encerre o processo anterior, execute `iniciar.bat` (Windows) ou `./iniciar.sh` (Linux) e atualize a página com Ctrl+F5.

Abra [http://127.0.0.1:8087](http://127.0.0.1:8087) no próprio servidor e cadastre o primeiro administrador global. Não há conta inicial predefinida. Depois cadastre usuários e ambientes conforme [as permissões](docs/environments.md).

Pessoas sem conta podem usar **Solicitar acesso** na tela de login. O ADM e os membros de ambientes com **Aprovar novos usuários** recebem as pendências e escolhem o ambiente inicial ao aprovar. A pessoa só consegue entrar depois da aprovação. Veja [solicitações de acesso](docs/access-requests.md).

## Assistente com IA local: instalação completa no Windows

O chat **Assistente local**, na tela Operações, ajuda a entender comparação, simulação, permissões e execuções. O backend consulta o Ollama no mesmo servidor e fornece o contexto autorizado da prévia ou execução. O assistente orienta; a aplicação e o push continuam nos controles existentes. Não é necessário instalar Ollama nos computadores que acessam pela rede.

O recurso vem desabilitado. Sua ativação não exige alterações no banco. A conversa fica na memória da interface, não é salva como histórico permanente e recomeça ao mudar de ambiente, prévia ou execução. O contexto enviado inclui estados, branches autorizadas e hashes; arquivos do repositório, configurações, assuntos de commits e saídas brutas do Git não são enviados automaticamente.

### 1. Preparar a máquina e instalar o Ollama

Faça estes passos **no servidor do Branch Control**, usando a conta Windows que executará o Ollama. O exemplo de implantação é Windows com 16 GB de RAM e NVIDIA RTX 3060. Atualize o driver NVIDIA e confira os [requisitos atuais do Ollama para Windows](https://docs.ollama.com/windows). Reserve espaço para o programa e para os modelos.

Baixe o instalador em [ollama.com/download/windows](https://ollama.com/download/windows), execute `OllamaSetup.exe` e conclua a instalação. Abra um **novo CMD** e confira:

```bat
ollama --version
where ollama
```

Se o comando não for encontrado, feche o terminal, abra outro e confira a instalação. O caminho retornado por `where ollama` será usado também na inicialização automática.

### 2. Definir execução somente local

No CMD da mesma conta, execute:

```bat
setx OLLAMA_NO_CLOUD "1"
setx OLLAMA_HOST "127.0.0.1:11434"
```

Feche o Ollama pelo ícone na área de notificação e abra-o novamente pelo menu Iniciar. Abra outro CMD: `setx` vale para processos iniciados depois da alteração. A opção `OLLAMA_NO_CLOUD` desabilita os recursos de nuvem, conforme a [documentação oficial](https://docs.ollama.com/faq#how-do-i-disable-ollamas-cloud-features).

Teste o serviço no próprio servidor:

```bat
curl.exe http://127.0.0.1:11434/api/tags
```

Uma resposta JSON, mesmo com a lista de modelos vazia, confirma que o serviço respondeu. Se não responder, abra o Ollama pelo menu Iniciar. Para executá-lo manualmente em um terminal, use `ollama serve` e mantenha esse terminal aberto; escolha uma única forma de execução para evitar disputa pela porta.

### 3. Baixar e testar o modelo

O exemplo usa [qwen3:4b](https://ollama.com/library/qwen3:4b), um modelo inicial de aproximadamente 2,5 GB. O uso efetivo de RAM/VRAM e o tempo de resposta dependem da máquina e do contexto. No CMD:

```bat
ollama pull qwen3:4b
ollama list
ollama run qwen3:4b "Responda em português: como revisar uma seleção de commits?"
ollama ps
```

O download exige acesso à Internet durante a preparação. Depois dele, a inferência usa o modelo local. `ollama ps` mostra o modelo carregado e a coluna `PROCESSOR`: GPU, CPU ou uso misto. Se não estiver usando a GPU, confira o driver e os [requisitos de aceleração](https://docs.ollama.com/gpu). Consulte a [FAQ do Ollama](https://docs.ollama.com/faq#how-can-i-tell-if-my-model-was-loaded-onto-the-gpu) para interpretar a saída.

### 4. Configurar o Branch Control

Na pasta do aplicativo, edite **`config/application.properties`** e acrescente estas propriedades, mantendo sua conexão PostgreSQL:

```properties
branch-control.assistant.enabled=true
branch-control.assistant.base-url=http://127.0.0.1:11434
branch-control.assistant.model=qwen3:4b
branch-control.assistant.timeout-seconds=120
```

O nome do modelo precisa coincidir com `ollama list`. O prazo de resposta aceita de 5 a 300 segundos. A URL precisa apontar para HTTP em loopback com porta explícita; o backend não aceita um serviço remoto nem modelos com indicação de nuvem. Não use o IP do computador que abriu o navegador. A porta 11434 atende somente o backend no servidor; os usuários continuam acessando a porta 8087 do Branch Control.

Pare o processo antigo do **Branch Control**. Para atualizar uma instalação existente, execute na pasta do projeto:

```bat
git pull --ff-only
compilar.bat
iniciar.bat
```

Se o projeto já estiver atualizado e compilado, basta reiniciar com `iniciar.bat`. Alterar somente `application.properties` não exige recompilar.

### 5. Testar o chat na aplicação

Entre na aplicação, abra **Operações**, selecione um ambiente autorizado e clique em **Assistente local**. Faça uma pergunta, por exemplo “Explique o resultado desta execução”. A indicação de configuração habilitada não é um teste de conexão: a disponibilidade do modelo é confirmada ao enviar a pergunta.

Para um conflito de simulação, a orientação deve explicar que a cópia temporária foi descartada e indicar revisão da seleção/dependências e nova simulação. Para um conflito de aplicação real, a orientação deve indicar resolução no clone do servidor. O chat não concede permissões nem substitui uma simulação bem-sucedida exigida para aplicar.

### 6. Manter o Ollama ativo após reiniciar o servidor

Abrir o Ollama manualmente é suficiente para testar. Para implantação que precisa funcionar sem uma pessoa conectada ao Windows, configure uma execução automática de `ollama serve`. Uma opção sem instalar outro gerenciador é o **Agendador de Tarefas do Windows**:

1. Abra o Agendador e escolha **Criar Tarefa**. Nomeie como `BranchControl-Ollama`.
2. Na aba **Geral**, escolha a mesma conta usada para instalar o Ollama e baixar o modelo. Marque **Executar independentemente de o usuário estar conectado ou não** e informe as credenciais pelo próprio Windows quando solicitado.
3. Em **Disparadores**, crie **Ao iniciar o sistema**. Pode usar um atraso curto para os serviços do Windows iniciarem.
4. Em **Ações**, escolha **Iniciar um programa**. Informe o caminho completo do `ollama.exe` encontrado em `where ollama`; em argumentos, informe apenas `serve`.
5. Em **Configurações**, desabilite o limite que interrompe a tarefa após determinado tempo; configure reinício em caso de falha e escolha **Não iniciar uma nova instância** quando a tarefa já estiver em execução.
6. Feche o Ollama da área de notificação e desabilite sua inicialização por login em **Aplicativos de Inicialização** do Windows para não iniciar dois servidores na mesma porta.
7. Execute a tarefa manualmente e repita `curl.exe http://127.0.0.1:11434/api/tags`. Faça uma pergunta pelo Branch Control e confira `ollama ps` na mesma conta.
8. Reinicie o servidor e valide novamente o serviço, o modelo e o chat. O Branch Control e o PostgreSQL também precisam ter sua própria inicialização configurada.

A conta escolhida precisa ter acesso ao modelo baixado. Se mudar de conta, prepare o modelo e as variáveis de ambiente nessa conta também. A aplicação não instala nem cria automaticamente essa tarefa. Como alternativa, a infraestrutura pode usar o pacote CLI e um gerenciador de serviços, seguindo o [guia oficial para Windows](https://docs.ollama.com/windows#standalone-cli). Para outros sistemas, consulte a [instalação oficial do Ollama](https://docs.ollama.com/).

### Diagnóstico rápido

| Situação | O que conferir no servidor |
| --- | --- |
| Assistente desativado | `branch-control.assistant.enabled=true` no arquivo externo e reinício do Branch Control |
| Configuração inválida | URL HTTP de loopback com porta, modelo local e prazo entre 5 e 300 segundos |
| Serviço indisponível | Ollama em execução e resposta de `curl.exe http://127.0.0.1:11434/api/tags` |
| Modelo não encontrado | Nome exato em `ollama list`; execute `ollama pull qwen3:4b` na conta correta |
| Resposta demora demais | Primeira carga do modelo, `ollama ps`, driver, memória disponível e prazo configurado |
| Assistente ocupado | Há uma pergunta em processamento; aguarde e envie novamente |
| Contexto sem permissão ou prévia expirada | Selecione um ambiente permitido e atualize a prévia; o chat revalida os acessos |
| Funciona conectado, mas não após reiniciar | Conta, disparador e ação da tarefa; acesso aos modelos e variáveis da conta |

## Aplicar commits e resolver conflitos

A listagem compara patches e também verifica os hashes resultantes das aplicações registradas no histórico já existente. Um commit resolvido com conflitos deixa de aparecer quando o Git confirma que o novo hash pertence ao histórico do destino selecionado. Se o destino for outro, sofrer reset ou não contiver o hash resultante, o commit continua pendente. A verificação não cria Git notes, novas refs nem armazenamento adicional. Rótulos de progresso pertencem somente à prévia que originou a execução.

A comparação também utiliza a equivalência nativa do Git para reconhecer commits vazios equivalentes, alinhando a listagem com os estados **Já presente** e **Já aplicado (equivalente)** da execução. Resoluções sem alterações são reconhecidas pelo hash do commit sem alterações registrado no destino. Registros antigos desses estados são revalidados contra o destino atual, em vez de ocultados apenas pelo rótulo.

O botão **Aplicar commits** executa os commits selecionados individualmente, na ordem da prévia. Se houver conflito, a execução pausa no commit atual e apresenta os arquivos para resolução com Left/Right. Ao salvar o último arquivo, o cherry-pick continua e os próximos commits são processados. O resultado mantém cada commit separado.

Na interface, **Left (esquerda) recebe o conteúdo da origem no destino** e **Right (direita) mantém o conteúdo do destino**. Os painéis, as prévias e os botões de trecho, arquivo, commit e sequência seguem essa correspondência, indicada junto às ações. A escolha afeta apenas os trechos em conflito.

A tela identifica o hash e a posição do commit em resolução. Quando outro commit apresentar conflito, o resolvedor carrega os arquivos e as escolhas desse novo commit. **Cancelar e desfazer toda a execução** aborta o cherry-pick atual e desfaz todos os commits aplicados nessa execução, restaurando a branch ao HEAD inicial. Commits que já existiam antes da execução são preservados. A execução fica interrompida, sem commits aplicados e sem opção de push. O cancelamento é recusado se a branch ou o HEAD tiver sido alterado fora da execução.

As ações **Aceitar todos Left na sequência** e **Aceitar todos Right na sequência** permitem confirmar uma única escolha para os conflitos atuais e dos próximos commits selecionados. O servidor preserva as partes sem conflito nos arquivos de texto, inclusive em arquivos criados nas duas branches, e continua os cherry-picks individualmente. Em arquivos binários, exclusões e renomeações, utiliza a versão completa do lado escolhido ou confirma a exclusão quando o arquivo não existe nesse lado. Links simbólicos, submódulos e falhas do Git interrompem a automação, com identificação do arquivo e do motivo no log. Após reiniciar o aplicativo, a escolha deve ser confirmada novamente.

Execuções antigas com falha na preparação conjunta podem ser retomadas pelo botão **Recuperar seleção e aplicar individualmente**. A seleção é recuperada da execução, validada contra o estado do repositório e confirmada antes da aplicação. Usuários comuns devem simular a seleção recuperada antes de aplicar.

## Abrir a IDE para resolver conflitos no servidor Windows

Durante um **conflito de aplicação real**, a tela pode mostrar a seleção **IDE no servidor** e o botão **Abrir na IDE**, com IntelliJ IDEA, Eclipse e/ou VS Code. A opção aparece para o responsável pela execução com permissão **Aplicar**, ou para o ADM, conforme as IDEs configuradas e o estado atual do repositório. O botão não aparece em simulações: a cópia temporária já foi descartada.

### Configurar as IDEs

1. Instale as IDEs desejadas no servidor e localize os executáveis. Não é necessário instalar as três.
2. Edite `config/application.properties`, mantendo a conexão PostgreSQL. Habilite o recurso e preencha apenas os caminhos existentes na sua instalação. Use `/` nos caminhos, sem aspas:

```properties
branch-control.ide.enabled=true
branch-control.ide.intellij-path=C:/Program Files/JetBrains/IntelliJ IDEA/bin/idea64.exe
branch-control.ide.vscode-path=C:/Program Files/Microsoft VS Code/Code.exe
branch-control.ide.eclipse-path=C:/eclipse/eclipse.exe
branch-control.ide.eclipse-workspace=
```

Os caminhos acima são exemplos: a pasta do IntelliJ costuma incluir a versão, e o VS Code também pode estar instalado na pasta do usuário. Caminhos vazios ou inválidos não são oferecidos. São aceitos executáveis nativos `idea64.exe`/`idea.exe`, `Code.exe` e `eclipse.exe`; comandos `.bat`, `.cmd` e argumentos adicionais não são aceitos.

3. Para o Eclipse, você pode informar em `branch-control.ide.eclipse-workspace` o caminho de um **workspace existente**, por exemplo `D:/desenvolvimento/eclipse`. O Branch Control não cria workspace e não exige colocar repositórios dentro da pasta do aplicativo. Se deixar vazio, o Eclipse usa sua escolha/padrão habitual. Quando necessário, importe os projetos existentes apontando para a pasta real do clone, sem copiá-los para outro local.
4. Reinicie o Branch Control com `iniciar.bat` na sessão de área de trabalho da conta que utilizará a IDE. Alterar essas propriedades não exige recompilar. Em um serviço Windows ou tarefa executada sem sessão interativa, a IDE não pode ser exibida e o recurso fica indisponível. Para usar o botão numa sessão RDP, execute o Branch Control nessa própria sessão; ele abre a IDE na sessão em que o processo Java está rodando.

### Usar durante um conflito

No **próprio servidor**, abra diretamente [http://127.0.0.1:8087](http://127.0.0.1:8087) ou `http://localhost:8087`, entre com sua conta e selecione a execução em conflito. Escolha a IDE e clique em **Abrir na IDE**. IntelliJ e VS Code recebem a pasta do repositório; o Eclipse recebe um arquivo em conflito e, se configurado, seu workspace existente. O seletor só oferece IDEs válidas para a configuração atual. Se nenhum arquivo em conflito existir fisicamente, como em certos conflitos de exclusão, o Eclipse não é oferecido; IntelliJ e VS Code ainda podem abrir a pasta.

O acesso de outros computadores pelo IP/nome do servidor **não mostra essa opção**. O mesmo vale ao usar a URL da rede no próprio servidor: use a URL local acima. As rotas de abertura também exigem conexão direta de loopback, sem cabeçalhos de proxy (`Forwarded` ou `X-Forwarded-*`). Não encaminhe essas rotas por proxy ou túnel local para permitir abertura a usuários remotos.

A confirmação indica que a solicitação de abertura foi enviada; confira a janela na área de trabalho do servidor. Corrija os arquivos, marque-os como resolvidos e continue no terminal dessa mesma pasta:

```bat
git status
git add caminho/do/arquivo
git cherry-pick --continue
```

Depois gere uma nova prévia e siga a simulação exigida para sua conta. Abrir a IDE não resolve, continua, cancela ou envia commits automaticamente. A abertura fica registrada no log da execução. Se o conflito já tiver sido resolvido/cancelado, a branch ou o HEAD tiver mudado ou o acesso tiver sido revogado, a aplicação recusa a abertura e orienta a conferir o estado atual.

Referências das IDEs: [IntelliJ pela linha de comando](https://www.jetbrains.com/help/idea/working-with-the-ide-features-from-command-line.html), [VS Code pela linha de comando](https://code.visualstudio.com/docs/configure/command-line) e [opções de execução do Eclipse](https://help.eclipse.org/latest/topic/org.eclipse.platform.doc.isv/reference/misc/runtime-options.html).

## Acesso pela rede

A porta padrão é 8087. Os navegadores da rede devem acessar `http://IP_DO_SERVIDOR:8087`. Configure o firewall e HTTPS conforme sua rede. O filtro da aplicação aceita endereços locais/privados; não exponha o servidor diretamente à Internet.

Para HTTPS, configure as propriedades normais do Spring Boot: `server.ssl.enabled`, `server.ssl.key-store`, `server.ssl.key-store-password`, `server.ssl.key-store-type` e `server.servlet.session.cookie.secure=true`. Use certificado confiável nos clientes.

A aplicação permite uma instância por banco/schema, protegida por lease PostgreSQL.

## Dados e manutenção

Toda persistência é relacional. Senhas de usuários são protegidas com hash bcrypt. Logs também têm espelho textual em `data/logs`; a pasta não contém uma instância PostgreSQL. Consulte [estrutura e backup](docs/database.md).

Não publique `config/application.properties`, `.env`, dumps, chaves, logs sensíveis ou clones de trabalho.
