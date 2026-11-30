package com.polyethene.polyhouse.trend;

import com.polyethene.polyhouse.common.constant.UserRoleEnum;
import com.polyethene.polyhouse.model.vo.*;
import com.polyethene.polyhouse.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 真实本机HTTP检查在Redis/业务前拒绝并发、伪造头、超大正文，随后能恢复。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TrendManagementLimitHttpTest {
    private static final String ID = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee";
    @LocalServerPort private int port;
    @MockBean private AuthService auth;
    @MockBean private TrendJobManagementService jobs;
    @MockBean private TrendFeeService fees;

    @Test void sharedBudgetRejectsBeforeAuthenticationAndRecoversWithoutLockingAccount() throws Exception {
        var entered = new CountDownLatch(2); var release = new CountDownLatch(1);
        when(auth.getCurrentUser("fixture")).thenAnswer(invocation -> {
            entered.countDown(); assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return new UserProfileVO("42", "fixture", "测试", null, UserRoleEnum.OWNER, "0", 1, "0", false);
        });
        when(jobs.query(any(), any())).thenReturn(new TrendJobVO(ID, "QUEUED", "QUEUED", false, TrendAiFixture.NOW,
                null, null, TrendAiFixture.NOW.plusSeconds(1800), null, null));
        when(fees.query(any(), any())).thenReturn(new TrendFeeVO("2026-11", 10_000_000, 0, 0, 10_000_000, 0, false, java.util.List.of(), null));
        try (var client = HttpClient.newHttpClient()) {
            var a = client.sendAsync(request("/api/manage/trend/jobs?jobId=" + ID, 1).GET().build(), HttpResponse.BodyHandlers.ofString());
            var b = client.sendAsync(request("/api/manage/trend/jobs?jobId=" + ID, 2).GET().build(), HttpResponse.BodyHandlers.ofString());
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                limited(client.send(request("/api/manage/%74rend/fees;fixture=1", 3).GET().build(), HttpResponse.BodyHandlers.ofString()));
                verify(auth, times(2)).getCurrentUser("fixture");
            } finally { release.countDown(); }
            assertThat(a.get(5, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
            assertThat(b.get(5, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
            clearInvocations(auth, jobs, fees);
            var large = client.send(request("/api/manage/trend/fees/resolutions", 4).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("x".repeat(384 * 1024 + 1))).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(large.statusCode()).isEqualTo(413); verifyNoInteractions(auth, jobs, fees);
            HttpResponse<String> rateLimited = null;
            // 只读管理 GET 拥有独立读预算（burst=15），循环足够次数以验证超额必返 429 + Retry-After。
            for (int i = 0; i < 20; i++) {
                String path = i % 2 == 0 ? "/api/manage/trend/jobs?jobId=" + ID : "/api/manage/trend/fees";
                var response = client.send(request(path, i + 5).GET().build(), HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 429) { limited(response); rateLimited = response; break; }
                assertThat(response.statusCode()).isEqualTo(200);
            }
            assertThat(rateLimited).isNotNull();
            // 写操作 POST 独立走严格写预算（burst=6），不因只读桶放宽而松懈，也不被只读桶耗尽连坐。
            when(jobs.submit(any(), any())).thenReturn(new TrendJobSubmissionVO(true, false,
                    new TrendJobVO(ID, "QUEUED", "QUEUED", false, TrendAiFixture.NOW,
                            null, null, TrendAiFixture.NOW.plusSeconds(1800), null, null)));
            HttpResponse<String> writeLimited = null;
            String body = "{\"requestId\":\"" + ID + "\"}";
            for (int i = 0; i < 10; i++) {
                var response = client.send(request("/api/manage/trend/jobs", i + 40)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 429) { limited(response); writeLimited = response; break; }
                assertThat(response.statusCode()).isEqualTo(202);
            }
            assertThat(writeLimited).isNotNull();
            // 按 429 响应携带的 Retry-After 有界轮询恢复，避免单次固定 sleep 在调度抖动时误红。
            int retryAfter = Integer.parseInt(rateLimited.headers().firstValue("Retry-After").orElseThrow());
            assertThat(awaitRecovery(client, "/api/manage/trend/fees", 20, retryAfter)).isEqualTo(200);
        }
    }

    private int awaitRecovery(HttpClient client, String path, int address, int retryAfterSeconds) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(retryAfterSeconds + 4L).toNanos();
        int lastStatus = 429;
        while (System.nanoTime() < deadline) {
            lastStatus = client.send(request(path, address).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode();
            if (lastStatus == 200) return lastStatus;
            assertThat(lastStatus).isEqualTo(429);
            Thread.sleep(100);
        }
        return lastStatus;
    }
    private HttpRequest.Builder request(String path, int address) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(12))
                .header("Authorization", "Bearer fixture").header("X-Forwarded-For", "192.0.2." + address)
                .header("CF-Connecting-IP", "198.51.100." + address);
    }
    private static void limited(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(429);
        assertThat(Integer.parseInt(response.headers().firstValue("Retry-After").orElseThrow())).isBetween(1, 2);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.body()).contains("42900").doesNotContain("192.0.2");
    }
}
