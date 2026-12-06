"""Executa quedas reais do 2PC sem apagar contas, volumes ou segredos."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from decimal import Decimal
import importlib.util
import json
import os
from pathlib import Path
import secrets
import subprocess
import time
from zoneinfo import ZoneInfo

RAIZ = Path(__file__).resolve().parents[1]
SAIDA = RAIZ / "evidencias/sprint4"
# Reutiliza o cliente HTTP das verificacoes da Parte C.
spec = importlib.util.spec_from_file_location("cliente_parte_c", RAIZ / "scripts/verificar-parte-c.py")
api = importlib.util.module_from_spec(spec)
spec.loader.exec_module(api)


def agora():
    return datetime.now(ZoneInfo("America/Sao_Paulo")).isoformat(timespec="seconds")


def executar(*args, env=None, capturar=False, conferir=True):
    r = subprocess.run(args, cwd=RAIZ, env=env, text=True, capture_output=True)
    if conferir and r.returncode:
        raise RuntimeError("Comando falhou: " + " ".join(args[:5]) + "\n" + r.stderr[-1200:])
    if not capturar:
        print(r.stdout.strip() or r.stderr.strip(), flush=True)
    return r


def ambiente(agencia=None, ponto=""):
    env = dict(os.environ)
    for i in range(3):
        env[f"FALHA_2PC_{i}"] = ponto if i == agencia else ""
    return env


def compose(*args, env=None):
    print("$ docker compose " + " ".join(args), flush=True)
    return executar("docker", "compose", *args, env=env or ambiente())


def volume(id_agencia):
    cid = executar("docker", "compose", "ps", "-a", "-q", f"agencia-{id_agencia}", capturar=True).stdout.strip()
    return executar("docker", "inspect", "--format",
        '{{range .Mounts}}{{if eq .Destination "/dados"}}{{.Name}}{{end}}{{end}}', cid, capturar=True).stdout.strip()


def ler_estado(id_agencia):
    r = executar("docker", "run", "--rm", "--network", "none", "-v", volume(id_agencia) + ":/dados:ro",
        "--entrypoint", "cat", "iceibank-agencia:local", f"/dados/estado-agencia-{id_agencia}.json", capturar=True)
    return json.loads(r.stdout, parse_float=Decimal)


def fotografar_estado():
    # Le tambem agencias paradas por um container auxiliar somente de leitura.
    estados = [ler_estado(i) for i in range(3)]
    total = sum((Decimal(str(c["saldo"])) for e in estados for c in e["contas"].values()), Decimal(0))
    reservado = sum((Decimal(str(c.get("reservado", 0))) for e in estados for c in e["contas"].values()), Decimal(0))
    preparadas = sum(p["estado"] == "PREPARADO" for e in estados for p in e["participacoes"].values())
    return {"soma_global": str(total), "reserva_global": str(reservado), "participacoes_preparadas": preparadas}, estados


def esperar_todas():
    fim = time.monotonic() + 100
    while time.monotonic() < fim:
        try:
            lideres = [api.chamar(i, "/bully/lider")[1]["liderAtual"] for i in range(3)]
            if lideres == [2, 2, 2]:
                return
        except Exception:
            pass
        time.sleep(1)
    raise RuntimeError("As tres agencias nao voltaram a lider 2 em 100 segundos")


def esperar_final(tx_id, interno):
    fim = time.monotonic() + 100
    while time.monotonic() < fim:
        try:
            coords = api.chamar(2, "/2pc/transacoes", headers=interno)[1]["coordenacoes"]
            coord = next(c for c in coords if c["txId"] == tx_id)
            preparadas = [p for i in range(3) for p in api.chamar(i, "/2pc/transacoes", headers=interno)[1]["participacoes"]
                if p["txId"] == tx_id and p["estado"] == "PREPARADO"]
            if coord["estado"] == "CONCLUIDA" and not preparadas:
                return coord
        except Exception:
            pass
        time.sleep(1)
    raise RuntimeError("Transacao nao estabilizou: " + tx_id)


def esperar_marcador(id_agencia, ponto):
    fim = time.monotonic() + 20
    while time.monotonic() < fim:
        r = executar("docker", "compose", "exec", "-T", f"agencia-{id_agencia}", "test", "-f",
            f"/dados/falha-{id_agencia}-{ponto}.consumida", capturar=True, conferir=False)
        if r.returncode == 0:
            return
        time.sleep(0.1)
    raise RuntimeError("O ponto de falha nao disparou: " + ponto)


def localizar_tx(origem):
    return next(c for c in ler_estado(2)["coordenacoes"].values()
        if any(p["operacao"]["tipo"] == "DEBITO" and p["operacao"]["idConta"] == origem for p in c["participantes"]))


def guardar_logs(numero, inicio, tx_id, sufixo):
    r = executar("docker", "compose", "logs", "--no-color", "--since", inicio, capturar=True)
    linhas = [linha.rstrip() for linha in r.stdout.splitlines()
        if (tx_id and tx_id in linha) or "FALHA INJETADA" in linha]
    (SAIDA / f"falha-cenario-{numero}{sufixo}-logs.txt").write_text(inicio + "\n" + "\n".join(linhas) + "\n")
    return linhas


def cenario(numero, sufixo="", observar=False):
    inicio = agora()
    print(f"\n{inicio} — CENARIO {numero}", flush=True)
    interno = api.token_interno()
    esperar_todas()
    auth = api.login(0, "ana")
    origem = secrets.randbelow(100000) * 3 + 1500000
    destino = origem + 1
    for agencia, conta, saldo in [(0, origem, 1000), (1, destino, 0)]:
        status, resposta = api.chamar(agencia, "/contas", {"id": conta, "nomeAluno": "Teste falha", "saldoInicial": saldo}, auth)
        assert status == 201, resposta
    antes, _ = fotografar_estado()
    assert Decimal(antes["reserva_global"]) == 0, antes
    print("ANTES: " + json.dumps(antes), flush=True)
    resultado = {"cenario": numero, "inicio": inicio, "origem": origem, "destino": destino, "antes": antes}
    alvo = 0 if numero == 2 else 2
    ponto = {2: "participante-apos-votar", 3: "coordenador-antes-de-decidir",
             4: "coordenador-apos-decidir", 5: "coordenador-antes-de-decidir"}.get(numero)
    tx_id = None
    try:
        if numero == 1:
            compose("stop", "agencia-1")
        else:
            # Remove somente o marcador especifico deste teste, nunca o estado.
            compose("exec", "-T", f"agencia-{alvo}", "rm", "-f", f"/dados/falha-{alvo}-{ponto}.consumida")
            compose("up", "-d", "--force-recreate", "--no-deps", "--wait", f"agencia-{alvo}", env=ambiente(alvo, ponto))
            esperar_todas()
        if numero == 5:
            cid = executar("docker", "compose", "ps", "-q", "agencia-2", capturar=True).stdout.strip()
            executar("docker", "update", "--restart=no", cid)
            print("Reinicio automatico desativado so para observar o bloqueio", flush=True)
        entrada = 2 if numero == 2 else 0
        valor = 1000 if numero == 5 else 100
        pedido = {"idOrigem": origem, "idDestino": destino, "valor": valor}
        with ThreadPoolExecutor(max_workers=1) as pool:
            requisicao = pool.submit(api.chamar, entrada, "/transferencias", pedido, auth)
            if ponto:
                esperar_marcador(alvo, ponto)
                print("PONTO DE QUEDA observado: " + ponto, flush=True)
            if numero == 5:
                compose("stop", "--timeout", "2", "agencia-2")
                time.sleep(5)
                bloqueio, estados = fotografar_estado()
                resultado["durante_bloqueio"] = bloqueio
                tx_id = next(c["txId"] for c in estados[2]["coordenacoes"].values()
                    if any(p["operacao"]["idConta"] == origem for p in c["participantes"]))
                resultado["txId"] = tx_id
                print("BLOQUEIO: " + json.dumps(bloqueio), flush=True)
                assert Decimal(bloqueio["soma_global"]) == Decimal(antes["soma_global"]), bloqueio
                assert estados[0]["contas"][str(origem)]["reservado"] == 1000
                status, conta = api.chamar(0, f"/contas/{origem}", headers=auth)
                assert status == 200 and conta["disponivel"] == 0, conta
                status_saque, erro = api.chamar(0, f"/contas/{origem}/sacar", {"valor": 1000}, auth)
                resultado["saque_durante_bloqueio"] = {"http": status_saque, "resposta": erro}
                print(f"SAQUE de 1000: HTTP {status_saque}; {erro}", flush=True)
                lideres = [api.chamar(i, "/bully/lider")[1]["liderAtual"] for i in [0, 1]]
                resultado["lideres_sem_coordenador"] = lideres
                print("Lideres vistos pelas agencias restantes: " + str(lideres), flush=True)
                bloqueadas = guardar_logs(numero, inicio, tx_id, sufixo)
                assert any("2PC_BLOQUEADA_AGUARDANDO_COORDENADOR" in linha for linha in bloqueadas), bloqueadas
                resultado["http_saque_conforme_roteiro"] = status_saque == 422
                if observar:
                    env_node = dict(os.environ)
                    env_node["TOKEN_INTERNO"] = interno["x-token-interno"]
                    consulta = executar("node", "agencia/transacoes.js", "--tx", tx_id,
                        env=env_node, capturar=True)
                    assert consulta.stdout.count("estado=PREPARADO") == 2, consulta.stdout
                    assert "fora do ar" in consulta.stdout, consulta.stdout
                    assert "[coordenador]" not in consulta.stdout, consulta.stdout
                    (SAIDA / "transacoes-bloqueio.txt").write_text(consulta.stdout)
                    # O script HTTP nao consulta uma agencia parada. Este dado vem do volume.
                    coordenacao = estados[2]["coordenacoes"][tx_id]
                    assert coordenacao["estado"] == "PREPARANDO" and coordenacao["decisao"] is None
                    (SAIDA / "transacoes-coordenador-parado.json").write_text(json.dumps({
                        "fonte": "Volume da agencia 2, montado somente para leitura durante o bloqueio",
                        "coordenacao": coordenacao,
                    }, indent=2, ensure_ascii=False, default=str) + "\n")
                    print("TRANSACOES.JS DURANTE O BLOQUEIO:\n" + consulta.stdout, flush=True)
                # Retoma antes de conferir o contrato HTTP, para nao deixar reservas presas se falhar.
                compose("start", "agencia-2")
            try:
                status, corpo = requisicao.result(timeout=30)
                resultado["cliente"] = {"http": status, "corpo": corpo}
                print("CLIENTE: " + json.dumps(resultado["cliente"]), flush=True)
            except Exception as erro:
                resultado["cliente"] = {"erro_transporte": str(erro)}
                print("CLIENTE perdeu a conexao: " + str(erro), flush=True)
        coord = localizar_tx(origem)
        tx_id = coord["txId"]
        resultado["txId"] = tx_id
        print("TRANSACAO: " + tx_id, flush=True)
        if numero == 1:
            assert resultado["cliente"]["http"] == 422
            compose("start", "agencia-1")
        coord = esperar_final(tx_id, interno)
        esperado = "COMMIT" if numero == 4 else "ABORT"
        assert coord["decisao"] == esperado, coord
        depois, estados = fotografar_estado()
        resultado["decisao"] = coord["decisao"]
        resultado["depois"] = depois
        resultado["saldos_teste"] = [str(estados[0]["contas"][str(origem)]["saldo"]), str(estados[1]["contas"][str(destino)]["saldo"])]
        assert Decimal(depois["soma_global"]) == Decimal(antes["soma_global"]), (antes, depois)
        assert Decimal(depois["reserva_global"]) == 0 and depois["participacoes_preparadas"] == 0, depois
        assert resultado["saldos_teste"] == (["900", "100"] if numero == 4 else ["1000", "0"]), resultado
        linhas = guardar_logs(numero, inicio, tx_id, sufixo)
        resultado["resolvida_por_consulta"] = any("2PC_RESOLVIDA_POR_CONSULTA" in linha for linha in linhas)
        resultado["aborto_presumido"] = any("2PC_ABORTO_PRESUMIDO" in linha for linha in linhas)
        if numero in [3, 5]:
            assert resultado["aborto_presumido"], linhas
        print("DEPOIS: " + json.dumps(depois), flush=True)
        print("SALDOS DO TESTE: " + str(resultado["saldos_teste"]), flush=True)
        if numero == 5:
            assert resultado["http_saque_conforme_roteiro"], "O saque foi recusado, mas o codigo HTTP divergiu do 422 exigido."
        resultado["sucesso"] = True
        print("OK: soma global preservada; nenhuma reserva ou participacao PREPARADA restante", flush=True)
    except Exception as erro:
        resultado["sucesso"] = False
        resultado["falha"] = str(erro)
        print("DIVERGENCIA: " + str(erro), flush=True)
        raise
    finally:
        (SAIDA / f"falha-cenario-{numero}{sufixo}.json").write_text(json.dumps(resultado, indent=2, ensure_ascii=False, default=str) + "\n")
        # Restaura todos os servicos e sua politica on-failure; nao altera o .env.
        if numero == 1:
            compose("start", "agencia-1")
        else:
            compose("up", "-d", "--force-recreate", "--no-deps", "--wait", f"agencia-{alvo}", env=ambiente())
        esperar_todas()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cenario", type=int, choices=range(1, 6))
    parser.add_argument("--rotulo", default="")
    parser.add_argument("--observar-transacoes", action="store_true")
    args = parser.parse_args()
    if args.rotulo and not args.rotulo.replace("-", "").isalnum():
        parser.error("Rotulo precisa conter apenas letras, numeros e hifens")
    for numero in ([args.cenario] if args.cenario else range(1, 6)):
        cenario(numero, "-" + args.rotulo if args.rotulo else "", args.observar_transacoes)
