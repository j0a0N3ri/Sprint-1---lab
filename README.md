# ICEIBank — Sprint 4

Banco simplificado dividido em tres agencias independentes. As contas sao particionadas entre
as agencias, as rotas bancarias sao protegidas por JWT e as transferencias usam 2PC por HTTP.
A lider eleita pelo Bully coordena a decisao; o RabbitMQ continua disponivel para o codigo legado do Sprint 2.
Cada evento recebe um relogio vetorial, que permite distinguir causalidade de concorrencia.

Projeto individual da disciplina de Laboratorio de Desenvolvimento de Aplicacoes Moveis e
Distribuidas. A Parte A do Sprint 4 acrescenta persistência, containers e proteção das rotas internas. As Partes B e C implementam participante e coordenadora do 2PC. O endpoint público de transferência encaminha o pedido à líder e aguarda a decisão durável.

## Requisitos

- JDK 21
- Maven 3.9+
- RabbitMQ local ou uma instancia CloudAMQP
- Navegador para o frontend

## Configuracao

A URL do RabbitMQ nao deve ser gravada no repositorio. Defina-a nos tres terminais:

```powershell
$env:RABBITMQ_URL="amqps://usuario:senha@host.cloudamqp.com/vhost"
```

Para RabbitMQ local, o valor padrao ja e `amqp://guest:guest@localhost:5672`.

## Como executar

```powershell
cd agencia
./mvnw clean package

# abra um terminal para cada processo
$env:AGENCIA_ID="0"; java -jar target/agencia-0.0.1-SNAPSHOT.jar
$env:AGENCIA_ID="1"; java -jar target/agencia-0.0.1-SNAPSHOT.jar
$env:AGENCIA_ID="2"; java -jar target/agencia-0.0.1-SNAPSHOT.jar
```

As agencias usam as portas 4000, 4001 e 4002. O frontend e HTML/CSS/JavaScript puro e nao
precisa de build.

Usuarios de demonstracao: `ana`, `bruno`, `carla` e `davi`. A senha e `senha123`.

## Particionamento

A agencia responsavel por uma conta e `id_conta % 3`.

| Agencia | Porta | Contas |
|---|---:|---|
| 0 | 4000 | 0, 3, 6, 9... |
| 1 | 4001 | 1, 4, 7, 10... |
| 2 | 4002 | 2, 5, 8, 11... |

## Mensageria — fluxo legado do Sprint 2

- Exchange principal: `iceibank.eventos`, tipo `topic` e duravel.
- Fila principal: `fila-agencia-<id>`, uma por agencia.
- Routing key: `agencia.<id>.creditar`.
- Mensagens publicadas como persistentes.
- Exchange de falhas: `iceibank.eventos.dlx`.
- Fila de falhas: `fila-agencia-<id>.nao-processadas`.

No Sprint 2, a transferencia remota debitava a origem e publicava um `EventoCredito`.
Esse fluxo foi substituído pelo 2PC na Parte C; novas transferências não publicam esse crédito. A
resposta `PUBLICADA` confirma que a publicacao foi aceita; o credito acontece depois, no
consumidor da agencia de destino.

Se a agência estiver desligada, a mensagem fica na fila. Se a conta de destino não existir,
o consumidor registra `CREDITO_REMOTO_FALHOU` e envia a mensagem para a fila de não processadas.
Essa dead-letter queue é a funcionalidade adicional da Sprint 2. Desde a Parte A do Sprint 4,
as contas sobrevivem ao reinício quando o diretório de dados é preservado.

## Relogio vetorial

Cada agencia guarda um vetor com tres posicoes. Eventos locais e envios incrementam a posicao da
propria agencia. Ao receber uma mensagem, a agencia calcula o maior valor de cada posicao e
depois incrementa sua posicao.

Os logs ficam em `agencia/data/eventos-agencia-<id>.jsonl`. Para exibir a linha do tempo e os
pares comprovadamente concorrentes:

```powershell
cd agencia
./mvnw -q exec:java
```

Logs antigos da Sprint 1 usam `timestampLamport` e sao ignorados pela analise vetorial.

## API

As rotas bancárias exigem `Authorization: Bearer <token>`. Login, `GET /saude` e
`GET /bully/lider` são públicos. As chamadas POST do Bully e todas as rotas `/2pc/**`
exigem o cabeçalho `x-token-interno`. Esse token não libera acesso às contas.

| Metodo | Rota | Funcao |
|---|---|---|
| POST | `/auth/login` | autenticar usuario |
| GET | `/contas` | listar contas do usuario nesta agencia |
| POST | `/contas` | criar conta nesta particao |
| GET | `/contas/{id}` | consultar conta |
| POST | `/contas/{id}/depositar` | depositar |
| POST | `/contas/{id}/sacar` | sacar |
| POST | `/transferencias` | transferir pelo 2PC coordenado pela líder |
| GET | `/limites` | consultar limites por operacao |

A antiga rota REST `creditar-remoto` foi removida. Creditos entre agencias entram somente pelo
consumidor RabbitMQ.

## Testes

```powershell
cd agencia
./mvnw test
```

A suite cobre JWT, limites, relogio vetorial, comparacao causal, persistencia do log e o fluxo de
publicacao/consumo de creditos.

## Estrutura principal

```text
iceibank/
├── agencia/
│   └── src/main/java/br/edu/iceibank/agencia/
│       ├── config/      configuracao da agencia, seguranca e topologia RabbitMQ
│       ├── controller/  entrada HTTP
│       ├── model/       Conta
│       ├── security/    JWT e autorizacao
│       ├── service/     banco, transferencias, mensageria, consumidor e relogio vetorial
│       └── tools/       linha do tempo causal
├── frontend/            HTML, CSS e JavaScript puro
├── app_mobile/          cliente Flutter para Android e web
├── evidencias/
│   ├── sprint1/
│   ├── sprint2/
│   └── sprint3/
└── RESPOSTAS.md
```

## Limitacao conhecida

As transferências usam uma decisão durável de COMMIT ou ABORT. Durante uma falha, o 2PC
pode manter reservas bloqueadas ou uma decisão ainda não aplicada em todas as agências.
O protocolo recupera e reentrega a decisão; não promete que consultas separadas aos saldos
observem a aplicação simultaneamente. O relógio vetorial e os identificadores de sincronização
offline continuam em memória, conforme a limitação já documentada.

## Sprint 3 — eleição, Flutter e sincronização

As agências elegem a de maior ID entre as que respondem. A líder aparece em `GET /bully/lider`.
Agências trocam `POST /bully/eleicao` e `POST /bully/coordenador`. O heartbeat faz nova
eleição se a líder deixar de responder. Na Sprint 3 a liderança era informativa;
na Parte C da Sprint 4, a líder também coordena as transferências.

Com as três agências em execução, em outro terminal PowerShell:

```powershell
Get-Date
4000..4002 | ForEach-Object { Invoke-RestMethod "http://localhost:$_/bully/lider" }
node agencia/historico-lideranca.js
```

A consulta deve convergir para a agência 2. Feche o processo da agência 2, espere a detecção
e consulte as portas 4000 e 4001 para observar a eleição da agência 1. Execute o histórico
depois da queda para ver os eventos combinados. Use Node.js para o script.

### App Flutter

Com o Flutter/Dart, JDK e Android SDK configurados, inicie o emulador Android e execute:

```powershell
cd app_mobile
flutter pub get
flutter run
```

O emulador Android padrão usa `10.0.2.2` para acessar as agências no computador. Para um
celular físico na mesma rede, passe `--dart-define=BANK_HOST=IP_DO_COMPUTADOR`. Se o
`OFFSET` pessoal mudar a porta inicial, passe também `--dart-define=BANK_PORT=PORTA_BASE`.
Para abrir a versão web local, use `flutter run -d chrome`. O lockfile atual usa Dart 3.13.

Entre como `ana` com a senha de demonstração citada acima. Se a lista estiver vazia,
use **Criar conta**. Por exemplo, as contas 0 e 3 ficam na agência 0 e a conta 1 fica na
agência 1. Faça um depósito antes de testar a transferência. Para transferência entre
agências, mantenha as agências ativas. O novo fluxo usa 2PC por HTTP. O painel mostra a
líder e o alcance das três agências automaticamente.

### Sincronização offline

`GET /contas/{id}` inclui `vetorAtual`. Depósitos e saques são enviados a
`POST /contas/{id}/sincronizar` com `tipo`, `valor`, `vetorConhecido` e
`operacaoId`. O servidor aceita vetores iguais e devolve 409 com `contaAtual` se
houver diferença. O app guarda a operação antes do envio e tenta esvaziar a fila
automaticamente. Uma resposta perdida pode ser repetida com o mesmo ID sem duplicar o
lançamento durante a vida do processo da agência.

Para demonstrar, consulte o saldo com conexão, desligue a rede do dispositivo e faça
um depósito. O saldo provisório e a pendência devem aparecer. Reative a rede e
aguarde a sincronização. Para reproduzir um conflito, faça outro depósito offline,
altere o saldo pelo frontend web e reconecte o app. A tela mostra o saldo confirmado
e permite descartar a fila bloqueada. O cache e a fila sobrevivem ao fechamento do
app. Uma sessão válida precisa ser iniciada online.

Os detalhes de validação e os cenários de captura estão em [evidencias/sprint3/README.md](evidencias/sprint3/README.md).


## Sprint 4 — Consulta de saúde

A rota pública `GET /saude` verifica se a API da agência está respondendo:

```bash
curl http://localhost:4000/saude
```

Exemplo de resposta da agência 0:

```json
{"status":"OK","idAgencia":0}
```

Essa consulta não exige JWT. As rotas bancárias continuam exigindo autenticação.
Ela verifica somente a resposta da API; não testa o RabbitMQ nem as outras agências.
O Docker Compose usa essa rota no healthcheck de cada agência.


## Parte A — Executar com Docker

O backend continua em Java 21/Spring Boot. A organização de classes mantém as camadas
anteriores; não é necessário criar arquivos Node.js para seguir o exemplo do roteiro.
O app Flutter e o frontend continuam usando as portas 4000, 4001 e 4002.

1. Instale e abra o Docker Desktop (inclui Docker Compose).
2. Copie `.env.example` para `.env` e substitua o valor de `TOKEN_INTERNO` por um segredo local.
   No PowerShell: `Copy-Item .env.example .env`. No macOS: `cp .env.example .env`.
3. Execute na raiz do repositório:

```bash
docker compose up -d --build --wait
docker compose ps
```

O Compose sobe as três agências e um RabbitMQ local, preservando a mensageria anterior.
Cada agência tem um volume próprio em `/dados`, que guarda o estado JSON e os logs JSONL.
A aplicação recusa iniciar sem `TOKEN_INTERNO`. Rodando fora do Docker, defina essa variável
no terminal antes de iniciar o Java. `DATA_DIR` define o diretório dos dados, com padrão `data`.
`PORTA_BASE`, `PORT`, `AGENCIAS_HOSTS` e `AGENCIA_URL_0` a `AGENCIA_URL_2` permitem ajustar a rede.

O estado reúne `contas`, `coordenacoes` e `participacoes` em um arquivo por agência.
As contas incluem o dono, o saldo e o valor reservado. O saque considera `saldo - reservado`.
O participante da Parte B registra suas promessas e decisões nesse mesmo arquivo.
A coordenadora da Parte C usa essa persistência para decisões e confirmações.
A gravação usa temporário, `FileChannel.force(true)` e renomeação atômica no mesmo diretório.
Um erro de gravação restaura o estado anterior na memória. Um JSON inválido impede a inicialização.

### Verificar persistência e acesso

As contas continuam exigindo `id`, `nomeAluno` e JWT, como nas sprints anteriores.
No PowerShell, por exemplo:

```powershell
Get-Date
$login = Invoke-RestMethod http://localhost:4000/auth/login -Method Post -ContentType application/json -Body '{"login":"ana","senha":"senha123"}'
$auth = @{ Authorization = "Bearer $($login.token)" }
Invoke-RestMethod http://localhost:4000/contas -Method Post -Headers $auth -ContentType application/json -Body '{"id":0,"nomeAluno":"Ana","saldoInicial":1000}'
docker compose restart agencia-0
# Aguarde a agência ficar saudável e então consulte com o mesmo JWT.
Invoke-RestMethod http://localhost:4000/contas/0 -Headers $auth
```

A consulta mantém `saldo` e `vetorAtual` e acrescenta `reservado` e `disponivel`.
O dono continua podendo consultar a conta após reiniciar; outro usuário recebe 403.
A consulta interna `GET /2pc/transacoes` recebe 401 sem o segredo e 200 com ele.
`GET /bully/lider` permanece público para o Flutter.

`docker compose down` mantém os volumes. A opção `down -v` os apaga e elimina os dados.
O LocalStack está no profile `nuvem`; a configuração e os resultados estão na Parte F abaixo.
As variáveis `FALHA_2PC_0`, `FALHA_2PC_1` e `FALHA_2PC_2` selecionam os pontos de queda
implementados na Parte B. A demonstração completa de falhas pertence à Parte D.


Para repetir a verificação completa da Parte A, com Python 3 instalado:

```bash
python3 scripts/verificar-parte-a.py
```

O script cria contas de demonstração, faz depósito e saque e reinicia e recria a agência 0.
Também confere os códigos HTTP da proteção interna e da autorização bancária.
Os resultados e as evidências estão em `evidencias/sprint4/`.


## Parte B — Participante do 2PC

As rotas abaixo exigem `x-token-interno`; as rotas de contas continuam exigindo JWT.

| Método | Rota | Comportamento |
|---|---|---|
| POST | `/2pc/preparar` | Valida a operação, persiste a promessa e devolve SIM ou NAO |
| POST | `/2pc/decidir` | Aplica COMMIT ou ABORT uma única vez |
| GET | `/2pc/transacoes` | Lista coordenações, participações e o vetor da agência |
| GET | `/2pc/status/{txId}` | Consulta a decisão registrada pela coordenadora |

Exemplo de preparo, sem precisar enviar vetor:

```json
{"txId":"teste-1","operacao":{"tipo":"DEBITO","idConta":0,"valor":100},"coordenador":2}
```

Exemplo de decisão:

```json
{"txId":"teste-1","decisao":"COMMIT"}
```

Use uma conta já criada com o usuário autenticado. O `txId` aceita até 128 letras, números,
hífens ou sublinhados e começa com letra ou número. Os tipos são `DEBITO` e `CREDITO`.
Um ID repetido com outros dados recebe 409; uma operação inválida recebe 400.
COMMIT desconhecido ou uma decisão que contradiz a decisão final também recebem 409.
ABORT desconhecido é lembrado em disco para impedir um preparo atrasado de reservar dinheiro.

O preparo do débito mantém o saldo, aumenta o reservado e reduz o disponível. Somente
COMMIT debita a conta. ABORT libera a reserva. A chave `txId:tipo` permite que a mesma agência
prepare o débito de uma conta e o crédito de outra, aplicando ambos na mesma gravação atômica.

A cada três segundos, o participante consulta a coordenadora original para resolver promessas
PREPARADAS. A consulta tem timeout de dois segundos e leva o segredo interno. Falta de resposta
ou ausência de decisão mantém a reserva. A líder atual não substitui a coordenadora da transação.
Desde a Parte C, a coordenadora responde `EM_ANDAMENTO` durante a votação e devolve sua
decisão final depois de persistida. Uma transação desconhecida recebe ABORT por aborto presumido.
A ausência de resposta continua sem autorizar o participante a decidir sozinho.

A demonstração manual da Parte B ficou registrada em `evidencias/sprint4/participante-2pc.txt`,
executada antes da integração da coordenadora, no commit `f8503e7`. A partir da Parte C,
preparar manualmente uma transação que a coordenadora desconhece provoca ABORT na consulta.
Por isso `scripts/verificar-parte-b.py` detecta a coordenadora ativa e orienta usar o novo
`python3 scripts/verificar-parte-c.py`. Os testes unitários continuam verificando o participante
isoladamente, inclusive a reserva persistida após reinício.

### Pontos de queda do participante

- `participante-apos-votar`: após persistir a promessa e antes de responder SIM.
- `participante-antes-de-aplicar`: após receber a decisão e antes de gravar seus efeitos.

Defina, por exemplo, `FALHA_2PC_0=participante-apos-votar` no `.env` e recrie a agência 0 para
aplicar a variável. O processo termina com código 1 e o Compose reinicia o container.
O marcador `falha-0-participante-apos-votar.consumida` fica no volume e impede quedas em loop.
Para repetir a injeção, é necessário remover somente esse marcador depois de resolver as
transações do teste. Não apague o arquivo de estado nem o volume.


## Parte C — Coordenadora e transferências públicas

Reconstrua as imagens e execute a validação completa:

```bash
docker compose up -d --build --wait
python3 scripts/verificar-parte-c.py
```

Qualquer agência pode receber `POST /transferencias`, com o mesmo corpo e JWT anteriores.
A agência verifica se o usuário é dono da origem. Se a origem está em outra agência, consulta
aquela conta com o JWT do cliente antes de encaminhar o pedido. Somente a líder aceita a
rota interna `POST /2pc/coordenar`; uma seguidora responde 409 nessa rota.

A líder grava PREPARANDO antes dos pedidos de voto. Pergunta aos dois participantes em paralelo,
com timeout de dois segundos por chamada, e decide COMMIT somente se os dois responderem SIM.
A decisão e os votos são persistidos antes de qualquer envio da fase 2. Em uma transferência
local há dois papéis na mesma agência, mas uma única entrega da decisão aplica os dois juntos.

As confirmações recebidas também ficam em disco. Se faltar alguma, a decisão permanece DECIDIDA
e é reenviada a cada três segundos. CONCLUIDA significa que todas as agências confirmaram.
A reentrega não disputa uma transação ainda conduzida pela requisição original.
Na inicialização, `@PostConstruct` transforma PREPARANDO em ABORT antes de aceitar requisições.
Decisões já gravadas são preservadas, inclusive se a liderança tiver mudado.

| HTTP | Significado |
|---|---|
| 200 | COMMIT durável; veja `pendentesDeConfirmacao` para saber se falta aplicação/confirmação |
| 422 | ABORT durável, com `motivos` e `erro` para o cliente |
| 503 | Sem líder ou falha na comunicação; consulte o estado antes de repetir |

A resposta mantém `mensagem`, `tipo`, `agenciaDestino` e `timestampVetorial` para o frontend,
e acrescenta `txId`, `resultado`, `motivos` e `pendentesDeConfirmacao`. O Flutter aguarda até
20 segundos na transferência; as demais consultas mantêm dois segundos. Um ABORT aparece
como erro e não entra na fila offline. Uma perda de conexão não prova que a transação abortou.
Repetir a decisão interna é idempotente; repetir o pedido público cria outra transação.

Os pontos de falha desta parte são `coordenador-antes-de-decidir` e `coordenador-apos-decidir`.
Os testes unitários simulam o encerramento nesses pontos. Os cenários reais de queda e bloqueio
foram exercitados na Parte D. A publicação opcional de comprovantes está descrita na Parte F.

Os resultados reais da API e os logs das duas fases estão em `evidencias/sprint4/coordenador-2pc.txt`
e `evidencias/sprint4/2pc-logs.txt`. Os prints `2pc-commit.png` e `2pc-abort.png` foram capturados
em janelas reais do Terminal em 2026-12-06. Eles exibem a revisão dos registros da execução,
com a data original e a data da captura. Os eventos selecionados aparecem por `horaParede`;
os arquivos de texto preservam os registros completos.


## Parte D — Repetir os testes reais de falha

```bash
python3 scripts/verificar-parte-d.py
# Ou apenas um cenario:
python3 scripts/verificar-parte-d.py --cenario 5
```

O script para/recria containers, cria contas próprias e remove somente o marcador do ponto
selecionado. Não apaga contas ou volumes nem altera o `.env`. Cada cenário desativa a injeção
no encerramento e restaura os serviços; no teste de bloqueio, também restaura `on-failure`.
As somas de todas as contas são lidas dos volumes por containers auxiliares somente de leitura.
A checagem final aguarda CONCLUIDA e ausência de promessas PREPARADAS. O bloqueio intermediário
é esperado e termina quando a coordenadora original volta.

`System.exit(1)` passa pelo fechamento do Spring antes do Docker reiniciar; os testes aguardam
a recuperação com prazo limitado. No bloqueio, o script desativa o reinício automático e usa
`docker compose stop --timeout 2` depois do marcador para impedir a volta prematura da líder.

O saque sem saldo disponível responde 422, inclusive quando o dinheiro está reservado.
Essa resposta foi ajustada após a primeira execução do cenário 5. Resultados, divergências,
respostas conceituais e limitações da soma distribuída estão em `RESPOSTAS.md`, Parte D.
As capturas e os registros reais estão em `evidencias/sprint4/`.


## Parte E — Observabilidade das transações

`agencia/transacoes.js` é uma ferramenta Node.js independente do backend Java, sem dependências
npm. Use Node.js com `fetch` nativo. Na raiz do repositório, pelo PowerShell:

```powershell
$env:TOKEN_INTERNO = "mesmo valor configurado no .env"
node agencia/transacoes.js
node agencia/transacoes.js --tx "ID-COMPLETO-RETORNADO-PELA-API"
```

O segredo vem da variável de ambiente; ele não aparece na saída. As URLs seguem `PORTA_BASE`,
`AGENCIAS_HOSTS` e `AGENCIA_URL_0` a `AGENCIA_URL_2`, com padrão localhost:4000 a 4002.
Cada consulta tem timeout de dois segundos. O script identifica HTTP 401 e continua consultando
as outras agências se uma não responder. Os IDs abreviados nas linhas não substituem o ID
completo usado no filtro.

Para reproduzir a verificação após COMMIT e durante um bloqueio real:

```bash
python3 scripts/verificar-parte-e.py
```

A automação lê o segredo do `.env`, cria contas próprias e repete o cenário 5 com a coordenadora
parada. O script de consulta roda antes da retomada da agência 2; depois a automação recupera
a transação e restaura os containers. A opção usada pelo verificador da Parte D é
`--cenario 5 --rotulo observabilidade --observar-transacoes`.

No bloqueio, a ferramenta HTTP mostra PREPARADO nos participantes e fora do ar no coordenador.
PREPARANDO no coordenador foi confirmado separadamente pelo volume, como explicado em
`RESPOSTAS.md`. As saídas e os prints estão em `evidencias/sprint4/transacoes-*`.


## Parte F — Comprovantes na nuvem local

Backend e Lambdas usam **Java 21**, conforme a seção 11. As funções são classes Java simples,
com AWS SDK v2, sem Spring. O script de observabilidade continua em Node.js, como solicitado.
Em 2026-12-06 passaram 70 testes do backend, 7 das Lambdas e o fluxo completo no LocalStack:
SNS → SQS → Lambda → S3/DynamoDB, consulta pela API Gateway com 200/404, idempotência,
lote parcial, transferência com a nuvem parada e os cenários 2 e 3 com SNS ativo.

Requisitos: Docker Desktop, JDK 21 e Python 3; o empacotador usa o Maven Wrapper já incluído
em `agencia/`. Node.js é necessário apenas para `agencia/transacoes.js`.
Configure no `.env`, ignorado pelo Git:

```text
LOCALSTACK_AUTH_TOKEN=seu-token-pessoal
SNS_TOPIC_ARN=arn:aws:sns:us-east-1:000000000000:iceibank-transferencias-concluidas
```

As condições do LocalStack foram consultadas em 2026-12-06:
[preços](https://www.localstack.cloud/pricing) e
[licenciamento](https://docs.localstack.cloud/aws/licensing/).
O token pessoal é diferente das credenciais fictícias `test/test` do emulador.

```powershell
python3 scripts/empacotar-lambdas.py
docker compose --profile nuvem up --build -d --wait
docker compose exec localstack sh /scripts/init.sh
Invoke-RestMethod http://localhost:4566/_localstack/health
```

O empacotador compila e testa `serverless/pom.xml`, incluindo o JAR das classes e os JARs
das dependências em `lib/` no ZIP. Os pacotes ficam em `serverless/build/`, fora do Git.
O runtime é `java21`; os handlers são `GerarComprovante::handleRequest` e
`ConsultarComprovante::handleRequest`, no pacote `br.edu.iceibank.comprovantes`.
Esse formato segue a [documentação de pacotes Java da AWS](https://docs.aws.amazon.com/lambda/latest/dg/java-package.html).

A imagem LocalStack é `2026.11.0`. Seu healthcheck usa Python porque ela não contém `curl`.
As Lambdas entram na rede `iceibank-rede`, usam `AWS_ENDPOINT_URL=http://localstack:4566`
e têm prazo de 30 segundos. A fila usa visibilidade de 180 segundos.
O `init.sh` pausa o consumo durante a atualização das funções, configura os recursos e
imprime `API_URL`. Substitua `{txId}` pelo identificador da transferência. Essa API de
comprovantes é pública na demonstração local; as rotas bancárias continuam protegidas por JWT.

A publicação SNS usa um executor separado, com prazo de dois segundos e sem reenvio.
A fila em memória comporta 100 eventos; se encher, registra falha e descarta o evento.
Sem `SNS_TOPIC_ARN`, o publicador fica inativo. Um recibo COMMIT registra a decisão durável,
que pode ainda estar sendo entregue aos participantes. Não há outbox nesta implementação.

```powershell
python3 scripts/verificar-parte-f.py
```

Esse verificador reconstrói as agências preservando os volumes, cria contas de teste e
exercita o fluxo completo. Para/reinicia o LocalStack, recria seus recursos e repete as
quedas do participante e da coordenadora. A consulta do evento perdido retorna 404.
O identificador da API pode mudar após reiniciar o emulador.

As capturas são `localstack-saude.png`, `comprovante-s3-dynamo.png`, `api-comprovante.png`
e `nuvem-fora-do-ar.png`. São janelas reais do Terminal revisando os registros, com datas.
Os dados completos estão em `nuvem-resultados.json`, `nuvem-consultas.json`,
`checklist-lambdas-java.json` e `nuvem-execucao.txt`.
As evidências da implementação anterior em Node foram preservadas em `historico-node/`.
O teste inicial sem token permanece em `nuvem-indisponivel.json` e
`nuvem-indisponivel-inicial.png`; ele é histórico, anterior ao fluxo completo.

API da última execução: `http://localhost:4566/_aws/execute-api/ogiuncdrht/local/comprovantes/{txId}`.

## Conferência final da entrega — seções 11 e 12

- [x] Estado durável: JSON temporário, `FileChannel.force(true)` e renomeação atômica.
- [x] Compose do zero com volumes novos; transferência e saldo após reinício verificados.
- [x] Token nas rotas internas e `/bully/lider` público.
- [x] Participante com reserva, voto durável e idempotência.
- [x] Coordenadora com decisão durável, reentrega e aborto presumido.
- [x] Transferência pública integrada ao 2PC.
- [x] Cinco cenários de falha documentados, com soma dos saldos e reservas verificadas.
- [x] Bloqueio provocado e explicado.
- [x] `transacoes.js` após COMMIT e durante bloqueio.
- [x] Lambdas Java executadas no LocalStack com SNS, SQS, S3 e DynamoDB.
- [x] Consulta de comprovantes pelo API Gateway, com 200 e 404.
- [x] Transferência concluída com LocalStack parado e falha SNS registrada.
- [x] `.env` ignorado e segredos ausentes dos arquivos preparados para o commit.
- [x] Regressão: backend, consumidores RabbitMQ, frontend e testes/análise do Flutter.
- [x] Funcionalidade adicional: `/saude`, com healthchecks e captura própria.
- [x] Todos os nomes de prints listados na seção 4.2 presentes.
- [x] Respostas A–F, registros dos cenários e declaração de uso de IA.
- [x] Commits incrementais por etapa, com datas reais.

O ensaio de instalação limpa está em `checklist-compose-limpo.json`. Para repeti-lo:
`python3 scripts/verificar-compose-limpo.py`. Ele usa portas 14000–14002, projeto e volumes
isolados e remove somente os recursos que criou. Os volumes do banco principal permanecem.
As imagens do build já estavam em cache; não foi simulada uma máquina sem Docker ou sem cache.

A continuidade está registrada em `checklist-frontend.json`, `checklist-flutter.txt`,
`checklist-rabbitmq.txt` e nos testes Java. O frontend fez login e transferências COMMIT/ABORT
no navegador; o Flutter teve testes automatizados e análise estática, sem ensaio em aparelho físico.
Os ajustes anteriores do app e do frontend foram revisados e incluídos na versão final.
A suíte Flutter passou com sete testes, incluindo cache offline, atualização por outro cliente
e confirmação de operação durante a consulta automática de saldo.
O histórico é incremental, mas está concentrado nas datas reais de trabalho; não simula três semanas.


## Publicação e submissão

O código e o histórico são publicados no repositório GitHub. Fazer push de vários commits
preserva cada commit com sua mensagem, data e alterações; o envio não reúne tudo em um único commit.
O recebimento do push tem sua própria data no GitHub.

A submissão no Canvas/portal e as regras de vídeo ainda dependem das instruções da atividade
Sprint 4. O link dessa atividade não estava nos materiais disponíveis na conferência final.
`ROTEIRO_VIDEO_SPRINT4.md` contém uma proposta de apresentação, sem afirmar que o vídeo é obrigatório.


## Estudo e defesa

[Plano de estudo da Sprint 4](PLANO_ESTUDO_SPRINT4.md): quatro horas em dois encontros,
com leitura do código, exercícios, cenários de falha e perguntas para simular a defesa.
