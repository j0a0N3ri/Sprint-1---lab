# Evidências do Sprint 4

Executado no macOS com Java 21 e Docker Desktop. O backend continua em Java.
As datas e os resultados reais estão nos arquivos abaixo. Nenhum token foi incluído.

| Arquivo | Verificação executada |
|---|---|
| `compose-up.txt` | Três agências saudáveis, resposta de `/saude` e eleição da líder 2 |
| `persistencia-volume.txt` | Criação nas três agências; depósito e saque; reinício e recriação da agência 0 mantendo saldo e dono |
| `token-interno-401.txt` | 401 sem segredo ou com segredo errado; 200 com segredo correto; JWT e token interno não se substituem |
| `testes-java.txt` | Resumo da suíte de testes Java, com persistência, reserva e falha real de escrita |

## Repetir a execução

Na raiz do repositório, com os containers iniciados:

```bash
python3 scripts/verificar-parte-a.py
```

O script cria contas de demonstração com IDs próprios e não apaga os volumes.
A senha utilizada é a dos usuários de demonstração das sprints anteriores.
As verificações de persistência fazem restart e recriam somente o container da agência 0.

## Capturas reais do Terminal

As capturas foram concluídas em 2026-12-06, usando a janela específica de cada evidência.
Os PNGs são capturas da janela nativa. `compose-up.png` e `token-interno-401.png`
mostram consultas daquele dia. `persistencia-volume.png` revisa o registro real de execução
identificado em `persistencia-volume.txt`, com as datas da execução e da captura visíveis.
A data local do macOS equivale ao `Get-Date` pedido para o PowerShell.

Para repetir as verificações da Parte A:

```bash
python3 scripts/verificar-parte-a.py --cenario compose
python3 scripts/verificar-parte-a.py --cenario persistencia
python3 scripts/verificar-parte-a.py --cenario token
```

## Limite desta etapa

Os arquivos da Parte A registram a validação da base de persistência e containers.
Na execução da Parte A, o LocalStack ainda não havia sido iniciado. A validação posterior
da nuvem está documentada na Parte F abaixo e no README da raiz.


## Parte B — Participante

`participante-2pc.txt` contém a execução real de `python3 scripts/verificar-parte-b.py`.
Naquela etapa, o script simulava a coordenadora por chamadas internas para verificar o participante.
A coordenação automática foi integrada na Parte C; esse registro da Parte B foi preservado como histórico.

`testes-java-parte-b.txt` registra o resumo da suíte após essa implementação. Os testes de
consulta ao coordenador usam respostas controladas para COMMIT, indisponibilidade e ausência
de decisão. O teste do marcador injeta uma função de encerramento controlada; não é uma
captura de um processo real caindo. Os testes em containers reiniciam de fato a agência 0.


## Parte C — Coordenadora

- `coordenador-2pc.txt`: execução real de `python3 scripts/verificar-parte-c.py`, com COMMIT,
  ABORT por saldo insuficiente e por destino inexistente, encaminhamento à líder e autorização.
- `2pc-logs.txt`: linhas reais dos containers para as transações dessa execução, mostrando as duas fases.
- `testes-java-parte-c.txt`: resumo dos testes Java, incluindo recuperação e reentrega com rede controlada.
- `testes-flutter-parte-c.txt`: testes do app com resposta demorada, ABORT e perda de conexão.

O teste em containers reinicia a líder depois de decisões concluídas e confere que elas
continuam em disco. As quedas antes e depois da decisão usam encerramento controlado nos testes
unitários; as quedas reais do processo e o bloqueio estão registrados na Parte D.
O registro manual da Parte B é histórico, anterior ao aborto presumido da coordenadora.

Os prints `2pc-commit.png` e `2pc-abort.png` mostram janelas reais do Terminal revisando
os registros dessa execução, com a data original e a data da captura (2026-12-06).
Os eventos relevantes foram selecionados dos logs e ordenados por `horaParede` para leitura;
as linhas originais completas continuam em `2pc-logs.txt`.


## Parte D — Quedas reais, recuperação e bloqueio

Para cada `N` de 1 a 5:

- `falha-cenario-N.txt`: comandos e resultados da execução.
- `falha-cenario-N.json`: IDs, resposta do cliente, decisão final, soma global e reservas.
- `falha-cenario-N-logs.txt`: linhas dos containers referentes à transação e à queda.

`falha-participante.png`, `falha-coordenador.png` e `bloqueio.png` são capturas reais do Terminal
revisando esses registros, com data da execução e data da captura. As linhas relevantes foram
ordenadas pelo horário para a revisão; os arquivos de logs mantêm as linhas originais.

O cenário 2 registrou resolução por consulta. Nos cenários 3 e 5, a reentrega alcançou os
participantes antes da próxima consulta; o aborto presumido e a liberação ficaram registrados.
O cenário 4 recebeu 503 no cliente e terminou em COMMIT após o reinício da coordenadora.

A primeira tentativa do cenário 5 foi mantida em `falha-cenario-5-inicial.*`: houve um erro
no filtro do verificador e o saque respondeu 400 em vez de 422. O registro JSON também contém
a recuperação após essa tentativa, com reservas zeradas. O teste corrigido passou e está nos
arquivos sem o sufixo `inicial`. O resumo da suíte após o ajuste está em `testes-java-parte-d.txt`.

Os testes conferem a soma de todas as contas em estados estáveis e durante o bloqueio. Eles não
provam leitura global atômica durante a aplicação de COMMIT em processos separados.
Para reproduzir: `python3 scripts/verificar-parte-d.py`.


## Parte E — Script de observabilidade

| Arquivo | Origem |
|---|---|
| `transacoes-commit.txt` | Saída real de `transacoes.js --tx ID` após um COMMIT |
| `transacoes-bloqueio.txt` | Saída real durante bloqueio, com agência 2 parada |
| `transacoes-completo.txt` | Consulta padrão, sem filtro, após a recuperação |
| `transacoes-coordenador-parado.json` | Leitura do volume, separada da ferramenta HTTP, mostrando PREPARANDO |
| `transacoes-validacao.txt` | Verificações de sintaxe, filtro e token ausente/incorreto |
| `observabilidade-execucao.txt` | Execução completa da automação da Parte E |
| `falha-cenario-5-observabilidade.*` | Recuperação e soma global da repetição do bloqueio para esta parte |

`transacoes-js.png` e `transacoes-js-commit.png` são capturas de janelas reais do Terminal
revisando as saídas do script, com a data da consulta e a data da captura visíveis.
Durante a consulta bloqueada, o coordenador apareceu fora do ar; PREPARANDO foi verificado
no volume e está identificado como outra fonte. Ao terminar, a soma permaneceu igual e
as reservas foram liberadas.

Reprodução: `python3 scripts/verificar-parte-e.py`.


## Parte F e conferência final

As evidências na raiz desta pasta são da execução atual com Lambdas Java 21.
`historico-node/` preserva a execução anterior, feita antes da adaptação solicitada na seção 11.
Os quatro prints da nuvem revisam registros reais do LocalStack, com datas visíveis.
`nuvem-resultados.json`, `nuvem-consultas.json` e `checklist-lambdas-java.json` mostram
recibos, respostas da API, índices e a configuração efetiva dos handlers Java.

`checklist-compose-limpo.json` registra containers e volumes novos em projeto isolado,
transferência e persistência após restart. `checklist-frontend.json` registra o teste no
navegador; `checklist-flutter.txt`, os testes e análise do app; `checklist-rabbitmq.txt`,
os consumidores e as filas. `funcionalidade-adicional.png` mostra `/saude` nas três agências.
O histórico de commits usa as datas reais de trabalho.
