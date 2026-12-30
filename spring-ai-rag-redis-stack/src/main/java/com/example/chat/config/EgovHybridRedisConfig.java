package com.example.chat.config;

import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import redis.clients.jedis.RedisClient;

import lombok.extern.slf4j.Slf4j;

/**
 * 하이브리드 검색용 Redis 구성
 *
 * <p>{@code rag.retrieval.hybrid.enabled=true} 일 때만 lexical 채널용
 * {@link RedisClient}와 {@link EgovHybridDocumentRetriever} 빈을 등록합니다.
 * 기본 설정에서는 dense 검색만 사용합니다.</p>
 *
 * <p>lexical 채널은 dense 검색과 같은 {@code spring.ai.vectorstore.redis.index-name}을 사용합니다.</p>
 */
@Slf4j
@Configuration
@ConditionalOnProperty(prefix = "rag.retrieval.hybrid", name = "enabled", havingValue = "true")
public class EgovHybridRedisConfig {

    @Value("${spring.data.redis.host:localhost}")
    private String redisHost;

    @Value("${spring.data.redis.port:6379}")
    private int redisPort;

    @Value("${spring.ai.vectorstore.redis.index-name:document-index}")
    private String indexName;

    @Value("${rag.top-k:3}")
    private int topK;

    @Value("${rag.retrieval.hybrid.weight.dense:1.0}")
    private double hybridDenseWeight;

    @Value("${rag.retrieval.hybrid.weight.lexical:1.0}")
    private double hybridLexicalWeight;

    @Value("${rag.retrieval.hybrid.top-k:#{null}}")
    private Integer hybridTopK;

    /**
     * lexical 채널용 RedisClient 빈.
     *
     * <p>RedisVectorStore의 내부 클라이언트와 별개로 {@code spring.data.redis}
     * 접속 정보로 직접 구성한다. FT.SEARCH 호출에만 사용한다.</p>
     */
    @Bean
    public RedisClient hybridRedisClient() {
        log.info("하이브리드 lexical 채널 RedisClient 구성 - {}:{}", redisHost, redisPort);
        return RedisClient.create(redisHost, redisPort);
    }

    /**
     * 하이브리드 DocumentRetriever 빈.
     *
     * <p>dense 검색({@link VectorStoreDocumentRetriever})과 lexical 검색
     * (RediSearch FT.SEARCH)을 RRF로 융합한다. dense 빈은 구체 타입으로 주입되어
     * 모호성이 없다.</p>
     *
     * @param denseRetriever dense 벡터 검색 빈
     * @param redisClient    lexical 검색용 RedisClient
     * @return 하이브리드 DocumentRetriever
     */
    @Bean
    public EgovHybridDocumentRetriever hybridDocumentRetriever(
            VectorStoreDocumentRetriever denseRetriever,
            RedisClient redisClient) {

        int effectiveTopK = (hybridTopK != null) ? hybridTopK : topK;
        log.info("EgovHybridDocumentRetriever 초기화 - index: {}, topK: {}, weight(dense/lexical): {}/{}",
                indexName, effectiveTopK, hybridDenseWeight, hybridLexicalWeight);

        return new EgovHybridDocumentRetriever(
                denseRetriever, redisClient, indexName,
                hybridDenseWeight, hybridLexicalWeight, effectiveTopK);
    }
}
