package com.arctic.backend_for_arctic_team.expedition.exceptions;

import com.arctic.backend_for_arctic_team.metrics.service.analytics.gigachat_implementation.exceptions.GigaChatClientException;
import com.arctic.backend_for_arctic_team.metrics.service.analytics.gigachat_implementation.exceptions.MetricsForAnalyticsNotFountException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.nio.charset.StandardCharsets;

@RestControllerAdvice
@Slf4j
public class ExpeditionExceptionHandler {

    @ExceptionHandler({ExpeditionNotFoundException.class, ParticipantNotFoundException.class})
    public ResponseEntity<?> handleNotFoundException(Exception e){
        log.warn("Handle not found exception: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(e.getMessage());
    }

    @ExceptionHandler({UserNotParticipantException.class})
    public ResponseEntity<?> handleUserException(Exception e){
        log.warn("Handle user not participant exception: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(e.getMessage());
    }

    @ExceptionHandler({EditExpeditionException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ResponseEntity<?> handleEditExpeditionException(Exception e){
        log.warn("Handle edit expedition exception: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(e.getMessage());
    }

    @ExceptionHandler({ParticipantException.class})
    public ResponseEntity<?> handleParticipantException(ParticipantException e){
        log.warn("Handle participant exception: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(e.getError());
    }
    
    @ExceptionHandler({PythonClientException.class, GigaChatClientException.class, MetricsForAnalyticsNotFountException.class})
    public ResponseEntity<?> handleAnalyticsException(ApiException e) {
        return ResponseEntity.status(e.getErrorCode().value())
                .contentType(new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8))
                .body(e.getMessage());
    }

}
