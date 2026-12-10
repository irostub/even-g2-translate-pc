package me.nirobase.g2translate.pair;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import me.nirobase.g2translate.config.G2tProperties;
import me.nirobase.g2translate.config.TokenAuth;
import me.nirobase.g2translate.message.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
@RequestMapping("/api/pair")
public class PairController {
    public record StartResponse(String code, Instant expiresAt) {
    }

    public record ClaimRequest(String code) {
    }

    public record ClaimResponse(String glassesToken) {
    }

    private final G2tProperties props;
    private final PairingService pairing;

    public PairController(G2tProperties props, PairingService pairing) {
        this.props = props;
        this.pairing = pairing;
    }

    @Operation(summary = "폰 연결용 6자리 코드를 만든다. 5분 유효, 한 번만 사용, 새로 만들면 이전 코드 무효 (PC 토큰)")
    @PostMapping("/start")
    public StartResponse start(@RequestHeader(value = "Authorization", required = false) String authorization) {
        if (!TokenAuth.matches(props.pcToken(), TokenAuth.bearer(authorization))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "unauthorized");
        }
        PairingService.Issued issued = pairing.start();
        return new StartResponse(issued.code(), issued.expiresAt());
    }

    @Operation(summary = "연결 코드로 안경 토큰을 받는다 (인증 없음). 틀린 시도 5회면 코드 무효, IP당 분당 10회")
    @PostMapping("/claim")
    public ClaimResponse claim(HttpServletRequest http, @RequestBody ClaimRequest request) {
        if (props.glassesToken().isEmpty()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "pairing unavailable", "pairing_unavailable");
        }
        switch (pairing.claim(clientIp(http), request.code())) {
            case OK -> {
                return new ClaimResponse(props.glassesToken());
            }
            case RATE_LIMITED -> throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate limit exceeded");
            default -> throw new ApiException(HttpStatus.BAD_REQUEST, "invalid code", "invalid_code");
        }
    }

    /** Cloudflare가 넣는 CF-Connecting-IP(클라이언트가 바꿀 수 없음)를 먼저 쓰고, 없으면 연결 주소. */
    static String clientIp(HttpServletRequest http) {
        String cf = http.getHeader("CF-Connecting-IP");
        if (cf != null && !cf.isBlank()) {
            String v = cf.strip();
            return v.length() > 64 ? v.substring(0, 64) : v;
        }
        return String.valueOf(http.getRemoteAddr());
    }
}
