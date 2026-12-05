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

As listas de coordenações e participações já fazem parte do arquivo durável e podem ser
consultadas por `/2pc/transacoes`. Ainda não há votação, decisão nem recuperação do 2PC;
essas funções pertencem às próximas partes do roteiro. O LocalStack não foi iniciado.
