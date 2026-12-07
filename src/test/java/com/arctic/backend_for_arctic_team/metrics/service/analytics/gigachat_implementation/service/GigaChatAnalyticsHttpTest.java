package com.arctic.backend_for_arctic_team.metrics.service.analytics.gigachat_implementation.service;

import chat.giga.client.GigaChatClient;
import chat.giga.http.client.HttpClientException;
import chat.giga.model.completion.Choice;
import chat.giga.model.completion.ChoiceMessage;
import chat.giga.model.completion.CompletionRequest;
import chat.giga.model.completion.CompletionResponse;
import com.arctic.backend_for_arctic_team.expedition.exceptions.ExpeditionExceptionHandler;
import com.arctic.backend_for_arctic_team.metrics.controller.AnalyticsController;
import org.junit.jupiter.api.Test;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GigaChatAnalyticsHttpTest {
    @Test
    void returnsCachedAnalyticsEvenWhenTheCircuitIsOpen() throws Exception {
        Prompt prompt = mock(Prompt.class);
        when(prompt.getText(anyString(), anyLong())).thenReturn("Данные сеансов");

        GigaChatClient gigaChat = mock(GigaChatClient.class);
        CompletionResponse completion = CompletionResponse.builder()
                .choice(Choice.builder().message(ChoiceMessage.builder().content("Сводка готова").build()).build())
                .build();
        when(gigaChat.completions(any(CompletionRequest.class)))
                .thenReturn(completion)
                .thenThrow(new HttpClientException(503, null));

        Map<String, String> cachedResponses = new ConcurrentHashMap<>();
        AnalyticsCache cache = mock(AnalyticsCache.class);
        when(cache.get(anyString(), anyLong())).thenAnswer(call ->
                Optional.ofNullable(cachedResponses.get(call.getArgument(0))));
        doAnswer(call -> {
            cachedResponses.put(call.getArgument(0), call.getArgument(2));
            return null;
        }).when(cache).put(anyString(), anyLong(), anyString());

        var service = new AnalyticsServiceGigaChatOnlyImpl(prompt, gigaChat, cache);
        try (var context = new AnnotationConfigWebApplicationContext();
             var client = HttpClient.newHttpClient()) {
            context.register(WebConfiguration.class, AnalyticsController.class, ExpeditionExceptionHandler.class);
            context.addBeanFactoryPostProcessor(factory -> factory.registerSingleton("analyticsService", service));

            var factory = new TomcatServletWebServerFactory(0);
            factory.setAddress(InetAddress.getByName("127.0.0.1"));
            var server = factory.getWebServer(servletContext -> {
                var servlet = servletContext.addServlet("dispatcher", new DispatcherServlet(context));
                servlet.addMapping("/");
                servlet.setLoadOnStartup(1);
            });

            try {
                server.start();
                int port = server.getPort();

                var success = readAnalytics(client, port, "cached");
                assertEquals(200, success.statusCode(), success.body());
                assertTrue(success.body().contains("Сводка готова"), success.body());

                // One success and four failed operations give the breaker five results.
                for (int failure = 0; failure < 4; failure++) {
                    var unavailable = readAnalytics(client, port, "uncached");
                    assertEquals(503, unavailable.statusCode(), unavailable.body());
                    assertEquals("Текстовая аналитика временно недоступна", unavailable.body());
                }
                verify(gigaChat, times(13)).completions(any(CompletionRequest.class));

                var blocked = readAnalytics(client, port, "uncached");
                assertEquals(503, blocked.statusCode(), blocked.body());
                assertEquals("Текстовая аналитика временно недоступна", blocked.body());
                var cached = readAnalytics(client, port, "cached");
                assertEquals(200, cached.statusCode(), cached.body());
                assertEquals(success.body(), cached.body());
                verify(gigaChat, times(13)).completions(any(CompletionRequest.class));
            } finally {
                server.stop();
            }
        }
    }

    private static HttpResponse<String> readAnalytics(HttpClient client, int port, String participant)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create(
                "http://127.0.0.1:" + port + "/api/v1/analytics/advices/" + participant + "/1"))
                .timeout(Duration.ofSeconds(10))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class WebConfiguration {
    }
}
