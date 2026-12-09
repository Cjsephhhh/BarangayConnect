package com.barangayconnect.config;

import java.util.Map;
import org.slf4j.LoggerFactory;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.http.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice
public class ApiExceptionHandler {
  @ExceptionHandler(ResponseStatusException.class)
  public ResponseEntity<Map<String, String>> status(ResponseStatusException e) {
    return ResponseEntity.status(e.getStatusCode())
        .body(Map.of("message", e.getReason() == null ? "Request failed." : e.getReason()));
  }

  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ResponseEntity<Map<String, String>> validation(MethodArgumentNotValidException e) {
    String m =
        e.getBindingResult().getFieldErrors().stream()
            .map(x -> x.getDefaultMessage())
            .findFirst()
            .orElse("Please check the submitted information.");
    return ResponseEntity.badRequest().body(Map.of("message", m));
  }

  @ExceptionHandler({HttpMessageNotReadableException.class, MissingServletRequestParameterException.class,
      MethodArgumentTypeMismatchException.class, MissingServletRequestPartException.class,
      MaxUploadSizeExceededException.class, jakarta.validation.ConstraintViolationException.class})
  public ResponseEntity<Map<String, String>> malformed(Exception e) {
    return ResponseEntity.badRequest().body(Map.of("message", "Invalid request or uploaded file."));
  }

  @ExceptionHandler(AccessDeniedException.class)
  public ResponseEntity<Map<String, String>> forbidden(AccessDeniedException e) {
    return ResponseEntity.status(403).body(Map.of("message", "Access denied."));
  }

  @ExceptionHandler(NoResourceFoundException.class)
  public ResponseEntity<Map<String, String>> notFound(NoResourceFoundException e) {
    return ResponseEntity.status(404).body(Map.of("message", "Resource not found."));
  }

  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  public ResponseEntity<Map<String, String>> methodNotAllowed(HttpRequestMethodNotSupportedException e) {
    return ResponseEntity.status(405).body(Map.of("message", "Method not allowed."));
  }

  @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
  public ResponseEntity<Map<String, String>> conflict(Exception e) {
    return ResponseEntity.status(409).body(Map.of("message", "The request conflicts with an existing record."));
  }

  @ExceptionHandler(Exception.class)
  public ResponseEntity<Map<String, String>> unexpected(Exception e) {
    LoggerFactory.getLogger(ApiExceptionHandler.class).error("Unexpected API error: {}", e.getClass().getSimpleName());
    return ResponseEntity.status(500).body(Map.of("message", "An unexpected error occurred. Please try again."));
  }
}
