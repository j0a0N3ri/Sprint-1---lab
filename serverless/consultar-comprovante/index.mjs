import { S3Client, GetObjectCommand } from '@aws-sdk/client-s3';
import { DynamoDBClient } from '@aws-sdk/client-dynamodb';
import { DynamoDBDocumentClient, GetCommand } from '@aws-sdk/lib-dynamodb';

const resposta = (statusCode, corpo) => ({ statusCode,
  headers: { 'content-type': 'application/json; charset=utf-8' }, body: JSON.stringify(corpo) });

export function criarHandler({ s3, dynamo, bucket, tabela }) {
  return async event => {
    const txId = event.pathParameters?.txId;
    if (!txId || !/^[a-zA-Z0-9][a-zA-Z0-9_-]{0,127}$/.test(txId)) {
      return resposta(400, { erro: 'Informe um txId valido.' });
    }
    try {
      const indice = await dynamo.send(new GetCommand({ TableName: tabela, Key: { txId }, ConsistentRead: true }));
      if (!indice.Item) return resposta(404, { erro: 'Comprovante nao encontrado.' });
      const arquivo = await s3.send(new GetObjectCommand({ Bucket: bucket, Key: indice.Item.chaveS3 }));
      const comprovante = JSON.parse(await arquivo.Body.transformToString());
      return resposta(200, comprovante);
    } catch (erro) {
      console.error('falha ao consultar comprovante', txId, erro.name);
      return resposta(503, { erro: 'Consulta indisponivel no momento.' });
    }
  };
}

export const handler = criarHandler({
  s3: new S3Client({ forcePathStyle: Boolean(process.env.AWS_ENDPOINT_URL), maxAttempts: 2 }),
  dynamo: DynamoDBDocumentClient.from(new DynamoDBClient({ maxAttempts: 2 })),
  bucket: process.env.BUCKET || 'iceibank-comprovantes',
  tabela: process.env.TABELA || 'comprovantes',
});
