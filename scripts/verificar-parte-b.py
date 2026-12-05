"""Simula a coordenadora pelas rotas internas e confere o participante em containers reais."""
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
        with urlopen(req, timeout=10) as resposta:
            texto = resposta.read().decode()
            return resposta.status, json.loads(texto) if texto else None
    except HTTPError as erro:
        return erro.code, json.loads(erro.read().decode())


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
    print(datetime.now().astimezone().isoformat(timespec="seconds"), flush=True)
    interno = token_interno()
    if chamar(2, "/2pc/status/verificacao-manual", headers=interno)[1].get("decisao") == "ABORT":
        raise SystemExit("A coordenadora da Parte C esta ativa. Use python3 scripts/verificar-parte-c.py; o teste manual da Parte B e historico.")
    status, dados = chamar(0, "/auth/login", {"login": "ana", "senha": "senha123"})
    assert status == 200, dados
    auth = {"Authorization": "Bearer " + dados["token"]}
    conta = secrets.randbelow(100000) * 3 + 600000
    for id_conta, saldo in [(conta, 1000), (conta + 3, 0)]:
        assert chamar(0, "/contas", {"id": id_conta, "nomeAluno": "Ana", "saldoInicial": saldo}, auth)[0] == 201
    prefixo = "manual-" + secrets.token_hex(6)

    def preparar(tx, tipo="DEBITO", id_conta=conta, valor=100, esperado="SIM"):
        corpo = {"txId": tx, "operacao": {"tipo": tipo, "idConta": id_conta, "valor": valor}, "coordenador": 2}
        status, resposta = chamar(0, "/2pc/preparar", corpo, interno)
        assert status == 200 and resposta["voto"] == esperado, (status, resposta)
        return corpo

    def decidir(tx, decisao):
        status, resposta = chamar(0, "/2pc/decidir", {"txId": tx, "decisao": decisao}, interno)
        assert status == 200 and resposta["ok"], (status, resposta)

    def saldo(esperado, reserva=0, id_conta=conta):
        status, dados = chamar(0, f"/contas/{id_conta}", headers=auth)
        assert status == 200, dados
        assert dados["saldo"] == esperado and dados["reservado"] == reserva, dados
        assert dados["disponivel"] == esperado - reserva, dados
        print(f"  conta {id_conta}: saldo={esperado}, reservado={reserva}, disponivel={esperado-reserva}", flush=True)

    tx = prefixo + "-commit"
    print("PREPARO repetido: reserva uma unica vez; saldo nao muda", flush=True)
    corpo = preparar(tx)
    preparar(tx)
    saldo(1000, 100)
    assert chamar(0, f"/contas/{conta}/sacar", {"valor": 901}, auth)[0] == 400
    print("  saque de 901 recusado: a reserva protege os 100 prometidos", flush=True)

    print("REINICIO enquanto PREPARADO: promessa continua no volume", flush=True)
    subprocess.run(["docker", "compose", "restart", "agencia-0"], cwd=RAIZ, check=True)
    for _ in range(60):
        try:
            if chamar(0, "/saude")[0] == 200:
                break
        except (URLError, TimeoutError, ConnectionError):
            pass
        time.sleep(1)
    saldo(1000, 100)
    # A coordenadora real ainda nao existe; sem decisao a reserva nao pode ser liberada.
    time.sleep(4)
    saldo(1000, 100)
    print("  reserva mantida apos consulta sem decisao da coordenadora", flush=True)

    print("COMMIT enviado duas vezes: debito aplicado uma unica vez", flush=True)
    decidir(tx, "COMMIT")
    decidir(tx, "COMMIT")
    saldo(900)
    assert chamar(0, "/2pc/decidir", {"txId": tx, "decisao": "ABORT"}, interno)[0] == 409
    print("  decisao contraditoria recusada com 409", flush=True)

    tx = prefixo + "-abort"
    print("ABORT enviado duas vezes: libera a reserva sem alterar o saldo", flush=True)
    preparar(tx)
    saldo(900, 100)
    decidir(tx, "ABORT")
    decidir(tx, "ABORT")
    saldo(900)

    print("VOTO NAO: saldo insuficiente e conta inexistente", flush=True)
    preparar(prefixo + "-sem-saldo", valor=901, esperado="NAO")
    preparar(prefixo + "-sem-conta", tipo="CREDITO", id_conta=conta + 6, esperado="NAO")
    saldo(900)

    tx = prefixo + "-duas-operacoes"
    print("MESMA AGENCIA: DEBITO e CREDITO usam chaves diferentes", flush=True)
    preparar(tx)
    preparar(tx, "CREDITO", conta + 3)
    decidir(tx, "COMMIT")
    decidir(tx, "COMMIT")
    saldo(800)
    saldo(100, id_conta=conta + 3)

    tx = prefixo + "-atrasada"
    print("ABORT antes do PREPARO: mensagem atrasada nao recria reserva", flush=True)
    decidir(tx, "ABORT")
    preparar(tx, esperado="NAO")
    saldo(800)
    status, dados = chamar(0, "/2pc/transacoes", headers=interno)
    assert status == 200, dados
    minhas = [p for p in dados["participacoes"] if p["txId"].startswith(prefixo)]
    assert all(p["estado"] != "PREPARADO" for p in minhas), minhas
    assert len(minhas) == 7, minhas
    print(f"Participacoes verificadas: {len(minhas)}; nenhuma reserva pendente")
    print("Verificacoes concluidas sem falhas.")


if __name__ == "__main__":
    verificar()
