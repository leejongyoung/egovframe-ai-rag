package com.example.chat.config;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.observation.EmbeddingModelObservationConvention;
import org.springframework.ai.model.transformers.autoconfigure.TransformersEmbeddingModelProperties;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.onnxruntime.OrtSession;
import io.micrometer.observation.ObservationRegistry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EgovTransformersEmbeddingModelTest {

    @Test
    @DisplayName("적재와 검색이 모두 끝나기 전에는 세션을 닫지 않고, 종료 중인 모델은 새 요청을 거부합니다")
    void drainsBothCallsEvenWhenTokenizationFails() throws Exception {
        var context = new GenericApplicationContext();
        context.refresh();
        var model = new EgovTransformersEmbeddingModel(context, new TransformersEmbeddingModelProperties(),
                context.getBeanProvider(ObservationRegistry.class),
                context.getBeanProvider(EmbeddingModelObservationConvention.class));
        var tokenizer = mock(HuggingFaceTokenizer.class);
        var session = mock(OrtSession.class);
        ReflectionTestUtils.setField(model, "tokenizer", tokenizer);
        ReflectionTestUtils.setField(model, "session", session);

        var entered = new CountDownLatch(2);
        var releaseIndex = new CountDownLatch(1);
        var releaseQuery = new CountDownLatch(1);
        var destroying = new CountDownLatch(1);
        context.getBeanFactory().registerSingleton("embeddingModel", model);
        context.getDefaultListableBeanFactory().registerDisposableBean("embeddingModel", () -> {
            destroying.countDown();
            model.close();
        });
        when(tokenizer.batchEncode(List.of("문서"))).thenAnswer(invocation -> failAfter(entered, releaseIndex));
        when(tokenizer.batchEncode(List.of("검색"))).thenAnswer(invocation -> failAfter(entered, releaseQuery));

        var workers = Executors.newFixedThreadPool(3);
        try {
            var index = workers.submit(() -> model.embed(List.of("문서")));
            var query = workers.submit(() -> model.embed("검색"));
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            var shutdown = workers.submit(context::close);
            assertThat(destroying.await(10, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> model.embed("새 검색")).isInstanceOf(IllegalStateException.class);
            releaseIndex.countDown();
            assertThatThrownBy(() -> index.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(IllegalArgumentException.class);
            assertThat(shutdown.isDone()).isFalse();
            verify(tokenizer, never()).close();
            verify(session, never()).close();

            releaseQuery.countDown();
            assertThatThrownBy(() -> query.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(IllegalArgumentException.class);
            shutdown.get(10, TimeUnit.SECONDS);
            model.close();
            verify(tokenizer).close();
            verify(session).close();
            assertThatThrownBy(() -> model.embed("종료 후 검색")).isInstanceOf(IllegalStateException.class);
        } finally {
            releaseIndex.countDown();
            releaseQuery.countDown();
            workers.shutdownNow();
            context.close();
        }
    }

    private static Object failAfter(CountDownLatch entered, CountDownLatch release) throws InterruptedException {
        entered.countDown();
        assertThat(release.await(15, TimeUnit.SECONDS)).isTrue();
        throw new IllegalArgumentException("토큰 변환 실패");
    }
}
