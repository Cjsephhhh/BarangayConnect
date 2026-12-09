package com.barangayconnect.config;

import java.util.Map;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ExternalFailureHandler {
  @ExceptionHandler({DataAccessResourceFailureException.class, QueryTimeoutException.class,
      TransientDataAccessResourceException.class, CannotCreateTransactionException.class})
  public ResponseEntity<Map<String, String>> unavailable(Exception failure) {
    LoggerFactory.getLogger(ExternalFailureHandler.class).warn("Database operation unavailable: {}", failure.getClass().getSimpleName());
    return ResponseEntity.status(503).body(Map.of("message", "The service is temporarily unavailable. Please retry shortly."));
  }
}
