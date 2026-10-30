package com.identityos.consent_management_service.web;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@RestControllerAdvice
public class ApiExceptionHandler {
  private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

  @ExceptionHandler(ApiException.class)
  ResponseEntity<ProblemDetail> domain(ApiException exception) {
    return problem(exception.status(), exception.getMessage());
  }

  @ExceptionHandler(MethodArgumentNotValidException.class)
  ResponseEntity<ProblemDetail> validation(MethodArgumentNotValidException exception) {
    var detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Request validation failed.");
    Map<String, String> fields = new LinkedHashMap<>();
    exception.getBindingResult().getFieldErrors().forEach(error -> fields.putIfAbsent(error.getField(), error.getDefaultMessage()));
    detail.setProperty("errors", fields);
    return ResponseEntity.badRequest().body(detail);
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  ResponseEntity<ProblemDetail> malformed(HttpMessageNotReadableException exception) {
    return problem(HttpStatus.BAD_REQUEST, "Malformed JSON or incorrect field type.");
  }

  @ExceptionHandler(DataIntegrityViolationException.class)
  ResponseEntity<ProblemDetail> integrity(DataIntegrityViolationException exception) {
    Throwable cause = exception;
    while (cause != null) {
      if (cause instanceof java.sql.SQLException sql && "23505".equals(sql.getSQLState())) {
        return problem(HttpStatus.CONFLICT, "A record with this unique name, code or version already exists.");
      }
      if (cause instanceof java.sql.SQLException sql && "23503".equals(sql.getSQLState()))
        return problem(HttpStatus.CONFLICT, "This record is referenced by another record and cannot be deleted or changed.");
      cause = cause.getCause();
    }
    log.warn("Consent database constraint rejected the request", exception);
    return problem(HttpStatus.UNPROCESSABLE_ENTITY, "Referenced master data changed or the request violates a data constraint.");
  }

  private ResponseEntity<ProblemDetail> problem(HttpStatus status, String message) {
    return ResponseEntity.status(status).body(ProblemDetail.forStatusAndDetail(status, message));
  }
}
