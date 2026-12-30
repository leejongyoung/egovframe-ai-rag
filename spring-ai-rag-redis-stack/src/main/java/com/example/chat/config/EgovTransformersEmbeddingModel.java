package com.example.chat.config;

import java.util.concurrent.locks.ReentrantReadWriteLock;

import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.observation.EmbeddingModelObservationConvention;
import org.springframework.ai.model.SpringAIModelProperties;
import org.springframework.ai.model.SpringAIModels;
import org.springframework.ai.model.transformers.autoconfigure.TransformersEmbeddingModelProperties;
import org.springframework.ai.transformers.TransformersEmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.stereotype.Component;

import ai.onnxruntime.OrtException;
import io.micrometer.observation.ObservationRegistry;

/** 문서 적재와 검색이 공유하는 ONNX 세션을 마지막 추론이 끝난 뒤에만 닫습니다. */
@Component("embeddingModel")
@ConditionalOnProperty(name = SpringAIModelProperties.EMBEDDING_MODEL,
        havingValue = SpringAIModels.TRANSFORMERS, matchIfMissing = true)
final class EgovTransformersEmbeddingModel extends TransformersEmbeddingModel {

    private final ConfigurableApplicationContext context;
    private final ReentrantReadWriteLock lifecycle = new ReentrantReadWriteLock();
    private volatile boolean closing;

    EgovTransformersEmbeddingModel(ConfigurableApplicationContext context,
            TransformersEmbeddingModelProperties properties,
            ObjectProvider<ObservationRegistry> registries,
            ObjectProvider<EmbeddingModelObservationConvention> conventions) {
        super(properties.getMetadataMode(), registries.getIfUnique(() -> ObservationRegistry.NOOP));
        this.context = context;
        setDisableCaching(!properties.getCache().isEnabled());
        setResourceCacheDirectory(properties.getCache().getDirectory());
        setTokenizerResource(properties.getTokenizer().getUri());
        setTokenizerOptions(properties.getTokenizer().getOptions());
        setModelResource(properties.getOnnx().getModelUri());
        setGpuDeviceId(properties.getOnnx().getGpuDeviceId());
        setModelOutputName(properties.getOnnx().getModelOutputName());
        conventions.ifAvailable(this::setObservationConvention);
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        // 모든 embed 경로가 call을 거칩니다. 토큰화부터 결과 텐서 정리까지 함께 보호합니다.
        var read = lifecycle.readLock();
        if (read.tryLock()) {
            try {
                if (!closing && !context.isClosed()) {
                    return super.call(request);
                }
            } finally {
                read.unlock();
            }
        }
        throw new IllegalStateException("종료 중인 임베딩 모델은 새 요청을 받을 수 없습니다.");
    }

    @Override
    public synchronized void close() throws OrtException {
        if (closing) {
            return;
        }
        closing = true;
        var write = lifecycle.writeLock();
        write.lock();
        try {
            super.close();
        } finally {
            write.unlock();
        }
    }
}
