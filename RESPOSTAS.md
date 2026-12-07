# ICEIBank — Sprint 1: respostas e decisoes de projeto

Aluno: Joao Vitor Neri Moreira
Disciplina: Laboratorio de Desenvolvimento de Aplicacoes Moveis e Distribuidas — U2
Linguagem escolhida: **Java 21 + Spring Boot** (mantida do Sprint 1 ao Sprint 4)
Frontend: HTML + CSS + JavaScript puro (sem framework)

## Declaracao de uso de IA

Utilizei ferramenta de IA como apoio na implementacao, nos testes e na revisao deste
documento, nos termos permitidos pelo enunciado. Revisei as decisoes adotadas e posso
explicar e defender o funcionamento do projeto.

---

## Parte B — Relogio de Lamport (secao 6.4)

**1. Por que o relogio usa `max(contador_local, timestampRecebido) + 1` ao receber uma
mensagem, em vez de adotar o timestamp recebido diretamente?**

Porque adotar o timestamp recebido diretamente permitiria que o relogio **andasse para tras**.
Se a Agencia 0 ja processou 10 eventos locais (contador 10) e recebe uma mensagem carimbada
com 3, adotar o 3 faria os proximos eventos dela receberem 4, 5, 6... — timestamps que ela ja
tinha usado. Dois eventos diferentes com o mesmo numero na mesma agencia destroem a unica
garantia do algoritmo: se A causou B, entao `timestamp(A) < timestamp(B)`.

O `max` garante que o relogio nunca retrocede (preserva a ordem dos eventos locais anteriores),
e o `+ 1` garante que o evento de recebimento seja estritamente maior que o de envio — afinal
enviar acontece antes de receber, e a desigualdade tem que ser estrita, nao "maior ou igual".
Escrevi esse comportamento como teste em `RelogioLamportTest.relogioNuncaAndaParaTras()`:
alimentando o relogio com timestamps fora de ordem (5, 1, 2, 40, 3, 41), o contador resultante
so cresce.

**2. Se a Agencia 0 esta no contador 10 e recebe uma mensagem com timestamp 3, qual o novo
valor? O que isso implica sobre agencias rapidas e agencias lentas?**

O novo valor e **11**: `max(10, 3) + 1`. A mensagem atrasada e simplesmente ignorada para
efeito de valor — quem manda e o relogio local, que ja estava mais adiantado.

A implicacao e que **o relogio de Lamport nao mede tempo, mede quantidade de eventos com
relacao causal**. Uma agencia que processa muitas operacoes sobe o contador rapido; uma agencia
ociosa fica com contador baixo. Quando a lenta manda uma mensagem para a rapida, o timestamp
dela e engolido pelo `max` e nao muda nada. Mas o contrario e visivel: quando a **rapida** manda
para a **lenta**, a lenta pula de uma vez para `contador_da_rapida + 1`. Ou seja, o contato
entre processos so puxa relogio para cima, nunca para baixo, e sempre no sentido de quem esta
mais adiantado. Isso e o que faz numeros de agencias diferentes serem comparaveis: eles so se
sincronizam quando ha **troca real de mensagem**, que e exatamente onde existe causalidade.
Entre eventos sem troca de mensagem, os numeros de duas agencias nao querem dizer nada um sobre
o outro — e por isso que a linha do tempo da Parte E mostra empates entre agencias diferentes.

---

## Parte D — Transferencias (secao 8.3)

**1. Por que a transferencia local nao precisa de `aoEnviar()`/`aoReceber()`, enquanto a
transferencia entre agencias precisa?**

Porque o relogio de Lamport so precisa das regras 2 e 3 quando ha **troca de mensagem entre
processos diferentes**. Na transferencia local, debito e credito acontecem dentro do mesmo
processo, na mesma agencia, sob o mesmo lock: sao dois eventos locais comuns, e a ordem entre
eles ja esta garantida pelo proprio incremento sequencial do contador (regra 1). Nao existe
mensagem atravessando a rede, entao nao ha nada para carimbar nem para receber.

Isso e visivel no log da Agencia 0. Na transferencia local, os dois eventos sao consecutivos
no mesmo arquivo:

```
TRANSFERENCIA_DEBITO   timestampLamport 3   (0 -> 3, valor 40)
TRANSFERENCIA_CREDITO  timestampLamport 4   (0 -> 3, valor 40)
```

Ja na transferencia entre agencias, os dois eventos estao em **arquivos diferentes**, gerados
por processos que nao compartilham memoria nem contador:

```
agencia-0:  TRANSFERENCIA_DEBITO           timestampLamport 5
            (envio da mensagem carimbou 6, via aoEnviar)
agencia-1:  TRANSFERENCIA_CREDITO_REMOTO   timestampLamport 7   timestampRecebido 6
```

A Agencia 1 estava no contador 1 e pulou para 7, porque `max(1, 6) + 1 = 7`. Sem a regra 3, ela
teria registrado o credito com timestamp 2, **menor** que o 5 do debito que o causou — e a linha
do tempo da Parte E mostraria o dinheiro chegando antes de sair.

**2. Reproduza a falha conhecida e observe o saldo da origem depois do erro. Ele foi revertido?
O que isso significa em termos de consistencia?**

Nao foi revertido. Derrubei a Agencia 1 (`kill -9` na porta 4001) e transferi 25 da conta 0 para
a conta 1. A API respondeu **502**:

```
{"erro":"Falha ao contatar a agencia de destino. Debito ja aplicado - inconsistencia conhecida (ver Sprint 4)."}
```

E o saldo da conta 0 caiu de 130 para **105** — os 25 sairam da origem e nunca chegaram ao
destino. O log da Agencia 0 registra a inconsistencia em vez de escode-la:

```
TRANSFERENCIA_DEBITO   timestampLamport 7   valor 25   saldoOrigem 105
TRANSFERENCIA_FALHOU   timestampLamport 9   valor 25   erro "Connection refused"   debitoRevertido false
```

Em termos de consistencia: o sistema perdeu a **atomicidade**. A transferencia deveria ser tudo
ou nada, e ficou pela metade — 25 reais deixaram de existir no somatorio do banco. Nenhuma
invariante local foi violada (a conta 0 nao ficou negativa, a Agencia 1 nao gravou nada errado),
mas a invariante **global** — a soma dos saldos das tres agencias e constante em qualquer
transferencia — quebrou. E o tipo de erro que nao aparece olhando uma agencia por vez.

Vale registrar por que o codigo nao simplesmente estorna no `catch`: **um timeout nao diz se a
operacao aconteceu**. Se a Agencia 1 tivesse recebido a mensagem, creditado a conta e caido
antes de responder, o estorno criaria dinheiro do nada — a conta 1 com o credito e a conta 0
com o valor de volta. Estornar as cegas troca "dinheiro sumiu" por "dinheiro duplicado", que e
pior. Por isso o sistema registra e para.

**3. Duas formas possiveis de corrigir isso no Sprint 4 (alto nivel).**

*a) Two-Phase Commit (2PC).* Um coordenador conduz a transferencia em duas fases. Na fase de
preparo, ele pergunta as duas agencias se conseguem executar sua parte e elas **reservam** o
valor sem efetiva-lo, respondendo "pronta" ou "abortar". So se todas responderem "pronta" ele
manda commit na segunda fase. Se qualquer uma falhar no preparo, todas recebem abort e a
reserva e liberada — nenhum saldo mudou de verdade. Ganha-se atomicidade real; o custo e que
as contas ficam bloqueadas durante o protocolo e que a queda do coordenador entre as fases
deixa os participantes travados esperando (o problema classico de bloqueio do 2PC).

*b) Saga com compensacao.* Em vez de bloquear, cada etapa e efetivada de imediato e cada uma
tem uma **operacao compensatoria** que desfaz seu efeito. A transferencia vira: debita na
origem; tenta creditar no destino; se o credito falhar em definitivo, executa a compensacao
"estorna o debito na origem". A diferenca para o estorno ingenuo do `catch` atual e que a saga
mantem estado persistente da transferencia e **reexecuta ate obter certeza**: ela reenvia o
credito enquanto nao souber o resultado, e so compensa quando confirmar que ele nao ocorreu.
Isso exige que o credito seja **idempotente** — identificado por um id unico de operacao, para
que o reenvio nao credite duas vezes. Nao ha bloqueio e o sistema tolera melhor a queda de um
no, mas existe uma janela em que o saldo esta visivelmente inconsistente (consistencia
eventual), o que num banco precisa ser uma decisao consciente, nao um acidente.

---

## Parte E — Linha do tempo unificada (secao 10.3)

### O que observei (tarefa, passo 3)

Rodei `mvn -q exec:java` depois de gerar operacoes quase simultaneas nas tres agencias. A
ferramenta encontrou **4 timestamps empatados entre agencias diferentes**. O par mais
interessante e o do **Lamport 6**:

```
Lamport 6:
  agencia-0  TRANSFERENCIA_CREDITO_REMOTO  hora de parede: 14:58:08.222747Z
  agencia-1  TRANSFERENCIA_CREDITO_REMOTO  hora de parede: 14:58:08.173053Z
```

Esses dois eventos **nao sao causalmente relacionados** — sao concorrentes. Cada um e a ponta
receptora de uma transferencia diferente: o da agencia-0 veio de uma mensagem da agencia-2
(conta 2 -> conta 3), e o da agencia-1 veio de uma mensagem da agencia-0 (conta 0 -> conta 1).
Nenhum dos dois influenciou o outro; nenhuma mensagem foi trocada entre eles. Cada um tem uma
cadeia causal propria, e as duas cadeias so por coincidencia chegaram ao numero 6:

```
agencia-2 debito (ts 3) -> envio (ts 4) -> agencia-0 recebe: max(5, 4) + 1 = 6
agencia-0 debito (ts 4) -> envio (ts 5) -> agencia-1 recebe: max(2, 5) + 1 = 6
```

O empate e o algoritmo funcionando como deveria: Lamport nao ordena eventos concorrentes
**porque nao existe ordem entre eles**. Inventar uma seria mentira.

**A ordem por hora de parede bate com a ordem por Lamport?** Nao. A ferramenta apontou **9
posicoes de divergencia** entre as duas ordenacoes. O caso mais claro:

```
agencia-1  DEPOSITO  Lamport 2  hora de parede 14:58:08.114267Z
agencia-0  DEPOSITO  Lamport 3  hora de parede 14:58:08.111877Z
```

O deposito da agencia-0 aconteceu **2,4 milissegundos antes** no relogio fisico, mas tem
timestamp de Lamport **maior**. As duas ordens discordam — e nenhuma das duas esta "errada",
porque os eventos sao concorrentes: nao ha fato do mundo que diga qual veio primeiro em termos
causais. O detalhe agravante e que isso aconteceu na **mesma maquina**, com o mesmo relogio
fisico. Em maquinas diferentes, com relogios derivando entre si, a hora de parede seria ainda
menos confiavel — e por isso ela existe no log so como campo de comparacao, e nenhuma decisao
do sistema a consulta.

### Perguntas

**1. Lamport garante que, se A causou B, entao timestamp(A) < timestamp(B), mas nao garante a
volta. O que isso significa na pratica ao ver dois eventos com timestamps diferentes?**

Significa que a implicacao so vale numa direcao, e nao dá para lê-la de tras para frente. Ver
`timestamp(A) < timestamp(B)` **nao** permite concluir que A influenciou B. Sao possiveis dois
mundos, indistinguiveis pelo numero:

- A realmente causou B (houve uma cadeia de eventos ou mensagens ligando um ao outro);
- A e B sao concorrentes e o numero menor de A e coincidencia de quantos eventos cada processo
  processou antes.

Na minha linha do tempo isso e literal: `agencia-1 DEPOSITO` (ts 2) e `agencia-0 DEPOSITO`
(ts 3) estao ordenados, mas um nao teve nada a ver com o outro — o de ts 3 ate aconteceu antes
no relogio fisico. Ou seja: a ordem que o log exibe e uma **linearizacao possivel**, nao a
historia real. Ela nunca contradiz a causalidade (essa garantia vale), mas acrescenta ordem
onde nao existia.

Na pratica, o que se pode afirmar com seguranca e a **contrapositiva**: se
`timestamp(A) >= timestamp(B)`, entao A com certeza **nao** causou B. Isso e util — serve para
descartar hipoteses de causalidade — mas e bem menos do que se costuma supor olhando a lista
ordenada.

**2. O relogio de Lamport, sozinho, bastaria para distinguir com certeza "A e B sao concorrentes"
de "A aconteceu antes de B"? Por que isso motiva o relogio vetorial do Sprint 2?**

Nao bastaria. Um empate (`timestamp(A) == timestamp(B)`) prova concorrencia, mas e o unico caso
em que o contador entrega essa informacao — e ele e raro. Nos meus dados, os dois depositos
concorrentes sairam com 2 e 3: numeros diferentes, sugerindo ordem, sendo concorrentes. Um
unico inteiro por processo **perde informacao** por construcao: ele resume "tudo o que eu ja
vi" em um numero so, e nao ha como recuperar de qual processo veio cada parte desse
conhecimento.

O relogio vetorial resolve exatamente isso guardando um contador **por processo** — cada
agencia carregaria algo como `[4, 2, 7]`, sabendo quantos eventos ja viu de cada uma das
outras. Com isso a comparacao vira elemento a elemento: `A -> B` se todo componente de A for
menor ou igual ao de B e pelo menos um for estritamente menor; e se cada vetor tiver um
componente maior que o do outro, os eventos sao **provadamente concorrentes**. A pergunta
"A e B sao concorrentes?" passa a ter resposta definitiva, e nao apenas quando ha empate.

O custo e o tamanho: em vez de um inteiro, cada mensagem e cada evento carregam N inteiros,
onde N e o numero de processos. Para 3 agencias e barato; para milhares de nos, nao. Essa troca
— precisao causal por tamanho de metadado — e a decisao que o Sprint 2 vai materializar.

---

## Parte F — Autenticacao JWT (secao 11.3)

### Decisoes de design (justificativas pedidas na secao 11.1)

**Formato das credenciais: login e senha, nao "numero da conta + senha".**
Uma pessoa pode ser dona de mais de uma conta — inclusive em agencias diferentes, ja que a
particao e por numero de conta e nao por dono. Amarrar a identidade ao numero da conta
obrigaria a um login por conta e quebraria assim que alguem tivesse duas. Com login proprio, a
identidade e da pessoa e as contas sao um atributo dela: o vinculo acontece na criacao da conta
(quem cria vira dono), e e esse vinculo que sustenta a autorizacao.

As senhas ficam guardadas com hash **BCrypt**, nunca em texto puro. Se a memoria do processo
vazar, o atacante nao ganha as senhas de graca. E o login responde a mesma mensagem
("Credenciais invalidas.") tanto para usuario inexistente quanto para senha errada — distinguir
os dois casos entregaria de graca a lista de logins validos do sistema.

**Expiracao: 15 minutos (900s), configuravel.**
Um JWT nao pode ser revogado antes de vencer — o servidor nao consulta nada para valida-lo, e e
justamente essa a vantagem dele. Logo, a expiracao e o unico limite real da janela de uso de um
token vazado. 15 minutos e o equilibrio entre seguranca e nao obrigar a pessoa a relogar toda
hora. O valor sai da propriedade `iceibank.jwt.expiracao-segundos`, o que permitiu testar o
cenario de token expirado com 5 segundos, sem esperar 15 minutos.

**Algoritmo: HMAC-SHA256 (simetrico).**
A mesma chave assina e verifica. Foi a escolha certa aqui porque as tres agencias sao do mesmo
dono, ja compartilham configuracao e qualquer uma precisa validar o token emitido por outra. Se
as agencias fossem de organizacoes diferentes, o correto seria um algoritmo assimetrico (RS256):
cada emissor guarda a chave privada e distribui apenas a publica, e ninguem consegue forjar
token em nome de outro. A agencia se recusa a subir se o segredo tiver menos de 32 caracteres —
HMAC-SHA256 exige 256 bits, e falhar na subida e melhor do que descobrir isso no primeiro login.

**A chamada entre agencias (`creditar-remoto`) carrega token — mas um token diferente.**
Essa era a decisao a justificar, e considerei tres caminhos:

1. *Deixar a rota aberta.* Descartado: seria o maior buraco do sistema. Qualquer um com acesso a
   rede poderia creditar qualquer conta em qualquer valor, sem autenticacao nenhuma — dinheiro
   de graca via `curl`.
2. *Repassar o token do usuario que iniciou a transferencia.* Descartado por dois motivos. O
   primeiro e conceitual: do lado da agencia de destino nao existe um usuario, existe um
   processo — a pessoa nem e cliente daquela agencia, e o dono da conta creditada normalmente e
   outra pessoa. O segundo e pratico: o token do usuario pode vencer no meio da operacao, e uma
   transferencia falharia por expiracao de credencial de terceiro.
3. *Token de servico proprio* — o que implementei. A agencia de origem emite um token com claim
   `tipo: SERVICO`, assinado com a mesma chave, valido por **60 segundos**: ele nasce, atravessa
   uma unica chamada e morre. A rota `/contas/{id}/creditar-remoto` exige `hasRole("SERVICO")`, e
   todas as outras exigem `hasRole("USUARIO")`.

O efeito e que as duas identidades ficam separadas de verdade, e isso e verificavel:

```
creditar-remoto SEM token                      -> 401
creditar-remoto com token de USUARIO valido    -> 403  (autenticado, mas sem permissao)
transferencia entre agencias (token de servico) -> 200
```

Um usuario legitimo nao consegue chamar a rota interna na mao para creditar a propria conta.

### Perguntas

**1. Qual a diferenca entre autenticacao e autorizacao? Sua implementacao verifica so uma das
duas? Um usuario autenticado consegue sacar de uma conta que nao e dele?**

**Autenticacao** responde "quem e voce" — e a validacao da assinatura do JWT, feita pelo
`JwtFiltro`, que coloca a identidade no contexto de seguranca. **Autorizacao** responde "voce
pode fazer isso" — e ela nao decorre da primeira: saber quem alguem e nao diz nada sobre o que
essa pessoa tem direito de fazer.

Implementei **as duas**, em duas camadas distintas:

- Autorizacao por *tipo de identidade*, no `SecurityConfig`: rota interna so aceita SERVICO,
  rotas de conta so aceitam USUARIO.
- Autorizacao por *propriedade do recurso*, no `ContextoDeSeguranca`: cada operacao sobre uma
  conta chama `exigirDonoDaConta(id)` antes de tocar no saldo.

Respondendo diretamente: **nao, um usuario autenticado nao consegue sacar de conta alheia**.
Testado — bruno, com token perfeitamente valido, tentando sacar da conta da ana:

```
POST /contas/0/sacar  Authorization: Bearer <token valido do bruno>
{"erro":"A conta 0 nao pertence ao usuario autenticado."}   [HTTP 403]
```

O 403 (e nao 401) e proposital e carrega significado: o token e valido, a pessoa esta
identificada — o que falta e permissao. Um 401 ali diria "faca login de novo", conselho inutil
para quem ja esta logado.

Uma decisao consciente: a autorizacao vale sobre a conta de **origem** da transferencia, nao
sobre a de destino. Transferir dinheiro para a conta de outra pessoa e o uso normal de um banco;
o que nao pode e *tirar* dinheiro de conta alheia.

**2. Por que o servidor nao precisa consultar um banco para validar a assinatura de um JWT? O
que isso implica sobre escalabilidade, comparado a guardar sessoes em memoria?**

Porque a validacao e um calculo, nao uma consulta. O token carrega o proprio conteudo
(`sub`, `exp`, `tipo`) e uma assinatura HMAC daquele conteudo. Para validar, o servidor
recalcula o HMAC com a chave que ja tem em memoria e compara: se bate, o conteudo nao foi
adulterado, porque nenhum atacante consegue produzir a assinatura correta sem a chave. Toda a
informacao necessaria viaja junto com a requisicao.

A implicacao pratica aparece exatamente neste projeto. Com sessao em memoria, o estado do login
moraria **dentro de um processo**: ana loga na Agencia 0, e a Agencia 1 nao faz ideia de quem
ela e. Para as tres agencias reconhecerem a mesma sessao seria preciso um armazenamento
compartilhado (um Redis, um banco) — mais uma peca de infraestrutura, mais uma consulta de rede
por requisicao, e um ponto unico de falha novo. Com JWT, basta as tres compartilharem a chave, e
elas ja compartilham. A configuracao do sistema e literalmente `SessionCreationPolicy.STATELESS`:
o servidor nao guarda nada entre requisicoes. Adicionar uma quarta agencia nao exige sincronizar
sessao com ninguem.

O custo dessa escolha e o outro lado da mesma moeda: como nada e consultado, nada pode ser
**revogado**. Um token roubado vale ate expirar, e nao ha "deslogar" de verdade — so esperar o
`exp`. Sistemas que precisam de revogacao imediata acabam reintroduzindo estado no servidor
(uma lista de tokens banidos), o que devolve parte do problema que o JWT veio resolver.

**3. O que aconteceria se a chave secreta usada para assinar o JWT vazasse?**

Seria comprometimento total do controle de acesso do sistema. Com a chave, qualquer um forja um
token valido para **qualquer** identidade, com **qualquer** validade — e as agencias nao teriam
como distinguir o forjado do legitimo, porque a unica prova que elas checam e a assinatura.
Concretamente, neste projeto o atacante poderia:

- emitir token como `ana` e esvaziar as contas dela, sem nunca saber a senha;
- emitir token com `tipo: SERVICO` e chamar `creditar-remoto` direto, creditando qualquer conta
  em qualquer valor — criando dinheiro do nada, ja que essa rota credita sem debitar ninguem;
- emitir tokens com expiracao de anos, garantindo acesso permanente.

O agravante e que **trocar as senhas nao resolveria**: a falha nao esta nas credenciais, esta na
prova de identidade. A unica reacao eficaz e trocar a chave, o que invalida de uma vez todos os
tokens em circulacao — inclusive os legitimos, derrubando todo mundo. Por isso, na configuracao,
o segredo vem de variavel de ambiente (`${JWT_SEGREDO:...}`) com um valor padrao apenas para o
ambiente local de desenvolvimento: em producao, chave em arquivo versionado no Git e um vazamento
esperando acontecer.

---

## Parte G — Frontend (secao 12.3)

### Decisoes de design (justificativas pedidas na secao 12)

**Tecnologia: HTML, CSS e JavaScript puro, sem framework.**
O requisito de plataforma era apenas "web". Escolhi sem framework por dois motivos praticos:
a pagina abre com duplo clique, sem `npm install`, sem servidor de desenvolvimento e sem etapa
de build — uma peca a menos para falhar na hora da apresentacao; e a separacao MVC fica visivel
no codigo, em tres arquivos, em vez de escondida atras das convencoes de um framework.

Uma consequencia dessa escolha: os scripts sao classicos, e nao modulos ES (`type="module"`).
Modulos ES sao bloqueados pelo navegador quando a pagina vem de `file://`, o que obrigaria a
subir um servidor HTTP so para abrir a tela. Isso tambem exigiu liberar CORS no backend, porque
uma pagina aberta por `file://` chega a API com `Origin: null`.

**Onde o token e guardado: `localStorage`.**
E o que faz a sessao sobreviver ao F5 — sem isso, recarregar a pagina exigiria novo login. A
limitacao e conhecida e vale registrar: `localStorage` e legivel por qualquer script da mesma
origem, entao um XSS rouba o token. A alternativa mais segura seria um cookie `HttpOnly`, que o
JavaScript nao enxerga, mas ai o backend precisaria emitir e ler cookie, e a API deixaria de ser
puramente stateless via cabecalho `Authorization`.

**Como o frontend aponta para as 3 agencias:** a tela de login tem um seletor de agencia de
entrada, e a agencia escolhida e guardada junto com o token. O rodape de cada opcao lembra a
particao (`contas 0, 3, 6...`), e antes de abrir uma conta o proprio frontend refaz o calculo
`id % 3` e avisa se o numero pertence a outra agencia — economiza uma requisicao e explica o
motivo, em vez de deixar a pessoa levar um 400 sem contexto.

### Perguntas

**1. Como o frontend "lembra" de reenviar o token em cada requisicao depois do login?**

Ele nao lembra em cada tela: existe **um unico ponto de saida** para a rede. Toda chamada a API
passa pela funcao `requisitar()` do `model.js`, e e la, num lugar so, que o cabecalho e anexado:

```javascript
if (estado.token) {
  opcoes.headers['Authorization'] = 'Bearer ' + estado.token;
}
```

Os metodos publicos do Model (`listarContas`, `depositar`, `sacar`, `transferir`...) sao todos
casca fina sobre essa funcao. O efeito pratico e que nenhum botao da tela sabe que existe um
token — nao ha como esquecer de mandar o cabecalho em uma tela nova, porque nenhuma tela monta
requisicao por conta propria. O token em si vem do `localStorage`, carregado na abertura da
pagina por `carregarSessaoSalva()`.

**2. Se o token expirar no meio de uma operacao, o que acontece? A interface avisa?**

Avisa, e com o motivo correto. Todo erro de API converge para a funcao `tratarErro()` do
`controller.js`, que trata o 401 de forma diferente dos demais:

```javascript
if (erro.status === 401) {
  Model.encerrarSessao();
  View.mostrarTelaLogin();
  View.mostrarMensagem('Sua sessao expirou (o token JWT tem validade limitada). Entre novamente.', 'aviso');
  return;
}
```

Fiz assim porque mostrar apenas "nao autorizado" e deixar a pessoa na tela seria pior do que
inutil: ela continuaria clicando em botoes que nunca mais funcionariam, sem entender por que.
Encerrar a sessao e voltar ao login torna o proximo passo obvio. Os outros status tem tratamento
proprio: **403** mostra a mensagem da API (a conta nao e sua), e **502** — a falha conhecida da
Parte D — alem de mostrar o erro, **recarrega os saldos**, para a pessoa ver com os proprios
olhos que o debito saiu e nao voltou.

Nenhum erro morre no console: a faixa de mensagens no topo da pagina e o unico destino de
qualquer falha, inclusive a de agencia fora do ar. Nesse caso especifico, o `fetch` rejeita com
"Failed to fetch", que nao diz nada a quem esta usando o sistema, entao o Model traduz para
"Nao foi possivel falar com a Agencia 1 (http://localhost:4001). Ela esta no ar?".

**3. Onde estao o M, o V e o C no seu frontend? Eles existem de forma clara?**

Existem, em tres arquivos com fronteiras que da para verificar lendo os `import`... ou melhor,
nesse caso, lendo o que cada arquivo **nao** faz:

| Camada | Arquivo | Responsabilidade | O que nao faz |
|---|---|---|---|
| **Model** | `js/model.js` | estado da sessao (token, usuario, agencia) e acesso a API | nunca toca no DOM |
| **View** | `js/view.js` | desenha a tela e le os campos | nunca chama `fetch` |
| **Controller** | `js/controller.js` | responde aos eventos, orquestra Model e View, trata erros | nao monta HTML nem faz requisicao |

O teste que uso para saber se a separacao e real: `model.js` nao contem nenhuma ocorrencia de
`document`, e `view.js` nao contem nenhuma de `fetch`. Se o ICEIBank ganhasse outra interface, o
Model seria reaproveitado inteiro.

Sendo honesto sobre onde o padrao fica menos puro: a comunicacao e de mao unica, do Controller
para a View. Nao ha observadores nem binding — quando um saldo muda, e o Controller que chama
`atualizarContas()` explicitamente. Num MVC classico, a View observaria o Model e se atualizaria
sozinha. Para o tamanho desta tela, achei que a indirecao de um sistema de eventos custaria mais
clareza do que traria: com sete acoes possiveis, redesenhar explicitamente e mais facil de seguir
do que rastrear quem escuta o que.

---

## Funcionalidade adicional: limite por operacao (secao 2.1)

**O que faz.** Nenhum saque pode passar de R$ 1.000,00 por operacao, e nenhuma transferencia
pode passar de R$ 5.000,00. Os dois tetos sao configuraveis por agencia
(`iceibank.limites.saque` e `iceibank.limites.transferencia`, sobrescritiveis por variavel de
ambiente), e uma rota nova, `GET /limites`, informa a regra vigente — o frontend a consulta
logo apos o login e exibe o teto na tela, para a pessoa conhecer a regra antes de tentar.

**Por que escolhi essa.** Limite por operacao e a defesa que um banco tem contra o dano de uma
credencial comprometida. Ele conversa diretamente com a Parte F: o JWT responde "quem e voce",
a autorizacao responde "esta conta e sua", e o limite responde **"mesmo sendo sua, nao tudo de
uma vez"**. As tres camadas juntas mostram que autenticacao sozinha nao e controle de risco.

**Tres decisoes de projeto que valem explicar:**

*Deposito nao tem limite.* Limite de operacao existe para conter **saida** de dinheiro; depositar
na propria conta nao causa perda a ninguem. Bancos reais seguem a mesma logica.

*O limite e checado ANTES do saldo.* Uma tentativa de sacar 20.000 de uma conta com 39.200 e
recusada por violar o limite, e nao por falta de saldo. A ordem importa porque a mensagem muda o
que a pessoa faz em seguida: "pedir aumento de limite" e um caminho, "depositar dinheiro" e
outro — e a segunda mensagem seria simplesmente falsa aqui, ja que o saldo dava.

*A recusa vai para o log de eventos, com timestamp de Lamport.* Os tipos `SAQUE_RECUSADO_LIMITE`
e `TRANSFERENCIA_RECUSADA_LIMITE` entram no mesmo `.jsonl` das demais operacoes e aparecem na
linha do tempo unificada. Uma sequencia de recusas por limite e exatamente o rastro que uma
tentativa de fraude deixaria, e ela ficaria invisivel se o sistema so respondesse 400 e
esquecesse o ocorrido.

**Evidencia de teste** (`evidencias/sprint1/funcionalidade-adicional.png`):

```
GET /limites                          -> {"limitePorSaque":1000,"limitePorTransferencia":5000,...}
deposito de 40000                     -> 200  (deposito nao tem limite)
saque de 1000    (exatamente o teto)  -> 200  (o limite e o maximo permitido, nao o primeiro proibido)
saque de 1000.01 (um centavo acima)   -> 400  "Valor acima do limite por saque (maximo 1000)."
saque de 20000   (com saldo de sobra) -> 400  recusa por LIMITE, nao por saldo
transferencia de 6000                 -> 400  "Valor acima do limite por transferencia (maximo 5000)."
saldo apos as recusas                 -> intacto: nenhuma operacao recusada mexeu no saldo
```

Cobertos tambem por 4 testes automatizados em `LimitesConfigTest`, incluindo o caso de borda que
mais erra na pratica: o valor **exatamente igual** ao limite, que deve passar.

---

# ICEIBank — Sprint 2: respostas e decisoes de projeto

## Parte B — Relogio vetorial (secao 6.4)

**1. O que acontece com o vetor ao crescer de 3 para 10 agencias?**

Cada vetor passa de 3 para 10 posicoes. O custo de armazenamento, envio e comparacao cresce
linearmente com o numero de agencias: O(n). Para 10 agencias isso ainda e pequeno, mas em um
sistema com milhares de participantes o metadado acompanha cada mensagem e cada evento, podendo
ficar caro. O beneficio desse custo e manter a informacao necessaria para provar causalidade ou
concorrencia, algo que um unico contador nao consegue fazer.

**2. Relacao entre `V1 = [3, 1, 0]` e `V2 = [3, 2, 0]`.**

`V1` aconteceu antes de `V2`. Comparando cada posicao: `3 <= 3`, `1 <= 2` e `0 <= 0`, com pelo
menos uma desigualdade estrita. Portanto, `V1 < V2` na ordem vetorial.

**3. Relacao entre `V1 = [3, 1, 0]` e `V2 = [1, 3, 0]`.**

Os eventos sao concorrentes. `V1` e maior na primeira posicao (`3 > 1`), enquanto `V2` e maior
na segunda (`3 > 1`). Nenhum vetor e menor ou igual ao outro em todas as posicoes, portanto nao
existe evidencia de que um tenha causado o outro.

## Parte C — Publish/Subscribe (secao 7.5)

**1. O que acontece quando a Agencia 1 volta?**

O RabbitMQ entrega a mensagem que ficou retida na fila duravel. Entretanto, reiniciar a agencia
apaga suas contas, pois elas continuam apenas em memoria. O consumidor recebe e incorpora o vetor
da mensagem, mas nao encontra a conta de destino. Ele registra `CREDITO_REMOTO_FALHOU`, rejeita a
mensagem sem reenfileirar na fila principal e o RabbitMQ a encaminha para
`fila-agencia-1.nao-processadas`. A mensageria entregou corretamente; o credito falhou por falta
de persistencia do estado da aplicacao. No teste real, a Agencia 0 publicou R$ 50 com vetor de
envio `[5, 0, 0]`. Quando a Agencia 1 voltou, registrou a falha com vetor `[5, 1, 0]`, e o
LavinMQ Manager mostrou `Ready: 1` na fila de nao processadas.

**2. O que melhorou em relacao ao Sprint 1 e o que continua aberto?**

No Sprint 1, a origem dependia da Agencia 1 responder naquele instante. Com mensageria, a origem
publica mesmo sem consumidor ativo, e o broker preserva a mensagem ate a agencia voltar. Isso
remove o acoplamento temporal entre as agencias. Ainda nao ha atomicidade nem persistencia das
contas: publicar com sucesso nao significa que o credito foi aplicado, e o debito pode continuar
sem credito correspondente. A fila de nao processadas preserva a falha para analise, mas nao
corrige automaticamente o saldo.

No caminho feliz observado, o debito de R$ 100 foi registrado na Agencia 0 com vetor `[2, 0, 0]`,
o envio carregou `[3, 0, 0]` e o credito na Agencia 1 ficou com `[3, 2, 0]`. Os saldos passaram
de R$ 1.000 para R$ 900 na origem e de R$ 500 para R$ 600 no destino.

**3. O consumidor nao validar JWT e um problema?**

O consumidor nao recebe uma requisicao HTTP, portanto JWT nao e o mecanismo adequado nessa
fronteira. A seguranca depende das credenciais e permissoes do RabbitMQ: somente produtores
autorizados devem conseguir publicar na exchange. No ambiente atual, quem obtiver a URL completa
do CloudAMQP consegue tentar publicar eventos, por isso ela fica apenas na variavel de ambiente e
nunca no repositorio. Em producao, cada servico deveria ter usuario proprio e permissoes minimas
de publicacao e consumo.

## Parte D — Linha do tempo causal (secao 8.3)

**1. O que torna a comparacao confiavel?**

Cada posicao registra quanto um processo conhece sobre uma agencia especifica. Se todos os
componentes de A sao menores ou iguais aos de B, B conhece toda a historia representada por A e
possivelmente mais: A aconteceu antes de B. Se A e maior em uma posicao e B e maior em outra,
nenhum contem o conhecimento completo do outro, provando concorrencia. O contador de Lamport
perdia a origem desse conhecimento ao resumir tudo em um numero.

**2. Exemplo de par concorrente.**

No teste final, um deposito na Agencia 0 recebeu vetor `[6, 0, 0]` e um deposito independente na
Agencia 2 recebeu `[0, 0, 2]`. Eles sao concorrentes: o primeiro vetor e maior na posicao 0 e o
segundo e maior na posicao 2. Nenhuma das operacoes enviou mensagem para a outra, portanto nao ha
relacao de causa e efeito. O resultado aparece em `evidencias/sprint2/linha-do-tempo-causal.png`.

**3. O custo O(n²) seria um problema em escala?**

Sim. Um milhao de eventos produziria aproximadamente 500 bilhoes de pares. Em um sistema real,
a analise poderia ser limitada por janela de tempo, agencia ou tipo de evento; processada em
lotes; ou substituida por indices e estruturas que mantenham apenas uma fronteira causal, em vez
de comparar todo evento historico com todos os demais. Para o volume didatico do ICEIBank, a
comparacao completa deixa o algoritmo mais simples de verificar.

## Funcionalidade adicional da Sprint 2 — fila de nao processadas

A fila principal de cada agencia aponta para a exchange `iceibank.eventos.dlx`. Quando uma
mensagem nao pode ser processada — por exemplo, porque a conta em memoria desapareceu depois de
um reinicio — o consumidor registra o motivo e rejeita sem reenfileirar. O RabbitMQ move o evento
para `fila-agencia-<id>.nao-processadas`.

Essa decisao evita dois problemas: perder definitivamente o evento e repetir a mesma mensagem em
um ciclo infinito. A fila preserva o identificador da transferencia, contas, valor, origem e vetor
causal para investigacao ou reprocessamento posterior. Ela melhora a observabilidade, mas nao e
uma solucao de atomicidade: decidir se o debito deve ser compensado continua exigindo o protocolo
distribuido previsto para a Sprint 4.

No teste de resiliência, a fila `fila-agencia-1.nao-processadas` terminou com uma mensagem pronta
e nenhum consumidor, conforme `evidencias/sprint2/funcionalidade-adicional.png`.

# ICEIBank — Sprint 3

## Declaração de uso de IA

O OpenAI Codex foi usado para implementar e revisar o backend Java, o cliente Flutter, os testes e esta documentação. As observações abaixo distinguem resultados executados de comportamentos esperados. Os commits refletem a ordem de implementação desta sessão.

## 5.5 — Mensagens de eleição e coordenador

1. Por convenção, o maior ID tem prioridade: cada candidato pergunta aos IDs maiores e só se declara líder se nenhum deles confirmar que está ativo. A regra poderia ser invertida para eleger o menor, desde que todas as agências invertessem também quem consulta quem e quais anúncios aceitam.
2. Declarações provisórias são possíveis na subida. A agência 0 pode consultar 1 e 2 antes que os servidores delas aceitem conexões e declarar a própria liderança. Quando 2 sobe, elege a si mesma e anuncia seu ID. O problema seria o sistema continuar com líderes divergentes depois de estabilizar. No teste com três instâncias do serviço e transporte em memória, a subida escalonada produziu 0 → 1 → 2. Ao retirar a agência 2, o heartbeat fez as restantes convergirem para 1.
3. Sim. Na rede do laboratório, uma rota aberta simplifica a comunicação interna. Se exposta, permite que chamadas externas provoquem tráfego, avancem o relógio e até forjem anúncios de liderança. Um sistema real deve restringir a rede interna e autenticar as mensagens entre agências. A API bancária continua exigindo JWT e validação de titularidade.

## 6.4 — Heartbeat e failover

1. Com 100 ms, uma agência acordaria cerca de dez vezes por segundo, aumentando as chamadas e o custo de rede e processamento. Com 60 s, a líder pode cair logo após uma consulta e demorar aproximadamente um minuto para ser detectada, além do tempo da eleição. Aqui o heartbeat tem pausa de três segundos entre verificações e timeout de um segundo por requisição.
2. Recuperar a liderança para o maior ID é coerente com Bully. Se a líder também coordenasse transações em produção, uma troca no meio de uma operação poderia deixar participantes sem saber se deveriam confirmar ou desfazer a operação. Neste sprint a líder é informativa. Coordenação de transações exigiria mecanismos adicionais, como épocas de liderança e recuperação do estado da operação.
3. Uma resposta acima de um segundo pode ser interpretada como falha. Isso pode gerar uma eleição desnecessária ou uma líder provisória com ID mais baixo. Quando a rede volta a responder, uma nova consulta ou anúncio permite convergir.

## 7.3 — Histórico de liderança

1. O script lê os eventos JSONL das agências, filtra os cinco tipos do Bully e ordena por horário físico para a demonstração. A primeira declaração é a eleição inicial. Cada declaração posterior com ID diferente conta como troca. Em uma subida com 2 já acessível pode haver zero trocas antes de estabilizar. Na subida escalonada do teste com transporte em memória houve duas, na sequência 0 → 1 → 2. O número da rodada com três processos depende da ordem em que esses processos passam a aceitar HTTP. Cada eleição provisória gera requisições, atualizações de relógio e gravações no log. Horários físicos em computadores diferentes dependem da sincronização dos relógios.

## 8.3 — Flutter

1. Um timer dispara a consulta a cada três segundos, sem sobrepor uma rodada anterior. O painel reage em poucos segundos e evita consultar dezenas de vezes por segundo. Uma estratégia adaptativa em segundo plano poderia reduzir o consumo de rede e bateria.
2. O app consulta as três agências em paralelo e considera as respostas válidas da rodada. Se houver duas que se declaram líderes, apresenta a de maior ID. Se nenhuma líder se confirmar, mostra que aguarda a eleição. A próxima rodada costuma resolver a divergência transitória. O painel é informativo para o cliente.
3. Foram reaproveitados a API REST, o JWT, a regra `id % 3` para localizar a agência e a separação entre tela e lógica bancária. No Flutter, formulários, troca de estado e chamadas periódicas são componentes do app. Em mobile, o saldo e a fila persistem localmente, e a interface distingue saldo provisório de saldo confirmado.

## 9.6 — Sincronização no backend

1. Dois eventos podem deixar o saldo final igual ao inicial, por exemplo um depósito de 20 seguido de um saque de 20. O vetor avança mesmo nesse caso. Também registra informação recebida de outras agências nas outras posições. Como a ação só pode prosseguir com vetor igual, a rota compara todas as posições.
2. O relógio é da agência. Operações de outras contas, mensagens recebidas e eventos de liderança podem invalidar um vetor mesmo que a conta em questão não tenha mudado. Para granularidade por conta, cada alteração, incluindo crédito remoto, precisaria avançar a revisão da conta afetada. Operações com várias contas precisariam considerar as revisões de todas as envolvidas.
3. O Flutter guarda o saldo e vetor reais enviados no 409, suspende a fila daquela conta e mostra a mensagem. A pessoa pode descartar a fila e registrar novamente a operação de acordo com o saldo confirmado. Reenviar com o novo vetor automaticamente poderia aplicar um saque que já não faz sentido.

**Resultado reproduzido com Spring MockMvc.** Uma conta com saldo 100 e vetor `[1,0,0]` recebeu depósito de 25. A sincronização com o vetor antigo retornou 409 com saldo 125 e vetor `[2,0,0]`. Com o vetor atualizado, o depósito de 10 resultou em 135. A repetição com o mesmo identificador manteve o saldo 135. A mesma rota respondeu 401 sem JWT.

## 10.3 — Offline-first no Flutter

1. Escolhi um arquivo JSON por usuário no diretório privado do app, localizado com `path_provider`. O conjunto de dados é pequeno e a fila e o cache da conta podem ser gravados juntos por substituição do arquivo temporário. A versão web usa armazenamento local do navegador. SQLite via `sqflite` serviria para consultas e transações mais complexas. Hive seria outra opção para guardar objetos por chave.
2. O comportamento implementado para 409 é mostrar **Sincronização bloqueada**, o erro associado ao lançamento e o **Saldo confirmado pela agência**. A captura de teste com API simulada mostra esse estado. Os lançamentos continuam visíveis até a pessoa decidir descartar a fila. A UI deixa de somar lançamentos dessa fila ao saldo exibido enquanto ela está bloqueada.
3. Um saldo provisório pode levar a pessoa a presumir que o dinheiro já está disponível ou que um saque já foi aceito. A interface identifica o saldo como provisório, lista os lançamentos pendentes e restaura a visão de saldo confirmado em caso de conflito. Transferências exigem conexão. O identificador de cada depósito ou saque também impede reaplicação se a resposta da agência se perder e o app reenviar, enquanto o processo da agência mantiver seu estado em memória.

## Funcionalidade adicional — Indicador de agências ativas

O cartão de liderança mostra as três agências como **Ativa** ou **Sem resposta**, com base nas respostas HTTP da rodada mais recente. Isso permite observar a perda de uma seguidora, mesmo sem troca de líder. A demonstração consiste em manter a agência 2 como líder, derrubar a agência 0 e observar somente o indicador da agência 0 mudar. O recurso está no commit `feat(mobile): show which agencies are reachable`.


# ICEIBank — Sprint 4

## Declaração de uso de IA

Utilizei o OpenAI Codex para apoiar a implementação Java, os testes e a documentação desta etapa.
Os resultados de execução ficam em `evidencias/sprint4/`. O README reúne o checklist final
e os limites da validação executada.

## Parte A — Persistência, containers e segurança interna

1. **Temporário e renomeação.** Sobrescrever o arquivo definitivo pode deixá-lo vazio ou com
   apenas parte do JSON se o processo cair. Primeiro escrevemos todo o temporário e forçamos
   a gravação com `fsync` (`FileChannel.force(true)` no Java). A renomeação atômica troca o
   arquivo completo pelo anterior. Uma queda antes da troca mantém a última versão válida.
   Isso pressupõe um sistema de arquivos que suporte a troca atômica no mesmo volume.

2. **Volume e promessa do participante.** Sem um volume, recriar o container perde seu arquivo
   de estado e as contas voltam vazias. O participante também esqueceria reservas e votos SIM.
   Poderia liberar e gastar dinheiro que já prometeu debitar, enquanto a coordenadora manda
   confirmar e outra agência credita o destino. Por isso saldo, reserva e participação precisam
   ser persistidos juntos antes do voto. Reiniciar o mesmo container pode preservar sua camada
   gravável; remover e recriar esse container é que demonstra a necessidade do volume.

3. **Vetor após reinício.** Considere um evento A na agência 0 com vetor `[5,0,0]`. Após reiniciar,
   um evento B posterior nessa agência recebe `[1,0,0]`. Comparar só esses vetores indicaria B
   antes de A, embora A tenha ocorrido primeiro. A correção simples é salvar também o vetor
   no estado durável e restaurá-lo antes de atender requisições. Nesta entrega ele continua
   reiniciando em zero, conforme a limitação pedida pelo roteiro.

4. **Limites do segredo compartilhado.** O token impede chamadas de quem não conhece o segredo,
   mas não identifica qual agência enviou a mensagem. Uma agência comprometida pode se passar
   por outra. HTTP também não protege o token em trânsito. TLS mútuo permite autenticar cada
   agência por certificado e criptografar a conexão. Uma rede privada e regras de acesso reduzem
   quem alcança as rotas. Rotação e segredos distintos por identidade também melhoram o controle.

## Funcionalidade adicional — Endpoint de saúde

`GET /saude` é público e retorna o estado da API e o ID da agência. O healthcheck do Docker
Compose consulta essa rota na porta de cada agência. Ele informa que a API responde, sem
prometer que a mensageria ou o protocolo distribuído estão funcionando. A implementação da
rota está no commit `14a8282`; a integração com os containers pertence à Parte A.
A captura `evidencias/sprint4/funcionalidade-adicional.png` mostra as três respostas HTTP 200
e o estado saudável do Compose na conferência final.


## Parte B — Participante do 2PC

1. **Promessa antes do SIM.** A coordenadora pode decidir COMMIT assim que recebe os votos.
   Se o participante respondesse SIM antes de gravar e caísse nesse intervalo, voltaria sem
   lembrar a operação nem sua reserva. O destino poderia receber o crédito sem que a origem
   conseguisse cumprir o débito. A promessa precisa estar em disco antes da resposta.

2. **Idempotência.** Repetir o preparo com os mesmos dados não cria outra reserva. Repetir
   COMMIT não debita nem credita outra vez, e repetir ABORT não libera a reserva duas vezes.
   Uma resposta pode se perder depois de a operação ter sido aplicada; nesse caso a coordenadora
   precisa reenviar a mensagem. Por isso não podemos presumir que uma requisição chega só uma vez.
   A implementação também recusa reutilizar um ID com dados diferentes e decisões contraditórias.

3. **Timeout não é decisão.** Após o voto SIM, a coordenadora pode ter gravado COMMIT e enviado
   a decisão ao outro participante. Abortar sozinho por demora deixaria um lado confirmado
   e outro desfeito. O participante mantém a reserva e consulta a coordenadora original até
   obter a decisão. Essa espera é o bloqueio conhecido do 2PC.

4. **Reserva na fase 1.** Reservar mantém o saldo contábil e impede que o mesmo valor seja gasto
   enquanto a transferência está pendente. Por exemplo, com saldo 100, duas transferências
   concorrentes de 80 não podem votar SIM juntas: a primeira reserva 80 e a segunda encontra
   apenas 20 disponíveis. Sem reserva, ambas leriam 100 e prometeriam um total de 160.
   Debitar de imediato também criaria um efeito financeiro antes da decisão e exigiria desfazê-lo
   no ABORT. Aqui o débito efetivo ocorre somente no COMMIT.

A chave `txId:tipo` distingue os dois papéis quando origem e destino pertencem à mesma agência.
Saldo, reserva, estado da participação e decisão final são gravados no mesmo arquivo atômico.
A injeção de falhas tem um marcador durável para não repetir a queda a cada reinício.
Nos testes unitários o encerramento é substituído por uma função controlada; os cenários
com quedas reais do processo foram executados e estão documentados na Parte D.


## Parte C — Coordenadora, decisão e recuperação

1. **Decisão antes da entrega.** Se a coordenadora enviasse COMMIT antes de gravá-lo, um
   participante poderia aplicar a operação e a coordenadora cair sem lembrar da decisão.
   Na recuperação, ela presumiria ABORT e deixaria os dois lados com decisões incompatíveis.
   Gravar primeiro garante que o reinício preserve a decisão que os participantes receberam.

2. **Aborto presumido.** Uma transação que ficou PREPARANDO não recebeu uma decisão final.
   Como nenhum COMMIT pode ser comunicado antes da gravação durável, é seguro decidir ABORT
   ao recuperar essa fase. Presumir COMMIT seria inseguro: algum participante pode ter votado
   NAO ou nem ter preparado a operação. O raciocínio depende de preservar o disco da coordenadora;
   perder seu histórico não equivale a uma queda com recuperação pelo volume.

3. **Coordenadora também participante.** Não há impedimento. Os papéis são separados: a
   coordenadora guarda a decisão e o participante guarda a promessa e aplica saldo/reserva.
   As chamadas HTTP acontecem sem segurar o bloqueio do banco; assim uma agência consegue
   atender o próprio preparo e decisão em outra thread. O teste em containers inclui origem
   na agência 0 e crédito na líder 2. Quando as duas contas estão na mesma agência, as chaves
   `txId:DEBITO` e `txId:CREDITO` distinguem os papéis e a decisão é aplicada numa única escrita.

4. **Garantia e custo.** No Sprint 2, a origem podia ser debitada sem que o crédito fosse
   publicado ou aplicado. O 2PC registra uma decisão única e durável: todas as operações
   preparadas devem aplicar COMMIT ou liberar suas reservas no ABORT. A entrega pode demorar,
   então uma consulta durante a recuperação ainda pode observar efeitos pendentes. O custo
   são duas fases de comunicação, gravações em disco, reservas e dependência da coordenadora.
   Se ela estiver indisponível, os participantes preparados podem bloquear, reduzindo disponibilidade.

Na API, 200 informa COMMIT e 422 informa ABORT. Uma falha de conexão não permite afirmar
que nada foi aplicado: o COMMIT pode já estar em disco. A mensagem orienta consultar os saldos
antes de repetir. A transferência pública continua exigindo JWT e autorização sobre a origem.
O Flutter recebeu somente o ajuste necessário de prazo e mensagem de resultado incerto;
as alterações que já estavam pendentes no aplicativo foram preservadas.


## Parte D — Testes reais de falha (2026-12-06)

Os cenários foram executados em containers reais com `scripts/verificar-parte-d.py`.
Cada cenário criou contas próprias com saldo inicial de 1000 na origem e 0 no destino.
A soma global inclui **todas as contas das três agências**, lidas dos volumes em modo somente
leitura, inclusive quando uma agência estava parada. As verificações finais aguardaram
CONCLUIDA e ausência de participações PREPARADAS.

| Cenário | HTTP observado | Decisão final | Soma global antes → depois | Reserva final |
|---|---|---|---|---|
| 1 | 422 | ABORT | 12845 → 12845 | 0 |
| 2 | 422 | ABORT | 13845 → 13845 | 0 |
| 3 | 503 | ABORT | 14845 → 14845 | 0 |
| 4 | 503 | COMMIT | 15845 → 15845 | 0 |
| 5 | 503 | ABORT | 17845 → 17845 | 0 |

As somas mudam **entre** cenários porque cada preparação cria e financia novas contas de teste.
O total de cada linha é comparado com ele mesmo antes/depois da transferência. A tentativa
inicial do cenário 5 também foi preservada e criou suas próprias contas.

### Cenário 1 — Participante fora do ar na fase 1

**Ação:** parar a agência 1, transferir 100 da agência 0 para ela e depois iniciá-la novamente.
**Esperado:** falta de voto produz ABORT e libera a reserva da origem.
**Observado:** HTTP 422 com ABORT; a agência 1 ficou pendente de confirmação até voltar.
A reentrega concluiu a transação. Origem/destino terminaram em 1000/0, sem reserva.
A conexão recusada pode produzir a falha de voto antes de esgotar o timeout completo.

Eventos extraídos dos logs (timestamps originais em UTC):

```text
2026-12-06T13:30:45.920906127Z agencia-2 2PC_VOTO_TIMEOUT txId=a8c305a5-0315-42fb-b38d-8780bf9599ee
2026-12-06T13:30:45.929770793Z agencia-0 2PC_ABORT_APLICADO txId=a8c305a5-0315-42fb-b38d-8780bf9599ee
2026-12-06T13:30:56.713529174Z agencia-2 2PC_CONCLUIDA txId=a8c305a5-0315-42fb-b38d-8780bf9599ee
```

### Cenário 2 — Participante cai após gravar SIM

**Ação:** configurar `participante-apos-votar` na agência 0 e enviar o pedido pela líder 2,
que permaneceu disponível para devolver a resposta ao cliente.
**Esperado:** a promessa sobrevive, mas o voto não chega; a coordenadora decide ABORT.
**Observado:** HTTP 422; a origem reiniciou automaticamente, consultou a coordenadora e
registrou `2PC_RESOLVIDA_POR_CONSULTA`. Os saldos finais foram 1000/0 e a reserva voltou a zero.

```text
2026-12-06T13:31:53.554019255Z agencia-1 2PC_VOTO_SIM txId=73be6793-d6f3-49d4-aed7-f9afab79e67f
2026-12-06T13:31:53.555651089Z agencia-0 2PC_VOTO_SIM txId=73be6793-d6f3-49d4-aed7-f9afab79e67f
2026-12-06T13:31:55.546070340Z agencia-2 2PC_DECISAO_ABORT txId=73be6793-d6f3-49d4-aed7-f9afab79e67f
2026-12-06T13:32:34.635027302Z agencia-0 2PC_RESOLVIDA_POR_CONSULTA txId=73be6793-d6f3-49d4-aed7-f9afab79e67f
```

Evidência visual: `evidencias/sprint4/falha-participante.png`.

### Cenário 3 — Coordenadora cai antes da decisão

**Ação:** configurar `coordenador-antes-de-decidir` na líder 2 e iniciar o pedido na agência 0.
**Esperado:** participantes preparados aguardam; a recuperação decide ABORT por aborto presumido.
**Observado:** o cliente recebeu 503. A líder voltou, registrou `2PC_ABORTO_PRESUMIDO` e
reentregou ABORT. Origem/destino permaneceram em 1000/0 e todas as reservas foram liberadas.
Nesta execução a reentrega venceu a consulta periódica dos participantes; por isso o caminho
final não gerou `2PC_RESOLVIDA_POR_CONSULTA`. As duas formas entregam a mesma decisão durável.

```text
2026-12-06T13:33:49.346190462Z agencia-1 2PC_BLOQUEADA_AGUARDANDO_COORDENADOR txId=dd771c7e-c358-48e3-8212-9485cc1170e8
2026-12-06T13:33:51.017043171Z agencia-0 2PC_BLOQUEADA_AGUARDANDO_COORDENADOR txId=dd771c7e-c358-48e3-8212-9485cc1170e8
2026-12-06T13:34:27.875700549Z agencia-2 2PC_ABORTO_PRESUMIDO txId=dd771c7e-c358-48e3-8212-9485cc1170e8
2026-12-06T13:34:28.438557591Z agencia-1 2PC_ABORT_APLICADO txId=dd771c7e-c358-48e3-8212-9485cc1170e8
2026-12-06T13:34:28.443853174Z agencia-0 2PC_ABORT_APLICADO txId=dd771c7e-c358-48e3-8212-9485cc1170e8
```

Evidência visual: `evidencias/sprint4/falha-coordenador.png`.

### Cenário 4 — Coordenadora cai após decidir COMMIT

**Ação:** configurar `coordenador-apos-decidir` na líder 2 e iniciar o pedido pela agência 0.
**Esperado:** a decisão já está em disco e deve ser entregue após a recuperação.
**Observado:** o cliente recebeu 503, mas a líder reiniciou e entregou COMMIT. Os saldos
terminaram em 900/100, mantendo o total global e sem reservas. O erro HTTP não significou ABORT.

```text
2026-12-06T13:34:44.852854668Z agencia-2 2PC_DECISAO_COMMIT txId=d7ad0232-0097-4931-8467-3fc2fb732ba6
2026-12-06T13:35:25.855610090Z agencia-0 2PC_COMMIT_APLICADO txId=d7ad0232-0097-4931-8467-3fc2fb732ba6
2026-12-06T13:35:25.856839423Z agencia-1 2PC_COMMIT_APLICADO txId=d7ad0232-0097-4931-8467-3fc2fb732ba6
2026-12-06T13:35:25.882749382Z agencia-2 2PC_CONCLUIDA txId=d7ad0232-0097-4931-8467-3fc2fb732ba6
```

### Cenário 5 — Bloqueio enquanto a coordenadora não volta

**Ação:** repetir a queda antes da decisão, desativar temporariamente o reinício automático
somente do container 2 e pará-lo após observar o marcador. A transferência reservou os 1000
da origem, permitindo testar um saque de 1000 sem ultrapassar o limite por operação.
**Esperado:** soma preservada, reserva presa e saque recusado enquanto a coordenadora está fora.
**Observado:** havia 1000 reservados e duas participações PREPARADAS. A API confirmou disponível
zero e recusou o saque com 422. O Bully elegeu a agência 1 nas duas agências restantes, mas os
participantes continuaram aguardando a coordenadora original 2. Quando ela voltou, o aborto
presumido liberou a reserva. O total global permaneceu 17845 durante o bloqueio e após a recuperação.
A política `on-failure` e a configuração sem falhas foram restauradas ao terminar.

```text
2026-12-06T13:40:18.906282545Z agencia-1 2PC_BLOQUEADA_AGUARDANDO_COORDENADOR txId=8ea5ec82-be75-451f-b390-5a2016e6652f
2026-12-06T13:40:19.063006753Z agencia-0 2PC_BLOQUEADA_AGUARDANDO_COORDENADOR txId=8ea5ec82-be75-451f-b390-5a2016e6652f
2026-12-06T13:40:27.417289174Z agencia-2 2PC_ABORTO_PRESUMIDO txId=8ea5ec82-be75-451f-b390-5a2016e6652f
2026-12-06T13:40:27.856505799Z agencia-0 2PC_ABORT_APLICADO txId=8ea5ec82-be75-451f-b390-5a2016e6652f
2026-12-06T13:40:27.866828799Z agencia-1 2PC_ABORT_APLICADO txId=8ea5ec82-be75-451f-b390-5a2016e6652f
```

Evidência visual: `evidencias/sprint4/bloqueio.png`.

### Divergências encontradas e correções

Na primeira tentativa do cenário 5, o bloqueio financeiro funcionou, mas o saque respondeu
**400**, herdado das sprints anteriores. O roteiro pede 422. A resposta foi corrigida e o teste
de persistência passou a conferir explicitamente 422 ao tentar gastar saldo reservado.

O verificador também usou um filtro de logs sem `txId` antes de identificá-lo, deixando de
incluir os eventos de bloqueio na conferência. O filtro foi corrigido para obter o ID no
estado durável antes da seleção. Essa falha era do script de teste, não uma ausência de bloqueio.
A tentativa original ficou em `falha-cenario-5-inicial.*`, marcada como falha, com o resultado
da recuperação posterior. A repetição corrigida está em `falha-cenario-5.*` e passou.

As capturas são janelas reais do Terminal mostrando a revisão dos registros identificados,
com data original e data da captura. Os eventos resumidos foram ordenados por `horaParede`;
os arquivos `falha-cenario-N-logs.txt` preservam as linhas originais.

**Limite da verificação:** a soma foi conferida antes, durante o bloqueio e após estabilizar.
Isso não prova visibilidade atômica em todos os instantes: uma leitura distribuída durante
aplicações de COMMIT por HTTP pode observar uma agência antes da outra. O 2PC garante a decisão
comum e sua recuperação; ele não oferece uma leitura global instantânea dos três arquivos.

### Perguntas — Parte D

1. **SIM é promessa, não decisão.** O participante garantiu que consegue aplicar a operação,
   mas ainda deve aceitar COMMIT ou ABORT da coordenadora. Se a resposta SIM se perde, a
   coordenadora pode decidir ABORT por falta do voto. O participante não aplicou o débito na
   fase 1: ao consultar a coordenadora, descobre o ABORT e libera a reserva. A decisão durável
   da coordenadora prevalece; não há votos e decisões finais competindo.

2. **É perda de disponibilidade/progresso (liveness).** A reserva impede gastar dinheiro já
   prometido e preserva a segurança (safety). A operação não progride sem a coordenadora,
   embora os participantes estejam ativos. Abortar por conta própria poderia violar safety.

3. **O resultado é incerto para o cliente.** Uma falha de comunicação não significa falha da
   transferência. Para um banco, devolver só um erro genérico é insuficiente: a API deveria
   oferecer um identificador conhecido pelo cliente, consulta pública autenticada de status
   e comprovante por `txId`. Uma chave de idempotência persistida também evita criar outra
   transferência quando o cliente repete o pedido. Hoje a consulta `/2pc/status` é interna;
   a consulta de comprovante da Parte F já foi implementada pelo API Gateway e testada com
   200/404. Ela consulta os recibos existentes, mas não garante um recibo se a publicação SNS
   falhar. Não se deve entregar o segredo interno ao cliente para resolver isso.

4. **A coordenadora original resolve as transações antigas.** A nova líder pode coordenar
   novos pedidos, mas não herda o arquivo de decisões da antiga. Os participantes continuam
   consultando o ID registrado na preparação. No teste, a líder mudou para 1 e a reserva ficou
   presa até 2 voltar. O código cobre a recuperação da antiga coordenadora e preserva COMMIT
   já gravado; não cobre sua perda permanente. Para assumir essas transações sem ela, faltaria
   replicar seu registro durável e definir recuperação/transferência de responsabilidade com
   consenso e proteção contra duas coordenadoras, além da eleição Bully.


## Parte E — Observabilidade das transações (2026-12-06)

O script `agencia/transacoes.js` consulta o backend Java por HTTP, usando o segredo interno
no ambiente. Ele segue `PORTA_BASE`, `AGENCIAS_HOSTS` e `AGENCIA_URL_0` a `AGENCIA_URL_2`,
como a configuração Java. O filtro opcional `--tx` recebe o ID completo; os oito caracteres
nas linhas são apenas uma abreviação para leitura.

### Consulta após transferência concluída

A transferência `f87210b2-61b6-4c5e-9aef-9ff91abeca30` retornou HTTP 200 com COMMIT.
A consulta real ficou em `evidencias/sprint4/transacoes-commit.txt`:

| Agência | Papel observado | Estado |
|---|---|---|
| 0 | Participante, DEBITO da conta 2283198 no valor 100 | COMMITADO |
| 1 | Participante, CREDITO da conta 2283199 no valor 100 | COMMITADO |
| 2 | Coordenadora eleita pelo Bully | CONCLUIDA, decisão COMMIT |

### Consulta durante o bloqueio

O cenário de bloqueio foi repetido com a coordenadora realmente parada, usando a opção
`--observar-transacoes` do verificador. A consulta foi executada **antes** de iniciar a
agência 2 novamente. Transação: `7f99158a-4bec-4c05-a4d7-1d3af3ac43cd`.

| Agência | O que o script mostrou |
|---|---|
| 0 | Participante DEBITO, valor 1000, PREPARADO, coordenadora original 2 |
| 1 | Participante CREDITO, valor 1000, PREPARADO, coordenadora original 2 |
| 2 | Fora do ar; a consulta HTTP não obteve seu estado |

O arquivo `transacoes-coordenador-parado.json` é uma leitura separada, somente de leitura,
do volume da agência 2. Ele confirmou PREPARANDO e decisão nula. Esse estado **não foi obtido
pelo script HTTP** nem foi inventado como resposta da agência desligada.
Após religar a coordenadora, o aborto presumido encerrou a transação e zerou as reservas;
a soma global continuou 19845 antes/depois do cenário.

Evidências: `transacoes-bloqueio.txt`, `transacoes-js.png` e `transacoes-js-commit.png`.
As imagens são capturas reais do Terminal revisando as saídas registradas, com as datas
original e de captura visíveis. Também foram verificadas a consulta sem filtro, a resposta
401 para segredo incorreto e a falha de configuração quando falta `TOKEN_INTERNO`.

### Perguntas — Parte E

1. **Crescimento e limpeza.** O histórico sem limite ocupa memória e disco e deixa cada gravação
   do arquivo inteiro mais cara. Uma política possível é manter todas as transações em andamento
   e arquivar as CONCLUIDAS somente após todas as confirmações e uma janela de retenção definida.
   O arquivo principal pode manter um índice compacto com `txId`, decisão final e informação de
   idempotência; o histórico completo e os comprovantes ficam num armazenamento durável separado.
   A consulta precisa procurar também nesse arquivo antes de concluir que uma transação é
   desconhecida. Apagar um COMMIT e depois responder ABORT por aborto presumido seria perigoso.
   Os participantes também precisam reconhecer mensagens antigas para não aplicar crédito ou
   débito outra vez. Se houver expiração, a API deve distinguir expirado de desconhecido e
   definir um limite seguro para repetição de mensagens. PREPARADO ou DECIDIDA com confirmação
   pendente não pode ser removido por um simples prazo.

2. **Causalidade quando os relógios físicos discordam.** Uma agência pode registrar o voto SIM
   com horário físico adiantado, fazendo a decisão COMMIT parecer anterior ao voto nos logs de
   outra máquina. Um vetor do voto `[4,0,5]` e um da decisão `[4,4,9]` preservam essa precedência
   causal, mesmo com os horários desencontrados. Os vetores também permitem distinguir os dois
   preparos concorrentes de uma relação de causa e efeito. Nesta implementação, o vetor reinicia
   em zero: não se deve comparar cegamente eventos de antes/depois do reinício como se fossem
   da mesma execução. Persistir o vetor ou registrar a identidade de cada execução seria
   necessário para analisar essas falhas sem a limitação já discutida na Parte A.


## Sprint 4 — Parte F: comprovantes em serverless

### Implementação e validação

Na conferência da seção 11, as duas funções foram adaptadas para **Java 21**, a mesma
linguagem do backend. A versão Node anteriormente testada foi substituída no código atual;
suas evidências foram preservadas em `evidencias/sprint4/historico-node/`.
O módulo `serverless/pom.xml` usa AWS SDK v2 e handlers `RequestHandler<Map<String,Object>,...>`.
Os ZIPs contêm JARs em `lib/`; o `init.sh` configura runtime `java21`, handlers Java,
30 segundos por invocação e visibilidade de 180 segundos na fila. Referências:
[handlers Java](https://docs.aws.amazon.com/lambda/latest/dg/java-handler.html) e
[empacotamento](https://docs.aws.amazon.com/lambda/latest/dg/java-package.html).

Em 2026-12-06 passaram 70 testes Java do backend, 7 das Lambdas e, na revisão final,
7 do Flutter. Os quatro testes de cache verificam limpeza do cache de contas ausentes,
preservação offline, operações pendentes e atualização do saldo alterado por outro cliente.
A análise do Flutter não apontou problemas. O fluxo foi reexecutado no LocalStack real
com as funções Java, incluindo duplicatas, lote parcial, API 200/404 e as duas quedas.
O `init.sh` também foi repetido sem perder os comprovantes. A imagem emite aviso de
obsolescência do `awslocal`, mas os comandos terminaram com sucesso; o aviso foi preservado.
O healthcheck usa Python, pois a imagem não contém `curl`.

### Comprovantes e nuvem indisponível

Início da verificação Java: 2026-12-06T18:20:09-03:00. Foram gerados recibos COMMIT e ABORT
pela cadeia SNS → SQS → Lambda → S3/DynamoDB. Depois de reiniciar a nuvem e recriar
os recursos, novos recibos foram gerados e continuam consultáveis:

| Resultado | txId |
|---|---|
| COMMIT | `2bbc3434-ce28-4639-83b7-963c8b7d54ff` |
| ABORT | `a23ea6be-8608-4c5d-a9da-ba4f797ac0c3` |

A API retornou 200 com o mesmo JSON do S3 e 404 para ID inexistente. O índice no DynamoDB
manteve o mesmo `emitidoEm` do objeto. Reentregar a primeira mensagem, junto com uma mensagem
inválida, preservou os dados e retornou somente `invalida` em `batchItemFailures`.

Com LocalStack parado, a transferência `71932e72-9acb-4ef5-977e-aa9c5488533f` retornou
HTTP 200 COMMIT. Os saldos ficaram em 890 e 110, soma 1000, sem reservas. Houve log
`NUVEM_PUBLICACAO_FALHOU`; após voltar a nuvem e recriar seus recursos, a consulta desse
`txId` retornou 404. O publicador é de melhor esforço e não reenvia eventos perdidos.
O teste inicial, anterior à configuração do token, foi preservado separadamente em
`nuvem-indisponivel.json` e `nuvem-indisponivel-inicial.png`.

### Quedas repetidas com SNS ativo e Lambdas Java

| Cenário | HTTP no cliente | Decisão | Soma antes/depois | Reservas finais |
|---|---|---|---|---|
| 2 | 422 | ABORT | 25845 / 25845 | 0 |
| 3 | 503 | ABORT | 26845 / 26845 | 0 |

A queda do participante terminou em ABORT; a queda da coordenadora antes da decisão foi
resolvida por aborto presumido. Não sobraram participações PREPARADO. A recuperação por
aborto presumido não republica no SNS; emissão garantida de recibos exigiria outbox.

Evidências atuais: `nuvem-resultados.json`, `nuvem-consultas.json`, `nuvem-execucao.txt`,
`checklist-lambdas-java.json`, `falha-cenario-2-nuvem*` e `falha-cenario-3-nuvem*`.
Os quatro prints da Parte F são capturas reais do Terminal revisando esses registros,
com datas da execução e da captura. Os dados históricos da versão Node estão em sua subpasta.

### Perguntas — Parte F

1. **Idempotência.** Em `serverless/src/main/java/br/edu/iceibank/comprovantes/Comprovantes.java`, a chave S3 depende do `txId`.
   O `PutObjectRequest` usa `ifNoneMatch("*")`: se o objeto já existe, a função lê o primeiro arquivo,
   confere os dados e preserva seu `emitidoEm`. O `PutItemRequest` do DynamoDB usa
   `attribute_not_exists(txId)`; se a condição falha, compara o índice existente com o recibo.
   Uma mesma transação com dados diferentes é recusada. Um caso concreto: S3 e DynamoDB
   foram gravados, mas a confirmação do processamento não chegou ao SQS. Na reentrega, nada
   é duplicado ou sobrescrito. Se só S3 foi gravado, a próxima tentativa completa o índice
   usando o recibo original. Isso evita a diferença de horários que surgiria ao sobrescrever
   o S3 em toda tentativa. A garantia do S3 está documentada em
   [gravações condicionais](https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes.html).

2. **Falha parcial.** A função captura a falha por registro e retorna somente seu `messageId`
   em `batchItemFailures`. O mapeamento em `localstack/init.sh` ativa
   `ReportBatchItemFailures`. Assim, uma mensagem inválida não obriga o SQS a reenviar
   as mensagens que já foram processadas com sucesso no mesmo lote. Lançar uma exceção
   para a invocação inteira provocaria a repetição do lote. Mesmo com essa configuração,
   a função continua precisando ser idempotente. Referência:
   [tratamento de erros SQS/Lambda](https://docs.aws.amazon.com/lambda/latest/dg/services-sqs-errorhandling.html).

3. **Perda do comprovante e outbox.** Melhor esforço atende à simplificação do roteiro,
   mas não seria suficiente se todo resultado bancário precisasse ter comprovante garantido.
   A decisão financeira persiste, enquanto a publicação pode se perder por queda ou
   indisponibilidade. O padrão outbox grava a decisão e um evento pendente na mesma alteração
   atômica do armazenamento. Aqui, incluiria a outbox no JSON de `EstadoDuravel`, junto à
   coordenação. Um worker enviaria os pendentes ao SNS e só depois os marcaria como enviados;
   a recuperação retomaria essa fila. Uma queda entre enviar e marcar permite duplicatas,
   por isso o consumidor precisa continuar idempotente. Essa melhoria foi pesquisada,
   **não implementada** nesta entrega. Referência:
   [Transactional outbox — AWS](https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/transactional-outbox.html).

4. **Containers e funções.** Nas agências, um processo contínuo facilita manter o Bully,
   os temporizadores e a recuperação, com estado durável em volume. É preciso dimensionar
   os processos e cuidar da disponibilidade do host; o custo tende a acompanhar o tempo
   de capacidade alocada. O comprovante é uma tarefa curta por evento: a função pode ter
   invocações concorrentes, com dados fora dela, e o custo acompanha o uso e os serviços
   envolvidos. Em contrapartida, há latência de partida e limites de execução e concorrência.
   No 2PC, um participante pode ficar PREPARADO indefinidamente aguardando a coordenadora.
   Uma função com duração limitada não deve guardar essa promessa apenas na memória nem
   depender da sobrevivência de uma invocação. Seria necessário externalizar persistência,
   recuperação e coordenação, acrescentando complexidade sem resolver o bloqueio do protocolo.
   O Docker Compose local também não oferece sozinho os mecanismos de escala de um serviço gerenciado.

5. **Emulador e AWS real.** Um exemplo a validar ao implantar seria a autorização efetiva
   da publicação SNS → SQS e das leituras/gravações das Lambdas. O script inclui políticas,
   mas ainda seria necessário conferir as permissões das identidades reais, a região e
   as configurações da conta. O backend local usa `test/test` e exige endpoint local;
   uma implantação real precisaria adaptar isso para credenciais por papel IAM.
   Os limites de concorrência, a latência de partida e os custos também exigiriam testes
   no ambiente real. Uma execução local bem-sucedida não provaria essas propriedades.


## Conferência final — seção 12

O Compose foi iniciado em um projeto isolado, com volumes novos, portas 14000–14002 e
rede própria. As três agências subiram; uma transferência deixou saldos 75 e 25, e o saldo
75 persistiu após reiniciar a agência 0. Somente os recursos desse ensaio foram removidos.
O build utilizou imagens/cache já existentes. Registro: `checklist-compose-limpo.json`.

No frontend, o login JWT, a transferência de R$ 1 e o ABORT por saldo insuficiente foram
verificados no navegador. Uma tentativa acima do limite por operação também foi recusada;
para exercitar 2PC, o teste usou R$ 1.001, abaixo do limite de R$ 5.000 e acima do saldo.
Os testes do Flutter cobrem transferência demorada, 422, perda de conexão e comportamento
offline; não foi executado ensaio em aparelho físico. As filas RabbitMQ mantiveram seus
consumidores, e a suíte Java verificou os contratos de mensageria, JWT e Bully.
As alterações anteriores do frontend e do app foram revisadas e incluídas na versão final,
com os testes e a análise estática passando.

O README contém o checklist com as evidências. As datas dos commits são reais; o histórico
não foi distribuído artificialmente por três semanas. O uso de IA está declarado no início
deste arquivo. A compreensão necessária para defender o trabalho depende da revisão pelo aluno.


### Ajuste encontrado durante a gravação

A confirmação de um formulário podia chegar enquanto o polling mantinha `busy=true` e
ser descartada por `Bank.action`. A ação agora aguarda o término dessa consulta antes de
verificar se pode executar. O teste `poll_action_test.dart` bloqueia a consulta, confirma
um depósito nesse intervalo e verifica uma única aplicação após sua liberação.
Os sete testes Flutter passaram e a análise estática não apontou problemas.
