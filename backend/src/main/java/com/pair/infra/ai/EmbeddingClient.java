package com.pair.infra.ai;

import java.util.List;

import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.pair.global.config.AiKeyProperties;

/**
 * 문서 조각과 검색 문장의 임베딩. 모델은 설정(pair.embedding.model, 기본 text-embedding-3-small)에서 정한다.
 * DB 열이 VECTOR(1536)이라 1536차원을 내는 모델만 쓸 수 있다. 모델 선택 근거: pAIr-docs 기획/기술검증_보고서_정현.md 12번.
 */
@Component
public class EmbeddingClient {

    private final AiKeyProperties keys;
    private final String modelName;
    private volatile OpenAiEmbeddingModel model;

    public EmbeddingClient(AiKeyProperties keys, @Value("${pair.embedding.model:text-embedding-3-small}") String modelName) {
        if (modelName == null || modelName.isBlank()) throw new IllegalArgumentException("임베딩 모델 이름(pair.embedding.model)이 비어 있습니다.");
        this.keys = keys;
        this.modelName = modelName;
    }

    /** 저장한 조각의 embedding_model 과 비교해, 모델이 바뀌면 조각을 다시 채운다. */
    public String modelName() {
        return modelName;
    }

    public record Result(List<float[]> vectors, long tokens) {}

    @SuppressWarnings("ConstantValue")
    public Result embed(List<String> texts) {
        try {
            EmbeddingResponse res = model().call(new EmbeddingRequest(texts, null));
            List<float[]> vectors = res.getResults().stream().map(Embedding::getOutput).toList();
            long tokens = res.getMetadata() != null && res.getMetadata().getUsage() != null
                    ? SpringAi.n(res.getMetadata().getUsage().getPromptTokens()) : 0;
            return new Result(vectors, tokens);
        } catch (AiUnavailableException e) {
            throw e;
        } catch (RuntimeException e) {
            throw SpringAi.unavailable("OpenAI 임베딩", e);
        }
    }

    private OpenAiEmbeddingModel model() {
        if (model == null) {
            synchronized (this) {
                if (model == null) {
                    if (!keys.hasOpenai()) {
                        throw new AiUnavailableException("OpenAI API 키(환경 변수 OPENAI_API_KEY)가 없어 문서 검색을 할 수 없습니다.");
                    }
                    model = new OpenAiEmbeddingModel(OpenAiApi.builder().apiKey(keys.openai()).build(), MetadataMode.EMBED,
                            OpenAiEmbeddingOptions.builder().model(modelName).build());
                }
            }
        }
        return model;
    }
}
