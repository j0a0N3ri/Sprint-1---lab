"""Empacota index.mjs e as dependencias fixadas pelo package-lock.json."""
from pathlib import Path
import subprocess
import zipfile

RAIZ = Path(__file__).resolve().parents[1]
PASTA = RAIZ / "serverless"

if __name__ == "__main__":
    subprocess.run(["npm", "ci", "--omit=dev", "--ignore-scripts"], cwd=PASTA, check=True)
    destino = PASTA / "build"
    destino.mkdir(exist_ok=True)
    for nome in ["gerar-comprovante", "consultar-comprovante"]:
        caminho = destino / (nome + ".zip")
        with zipfile.ZipFile(caminho, "w", zipfile.ZIP_DEFLATED) as pacote:
            pacote.write(PASTA / nome / "index.mjs", "index.mjs")
            for arquivo in sorted((PASTA / "node_modules").rglob("*")):
                if arquivo.is_file(): pacote.write(arquivo, arquivo.relative_to(PASTA))
        print(caminho.relative_to(RAIZ))
