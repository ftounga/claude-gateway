package fr.claudegateway.atelier.routine.bench;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import fr.claudegateway.shared.error.ErrorResponse;

/** Traduit les refus du banc (F-296 / SF-296-01) en 400 / 404 explicites. */
@RestControllerAdvice(basePackageClasses = RoutineBenchExceptionHandler.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RoutineBenchExceptionHandler {

    @ExceptionHandler(RoutineBenchException.class)
    public ResponseEntity<ErrorResponse> handle(RoutineBenchException ex) {
        HttpStatus status = ex.notFound() ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status)
                .body(new ErrorResponse(ex.notFound() ? "not_found" : "invalid_request", ex.getMessage()));
    }
}
