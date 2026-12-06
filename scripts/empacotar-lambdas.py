"""Compila as Lambdas Java 21 e empacota seus JARs em lib/, conforme o runtime AWS."""
from pathlib import Path
import os
import subprocess
import zipfile

RAIZ = Path(__file__).resolve().parents[1]
PASTA = RAIZ / "serverless"

if __name__ == "__main__":
    wrapper = RAIZ / "agencia" / ("mvnw.cmd" if os.name == "nt" else "mvnw")
    subprocess.run([str(wrapper), "-q", "-f", str(PASTA / "pom.xml"), "clean", "package"], cwd=RAIZ, check=True)
    destino = PASTA / "build"
    destino.mkdir(exist_ok=True)
    jars = [PASTA / "target/comprovantes-1.0.0.jar", *sorted((PASTA / "target/lib").glob("*.jar"))]
    for nome in ["gerar-comprovante", "consultar-comprovante"]:
        caminho = destino / (nome + ".zip")
        with zipfile.ZipFile(caminho, "w", zipfile.ZIP_DEFLATED) as pacote:
            for arquivo in jars: pacote.write(arquivo, "lib/" + arquivo.name)
        print(caminho.relative_to(RAIZ))
