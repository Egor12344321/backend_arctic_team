package com.arctic.backend_for_arctic_team.metrics.service.analytics.gigachat_implementation.service;


import chat.giga.client.GigaChatClient;
import chat.giga.http.client.HttpClientException;
import chat.giga.model.ModelName;
import chat.giga.model.completion.ChatMessage;
import chat.giga.model.completion.ChatMessageRole;
import chat.giga.model.completion.CompletionRequest;
import chat.giga.model.completion.CompletionResponse;
import com.arctic.backend_for_arctic_team.expedition.model.dto.response.AnalyticsAdviceResponse;
import com.arctic.backend_for_arctic_team.metrics.service.analytics.AnalyticsService;
import com.arctic.backend_for_arctic_team.metrics.service.analytics.gigachat_implementation.exceptions.GigaChatClientException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.util.Optional;


@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "analytics.provider", havingValue = "gigachat", matchIfMissing = true)
public class AnalyticsServiceGigaChatOnlyImpl implements AnalyticsService {

    private final Prompt prompt;
    private final GigaChatClient gigaChatClient;
    private final AnalyticsCache analyticsCache;
    private final GigaChatResilience resilience = new GigaChatResilience(AnalyticsServiceGigaChatOnlyImpl::isTransient);

    @Override
    public AnalyticsAdviceResponse getAnalyticsAdvice(String indNum, Long expeditionId) {

        // проверка кеша
        Optional<String> cached = analyticsCache.get(indNum, expeditionId);

        if (cached.isPresent()) {
            log.info("Получен совет от нейросети для участника: {}, экспедиции: {} из кеша", indNum, expeditionId);
            return new AnalyticsAdviceResponse(cached.get());
        }

        String textForPrompt = prompt.getText(indNum, expeditionId);

        if (textForPrompt == null) return new AnalyticsAdviceResponse("Недостаточно данных для анализа.");

        String advice = getAdvice(textForPrompt);
        String formatAdvice = processAdviceFromGigaChat(advice);
        analyticsCache.put(indNum, expeditionId, formatAdvice);
        return new AnalyticsAdviceResponse(formatAdvice);
    }

    private String processAdviceFromGigaChat(String advice){
        if (advice == null) return "";

        return advice
                .replaceAll("(?m)^#{1,3}\\s*", "")
                .replaceAll("\\*\\*([^*]+)\\*\\*", "$1")
                .replaceAll("\\*([^*]+)\\*", "$1")
                .replaceAll("(?m)^\\s*[-*]\\s+", "  • ")
                .replaceAll("(?m)^\\s*(\\d+)\\.\\s+", "  $1. ")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
    }

    private String getAdvice(String textForPrompt){
        CompletionRequest request = CompletionRequest.builder()
                .model(ModelName.GIGA_CHAT)
                .message(ChatMessage.builder()
                        .content(textForPrompt)
                        .role(ChatMessageRole.USER)
                        .build())
                .build();
        CompletionResponse response;
        try {
            response = resilience.execute(() -> gigaChatClient.completions(request));
        } catch (HttpClientException failure) {
            log.warn("Запрос к GigaChat завершился с HTTP {}", failure.statusCode());
            if (isTransient(failure)) {
                throw analyticsUnavailable();
            }
            HttpStatus status = failure.statusCode() == 429 ? HttpStatus.TOO_MANY_REQUESTS : HttpStatus.BAD_GATEWAY;
            throw new GigaChatClientException("GigaChat отклонил запрос на анализ.", status);
        } catch (GigaChatResilience.CircuitOpenException | GigaChatResilience.RetryInterruptedException failure) {
            throw analyticsUnavailable();
        } catch (RuntimeException failure) {
            if (isTransient(failure) || failure.getCause() instanceof InterruptedException) {
                throw analyticsUnavailable();
            }
            throw failure;
        }
        return response.choices().getFirst().message().content();
    }

    private static boolean isTransient(RuntimeException failure) {
        if (failure instanceof HttpClientException response) {
            return switch (response.statusCode()) {
                case 408, 500, 502, 503, 504 -> true;
                default -> false;
            };
        }
        // The SDK wraps transport I/O in RuntimeException and decoding I/O in UncheckedIOException.
        return failure.getClass() == RuntimeException.class
                && failure.getCause() instanceof IOException
                && !(failure.getCause() instanceof SSLException);
    }

    private static GigaChatClientException analyticsUnavailable() {
        return new GigaChatClientException("Текстовая аналитика временно недоступна", HttpStatus.SERVICE_UNAVAILABLE);
    }
}
