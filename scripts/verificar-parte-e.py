"""Registra o transacoes.js depois de COMMIT e durante bloqueio real."""
import importlib.util
import json
import os
from pathlib import Path
import secrets

RAIZ = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("testes_d", RAIZ / "scripts/verificar-parte-d.py")
d = importlib.util.module_from_spec(spec)
spec.loader.exec_module(d)


def verificar():
    d.esperar_todas()
    auth = d.api.login(0, "ana")
    interno = d.api.token_interno()
    origem = secrets.randbelow(100000) * 3 + 2100000
    destino = origem + 1
    for agencia, conta, saldo in [(0, origem, 1000), (1, destino, 0)]:
        status, resposta = d.api.chamar(agencia, "/contas",
            {"id": conta, "nomeAluno": "Teste observabilidade", "saldoInicial": saldo}, auth)
        assert status == 201, resposta
    status, resposta = d.api.chamar(0, "/transferencias",
        {"idOrigem": origem, "idDestino": destino, "valor": 100}, auth)
    assert status == 200 and resposta["resultado"] == "COMMIT", (status, resposta)
    tx_id = resposta["txId"]
    d.esperar_final(tx_id, interno)
    env = dict(os.environ)
    env["TOKEN_INTERNO"] = interno["x-token-interno"]
    consulta = d.executar("node", "agencia/transacoes.js", "--tx", tx_id, env=env, capturar=True)
    assert consulta.stdout.count("estado=COMMITADO") == 2, consulta.stdout
    assert "[coordenador]" in consulta.stdout and "estado=CONCLUIDA decisao=COMMIT" in consulta.stdout
    (d.SAIDA / "transacoes-commit.txt").write_text(consulta.stdout)
    (d.SAIDA / "transacoes-commit.json").write_text(json.dumps({
        "txId": tx_id, "origem": origem, "destino": destino, "cliente_http": status,
        "resultado": resposta["resultado"],
    }, indent=2, ensure_ascii=False) + "\n")
    print("TRANSACOES.JS APOS COMMIT:\n" + consulta.stdout, flush=True)
    d.cenario(5, "-observabilidade", observar=True)
    print("Observabilidade validada apos COMMIT e durante o bloqueio real.")


if __name__ == "__main__":
    verificar()
