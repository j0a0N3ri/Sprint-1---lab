# Evidências do Sprint 4 — Parte A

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

## Prints ainda pendentes

Os testes foram executados, mas a captura da janela do Terminal ficou aguardando acesso
pelo macOS. Os arquivos de texto não substituem os prints exigidos pelo professor.
Ainda é preciso capturar `compose-up.png`, `persistencia-volume.png` e
`token-interno-401.png`. Mantenha a data visível (`Get-Date` no PowerShell ou `date` no macOS)
e execute o cenário correspondente:

```bash
python3 scripts/verificar-parte-a.py --cenario compose
python3 scripts/verificar-parte-a.py --cenario persistencia
python3 scripts/verificar-parte-a.py --cenario token
```

## Limite desta etapa

Os arquivos da Parte A registram a validação da base de persistência e containers.
O escopo implementado atualmente está descrito no README da raiz. O LocalStack não foi iniciado.


## Parte B — Participante

`participante-2pc.txt` contém a execução real de `python3 scripts/verificar-parte-b.py`.
O script simula a coordenadora por chamadas internas. Isso verifica as rotas do participante;
a coordenação automática das transferências será integrada na Parte C.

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
unitários; as quedas reais do processo e o bloqueio serão demonstrados na Parte D.
O registro manual da Parte B é histórico, anterior ao aborto presumido da coordenadora.

Os prints `2pc-commit.png` e `2pc-abort.png` ainda precisam ser capturados com data e logs
visíveis no terminal. A tentativa de acesso ao Terminal não respondeu no macOS. Os arquivos
de texto registram execuções reais, mas não substituem esses prints exigidos pelo roteiro.
