package me.nirobase.g2translate.message;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.Map;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(ApiException.class)
    ResponseEntity<Map<String, String>> api(ApiException e) {
        Map<String, String> body = e.code() == null
                ? Map.of("error", e.getMessage())
                : Map.of("error", e.getMessage(), "code", e.code());
        return ResponseEntity.status(e.status()).body(body);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<Map<String, String>> badRequest(Exception e) {
        // 예외 메시지에 요청 본문이 들어갈 수 있어 쓰지 않는다
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", "invalid request"));
    }
}
