// Consulta o backend Java. Nao precisa de package.json nem de dependencias npm.
// Uso: TOKEN_INTERNO definido no terminal; node transacoes.js [--tx ID]
async function main() {
  const token = process.env.TOKEN_INTERNO || '';
  if (!token.trim()) {
    throw new Error('Defina TOKEN_INTERNO no ambiente antes de executar o script.');
  }
  const args = process.argv.slice(2);
  if (args.length && (args.length !== 2 || args[0] !== '--tx' || !args[1])) {
    throw new Error('Uso: node transacoes.js [--tx ID]');
  }
  const filtro = args[1];
  const portaBase = Number(process.env.PORTA_BASE || 4000);
  const hosts = (process.env.AGENCIAS_HOSTS || 'localhost,localhost,localhost')
    .split(',').map(host => host.trim());
  if (!Number.isInteger(portaBase) || portaBase < 1 || portaBase > 65533 || hosts.length !== 3) {
    throw new Error('Confira PORTA_BASE e os tres enderecos de AGENCIAS_HOSTS.');
  }
  console.log('Consulta: ' + new Date().toLocaleString('pt-BR', {
    timeZone: 'America/Sao_Paulo',
  }) + ' (America/Sao_Paulo)');
  if (filtro) console.log('Filtro txId: ' + filtro);

  for (let id = 0; id < 3; id++) {
    const url = process.env[`AGENCIA_URL_${id}`] || `http://${hosts[id]}:${portaBase + id}`;
    console.log(`\n=== Agencia ${id} (${url}) ===`);
    try {
      const resposta = await fetch(`${url}/2pc/transacoes`, {
        headers: { 'x-token-interno': token },
        signal: AbortSignal.timeout(2000),
      });
      if (!resposta.ok) {
        console.log(`  resposta HTTP ${resposta.status} (confira TOKEN_INTERNO)`);
        continue;
      }
      const dados = await resposta.json();
      const coordenacoes = dados.coordenacoes.filter(c => !filtro || c.txId === filtro);
      const participacoes = dados.participacoes.filter(p => !filtro || p.txId === filtro);
      console.log(`  vetor=[${dados.vetor.join(', ')}]`);
      for (const c of coordenacoes) {
        console.log(`  [coordenador] ${c.txId.slice(0, 8)} estado=${c.estado} decisao=${c.decisao}`);
      }
      for (const p of participacoes) {
        const op = p.operacao;
        console.log(`  [participante] ${p.txId.slice(0, 8)} ${op.tipo} conta ${op.idConta} valor ${op.valor} estado=${p.estado} coord=${p.coordenador}`);
      }
      if (!coordenacoes.length && !participacoes.length) {
        console.log(filtro ? '  (nenhuma transacao com esse ID)' : '  (nenhuma transacao)');
      }
    } catch (erro) {
      console.log('  fora do ar ou sem resposta valida dentro de 2 segundos');
    }
  }
}

main().catch(erro => {
  console.error(erro.message);
  process.exitCode = 1;
});
