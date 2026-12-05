"""Verifica a Parte A contra as agencias reais iniciadas pelo Docker Compose."""
import argparse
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
    dados = None if corpo is None else json.dumps(corpo).encode()
    cabecalhos = {"Content-Type": "application/json", **(headers or {})}
    req = Request(f"http://localhost:{4000 + agencia}{rota}", data=dados, headers=cabecalhos)
    try:
        with urlopen(req, timeout=10) as resposta:
            texto = resposta.read().decode()
            return resposta.status, json.loads(texto) if texto else None
    except HTTPError as erro:
        return erro.code, json.loads(erro.read().decode())


def login(agencia, usuario="ana"):
    status, resposta = chamar(agencia, "/auth/login", {"login": usuario, "senha": "senha123"})
    assert status == 200, resposta
    return {"Authorization": "Bearer " + resposta["token"]}


def aguardar(agencia):
    for _ in range(60):
        try:
            if chamar(agencia, "/saude")[0] == 200:
                return
        except (URLError, TimeoutError, ConnectionError):
            pass
        time.sleep(1)
    raise RuntimeError(f"Agencia {agencia} nao respondeu em 60 segundos")


def docker(*args):
    print("$ docker " + " ".join(args), flush=True)
    subprocess.run(["docker", *args], cwd=RAIZ, check=True)


def token_interno():
    token = os.environ.get("TOKEN_INTERNO")
    if not token:
        for linha in (RAIZ / ".env").read_text().splitlines():
            if linha.startswith("TOKEN_INTERNO="):
                token = linha.split("=", 1)[1].strip().strip("\"'")
    if not token:
        raise RuntimeError("Defina TOKEN_INTERNO no ambiente ou no .env")
    return token


def compose():
    docker("compose", "ps")
    for agencia in range(3):
        status, saude = chamar(agencia, "/saude")
        assert status == 200 and saude == {"status": "OK", "idAgencia": agencia}, saude
        print(f"GET :{4000 + agencia}/saude -> {status} {saude}")
    # A lideranca pode estar convergindo durante a subida.
    for _ in range(20):
        lideres = [chamar(i, "/bully/lider")[1]["liderAtual"] for i in range(3)]
        if lideres == [2, 2, 2]:
            break
        time.sleep(1)
    assert lideres == [2, 2, 2], lideres
    print("Bully: as tres agencias reconhecem a lider 2")


def persistencia():
    base = secrets.randbelow(100000) * 3 + 300
    for agencia in range(3):
        auth = login(agencia)
        conta = base + agencia
        status, resposta = chamar(agencia, "/contas",
            {"id": conta, "nomeAluno": "Ana", "saldoInicial": 1000}, auth)
        assert status == 201, resposta
        assert chamar(agencia, f"/contas/{conta}", headers=auth)[1]["saldo"] == 1000
        print(f"Agencia {agencia}: conta {conta} criada com saldo 1000")

    auth = login(0)
    outro = login(0, "bruno")
    assert chamar(0, f"/contas/{base}/depositar", {"valor": 25}, auth)[0] == 200
    assert chamar(0, f"/contas/{base}/sacar", {"valor": 10}, auth)[0] == 200
    antes = chamar(0, f"/contas/{base}", headers=auth)[1]
    assert antes["saldo"] == 1015 and antes["reservado"] == 0
    assert chamar(0, f"/contas/{base}", headers=outro)[0] == 403
    print("Antes: saldo=1015, reservado=0, disponivel=1015; outro usuario recebe 403", flush=True)

    for comando in [("compose", "restart", "agencia-0"),
                    ("compose", "up", "-d", "--force-recreate", "--wait", "agencia-0")]:
        docker(*comando)
        aguardar(0)
        status, depois = chamar(0, f"/contas/{base}", headers=auth)
        assert status == 200, depois
        for campo in ["saldo", "reservado", "disponivel"]:
            assert antes[campo] == depois[campo], (antes, depois)
        assert chamar(0, f"/contas/{base}", headers=outro)[0] == 403
        print("Depois: mesmo dono recebe 200; saldo=1015; outro usuario continua recebendo 403", flush=True)
    print("OK: saldo e autorizacao sobreviveram ao reinicio e a recriacao do container")


def token():
    segredo = {"x-token-interno": token_interno()}
    for agencia in range(3):
        rota = "/2pc/transacoes"
        sem = chamar(agencia, rota)[0]
        errado = chamar(agencia, rota, headers={"x-token-interno": "invalido"})[0]
        certo = chamar(agencia, rota, headers=segredo)[0]
        assert (sem, errado, certo) == (401, 401, 200)
        assert chamar(agencia, rota, headers=login(agencia))[0] == 401
        assert chamar(agencia, "/contas", headers=segredo)[0] == 401
        assert chamar(agencia, "/bully/lider")[0] == 200
        print(f"Agencia {agencia}: /2pc/transacoes sem token=401; token errado=401; correto=200")
        print("  JWT sozinho nao libera 2PC; token interno nao libera contas; lider continua publico")
    for rota, corpo in [("/bully/eleicao", {"origemId": 0, "vetorEnvio": [0, 0, 0]}),
                        ("/bully/coordenador", {"liderId": 2, "vetorEnvio": [0, 0, 1]})]:
        assert chamar(2, rota, corpo)[0] == 401
        assert chamar(2, rota, corpo, segredo)[0] == 200
        print(f"POST {rota}: sem token=401; correto=200")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cenario", choices=["compose", "persistencia", "token", "todos"], default="todos")
    args = parser.parse_args()
    print(datetime.now().astimezone().isoformat(timespec="seconds"), flush=True)
    cenarios = {"compose": compose, "persistencia": persistencia, "token": token}
    for nome, executar in cenarios.items():
        if args.cenario in [nome, "todos"]:
            print(f"\nCenario: {nome}", flush=True)
            executar()
    print("\nVerificacoes concluidas sem falhas.")
