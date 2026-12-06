package br.edu.iceibank.comprovantes;

import java.net.URI;
import java.time.Duration;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.retry.RetryPolicy;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;

final class Clientes {
    private Clientes() {}
    static Comprovantes criar() {
        String endpoint = System.getenv("AWS_ENDPOINT_URL");
        var config = ClientOverrideConfiguration.builder().apiCallTimeout(Duration.ofSeconds(4))
            .retryPolicy(RetryPolicy.builder().numRetries(1).build()).build();
        var s3 = S3Client.builder().region(Region.of(variavel("AWS_REGION", "us-east-1")))
            .httpClientBuilder(UrlConnectionHttpClient.builder()).overrideConfiguration(config);
        var dynamo = DynamoDbClient.builder().region(Region.of(variavel("AWS_REGION", "us-east-1")))
            .httpClientBuilder(UrlConnectionHttpClient.builder()).overrideConfiguration(config);
        if (endpoint != null && !endpoint.isBlank()) {
            s3.endpointOverride(URI.create(endpoint)).forcePathStyle(true);
            dynamo.endpointOverride(URI.create(endpoint));
        }
        return new Comprovantes(s3.build(), dynamo.build(), variavel("BUCKET", "iceibank-comprovantes"), variavel("TABELA", "comprovantes"));
    }
    static String variavel(String nome, String padrao) {
        String valor = System.getenv(nome);
        return valor == null || valor.isBlank() ? padrao : valor;
    }
}
