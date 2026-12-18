package co.yiiu.pybbs.it;

import co.yiiu.pybbs.exception.ApiException;
import co.yiiu.pybbs.model.User;
import co.yiiu.pybbs.service.ICheckinService;
import co.yiiu.pybbs.service.ISystemConfigService;
import co.yiiu.pybbs.util.TodayRange;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 积分明细（每次变动都有记录、余额正确）和补签卡（购买、补签、重算连续天数、并发、后台发卡） */
public class ScoreLogAndCheckinCardTest extends AbstractApiTest {

    @Autowired
    private ISystemConfigService systemConfigService;
    @Autowired
    private ICheckinService checkinService;
    @Autowired
    private DataSource dataSource;

    private JdbcTemplate jdbc;
    private LocalDate today;

    private void setConfig(String key, String value) {
        Map<String, String> m = new HashMap<>();
        m.put("name", key);
        m.put("value", value);
        systemConfigService.update(Collections.singletonList(m));
    }

    @Before
    public void setUp() {
        jdbc = new JdbcTemplate(dataSource);
        today = LocalDate.now(TodayRange.zone());
        setConfig("checkin_enabled", "1");
        setConfig("checkin_score_min", "5");
        setConfig("checkin_score_max", "5");
        setConfig("checkin_card_price", "50");
        setConfig("checkin_card_days", "7");
    }

    @After
    public void restore() {
        setConfig("checkin_score_min", "1");
        setConfig("checkin_score_max", "10");
    }

    /** 建一个“10 天前注册”、积分为 score 的用户 */
    private User user(String prefix, int score) {
        User u = createUser(prefix);
        jdbc.update("update `user` set score = ?, in_time = ? where id = ?", score,
                java.sql.Timestamp.valueOf(today.minusDays(10).atStartOfDay()), u.getId());
        return userService.selectByIdWithoutCache(u.getId());
    }

    private JsonNode call(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req) throws Exception {
        return json.readTree(mvc.perform(req).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode makeup(String token, LocalDate day) throws Exception {
        return call(withToken(post("/api/checkin/makeup"), token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"date\":\"" + day + "\"}"));
    }

    private int score(User u) {
        return jdbc.queryForObject("select score from `user` where id = ?", Integer.class, u.getId());
    }

    private Integer streak(User u, LocalDate day) {
        List<Integer> l = jdbc.queryForList("select streak from checkin where user_id = ? and checkin_date = ?",
                Integer.class, u.getId(), day.toString());
        return l.isEmpty() ? null : l.get(0);
    }

    private List<Map<String, Object>> logs(User u) {
        return jdbc.queryForList("select score, balance, type, detail from score_log where user_id = ? order by id", u.getId());
    }

    private static Object col(Map<String, Object> row, String name) {
        for (Map.Entry<String, Object> e : row.entrySet()) if (e.getKey().equalsIgnoreCase(name)) return e.getValue();
        return null;
    }

    @Test
    public void checkinAndCardPurchaseAreLoggedWithBalance() throws Exception {
        User u = user("sl", 0);
        String token = loginToken(u.getUsername());

        call(withToken(post("/api/checkin"), token));
        assertEquals(5, score(u));

        // 积分不够买卡：不扣积分、不给卡、不记明细
        JsonNode poor = call(withToken(post("/api/checkin/card/buy"), token));
        assertEquals(201, poor.path("code").asInt());
        assertEquals(5, score(u));

        jdbc.update("update `user` set score = 105 where id = ?", u.getId());
        JsonNode bought = call(withToken(post("/api/checkin/card/buy"), token));
        assertEquals(bought.toString(), 200, bought.path("code").asInt());
        assertEquals(1, bought.path("detail").path("cards").asInt());
        assertEquals(55, bought.path("detail").path("totalScore").asInt());
        assertEquals(55, score(u));

        List<Map<String, Object>> logs = logs(u);
        assertEquals(2, logs.size());
        assertEquals("checkin", col(logs.get(0), "type"));
        assertEquals(5, ((Number) col(logs.get(0), "score")).intValue());
        assertEquals(5, ((Number) col(logs.get(0), "balance")).intValue());
        assertEquals("checkin_card_buy", col(logs.get(1), "type"));
        assertEquals(-50, ((Number) col(logs.get(1), "score")).intValue());
        assertEquals(55, ((Number) col(logs.get(1), "balance")).intValue());
    }

    @Test
    public void makeupFillsGapAndRecomputesStreak() throws Exception {
        User u = user("mk", 200);
        String token = loginToken(u.getUsername());
        // 前天签过（连续 1 天），昨天漏了，今天签到（连续 1 天）
        jdbc.update("insert into checkin (user_id, checkin_date, score, streak, in_time) values (?, ?, 3, 1, now())",
                u.getId(), today.minusDays(2).toString());
        call(withToken(post("/api/checkin"), token));
        assertEquals(Integer.valueOf(1), streak(u, today));

        JsonNode status = call(withToken(get("/api/checkin/status"), token)).path("detail");
        assertEquals(0, status.path("cards").asInt());
        assertEquals(7, status.path("makeupDays").asInt());
        assertEquals(50, status.path("cardPrice").asInt());
        // 漏掉的：昨天，以及 3~7 天前（前天签过；更早的不超过 7 天、不早于注册日）
        assertEquals(today.minusDays(1).toString(), status.path("missedDays").get(0).asText());
        assertEquals(6, status.path("missedDays").size());

        // 没有卡不能补签
        assertEquals(201, makeup(token, today.minusDays(1)).path("code").asInt());

        call(withToken(post("/api/checkin/card/buy"), token));
        JsonNode r = makeup(token, today.minusDays(1));
        assertEquals(r.toString(), 200, r.path("code").asInt());
        assertEquals(5, r.path("detail").path("score").asInt());
        assertEquals(0, r.path("detail").path("cards").asInt());
        // 前天 1 → 昨天 2 → 今天 3
        assertEquals(Integer.valueOf(2), streak(u, today.minusDays(1)));
        assertEquals(Integer.valueOf(3), streak(u, today));
        assertEquals(3, r.path("detail").path("streak").asInt());
        assertEquals(3, call(withToken(get("/api/checkin/status"), token)).path("detail").path("streak").asInt());
        // 200 + 签到 5 - 卡 50 + 补签 5
        assertEquals(160, score(u));
        Map<String, Object> last = logs(u).get(logs(u).size() - 1);
        assertEquals("checkin_makeup", col(last, "type"));
        assertEquals(today.minusDays(1).toString(), col(last, "detail"));
    }

    @Test
    public void makeupRejectsInvalidDaysAndRefundsCard() throws Exception {
        User u = user("mkbad", 500);
        String token = loginToken(u.getUsername());
        call(withToken(post("/api/checkin/card/buy"), token));
        call(withToken(post("/api/checkin/card/buy"), token));
        call(withToken(post("/api/checkin"), token));

        assertEquals(201, makeup(token, today).path("code").asInt());                 // 今天直接签到
        assertEquals(201, makeup(token, today.plusDays(1)).path("code").asInt());     // 未来
        assertEquals(201, makeup(token, today.minusDays(8)).path("code").asInt());    // 超过 7 天
        assertEquals(201, call(withToken(post("/api/checkin/makeup"), token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"date\":\"abc\"}")).path("code").asInt());

        assertEquals(200, makeup(token, today.minusDays(3)).path("code").asInt());
        // 同一天再补一次：失败，卡退回（整个事务回滚）
        JsonNode again = makeup(token, today.minusDays(3));
        assertEquals(201, again.path("code").asInt());
        assertEquals(1, checkinService.cardsOf(u.getId()));

        // 注册以前的日期不能补
        jdbc.update("update `user` set in_time = ? where id = ?",
                java.sql.Timestamp.valueOf(today.minusDays(2).atStartOfDay()), u.getId());
        assertEquals(201, makeup(token, today.minusDays(4)).path("code").asInt());
        assertEquals(1, checkinService.cardsOf(u.getId()));
    }

    @Test
    public void concurrentMakeupsUseEachCardOnce() throws Exception {
        User u = user("mkconc", 0);
        checkinService.grantCards(u.getId(), 1);
        int n = 6;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        for (int i = 1; i <= n; i++) {
            LocalDate day = today.minusDays(i);
            pool.submit(() -> {
                try {
                    start.await();
                    checkinService.makeup(u, day.toString());
                    ok.incrementAndGet();
                } catch (ApiException expected) {
                    // 没卡了
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        assertEquals(1, ok.get());
        assertEquals(0, checkinService.cardsOf(u.getId()));
        assertEquals(Integer.valueOf(1), jdbc.queryForObject("select count(*) from checkin where user_id = ?", Integer.class, u.getId()));
        assertEquals(5, score(u));
    }

    @Test
    public void topicCommentVoteAndDeleteAreLogged() throws Exception {
        User author = user("slauthor", 1000);
        User voter = user("slvoter", 1000);
        String authorToken = loginToken(author.getUsername());
        String voterToken = loginToken(voter.getUsername());
        String title = unique("sltopic");
        int topicId = call(withToken(post("/api/topic"), authorToken).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"" + title + "\",\"content\":\"hi\",\"tag\":\"\"}")).path("detail").path("id").asInt();
        call(withToken(post("/api/comment"), voterToken).contentType(MediaType.APPLICATION_JSON)
                .content("{\"topicId\":" + topicId + ",\"content\":\"nice post\"}"));
        call(withToken(get("/api/topic/" + topicId + "/vote"), voterToken));
        call(withToken(get("/api/topic/" + topicId + "/vote"), voterToken));

        List<Map<String, Object>> a = logs(author);
        assertEquals("topic_create", col(a.get(0), "type"));
        assertEquals(title, col(a.get(0), "detail"));
        assertEquals(score(author), ((Number) col(a.get(a.size() - 1), "balance")).intValue());

        List<Map<String, Object>> v = logs(voter);
        assertEquals(v.toString(), 3, v.size());
        assertEquals("comment_create", col(v.get(0), "type"));
        assertEquals("topic_vote", col(v.get(1), "type"));
        assertEquals("topic_unvote", col(v.get(2), "type"));
        assertEquals(-((Number) col(v.get(1), "score")).intValue(), ((Number) col(v.get(2), "score")).intValue());
        // 明细的合计 = 积分的实际变化
        int sum = v.stream().mapToInt(r -> ((Number) col(r, "score")).intValue()).sum();
        assertEquals(1000 + sum, score(voter));
    }

    @Test
    public void adminListGrantAndScoreEdit() throws Exception {
        User u = user("sladmin", 100);
        String token = loginToken(u.getUsername());
        call(withToken(post("/api/checkin"), token));

        String admin = adminToken();
        JsonNode granted = call(withToken(post("/admin/checkin_card/grant"), admin).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("username", u.getUsername()).param("count", "3"));
        assertEquals(granted.toString(), 3, granted.path("detail").path("cards").asInt());
        JsonNode taken = call(withToken(post("/admin/checkin_card/grant"), admin).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("username", u.getUsername()).param("count", "-1"));
        assertEquals(2, taken.path("detail").path("cards").asInt());

        // 后台改积分：记一条“后台修改”，差额 +45
        call(withToken(post("/admin/user/edit"), admin).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("id", u.getId().toString()).param("username", u.getUsername()).param("score", "150"));
        assertEquals(150, score(u));

        JsonNode list = call(withToken(get("/admin/score_log/list"), admin).param("username", u.getUsername())).path("detail");
        assertEquals(list.toString(), 2, list.path("page").path("total").asInt());
        JsonNode first = list.path("page").path("records").get(0);
        assertEquals("admin_edit", first.path("type").asText());
        assertEquals("后台修改", first.path("typeName").asText());
        assertEquals(45, first.path("score").asInt());
        assertEquals(150, first.path("balance").asInt());
        assertEquals(u.getUsername(), first.path("username").asText());
        assertEquals(50, list.path("gain").asInt());
        assertEquals(2, list.path("user").path("checkinCards").asInt());
        assertTrue(list.path("types").has("checkin_makeup"));

        JsonNode filtered = call(withToken(get("/admin/score_log/list"), admin).param("username", u.getUsername())
                .param("type", "checkin").param("start", today.toString()).param("end", today.toString())).path("detail");
        assertEquals(1, filtered.path("page").path("total").asInt());
        JsonNode none = call(withToken(get("/admin/score_log/list"), admin).param("username", "no-such-user-" + unique("x"))).path("detail");
        assertEquals(0, none.path("page").path("total").asInt());
        assertFalse(none.path("page").path("records").elements().hasNext());
    }

    private String adminToken() throws Exception {
        String body = mvc.perform(post("/admin/api/login").sessionAttr("_captcha", CAPTCHA)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("username", AdminApiTest.SEED_ADMIN).param("password", AdminApiTest.SEED_PASSWORD).param("code", CAPTCHA))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return readDetail(body).path("token").asText();
    }
}
