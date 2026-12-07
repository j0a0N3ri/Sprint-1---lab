# Proposta de apresentação — Sprint 4

Ainda falta conferir as instruções atuais do Canvas/portal: obrigatoriedade, duração,
formato e local de envio do vídeo não foram confirmados. Este roteiro é uma proposta
para 6–8 minutos se a atividade permitir; ajuste-o às regras do professor.
Foi gravada uma demonstração sem narração de quatro minutos, disponível localmente em
`build/video/iceibank-sprint4.mp4`. O arquivo está fora do Git e pode ser enviado no portal.
Ele contém o frontend web e uma tomada válida do app Flutter no emulador Android,
com transferência confirmada, saldo insuficiente e depósito sincronizado.
As tentativas com travamentos e o ensaio do Flutter web não entraram no MP4 final.
O roteiro de 6–8 minutos abaixo é uma proposta mais ampla de defesa técnica, não uma
transcrição da gravação de quatro minutos.

## Antes de gravar

- Abra o Docker Desktop e confirme que as três agências e o LocalStack respondem.
- Deixe frontend, terminal e código abertos, com fonte legível.
- Mantenha `.env`, tokens e credenciais fora da tela. Não execute `docker compose config`
  durante a gravação, pois ele pode expandir segredos.
- Use contas de demonstração próprias. Os IDs disponíveis estão nos registros de teste.
- Revise os conceitos abaixo e explique com suas palavras. Só afirme que revisou e compreendeu
  um trecho depois de realmente fazer essa revisão.

## 0:00–0:40 — Problema e objetivo

Apresente o ICEIBank e suas três agências Java. Explique que, no fluxo antigo, a origem era
debitada antes da publicação do crédito no RabbitMQ. Uma queda nesse intervalo podia deixar
um débito sem crédito. A Sprint 4 acrescenta persistência, containers, 2PC e comprovantes.

## 0:40–1:30 — Containers e persistência

Mostre:

```sh
docker compose --profile nuvem ps
```

Explique que cada agência tem seu próprio volume. Em `EstadoDuravel.java`, mostre a escrita
do temporário, `FileChannel.force(true)` e `Files.move` com `ATOMIC_MOVE`. Explique por que
não sobrescrever diretamente o arquivo definitivo e por que é necessário sincronizar as threads.
A evidência `persistencia-volume.png` mostra o teste registrado de reinício preservando saldo.

## 1:30–2:40 — As duas fases

Abra `ParticipanteService.java` e `CoordenadorService.java`.

- Preparar: verifica saldo disponível, reserva e persiste a promessa antes de votar SIM.
- Decidir: a coordenadora só confirma com todos SIM e grava a decisão antes de enviá-la.
- Aplicar: COMMIT efetiva a operação; ABORT libera a reserva.
- Repetição: o mesmo `txId` e a mesma decisão não aplicam os efeitos duas vezes.

Explique que a líder eleita pelo Bully coordena os pedidos novos, mas a recuperação de uma
transação antiga continua dependendo da coordenadora original.

## 2:40–3:40 — Uso pela interface e observabilidade

No frontend, entre com um usuário de demonstração e faça uma transferência pequena entre
suas contas de teste. Depois tente um valor acima do saldo, mas abaixo do limite por operação,
para provocar ABORT pelo 2PC. A operação acima do limite seria recusada antes do protocolo.

Mostre as transações sem imprimir o segredo interno, usando Node.js 20.6 ou superior:

```sh
node --env-file=.env agencia/transacoes.js
```

Identifique a coordenadora, os participantes e os estados. O Flutter continua offline-first
para as operações permitidas e aguarda mais tempo na transferência; não enfileira transferências.

## 3:40–4:50 — Quedas e bloqueio

Mostre as evidências reais da Parte D e identifique que está revisando uma execução registrada.
Se demonstrar ao vivo, reserve tempo adicional para os reinícios e a recuperação.

- Participante cai depois do voto: a promessa persiste, e ele recebe a decisão após retornar.
- Coordenadora cai antes de decidir: na recuperação, registra aborto presumido.
- Coordenadora cai depois do COMMIT durável: a transferência pode concluir mesmo após um 503 no cliente.
- Coordenadora permanece fora: os participantes ficam PREPARADO, com reserva presa.

Explique que o bloqueio impede progresso (liveness), enquanto preservar a promessa mantém
safety. Os testes conferiram soma dos saldos e reservas nos estados observados; não são
uma prova de leitura global atômica durante a aplicação das decisões.

## 4:50–6:20 — Fluxo serverless

Mostre os handlers Java em `serverless/src/main/java/br/edu/iceibank/comprovantes/`.
Explique o caminho SNS → SQS → Lambda → S3/DynamoDB. Mostre os registros COMMIT e ABORT
em `evidencias/sprint4/nuvem-consultas.json` e a resposta da API por `txId`.

Explique a condição de escrita no S3, a condição no DynamoDB e `batchItemFailures`:
uma mensagem inválida não obriga repetir todo o lote.

Mostre `nuvem-fora-do-ar.png`: com o LocalStack parado, a transferência confirmou,
mas a publicação falhou. Depois da volta, não havia comprovante dessa transação.
Explique que o envio é de melhor esforço, e que outbox foi pesquisado, mas não implementado.

## 6:20–7:20 — Extra, limites e apoio de IA

Mostre `funcionalidade-adicional.png`: `/saude` público e os healthchecks das três agências.
Explique que a resposta de saúde não prova, sozinha, que todo o protocolo está funcionando.

Apresente os resultados: 70 testes do backend, 7 das Lambdas e 6 do Flutter; a validação
inclui containers e LocalStack reais. O Flutter teve testes e análise, sem ensaio em aparelho físico.
Informe o uso de IA na implementação, nos testes e na documentação, conforme a declaração
em `RESPOSTAS.md`. Descreva honestamente quais decisões você revisou e consegue explicar.

## Antes de enviar

Confirme no Canvas as regras atuais, confira áudio e legibilidade, verifique que não aparecem
segredos e confirme que os links do repositório e do vídeo estão acessíveis ao professor.
A publicação do código no GitHub não substitui a submissão da atividade no portal.
