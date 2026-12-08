package com.polyethene.polyhouse.trend;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.polyethene.polyhouse.model.entity.TrendCollection;
import com.polyethene.polyhouse.model.entity.User;
import com.polyethene.polyhouse.common.constant.UserRoleEnum;
import com.polyethene.polyhouse.model.vo.TrendReportVO;
import com.polyethene.polyhouse.service.trend.GithubTrendingParser;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;

/** 仅供技术雷达测试共用的公开假资料，不依赖开发库或真实令牌。 */
final class TrendFixture {
    private TrendFixture() { }
    static ObjectMapper json() { return new ObjectMapper().findAndRegisterModules(); }
    /** 只构造内存身份用于模拟验证，从不向数据库插入OWNER。 */
    static User owner() {
        var user = new User(); user.setId(42L); user.setRole(UserRoleEnum.OWNER); user.setStatus(1);
        user.setDeleted(0); user.setCredentialVersion(0L); user.setPasswordChangeRequired(false); return user;
    }
    static String html() {
        return resource("daily.html");
    }
    static String resource(String filename) {
        try (var input = Objects.requireNonNull(TrendFixture.class.getResourceAsStream("/trend/" + filename))) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }
    static String htmlWithStarIdentity() {
        return html().replace("sample / engine</a></h2>", "sample / engine</a></h2>" + starLogin("sample/engine", 1))
                .replace("sample / awesome-books</a></h2>", "sample / awesome-books</a></h2>" + starLogin("sample/awesome-books", 2));
    }
    static String starLogin(String repository, long id) {
        return """
                <a href="/login?return_to=%%2F%s" data-hydro-click='{"event_type":"authentication.click",
                "payload":{"location_in_page":"star button","auth_type":"LOG_IN","repository_id":%d}}'>Star</a>
                """.formatted(repository.replace("/", "%2F"), id);
    }
    static String readme(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return "{\"sha\":\"" + "a".repeat(40) + "\",\"size\":" + bytes.length + ",\"encoding\":\"base64\",\"content\":\""
                + Base64.getEncoder().encodeToString(bytes) + "\"}";
    }
    static TrendCollection collection(String capturedAt) {
        return new TrendCollection(Instant.parse(capturedAt), new GithubTrendingParser().parse(html()).stream()
                .map(item -> new TrendCollection.Project(item, "a".repeat(40), "private internal material")).toList());
    }
    /** 构造带有指定涨星增量的采集快照，用于模拟真实冻榜下仅滚动 24h 涨星微调的快照。 */
    static TrendCollection collectionWithStarsOffset(String capturedAt, long deltaStars) {
        return new TrendCollection(Instant.parse(capturedAt), new GithubTrendingParser().parse(html()).stream()
                .map(item -> {
                    Long updatedStars = item.starsAdded() == null ? deltaStars : item.starsAdded() + deltaStars;
                    var shifted = new com.polyethene.polyhouse.model.vo.TrendProjectVO(
                            item.rankNum(), item.repositoryId(), item.fullName(), item.repoUrl(),
                            item.description(), item.primaryLanguage(), item.totalStars(), updatedStars,
                            item.forksCount(), item.license(), item.archived(), item.repoType(),
                            item.classificationReason(), item.metadataStatus(), item.readmeStatus(),
                            item.insightStatus(), item.insight(), item.insightReason(), item.presence());
                    return new TrendCollection.Project(shifted, "a".repeat(40), "private internal material");
                }).toList());
    }
    /** 构造互换名次顺序的采集快照（可选附加涨星微调），用于集成测试构造真实有效更新日及其后续冻榜日。 */
    static TrendCollection collectionWithSwappedRanks(String capturedAt) {
        return collectionWithSwappedRanks(capturedAt, 0L);
    }
    static TrendCollection collectionWithSwappedRanks(String capturedAt, long deltaStars) {
        var parsed = new GithubTrendingParser().parse(html());
        int total = parsed.size();
        var swapped = new java.util.ArrayList<TrendCollection.Project>(total);
        for (int i = 0; i < total; i++) {
            var item = parsed.get(total - 1 - i);
            Long updatedStars = item.starsAdded();
            if (deltaStars != 0L) {
                updatedStars = updatedStars == null ? deltaStars : updatedStars + deltaStars;
            }
            var reordered = new com.polyethene.polyhouse.model.vo.TrendProjectVO(
                    i + 1, item.repositoryId(), item.fullName(), item.repoUrl(),
                    item.description(), item.primaryLanguage(), item.totalStars(), updatedStars,
                    item.forksCount(), item.license(), item.archived(), item.repoType(),
                    item.classificationReason(), item.metadataStatus(), item.readmeStatus(),
                    item.insightStatus(), item.insight(), item.insightReason(), item.presence());
            swapped.add(new TrendCollection.Project(reordered, "a".repeat(40), "private internal material"));
        }
        return new TrendCollection(Instant.parse(capturedAt), swapped);
    }
    static TrendReportVO report() {
        var collection = collection("2026-11-15T22:30:00Z");
        return new TrendReportVO(UUID.randomUUID().toString(), "DAILY", java.time.LocalDate.of(2026, 11, 16),
                collection.capturedAt(), Instant.parse("2026-11-15T22:31:00Z"), GithubTrendingParser.SOURCE, false,
                collection.projects().stream().map(TrendCollection.Project::snapshot).toList());
    }
}
