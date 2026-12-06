import test from 'node:test';
import assert from 'node:assert/strict';
import { PutObjectCommand, GetObjectCommand } from '@aws-sdk/client-s3';
import { PutCommand, GetCommand } from '@aws-sdk/lib-dynamodb';
import { criarHandler as gerar } from '../gerar-comprovante/index.mjs';
import { criarHandler as consultar } from '../consultar-comprovante/index.mjs';

function memoria() {
  const objetos = new Map();
  const itens = new Map();
  let falharDynamo = false;
  const s3 = { async send(command) {
    const input = command.input;
    if (command instanceof PutObjectCommand) {
      assert.equal(input.IfNoneMatch, '*');
      if (objetos.has(input.Key)) throw Object.assign(new Error('Existe'), { name: 'PreconditionFailed' });
      objetos.set(input.Key, input.Body);
      return {};
    }
    assert.ok(command instanceof GetObjectCommand);
    if (!objetos.has(input.Key)) throw new Error('Objeto ausente');
    return { Body: { transformToString: async () => objetos.get(input.Key) } };
  } };
  const dynamo = { async send(command) {
    const input = command.input;
    if (command instanceof PutCommand) {
      if (falharDynamo) throw new Error('Dynamo indisponivel');
      assert.equal(input.ConditionExpression, 'attribute_not_exists(txId)');
      if (itens.has(input.Item.txId)) throw Object.assign(new Error('Existe'), { name: 'ConditionalCheckFailedException' });
      itens.set(input.Item.txId, input.Item);
      return {};
    }
    assert.ok(command instanceof GetCommand);
    return { Item: itens.get(input.Key.txId) };
  } };
  return { s3, dynamo, objetos, itens, bucket: 'teste', tabela: 'teste',
    falharDynamo: valor => { falharDynamo = valor; } };
}
const evento = (txId = 'tx-1', resultado = 'COMMIT') => ({
  txId, resultado, idOrigem: 0, idDestino: 1, valor: 100, coordenador: 2,
  decididaEm: '2026-12-06T12:00:00Z',
});
const registro = (id, ev) => ({ messageId: id, body: JSON.stringify(ev) });

test('reentrega preserva o mesmo comprovante e o mesmo horario no S3 e DynamoDB', async () => {
  const m = memoria(); const handler = gerar(m);
  const lote = { Records: [registro('m1', evento())] };
  assert.deepEqual(await handler(lote), { batchItemFailures: [] });
  const antes = m.objetos.get('comprovantes/tx-1.json');
  assert.deepEqual(await handler(lote), { batchItemFailures: [] });
  assert.equal(m.objetos.get('comprovantes/tx-1.json'), antes);
  assert.equal(m.objetos.size, 1); assert.equal(m.itens.size, 1);
  assert.equal(JSON.parse(antes).emitidoEm, m.itens.get('tx-1').emitidoEm);
});

test('falha parcial devolve apenas o ID invalido e aceita envelope SNS', async () => {
  const m = memoria();
  const r = await gerar(m)({ Records: [registro('bom', evento()),
    { messageId: 'ruim', body: '{invalido' }, registro('sns', { Message: JSON.stringify(evento('tx-2', 'ABORT')) })] });
  assert.deepEqual(r, { batchItemFailures: [{ itemIdentifier: 'ruim' }] });
  assert.equal(m.itens.size, 2); assert.equal(m.itens.get('tx-2').resultado, 'ABORT');
});

test('falha no Dynamo apos S3 e recuperada sem mudar o comprovante', async () => {
  const m = memoria(); const handler = gerar(m); const lote = { Records: [registro('m1', evento())] };
  m.falharDynamo(true);
  assert.deepEqual(await handler(lote), { batchItemFailures: [{ itemIdentifier: 'm1' }] });
  const antes = m.objetos.get('comprovantes/tx-1.json');
  m.falharDynamo(false);
  assert.deepEqual(await handler(lote), { batchItemFailures: [] });
  assert.equal(m.objetos.get('comprovantes/tx-1.json'), antes);
  assert.equal(m.itens.get('tx-1').emitidoEm, JSON.parse(antes).emitidoEm);
});

test('mesmo txId com outros dados nao sobrescreve comprovante', async () => {
  const m = memoria(); const handler = gerar(m);
  await handler({ Records: [registro('primeiro', evento())] });
  const antes = m.objetos.get('comprovantes/tx-1.json');
  const r = await handler({ Records: [registro('conflitante', { ...evento(), valor: 200 })] });
  assert.deepEqual(r, { batchItemFailures: [{ itemIdentifier: 'conflitante' }] });
  assert.equal(m.objetos.get('comprovantes/tx-1.json'), antes);
  assert.equal(m.itens.get('tx-1').valor, 100);
});

test('duas entregas concorrentes continuam com um unico comprovante', async () => {
  const m = memoria(); const handler = gerar(m);
  const lote = { Records: [registro('m1', evento())] };
  const respostas = await Promise.all([handler(lote), handler(lote)]);
  assert.ok(respostas.every(r => r.batchItemFailures.length === 0));
  assert.equal(m.objetos.size, 1); assert.equal(m.itens.size, 1);
});

test('consulta devolve 200 e 404, com validacao de txId', async () => {
  const m = memoria(); await gerar(m)({ Records: [registro('m1', evento())] });
  const handler = consultar(m);
  const ok = await handler({ pathParameters: { txId: 'tx-1' } });
  assert.equal(ok.statusCode, 200); assert.equal(JSON.parse(ok.body).resultado, 'COMMIT');
  assert.equal((await handler({ pathParameters: { txId: 'ausente' } })).statusCode, 404);
  assert.equal((await handler({ pathParameters: { txId: '../invalido' } })).statusCode, 400);
});

test('indice existente com S3 indisponivel devolve 503, sem fingir 404', async () => {
  const m = memoria(); await gerar(m)({ Records: [registro('m1', evento())] });
  m.objetos.clear();
  assert.equal((await consultar(m)({ pathParameters: { txId: 'tx-1' } })).statusCode, 503);
});
