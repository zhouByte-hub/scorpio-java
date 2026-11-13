package com.zhoubyte.rag.eval.config;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.ElasticsearchTransport;
import co.elastic.clients.transport.rest_client.RestClientTransport;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Elasticsearch 8.x Java 客户端装配（评测专用，序列化用独立 ObjectMapper）。
 */
@Configuration
public class EsClientConfig {

    @Bean
    public RestClient evalRestClient(EvalProperties properties) {
        EvalProperties.Es es = properties.es();
        return RestClient.builder(new HttpHost(es.host(), es.port(), "http")).build();
    }

    @Bean
    public ElasticsearchClient elasticsearchClient(RestClient evalRestClient) {
        ElasticsearchTransport transport =
                new RestClientTransport(evalRestClient, new JacksonJsonpMapper(new ObjectMapper()));
        return new ElasticsearchClient(transport);
    }
}
