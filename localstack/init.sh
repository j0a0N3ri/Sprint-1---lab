#!/bin/sh
# Executar dentro do LocalStack: docker compose exec localstack sh /scripts/init.sh
set -eu
CONTA=000000000000
REGIAO=us-east-1
export AWS_DEFAULT_REGION=$REGIAO AWS_ACCESS_KEY_ID=test AWS_SECRET_ACCESS_KEY=test
TOPICO=arn:aws:sns:$REGIAO:$CONTA:iceibank-transferencias-concluidas
FILA_ARN=arn:aws:sqs:$REGIAO:$CONTA:comprovantes
PAPEL=arn:aws:iam::$CONTA:role/iceibank-lambda-role
TMP_INIT=$(mktemp -d /tmp/iceibank-init.XXXXXX)
trap 'rm -rf "$TMP_INIT"' EXIT

awslocal sts get-caller-identity >/dev/null
printf 'Criando topico e fila...\n'
awslocal sns create-topic --name iceibank-transferencias-concluidas >/dev/null
FILA_URL=$(awslocal sqs create-queue --queue-name comprovantes --query QueueUrl --output text)
cat > "$TMP_INIT/fila.json" <<EOF
{"VisibilityTimeout":"180","Policy":"{\"Version\":\"2012-10-17\",\"Statement\":[{\"Effect\":\"Allow\",\"Principal\":{\"Service\":\"sns.amazonaws.com\"},\"Action\":\"sqs:SendMessage\",\"Resource\":\"$FILA_ARN\",\"Condition\":{\"ArnEquals\":{\"aws:SourceArn\":\"$TOPICO\"}}}]}"}
EOF
awslocal sqs set-queue-attributes --queue-url "$FILA_URL" --attributes "file://$TMP_INIT/fila.json"
INSCRICAO=$(awslocal sns list-subscriptions-by-topic --topic-arn "$TOPICO" --query "Subscriptions[?Endpoint=='$FILA_ARN'].SubscriptionArn | [0]" --output text)
if [ "$INSCRICAO" = None ] || [ -z "$INSCRICAO" ]; then
  INSCRICAO=$(awslocal sns subscribe --topic-arn "$TOPICO" --protocol sqs --notification-endpoint "$FILA_ARN" --attributes RawMessageDelivery=true --query SubscriptionArn --output text)
fi
awslocal sns set-subscription-attributes --subscription-arn "$INSCRICAO" --attribute-name RawMessageDelivery --attribute-value true

printf 'Criando bucket e tabela...\n'
if ! awslocal s3api head-bucket --bucket iceibank-comprovantes >/dev/null 2>&1; then
  awslocal s3api create-bucket --bucket iceibank-comprovantes >/dev/null
fi
if ! awslocal dynamodb describe-table --table-name comprovantes >/dev/null 2>&1; then
  awslocal dynamodb create-table --table-name comprovantes --attribute-definitions AttributeName=txId,AttributeType=S --key-schema AttributeName=txId,KeyType=HASH --billing-mode PAY_PER_REQUEST >/dev/null
fi
awslocal dynamodb wait table-exists --table-name comprovantes

printf 'Configurando permissoes das Lambdas...\n'
if ! awslocal iam get-role --role-name iceibank-lambda-role >/dev/null 2>&1; then
  awslocal iam create-role --role-name iceibank-lambda-role --assume-role-policy-document '{"Version":"2012-10-17","Statement":[{"Effect":"Allow","Principal":{"Service":"lambda.amazonaws.com"},"Action":"sts:AssumeRole"}]}' >/dev/null
fi
cat > "$TMP_INIT/permissoes.json" <<EOF
{"Version":"2012-10-17","Statement":[
 {"Effect":"Allow","Action":["sqs:ReceiveMessage","sqs:DeleteMessage","sqs:GetQueueAttributes"],"Resource":"$FILA_ARN"},
 {"Effect":"Allow","Action":["s3:PutObject","s3:GetObject"],"Resource":"arn:aws:s3:::iceibank-comprovantes/comprovantes/*"},
 {"Effect":"Allow","Action":["dynamodb:PutItem","dynamodb:GetItem"],"Resource":"arn:aws:dynamodb:$REGIAO:$CONTA:table/comprovantes"},
 {"Effect":"Allow","Action":["logs:CreateLogGroup","logs:CreateLogStream","logs:PutLogEvents"],"Resource":"arn:aws:logs:$REGIAO:$CONTA:*"}
]}
EOF
awslocal iam put-role-policy --role-name iceibank-lambda-role --policy-name iceibank-comprovantes --policy-document "file://$TMP_INIT/permissoes.json"
case $(uname -m) in aarch64|arm64) ARQUITETURA=arm64 ;; *) ARQUITETURA=x86_64 ;; esac
# Evita consumir mensagens durante a troca de runtime/codigo.
MAPEAMENTO=$(awslocal lambda list-event-source-mappings --function-name gerar-comprovante --event-source-arn "$FILA_ARN" --query 'EventSourceMappings[0].UUID' --output text)
if [ "$MAPEAMENTO" != None ] && [ -n "$MAPEAMENTO" ]; then
  awslocal lambda update-event-source-mapping --uuid "$MAPEAMENTO" --no-enabled >/dev/null
fi
for FUNCAO in gerar-comprovante consultar-comprovante; do
  case "$FUNCAO" in gerar-comprovante) HANDLER=br.edu.iceibank.comprovantes.GerarComprovante::handleRequest ;; *) HANDLER=br.edu.iceibank.comprovantes.ConsultarComprovante::handleRequest ;; esac
  printf 'Configurando Lambda %s...\n' "$FUNCAO"
  if awslocal lambda get-function --function-name "$FUNCAO" >/dev/null 2>&1; then
    awslocal lambda update-function-code --function-name "$FUNCAO" --zip-file "fileb:///serverless/$FUNCAO.zip" >/dev/null
    awslocal lambda wait function-updated-v2 --function-name "$FUNCAO"
    awslocal lambda update-function-configuration --function-name "$FUNCAO" --runtime java21 --handler "$HANDLER" --timeout 30 --memory-size 512 --environment 'Variables={BUCKET=iceibank-comprovantes,TABELA=comprovantes,AWS_ENDPOINT_URL=http://localstack:4566}' >/dev/null
    awslocal lambda wait function-updated-v2 --function-name "$FUNCAO"
  else
    awslocal lambda create-function --function-name "$FUNCAO" --runtime java21 --architectures "$ARQUITETURA" --handler "$HANDLER" --role "$PAPEL" --timeout 30 --memory-size 512 --zip-file "fileb:///serverless/$FUNCAO.zip" --environment 'Variables={BUCKET=iceibank-comprovantes,TABELA=comprovantes,AWS_ENDPOINT_URL=http://localstack:4566}' >/dev/null
  fi
  awslocal lambda wait function-active-v2 --function-name "$FUNCAO"
done
MAPEAMENTO=$(awslocal lambda list-event-source-mappings --function-name gerar-comprovante --event-source-arn "$FILA_ARN" --query 'EventSourceMappings[0].UUID' --output text)
if [ "$MAPEAMENTO" = None ] || [ -z "$MAPEAMENTO" ]; then
  awslocal lambda create-event-source-mapping --function-name gerar-comprovante --event-source-arn "$FILA_ARN" --batch-size 5 --function-response-types ReportBatchItemFailures >/dev/null
else
  awslocal lambda update-event-source-mapping --uuid "$MAPEAMENTO" --batch-size 5 --function-response-types ReportBatchItemFailures --enabled >/dev/null
fi

printf 'Configurando API Gateway...\n'
API_ID=$(awslocal apigateway get-rest-apis --query "items[?name=='iceibank-comprovantes'].id | [0]" --output text)
if [ "$API_ID" = None ] || [ -z "$API_ID" ]; then
  API_ID=$(awslocal apigateway create-rest-api --name iceibank-comprovantes --query id --output text)
fi
RAIZ_ID=$(awslocal apigateway get-resources --rest-api-id "$API_ID" --query "items[?path=='/'].id | [0]" --output text)
RECURSO=$(awslocal apigateway get-resources --rest-api-id "$API_ID" --query "items[?path=='/comprovantes'].id | [0]" --output text)
if [ "$RECURSO" = None ] || [ -z "$RECURSO" ]; then
  RECURSO=$(awslocal apigateway create-resource --rest-api-id "$API_ID" --parent-id "$RAIZ_ID" --path-part comprovantes --query id --output text)
fi
CONSULTA=$(awslocal apigateway get-resources --rest-api-id "$API_ID" --query "items[?path=='/comprovantes/{txId}'].id | [0]" --output text)
if [ "$CONSULTA" = None ] || [ -z "$CONSULTA" ]; then
  CONSULTA=$(awslocal apigateway create-resource --rest-api-id "$API_ID" --parent-id "$RECURSO" --path-part '{txId}' --query id --output text)
fi
if ! awslocal apigateway get-method --rest-api-id "$API_ID" --resource-id "$CONSULTA" --http-method GET >/dev/null 2>&1; then
  awslocal apigateway put-method --rest-api-id "$API_ID" --resource-id "$CONSULTA" --http-method GET --authorization-type NONE >/dev/null
fi
awslocal apigateway put-integration --rest-api-id "$API_ID" --resource-id "$CONSULTA" --http-method GET --type AWS_PROXY --integration-http-method POST --uri "arn:aws:apigateway:$REGIAO:lambda:path/2015-03-31/functions/arn:aws:lambda:$REGIAO:$CONTA:function:consultar-comprovante/invocations" >/dev/null
if awslocal lambda get-policy --function-name consultar-comprovante --query Policy --output text > "$TMP_INIT/politica-atual.json" 2>/dev/null; then
  if python3 -c 'import json,sys; sys.exit(0 if any(s.get("Sid")=="api-comprovantes" for s in json.load(open(sys.argv[1]))["Statement"]) else 1)' "$TMP_INIT/politica-atual.json"; then
    awslocal lambda remove-permission --function-name consultar-comprovante --statement-id api-comprovantes
  fi
fi
awslocal lambda add-permission --function-name consultar-comprovante --statement-id api-comprovantes --action lambda:InvokeFunction --principal apigateway.amazonaws.com --source-arn "arn:aws:execute-api:$REGIAO:$CONTA:$API_ID/*/GET/comprovantes/*" >/dev/null
awslocal apigateway create-deployment --rest-api-id "$API_ID" --stage-name local >/dev/null
printf 'API_ID=%s\n' "$API_ID"
printf 'API_URL=http://localhost:4566/_aws/execute-api/%s/local/comprovantes/{txId}\n' "$API_ID"
printf 'Recursos configurados.\n'
