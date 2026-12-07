# Plano de estudo e defesa — Sprint 4 do ICEIBank

Este guia cobre os assuntos do roteiro e as decisões presentes no código. Não prevê todas
as perguntas possíveis do professor. A meta é conseguir explicar, localizar e demonstrar
cada comportamento, usando suas palavras. Não basta decorar as respostas.

## Como estudar: quatro horas em dois encontros

Em cada bloco, leia o arquivo indicado, feche-o e explique o assunto em voz alta.
Depois confira sua explicação no código e nas evidências. Anote as dúvidas que sobraram.

| Bloco | Tempo | Assunto | Resultado esperado |
|---|---:|---|---|
| 1 | 30 min | Arquitetura, persistência e Docker | Desenhar as três agências e explicar o arquivo durável e o volume |
| 2 | 60 min | Participante e coordenadora do 2PC | Narrar uma transferência, incluindo as duas gravações críticas |
| 3 | 50 min | Quedas, recuperação e bloqueio | Prever os cinco cenários antes de consultar os resultados |
| 4 | 45 min | SNS, SQS, Lambdas, S3 e DynamoDB | Explicar o caminho do evento e suas possibilidades de perda e repetição |
| 5 | 25 min | Segurança, observabilidade e clientes | Distinguir JWT, token interno, vetor e comportamento do app |
| 6 | 30 min | Simulado oral | Responder sem ler e apontar o trecho de código que sustenta cada resposta |

Primeiro encontro: blocos 1 e 2 e os primeiros 30 minutos do bloco 3.
Segundo encontro: finalize o bloco 3 e faça os blocos 4, 5 e 6.
Se tiver apenas uma hora, priorize os dois pontos de persistência do 2PC, os cenários 3–5,
a diferença entre decisão e aplicação, e o caminho dos comprovantes.

## 1. Arquitetura, persistência e containers — 30 minutos

Leia [EstadoDuravel.java](agencia/src/main/java/br/edu/iceibank/agencia/service/EstadoDuravel.java),
[Dockerfile](agencia/Dockerfile) e [docker-compose.yml](docker-compose.yml).

O banco tem três processos independentes, com IDs 0, 1 e 2. O código é o mesmo, mas cada
processo tem configuração e volume próprios. Uma conta pertence à agência `id % 3`.
Por exemplo, 6000 pertence à agência 0 e 6001 à agência 1. Particionamento não é replicação:
as três agências não guardam uma cópia de todas as contas.

O estado durável reúne contas, reservas, participações, coordenações e decisões conhecidas.
A gravação faz: serializar → escrever um temporário → `FileChannel.force(true)` →
`Files.move(..., ATOMIC_MOVE)`. Se a escrita falha, o código restaura o estado anterior em
memória. Se o JSON existente está corrompido, a agência recusa iniciar; não começa vazia.

O volume conserva os arquivos quando o container é removido e recriado. Reiniciar o mesmo
container também pode conservar sua camada gravável; isso, sozinho, não prova a necessidade
do volume. `docker compose down` e `docker compose down -v` têm efeitos diferentes:
a segunda forma remove os volumes. Não é preciso executá-la para estudar.

**Perguntas para treinar**

1. Por que não sobrescrever diretamente o JSON definitivo?
2. Qual a diferença entre escrita atômica e forçar a gravação em disco?
3. Por que saldo e reserva precisam estar no mesmo estado persistido?
4. O que acontece se o arquivo estiver inválido ou o disco recusar uma escrita?
5. Por que usar `synchronized` em Java? Escrita atômica do arquivo resolve uma corrida entre threads?
6. O volume resolve a perda física do disco? Resolve a perda do histórico da coordenadora?

**O que precisa aparecer na resposta:** atomicidade impede observar um arquivo parcialmente
substituído; `force(true)` força a gravação do arquivo; sincronização protege operações
concorrentes no processo. São garantias distintas. Esta persistência é didática, dependente
do sistema de arquivos e do volume; não equivale a um banco de produção com WAL e replicação.

**Exercício:** explique por que a imagem Docker não precisa conter os saldos atuais.
Mostre [persistencia-volume.txt](evidencias/sprint4/persistencia-volume.txt) e
[checklist-compose-limpo.json](evidencias/sprint4/checklist-compose-limpo.json).
O segundo ensaio usou volumes novos e imagens já disponíveis em cache.

## 2. O caminho de uma transferência e o 2PC — 60 minutos

Leia nesta ordem:

1. [TransferenciaService.java](agencia/src/main/java/br/edu/iceibank/agencia/service/TransferenciaService.java).
2. [CoordenadorService.java](agencia/src/main/java/br/edu/iceibank/agencia/service/CoordenadorService.java).
3. [ParticipanteService.java](agencia/src/main/java/br/edu/iceibank/agencia/service/ParticipanteService.java).
4. [ClienteInterno.java](agencia/src/main/java/br/edu/iceibank/agencia/service/ClienteInterno.java).

Desenhe este percurso:

```text
Cliente autenticado → agência de entrada → líder eleita pelo Bully
                                           ├─ prepara débito na origem
                                           ├─ prepara crédito no destino
                                           ├─ grava COMMIT ou ABORT
                                           └─ entrega a decisão aos participantes
```

A API verifica os dados e a autorização sobre a origem. A líder gera um `txId`, grava
PREPARANDO e pede os votos. Os participantes não decidem o resultado global.
No débito, o participante verifica o disponível, reserva o valor e grava PREPARADO antes
de responder SIM. No crédito, registra a promessa; ainda não aumenta o saldo.

Todos SIM permitem COMMIT. Qualquer NAO, resposta inválida ou timeout produz ABORT.
A coordenadora grava a decisão antes de comunicá-la. No COMMIT, o participante aplica o
efeito e libera a reserva do débito; no ABORT, libera a reserva sem efetivar a transferência.

**As duas frases mais importantes da defesa**

- O participante grava a promessa antes de responder SIM.
- A coordenadora grava a decisão antes de comunicá-la.

Para cada frase, explique qual inconsistência surgiria se a ordem fosse invertida.

**Exercício numérico**

Origem com saldo 100, reserva 0 e disponível 100; destino com saldo 0. Prepare uma transferência
de 80. A origem passa a ter saldo 100, reserva 80 e disponível 20. Uma segunda transferência
de 80 deve ser recusada. Se a primeira abortar, o disponível volta a 100. Se confirmar,
a origem termina com saldo 20 e reserva 0; o destino recebe 80.

**Estados reais do projeto**

| Papel | Estados |
|---|---|
| Coordenadora | PREPARANDO → DECIDIDA → CONCLUIDA |
| Participante | PREPARADO → COMMITADO ou ABORTADO |

DECIDIDA pode ter confirmações pendentes. CONCLUIDA informa que todas as confirmações foram
registradas. Não confunda voto SIM, decisão COMMIT e aplicação do COMMIT.

**Perguntas para treinar**

1. SIM obriga a coordenadora a confirmar? Não: é uma promessa condicional, não a decisão.
2. Por que timeout conta como NAO na fase de votação?
3. Depois de votar SIM, o participante pode abortar por timeout? Por quê?
4. Por que reservar em vez de debitar imediatamente?
5. Qual a diferença entre saldo, reservado e disponível?
6. O que impede duas threads de prometerem o mesmo dinheiro?
7. Como a repetição de PREPARAR ou DECIDIR evita duplicar reserva, débito ou crédito?
8. Por que um ABORT desconhecido é lembrado? Para impedir que um preparo atrasado volte a reservar.
9. A coordenadora pode ser também participante? Sim, e as chamadas de rede ficam fora do lock do banco.
10. Por que usar a chave `txId:tipo`? Para distinguir débito e crédito, inclusive na mesma agência.
11. Por que `BigDecimal` é adequado para dinheiro? E por que comparar valores com `compareTo`?
12. Repetir o pedido público é idempotente? Não: cada novo pedido gera outro `txId`.

**Cuidado com uma generalização:** as mensagens internas são idempotentes, mas isso não
impede duas transferências se o cliente repetir a solicitação pública. Uma chave de
idempotência persistida na API seria uma melhoria.

**Exercício:** encontre `pedirVoto`, a gravação de DECIDIDA e `entregarPendentes`.
Explique por que a rede não fica dentro de `synchronized (banco)`; uma chamada à própria
agência poderia precisar de outra thread que estivesse esperando esse mesmo lock.

## 3. Quedas, recuperação e bloqueio — 50 minutos

Leia as respostas da Parte D em [RESPOSTAS.md](RESPOSTAS.md), os arquivos
`evidencias/sprint4/falha-cenario-N.json` e os respectivos logs.
Leia também [Falhas.java](agencia/src/main/java/br/edu/iceibank/agencia/service/Falhas.java).

Antes de abrir cada resultado, preveja o que ficará gravado em cada processo:

| Cenário | Situação | Resultado esperado |
|---|---|---|
| 1 | Participante indisponível antes do preparo | ABORT; confirmações são entregues quando ele volta |
| 2 | Participante grava SIM e cai antes de responder | Coordenadora pode abortar; a promessa persistida será resolvida |
| 3 | Coordenadora cai antes de gravar a decisão | PREPARANDO vira ABORT na recuperação, por aborto presumido |
| 4 | Coordenadora cai após gravar COMMIT | Recupera COMMIT e o reentrega; o cliente pode ter recebido 503 |
| 5 | Coordenadora permanece fora depois dos votos | Participantes ficam PREPARADO, com reserva presa até a resolução |

A resolução do participante consulta a coordenadora original. A reentrega da coordenadora
pode chegar antes da consulta; procure no log qual caminho realmente ocorreu. Não é correto
exigir que toda recuperação gere `2PC_RESOLVIDA_POR_CONSULTA` se a reentrega já a resolveu.

O código também oferece `participante-antes-de-aplicar`: a promessa permanece durável, e a
decisão pode ser recebida novamente ou descoberta por consulta. Cada ponto de falha dispara
uma vez porque grava um marcador no volume. As injeções usam `System.exit(1)` e podem passar
pelo encerramento do Spring; os testes aguardam isso. Não equivalem a testar toda falha de energia.

**Perguntas decisivas**

1. Por que o SIM gravado do cenário 2 é compatível com ABORT?
2. Por que é seguro abortar uma coordenação que voltou como PREPARANDO?
3. Por que não presumir COMMIT?
4. Se COMMIT já foi gravado, ele pode ser trocado por ABORT na recuperação?
5. O bloqueio é falha de safety ou de liveness? É de progresso/disponibilidade; manter a reserva preserva safety.
6. Por que uma nova líder eleita pelo Bully não resolve automaticamente as transações antigas?
7. O que aconteceria se a coordenadora antiga nunca voltasse ou perdesse o disco?
8. Como o cliente descobre o resultado se recebeu 503? O que a API atual ainda limita?
9. Por que repetir cegamente uma transferência após 503 é perigoso?
10. Qual a diferença entre o lock Java e o bloqueio do 2PC? O primeiro é exclusão mútua local;
    o segundo é a impossibilidade de decidir com segurança sem a coordenadora.

**Limites que você deve saber explicar**

- A nova líder pode coordenar pedidos novos; não herda o registro durável da antiga.
- A recuperação pressupõe preservar o estado da coordenadora. Perder o disco não é um simples reinício.
- Os testes compararam a soma dos saldos nos estados observados e verificaram a liberação das reservas.
- Consultas separadas não formam um snapshot global: durante a aplicação assíncrona do COMMIT,
  é possível consultar uma agência antes de outra aplicar seu efeito. Não prometa uma leitura global atômica.
- O 2PC não é uma solução de alta disponibilidade nem de tolerância a participantes maliciosos.

**Exercício:** explique o cenário 4 sem usar a frase “deu erro, então nada aconteceu”.
Depois explique por que o saque de dinheiro reservado recebeu 422 no cenário de bloqueio.

## 4. A nuvem local e os comprovantes — 45 minutos

Leia [EventosNuvem.java](agencia/src/main/java/br/edu/iceibank/agencia/service/EventosNuvem.java),
[init.sh](localstack/init.sh) e as classes de [comprovantes](serverless/src/main/java/br/edu/iceibank/comprovantes/).

```text
Decisão durável → publicação SNS → fila SQS → GerarComprovante
                                               ├─ JSON no S3
                                               └─ índice no DynamoDB
API Gateway → ConsultarComprovante → consulta por txId
```

| Componente | Papel |
|---|---|
| SNS | Distribui o evento publicado |
| SQS | Mantém a mensagem para processamento assíncrono |
| Lambda de geração | Processa os registros e grava o comprovante e seu índice |
| S3 | Guarda o comprovante JSON |
| DynamoDB | Permite localizar o comprovante por `txId` |
| API Gateway + Lambda de consulta | Expõem a consulta do recibo |

As duas funções são Java 21 e usam AWS SDK v2. `AWS_ENDPOINT_URL` aponta para o LocalStack.
O token pessoal licencia o emulador; não é JWT nem a credencial fictícia `test/test` usada
nas APIs locais. O LocalStack emula serviços AWS, mas não prova comportamento de produção,
permissões efetivas na conta real, limites, custos ou latência reais.

**Disponibilidade do banco e publicação**

A rede SNS roda em um executor separado, com timeout de dois segundos e sem repetição automática.
A fila de publicação em memória é limitada a 100 eventos. Se a nuvem falha, a fila enche ou o
processo cai, eventos podem se perder. A recuperação atual não republica os eventos das decisões.
O banco pode confirmar e ficar sem comprovante. Isso é uma limitação declarada, não uma outbox.

**Idempotência da Lambda**

SQS pode entregar a mesma mensagem mais de uma vez. O S3 usa `ifNoneMatch("*")` para preservar
o primeiro objeto; na repetição, lê o existente. O DynamoDB usa `attribute_not_exists(txId)`
e confere o índice existente. Se S3 foi gravado e DynamoDB falhou, a repetição termina o índice
usando o mesmo comprovante, preservando `emitidoEm`. Um mesmo `txId` com dados conflitantes é recusado.

`batchItemFailures` indica somente os IDs que falharam. O mapeamento SQS/Lambda ativa
`ReportBatchItemFailures`; essa configuração faz parte do contrato. Uma exceção da invocação
inteira pode provocar a repetição do lote, inclusive dos registros já processados.

**Perguntas para treinar**

1. Por que a nuvem não pode impedir a transferência?
2. Por que existe uma fila entre SNS e Lambda?
3. Por que a função precisa ser idempotente mesmo funcionando corretamente na primeira execução?
4. Qual o problema de sobrescrever o horário do comprovante em toda repetição?
5. O que ocorre quando só o S3 foi gravado?
6. O que aconteceria se uma mensagem inválida lançasse uma exceção para todo o lote?
7. O comprovante COMMIT garante que os dois participantes já aplicaram a operação? Não: registra a decisão.
8. Um 404 no comprovante prova que a transferência abortou? Não: pode haver atraso, perda de publicação ou reinício da nuvem.
9. Onde fica a janela entre gravar a decisão e publicar o evento?
10. Como uma outbox fecharia essa janela? Gravar decisão e evento pendente na mesma alteração atômica;
    um worker reenvia após reinício e marca o evento enviado. Ainda pode haver duplicatas no envio.
11. Por que coordenar 2PC em uma Lambda comum seria difícil? A promessa pode precisar durar
    indefinidamente, enquanto a invocação tem duração limitada e não deve depender de memória ou disco efêmero.
12. Qual a diferença para Saga? A Saga aplica etapas e usa compensações; exige lidar com falhas
    e repetições também na compensação. Não foi implementada neste projeto.

**Exercício:** abra `nuvem-resultados.json`, `nuvem-consultas.json` e `checklist-lambdas-java.json`.
Localize um COMMIT, um ABORT, a publicação perdida e a configuração real dos handlers Java.
Os arquivos em `historico-node/` são de uma implementação anterior, preservada como histórico.
O código atual das funções é Java, conforme a seção 11.

## 5. Segurança, observabilidade e continuidade — 25 minutos

Leia o filtro de [autenticação interna](agencia/src/main/java/br/edu/iceibank/agencia/security/AutenticacaoInterna.java),
[transacoes.js](agencia/transacoes.js), a Parte E das respostas e [Bank](app_mobile/lib/bank.dart).

- **JWT:** autentica o usuário nas operações bancárias e permite verificar a titularidade da origem.
- **`x-token-interno`:** protege as rotas entre agências. O segredo compartilhado não identifica
  individualmente cada remetente nem criptografa HTTP. TLS mútuo seria uma melhoria.
- **`/bully/lider` público:** permite que os clientes acompanhem a eleição.
- **`/saude` público:** é o extra da Sprint 4 e alimenta os healthchecks; indica resposta da API,
  não garante funcionamento completo de RabbitMQ, LocalStack ou 2PC.
- **Vetor:** ajuda a estabelecer causalidade; não mede tempo físico. Reinicia em zero neste projeto,
  então não compare cegamente eventos de antes e depois de reiniciar como uma única execução.
- **`transacoes.js`:** consulta os estados por HTTP. Não consegue ler uma coordenadora desligada;
  o estado visto no volume foi registrado separadamente, com essa origem identificada.
- **Flutter:** transferência espera até 20 segundos, trata ABORT e não entra na fila offline.
  Depósitos/saques permitidos podem ter saldo provisório e fila de sincronização.
- **Correção do polling:** uma confirmação durante a consulta de saldo agora aguarda sua conclusão,
  em vez de ser descartada por `busy=true`. Há um teste específico para essa disputa.

**Treine responder:** qual parte usa Node.js e por quê? O backend e as Lambdas são Java;
o script de observabilidade em Node é uma ferramenta CLI, não outro backend.

**Limpeza do histórico:** não basta apagar um COMMIT antigo e responder ABORT quando alguém
perguntar. Arquive as decisões com consulta ao arquivo, mantenha dados de idempotência e defina
retenção segura. Não remova promessas PREPARADO somente porque envelheceram.

## 6. Simulado oral — 30 minutos

Sem ler, responda em até 90 segundos cada uma:

1. O que a Sprint 4 resolveu no fluxo de transferência da Sprint 2?
2. Qual a diferença entre saldo e disponível? Faça o exemplo de uma reserva de 80 sobre 100.
3. Quais são as duas gravações que precisam anteceder respostas de rede?
4. Por que todos SIM não autorizam o participante a decidir sozinho?
5. Por que timeout no preparo e timeout depois do SIM têm consequências diferentes?
6. O que distingue os cenários 3, 4 e 5?
7. Por que a líder nova não herda as transações antigas?
8. Qual a diferença entre decisão durável e confirmação de aplicação?
9. Como a repetição de mensagens evita duplicar efeitos? E repetir o pedido público?
10. O que acontece com um crédito se a agência cair antes de aplicá-lo?
11. Por que um erro no cliente não prova ABORT?
12. Qual o caminho de um comprovante? Por que ele pode não existir depois de um COMMIT?
13. Como funcionam as duas condições de idempotência e o lote parcial?
14. Como aplicaria outbox? Isso já está implementado?
15. Mostre uma limitação real do projeto e uma evidência que sustenta um comportamento testado.

Dê a cada resposta: 0 = não consegui; 1 = sei o conceito; 2 = expliquei e apontei código ou
log correspondente. Volte aos itens 0 e 1. Peça uma variação da pergunta, em vez de repetir
somente a mesma frase até memorizá-la.

## Perguntas práticas sobre o trabalho entregue

- **O que foi testado?** Setenta testes Java do backend, sete das Lambdas e sete do Flutter,
  além dos cenários e fluxos reais documentados. Não chame todos eles de testes ponta a ponta.
- **Onde rodou?** As evidências foram obtidas no macOS com Docker Desktop; houve execução real
  do LocalStack. O Flutter teve testes automatizados, análise e ensaios de interface; não há
  validação em aparelho físico documentada.
- **Que problemas apareceram?** Healthcheck do LocalStack sem `curl`, saque respondendo código
  diferente do esperado, atualização de liderança e confirmação durante polling. Consulte os
  registros e commits para explicar o que mudou, sem inventar uma história de implementação.
- **Qual foi o extra?** O endpoint `/saude`, com integração aos healthchecks e evidência própria.
- **Usou IA?** Sim, na implementação, nos testes e na documentação, como declarado. Descreva
  sua revisão e compreensão reais. Não afirme que escreveu sozinho o que foi produzido com apoio.
- **O que falta para produção?** Entre outros pontos: armazenamento e replicação mais robustos,
  autenticação entre identidades de serviços, consulta pública autenticada do resultado financeiro,
  idempotência na entrada da API, outbox e política segura de retenção.

## Comandos de observação

Na raiz do repositório, com os serviços iniciados:

```sh
docker compose --profile nuvem ps
node --env-file=.env agencia/transacoes.js
```

O segundo comando exige uma versão de Node que suporte `--env-file` e carrega o segredo
sem imprimi-lo. Não mostre `.env` ou a saída expandida de `docker compose config` na apresentação.
Os verificadores de falha reiniciam agências e criam contas de teste; leia os registros antes
de decidir reproduzir todos os cenários. Para a defesa, saiba explicar também os testes já executados.

Você está preparado quando consegue prever uma falha, justificar a decisão e encontrar a
implementação correspondente sem depender de uma resposta decorada.
