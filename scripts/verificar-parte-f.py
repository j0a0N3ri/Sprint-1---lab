"""Verifica a nuvem real do LocalStack; nao usa um substituto do emulador."""
import argparse
from datetime import datetime
import importlib.util
import json
import os
from pathlib import Path
import secrets
import subprocess
import time
from urllib.error import HTTPError, URLError
from urllib.request import urlopen
from zoneinfo import ZoneInfo

RAIZ = Path(__file__).resolve().parents[1]
SAIDA = RAIZ / "evidencias/sprint4"
TOPICO = "arn:aws:sns:us-east-1:000000000000:iceibank-transferencias-concluidas"
spec = importlib.util.spec_from_file_location("parte_c", RAIZ / "scripts/verificar-parte-c.py")
api = importlib.util.module_from_spec(spec)
spec.loader.exec_module(api)


def executar(*args, entrada=None):
    p = subprocess.run(args, cwd=RAIZ, input=entrada, capture_output=True, text=True, check=True)
    return p.stdout.strip()


def compose(*args):
    return executar("docker", "compose", "--profile", "nuvem", *args)


def aws(*args):
    return compose("exec", "-T", "localstack", "awslocal", *args)


def configurar():
    # Nao imprime nem altera os segredos locais.
    if (RAIZ / ".env").exists():
        for linha in (RAIZ / ".env").read_text().splitlines():
            if "=" in linha and not linha.lstrip().startswith("#"):
                chave, valor = linha.split("=", 1)
                os.environ.setdefault(chave.strip(), valor.strip().strip("\"'"))
    for i in range(3):
        os.environ[f"FALHA_2PC_{i}"] = ""
    os.environ["SNS_TOPIC_ARN"] = TOPICO


def aguardar(acao, descricao, segundos=180):
    fim = time.monotonic() + segundos
    ultimo = None
    while time.monotonic() < fim:
        try:
            resultado = acao()
            if resultado:
                return resultado
        except (URLError, TimeoutError, ConnectionError, subprocess.CalledProcessError) as erro:
            ultimo = type(erro).__name__
        time.sleep(2)
    raise RuntimeError(f"Prazo excedido: {descricao}; ultimo erro={ultimo}")


def preparar_banco():
    print(compose("up", "-d", "--build", "--force-recreate", "--wait", "rabbitmq", "agencia-0", "agencia-1", "agencia-2"), flush=True)
    aguardar(lambda: [api.chamar(i, "/bully/lider")[1]["liderAtual"] for i in range(3)] == [2, 2, 2], "eleicao")
    auth = api.login(0, "ana")
    outro = api.login(1, "bruno")
    base = secrets.randbelow(100000) * 3 + 3000000
    for agencia, conta, saldo, cabecalho in [(0, base, 1000, auth), (1, base + 1, 0, outro)]:
        status, dados = api.chamar(agencia, "/contas", {"id": conta, "nomeAluno": "Teste nuvem", "saldoInicial": saldo}, cabecalho)
        assert status == 201, dados
    return auth, outro, base


def transferir(auth, base, valor, esperado):
    status, dados = api.chamar(0, "/transferencias", {"idOrigem": base, "idDestino": base + 1, "valor": valor}, auth)
    assert status == esperado, (status, dados)
    assert dados["resultado"] == ("COMMIT" if esperado == 200 else "ABORT"), dados
    print(f"HTTP {status}: {dados['resultado']}; txId={dados['txId']}", flush=True)
    return dados["txId"]


def saldos(auth, outro, base):
    contas = [api.chamar(0, f"/contas/{base}", headers=auth)[1], api.chamar(1, f"/contas/{base + 1}", headers=outro)[1]]
    assert sum(c["saldo"] for c in contas) == 1000, contas
    assert all(c["reservado"] == 0 for c in contas), contas
    return contas


def consulta(url, tx):
    try:
        with urlopen(url.replace("{txId}", tx), timeout=25) as resp:
            return resp.status, json.load(resp)
    except HTTPError as erro:
        return erro.code, json.loads(erro.read())


def comprovante(url, tx):
    status, corpo = consulta(url, tx)
    return corpo if status == 200 else None


def objeto(tx):
    return json.loads(aws("s3", "cp", f"s3://iceibank-comprovantes/comprovantes/{tx}.json", "-"))


def indice(tx):
    return json.loads(aws("dynamodb", "get-item", "--table-name", "comprovantes", "--key", json.dumps({"txId": {"S": tx}})))["Item"]


def invocar(evento):
    executar("docker", "compose", "exec", "-T", "localstack", "sh", "-c", "cat > /tmp/iceibank-lote.json", entrada=json.dumps(evento))
    meta = json.loads(aws("lambda", "invoke", "--function-name", "gerar-comprovante", "--payload", "fileb:///tmp/iceibank-lote.json", "/tmp/iceibank-retorno.json"))
    assert not meta.get("FunctionError"), meta
    return json.loads(compose("exec", "-T", "localstack", "cat", "/tmp/iceibank-retorno.json"))


def iniciar_nuvem():
    print(compose("up", "-d", "--wait", "localstack"), flush=True)
    saida = compose("exec", "-T", "localstack", "sh", "/scripts/init.sh")
    print(saida, flush=True)
    return next(l.split("=", 1)[1] for l in saida.splitlines() if l.startswith("API_URL="))


def verificar(apenas_indisponivel=False):
    configurar()
    if not apenas_indisponivel and not os.environ.get("LOCALSTACK_AUTH_TOKEN"):
        raise SystemExit("Falta LOCALSTACK_AUTH_TOKEN no .env. Nenhum recurso foi alterado.")
    inicio = datetime.now(ZoneInfo("America/Sao_Paulo")).isoformat(timespec="seconds")
    print(inicio, flush=True)
    if apenas_indisponivel:
        # Exige que o emulador esteja parado, para nao interromper um fluxo existente.
        assert not compose("ps", "--status", "running", "-q", "localstack"), "Pare o LocalStack antes desta verificacao isolada."
        url = None
    else:
        print(executar("python3", "scripts/empacotar-lambdas.py"), flush=True)
        url = iniciar_nuvem()
        with urlopen("http://localhost:4566/_localstack/health", timeout=10) as resp:
            saude = json.load(resp)
        (SAIDA / "localstack-saude.json").write_text(json.dumps(saude, indent=2))
    auth, outro, base = preparar_banco()
    resultado = {"inicio": inicio, "modo": "nuvem indisponivel" if apenas_indisponivel else "LocalStack real"}
    if url:
        txs = [transferir(auth, base, 100, 200), transferir(auth, base, 1001, 422)]
        recibos = [aguardar(lambda tx=tx: comprovante(url, tx), "comprovante " + tx) for tx in txs]
        assert [r["resultado"] for r in recibos] == ["COMMIT", "ABORT"]
        for tx, recibo in zip(txs, recibos):
            assert objeto(tx) == recibo
            assert indice(tx)["emitidoEm"]["S"] == recibo["emitidoEm"]
        antes = objeto(txs[0])
        evento = {k: antes[k] for k in ["txId", "resultado", "idOrigem", "idDestino", "valor", "coordenador", "decididaEm"]}
        lote = {"Records": [{"messageId": "repetida", "body": json.dumps(evento)}, {"messageId": "invalida", "body": "json quebrado"}]}
        assert invocar(lote) == {"batchItemFailures": [{"itemIdentifier": "invalida"}]}
        assert objeto(txs[0]) == antes
        assert indice(txs[0])["emitidoEm"]["S"] == antes["emitidoEm"]
        assert consulta(url, "inexistente-" + secrets.token_hex(8))[0] == 404
        resultado.update(api=url, comprovantes=recibos, lote_parcial="apenas invalida", idempotencia=True)
        print(compose("stop", "localstack"), flush=True)
    tx_sem_nuvem = transferir(auth, base, 10, 200)
    resultado.update(tx_sem_nuvem=tx_sem_nuvem, contas=saldos(auth, outro, base))
    def logs_falha():
        linhas = compose("logs", "--no-color", "--since", inicio, "agencia-2")
        return [l for l in linhas.splitlines() if tx_sem_nuvem in l and "NUVEM_PUBLICACAO_FALHOU" in l]
    resultado["falha_publicacao"] = aguardar(logs_falha, "log da falha SNS", 20)
    if url:
        url = iniciar_nuvem()  # O emulador pode recriar seus recursos ao reiniciar.
        time.sleep(3)
        aguardar(lambda: consulta(url, tx_sem_nuvem)[0] == 404, "404 para evento perdido")
        resultado["sem_reenvio_apos_reinicio"] = True
        # Deixa comprovantes consultaveis mesmo se o reinicio apagou os anteriores.
        finais = [transferir(auth, base, 10, 200), transferir(auth, base, 1001, 422)]
        resultado["api"] = url
        resultado["comprovantes_finais"] = [aguardar(lambda tx=tx: comprovante(url, tx), "comprovante final") for tx in finais]
        for tx in finais:
            objeto(tx)
            indice(tx)
        spec_d = importlib.util.spec_from_file_location("parte_d", RAIZ / "scripts/verificar-parte-d.py")
        d = importlib.util.module_from_spec(spec_d)
        spec_d.loader.exec_module(d)
        for numero in [2, 3]:
            d.cenario(numero, "-nuvem")
        resultado["cenarios_d_repetidos"] = [2, 3]
    nome = "nuvem-indisponivel.json" if apenas_indisponivel else "nuvem-resultados.json"
    (SAIDA / nome).write_text(json.dumps(resultado, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps(resultado, ensure_ascii=False, indent=2), flush=True)
    print("Verificacoes concluidas.", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--somente-nuvem-indisponivel", action="store_true")
    verificar(parser.parse_args().somente_nuvem_indisponivel)
