package com.polyethene.polyhouse.common.constant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** 验证 ErrorCode.fromHttpStatus 对标准状态码、未知 4xx/5xx 与空输入的显式稳定映射。 */
class ErrorCodeTest {

    @ParameterizedTest(name = "HTTP {0} 固定映射为 {1}")
    @MethodSource("statusMappingCases")
    void mapsHttpStatusDeterministicallyToCanonicalErrorCode(HttpStatusCode status, ErrorCode expected) {
        assertThat(ErrorCode.fromHttpStatus(status)).isEqualTo(expected);
    }

    static Stream<Arguments> statusMappingCases() {
        return Stream.of(
                // 多业务子码共用同一 HTTP 状态时，必须显式映射到通用主码而非子业务码。
                Arguments.of(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_PARAMETER),
                Arguments.of(HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED),
                Arguments.of(HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN),
                Arguments.of(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND),
                Arguments.of(HttpStatus.METHOD_NOT_ALLOWED, ErrorCode.METHOD_NOT_ALLOWED),
                Arguments.of(HttpStatus.NOT_ACCEPTABLE, ErrorCode.NOT_ACCEPTABLE),
                Arguments.of(HttpStatus.CONFLICT, ErrorCode.CONFLICT),
                Arguments.of(HttpStatus.PAYLOAD_TOO_LARGE, ErrorCode.PAYLOAD_TOO_LARGE),
                Arguments.of(HttpStatus.UNSUPPORTED_MEDIA_TYPE, ErrorCode.UNSUPPORTED_MEDIA_TYPE),
                Arguments.of(HttpStatus.TOO_MANY_REQUESTS, ErrorCode.TOO_MANY_REQUESTS),
                Arguments.of(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCode.INTERNAL_ERROR),
                Arguments.of(HttpStatus.SERVICE_UNAVAILABLE, ErrorCode.SERVICE_UNAVAILABLE),
                // 未知 4xx 统一归入通用客户端拒绝，其余统一归入服务端内部错误。
                Arguments.of(HttpStatusCode.valueOf(418), ErrorCode.REQUEST_REJECTED),
                Arguments.of(HttpStatus.BAD_GATEWAY, ErrorCode.INTERNAL_ERROR)
        );
    }

    @Test
    void returnsInternalErrorWhenStatusIsNull() {
        assertThat(ErrorCode.fromHttpStatus(null)).isEqualTo(ErrorCode.INTERNAL_ERROR);
    }
}
