"""Valida transferencias publicas pelo 2PC, sem publicar creditos no RabbitMQ."""
from datetime import datetime
import json
import os
from pathlib import Path
import secrets
import subprocess
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

RAIZ = Path(__file__).resolve().parents[1]


def chamar(agencia, rota, corpo=None, headers=None):
    req = Request(f"http://localhost:{4000 + agencia}{rota}",
        data=None if corpo is None else json.dumps(corpo).encode(),
        headers={"Content-Type": "application/json", **(headers or {})})
    try:
        with urlopen(req, timeout=20) as resposta:
            texto = resposta.read().decode()
            return resposta.status, json.loads(texto) if texto else None
    except HTTPError as erro:
        return erro.code, json.loads(erro.read().decode())


def login(agencia, usuario):
    status, dados = chamar(agencia, "/auth/login", {"login": usuario, "senha": "senha123"})
    assert status == 200, dados
    return {"Authorization": "Bearer " + dados["token"]}


def token_interno():
    token = os.environ.get("TOKEN_INTERNO")
    if not token:
        for linha in (RAIZ / ".env").read_text().splitlines():
            if linha.startswith("TOKEN_INTERNO="):
                token = linha.split("=", 1)[1].strip().strip("\"'")
    if not token:
        raise RuntimeError("Defina TOKEN_INTERNO no ambiente ou no .env")
    return {"x-token-interno": token}


def verificar():
    inicio = datetime.now().astimezone().isoformat(timespec="seconds")
    print(inicio, flush=True)
    interno = token_interno()
    ana, bruno, carla = login(0, "ana"), login(1, "bruno"), login(2, "carla")
    for _ in range(30):
        if [chamar(i, "/bully/lider")[1]["liderAtual"] for i in range(3)] == [2, 2, 2]:
            break
        time.sleep(1)
    else:
        raise RuntimeError("As agencias nao convergiram para a lider 2")
    print("Lider 2 confirmada nas tres agencias", flush=True)
    base = secrets.randbelow(100000) * 3 + 900000
    contas = [(0, base, 1000, ana), (1, base + 1, 0, bruno),
              (2, base + 2, 0, carla), (0, base + 3, 0, ana)]
    for agencia, id_conta, saldo, auth in contas:
        status, dados = chamar(agencia, "/contas", {"id": id_conta, "nomeAluno": "Teste 2PC", "saldoInicial": saldo}, auth)
        assert status == 201, dados
    txs = []

    def conferir(esperados):
        saldos = []
        for (agencia, id_conta, _, auth), esperado in zip(contas, esperados):
            status, dados = chamar(agencia, f"/contas/{id_conta}", headers=auth)
            assert status == 200 and dados["saldo"] == esperado and dados["reservado"] == 0, dados
            saldos.append(dados["saldo"])
        assert sum(saldos) == 1000, saldos
        print(f"  saldos={saldos}; total=1000; reservas=0", flush=True)

    def transferir(entrada, destino, valor, esperado):
        status, resposta = chamar(entrada, "/transferencias",
            {"idOrigem": base, "idDestino": destino, "valor": valor}, ana)
        assert status == esperado, (status, resposta)
        assert resposta["resultado"] == ("COMMIT" if esperado == 200 else "ABORT"), resposta
        assert resposta["pendentesDeConfirmacao"] == [], resposta
        txs.append(resposta["txId"])
        print(f"  agencia de entrada={entrada}; HTTP {status}; {resposta['resultado']}; txId={resposta['txId']}", flush=True)
        if esperado == 422:
            assert resposta["erro"] and resposta["motivos"], resposta
            print("  motivos=" + str(resposta["motivos"]), flush=True)
        status, estado = chamar(2, "/2pc/transacoes", headers=interno)
        coord = next(c for c in estado["coordenacoes"] if c["txId"] == resposta["txId"])
        assert coord["estado"] == "CONCLUIDA" and all(p["confirmou"] for p in coord["participantes"]), coord
        assert not any(c["txId"] == resposta["txId"] for c in chamar(0, "/2pc/transacoes", headers=interno)[1]["coordenacoes"])
        return resposta

    print("COMMIT: pedido recebido pela seguidora 0 e coordenado pela lider 2", flush=True)
    commit = transferir(0, base + 1, 100, 200)
    conferir([900, 100, 0, 0])

    print("ABORT: saldo insuficiente nao altera nenhuma conta", flush=True)
    abort = transferir(0, base + 1, 901, 422)
    conferir([900, 100, 0, 0])

    inexistente = 99 if chamar(0, "/contas/99", headers=ana)[0] == 404 else base + 6
    print(f"ABORT: destino inexistente {inexistente}; o debito nao fica aplicado", flush=True)
    transferir(0, inexistente, 100, 422)
    conferir([900, 100, 0, 0])

    print("COMMIT local: duas contas da mesma agencia", flush=True)
    transferir(0, base + 3, 50, 200)
    conferir([850, 100, 0, 50])

    print("COMMIT: entrada na agencia 1, origem na 0 e coordenadora tambem participante na 2", flush=True)
    transferir(1, base + 2, 25, 200)
    conferir([825, 100, 25, 50])

    print("COMMIT: entrada diretamente pela lider 2", flush=True)
    transferir(2, base + 1, 10, 200)
    conferir([815, 110, 25, 50])

    print("AUTORIZACAO: outro usuario nao pode debitar a origem, local ou remotamente", flush=True)
    pedido = {"idOrigem": base, "idDestino": base + 1, "valor": 10}
    assert chamar(0, "/transferencias", pedido)[0] == 401
    assert chamar(0, "/transferencias", pedido, bruno)[0] == 403
    assert chamar(1, "/transferencias", pedido, bruno)[0] == 403
    assert chamar(0, "/2pc/coordenar", pedido, interno)[0] == 409
    assert chamar(2, "/2pc/coordenar", pedido)[0] == 401
    assert chamar(2, "/2pc/coordenar", {"idOrigem": -1, "idDestino": 1, "valor": 1}, interno)[0] == 400
    conferir([815, 110, 25, 50])

    print("IDEMPOTENCIA: reenviar a decisao do primeiro COMMIT nao duplica efeitos", flush=True)
    for agencia in [0, 1]:
        assert chamar(agencia, "/2pc/decidir", {"txId": commit["txId"], "decisao": "COMMIT"}, interno)[0] == 200
    conferir([815, 110, 25, 50])

    print("REINICIO: lider preserva COMMIT e ABORT registrados em disco", flush=True)
    subprocess.run(["docker", "compose", "restart", "agencia-2"], cwd=RAIZ, check=True)
    for _ in range(60):
        try:
            if chamar(2, "/saude")[0] == 200:
                break
        except (URLError, TimeoutError, ConnectionError):
            pass
        time.sleep(1)
    assert chamar(2, f"/2pc/status/{commit['txId']}", headers=interno)[1]["decisao"] == "COMMIT"
    assert chamar(2, f"/2pc/status/{abort['txId']}", headers=interno)[1]["decisao"] == "ABORT"
    assert chamar(2, "/2pc/status/desconhecida", headers=interno)[1]["decisao"] == "ABORT"
    conferir([815, 110, 25, 50])

    logs = subprocess.check_output(["docker", "compose", "logs", "--no-color", "--since", inicio], cwd=RAIZ, text=True)
    linhas = [linha.rstrip() for linha in logs.splitlines() if "2PC_" in linha and any(tx in linha for tx in txs)]
    assert any("2PC_DECISAO_COMMIT" in linha for linha in linhas), linhas
    assert any("2PC_DECISAO_ABORT" in linha for linha in linhas), linhas
    (RAIZ / "evidencias/sprint4/2pc-logs.txt").write_text(inicio + "\n" + "\n".join(linhas) + "\n")
    print("Logs reais das duas fases salvos em evidencias/sprint4/2pc-logs.txt")
    print("Verificacoes concluidas sem falhas.")


if __name__ == "__main__":
    verificar()
