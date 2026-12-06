import { S3Client, PutObjectCommand, GetObjectCommand } from '@aws-sdk/client-s3';
import { DynamoDBClient } from '@aws-sdk/client-dynamodb';
import { DynamoDBDocumentClient, PutCommand, GetCommand } from '@aws-sdk/lib-dynamodb';

const campos = ['txId', 'resultado', 'idOrigem', 'idDestino', 'valor', 'coordenador', 'decididaEm'];

function lerEvento(corpo) {
  const externo = JSON.parse(corpo);
  const ev = typeof externo.Message === 'string' ? JSON.parse(externo.Message) : externo;
  if (!ev || !/^[a-zA-Z0-9][a-zA-Z0-9_-]{0,127}$/.test(ev.txId || '')
      || !['COMMIT', 'ABORT'].includes(ev.resultado)
      || !Number.isInteger(ev.idOrigem) || ev.idOrigem < 0
      || !Number.isInteger(ev.idDestino) || ev.idDestino < 0 || ev.idOrigem === ev.idDestino
      || !Number.isFinite(ev.valor) || ev.valor <= 0
      || ![0, 1, 2].includes(ev.coordenador) || !Number.isFinite(Date.parse(ev.decididaEm))) {
    throw new Error('Evento de transferencia invalido');
  }
  return Object.fromEntries(campos.map(campo => [campo, ev[campo]]));
}

function conferirMesmoEvento(recebido, salvo) {
  if (campos.some(campo => recebido[campo] !== salvo[campo])) {
    throw new Error('txId ja utilizado por outro evento');
  }
}

export function criarHandler({ s3, dynamo, bucket, tabela }) {
  return async event => {
    const falhas = [];
    for (const registro of event.Records) {
      try {
        const ev = lerEvento(registro.body);
        let comprovante = { ...ev, emitidoEm: new Date().toISOString(),
          mensagem: ev.resultado === 'COMMIT' ? 'Transferencia confirmada.' : 'Transferencia nao realizada.' };
        const chaveS3 = `comprovantes/${ev.txId}.json`;
        try {
          // Uma reentrega nao sobrescreve o primeiro comprovante nem seu horario.
          await s3.send(new PutObjectCommand({ Bucket: bucket, Key: chaveS3,
            Body: JSON.stringify(comprovante), ContentType: 'application/json', IfNoneMatch: '*' }));
        } catch (erro) {
          if (erro.name !== 'PreconditionFailed' && erro.$metadata?.httpStatusCode !== 412) throw erro;
          const existente = await s3.send(new GetObjectCommand({ Bucket: bucket, Key: chaveS3 }));
          comprovante = JSON.parse(await existente.Body.transformToString());
          conferirMesmoEvento(ev, comprovante);
        }
        try {
          await dynamo.send(new PutCommand({ TableName: tabela,
            Item: { ...comprovante, chaveS3 }, ConditionExpression: 'attribute_not_exists(txId)' }));
        } catch (erro) {
          if (erro.name !== 'ConditionalCheckFailedException') throw erro;
          const existente = await dynamo.send(new GetCommand({ TableName: tabela,
            Key: { txId: ev.txId }, ConsistentRead: true }));
          conferirMesmoEvento(comprovante, existente.Item || {});
          if (existente.Item.emitidoEm !== comprovante.emitidoEm) throw new Error('Indice e comprovante divergentes');
        }
      } catch (erro) {
        console.error('falha ao processar', registro.messageId, erro.name);
        falhas.push({ itemIdentifier: registro.messageId });
      }
    }
    return { batchItemFailures: falhas };
  };
}

export const handler = criarHandler({
  s3: new S3Client({ forcePathStyle: Boolean(process.env.AWS_ENDPOINT_URL), maxAttempts: 2 }),
  dynamo: DynamoDBDocumentClient.from(new DynamoDBClient({ maxAttempts: 2 })),
  bucket: process.env.BUCKET || 'iceibank-comprovantes',
  tabela: process.env.TABELA || 'comprovantes',
});
