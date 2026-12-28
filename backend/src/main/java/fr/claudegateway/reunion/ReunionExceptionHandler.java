package fr.claudegateway.reunion;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import fr.claudegateway.atelier.routine.RoutineExceptions.InvalidRoutineException;
import fr.claudegateway.atelier.routine.RoutineExceptions.RoutineConflictException;
import fr.claudegateway.atelier.routine.RoutineExceptions.RoutineException;
import fr.claudegateway.atelier.routine.RoutineExceptions.RoutineNotFoundException;
import fr.claudegateway.atelier.routine.RoutineExceptions.RoutineUnsupportedException;
import fr.claudegateway.reunion.ReunionExceptions.InvalidReunionRequestException;
import fr.claudegateway.reunion.ReunionExceptions.ReunionAnswerException;
import fr.claudegateway.shared.error.ErrorResponse;

/**
 * Les erreurs du mode réunion (F-306), et celles des routines qu'il appelle : le gestionnaire des routines ne couvre que
 * leurs propres contrôleurs.
 */
@RestControllerAdvice(basePackageClasses = ReunionExceptionHandler.class)
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ReunionExceptionHandler {

    @ExceptionHandler(InvalidReunionRequestException.class)
    ResponseEntity<ErrorResponse> invalid(InvalidReunionRequestException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorResponse("reunion_invalid", ex.getMessage()));
    }

    @ExceptionHandler(ReunionAnswerException.class)
    ResponseEntity<ErrorResponse> noAnswer(ReunionAnswerException ex) {
        return ResponseEntity.status(ex.status()).body(new ErrorResponse(ex.code(), ex.getMessage()));
    }

    @ExceptionHandler({InvalidRoutineException.class, RoutineUnsupportedException.class})
    ResponseEntity<ErrorResponse> routineInvalid(RoutineException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorResponse(ex.code(), ex.getMessage()));
    }

    @ExceptionHandler(RoutineNotFoundException.class)
    ResponseEntity<ErrorResponse> routineNotFound(RoutineNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorResponse(ex.code(), ex.getMessage()));
    }

    @ExceptionHandler(RoutineConflictException.class)
    ResponseEntity<ErrorResponse> routineConflict(RoutineConflictException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorResponse(ex.code(), ex.getMessage()));
    }
}
