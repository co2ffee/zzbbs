package co.yiiu.pybbs.it;

import co.yiiu.pybbs.model.User;
import co.yiiu.pybbs.service.ISystemConfigService;
import co.yiiu.pybbs.service.impl.OrphanFileService;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 存储桶疑似废弃文件：引用收集要宽松（宁可漏删），超过宽限期才算废弃，后台接口有权限、自动清理默认关闭 */
public class OrphanFileTest extends AbstractApiTest {

    private static final String CDN = "https://cdn.example.test/";

    @Autowired
    private OrphanFileService orphanFileService;
    @Autowired
    private ISystemConfigService systemConfigService;
    @Autowired
    private DataSource dataSource;

    private static String uuidName(String ext) {
        return UUID.randomUUID().toString().replace("-", "") + "." + ext;
    }

    private static Map<String, Object> object(String key, long size, Instant modified) {
        Map<String, Object> f = new HashMap<>();
        f.put("key", key);
        f.put("size", size);
        f.put("lastModified", modified.toString());
        f.put("url", CDN + key);
        return f;
    }

    private static List<String> keys(List<Map<String, Object>> files) {
        List<String> keys = new ArrayList<>();
        files.forEach(f -> keys.add((String) f.get("key")));
        return keys;
    }

    @Test
    public void tokenizerToleratesMarkdownJsonPunctuationAndEncoding() {
        String a = uuidName("jpeg"), b = uuidName("mp4"), c = uuidName("png"), d = uuidName("webp"), e = uuidName("gif");
        Set<String> names = new HashSet<>();
        // Markdown 图片、后面紧跟中文标点、句号结尾、JSON（含转义的 /）、URL 编码、带查询参数
        OrphanFileService.addNames("看这里![](" + CDN + a + ")，还有" + CDN + b + "。", names);
        OrphanFileService.addNames("[{\"type\":\"image\",\"url\":\"https:\\/\\/cdn.example.test\\/" + c + "\"}]", names);
        OrphanFileService.addNames("结尾是句号 " + CDN + d + ".", names);
        OrphanFileService.addNames(CDN + "topic/%E4%B8%AD/" + e + "?x=1#y", names);
        for (String n : new String[]{a, b, c, d, e}) assertTrue(n, names.contains(n));
    }

    @Test
    public void onlyUnreferencedFilesOlderThanGracePeriodAreOrphans() {
        Instant now = Instant.now();
        Instant old = now.minus(Duration.ofDays(10));
        String used = uuidName("jpeg"), usedWithPrefix = uuidName("mp4"), unused = uuidName("jpeg"),
                fresh = uuidName("mp4"), chinese = "截图.png";
        Set<String> referenced = new HashSet<>();
        referenced.add(used);
        referenced.add(usedWithPrefix);
        List<Map<String, Object>> objects = new ArrayList<>();
        objects.add(object(used, 10, old));
        objects.add(object("video/someone/" + usedWithPrefix, 20, old));   // 带目录前缀的 key 按文件名匹配
        objects.add(object(unused, 30, old));
        objects.add(object(fresh, 40, now.minus(Duration.ofHours(2))));  // 刚上传的，用户可能还在编辑
        objects.add(object(chinese, 50, old));                            // 文件名有中文，判断不准，保留
        objects.add(object("folder/", 0, old));                           // “目录”占位对象

        List<Map<String, Object>> orphans = OrphanFileService.findOrphans(objects, referenced, 3, now);
        assertEquals(java.util.Collections.singletonList(unused), keys(orphans));
        // 宽限期再短也至少 1 天：2 小时前上传的文件永远不会被判成废弃
        assertFalse(keys(OrphanFileService.findOrphans(objects, referenced, 0, now)).contains(fresh));
    }

    @Test
    public void referencesAreCollectedFromDatabase() throws Exception {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        User user = createUser("orphan");
        String avatar = uuidName("jpeg"), tagIcon = uuidName("png"), topicImage = uuidName("jpeg"),
                orderFile = uuidName("mp4"), commentVideo = uuidName("mp4"), unused = uuidName("jpeg");

        jdbc.update("update `user` set avatar = ? where id = ?", CDN + avatar, user.getId());
        jdbc.update("insert into tag (name, icon, topic_count, in_time) values (?, ?, 0, now())", unique("orphanTag"), CDN + tagIcon);
        jdbc.update("insert into topic (title, content, in_time, user_id) values (?, ?, now(), ?)",
                unique("orphanTopic"), "图片：![](" + CDN + topicImage + ")。", user.getId());
        Integer topicId = jdbc.queryForObject("select max(id) from topic", Integer.class);
        jdbc.update("insert into comment (topic_id, user_id, content, in_time) values (?, ?, ?, now())",
                topicId, user.getId(), "视频 " + CDN + commentVideo);
        // 成交订单里的快照：卖家后来换了文件，买家仍要能看，所以必须算引用
        jdbc.update("insert into market_order (item_id, buyer_id, seller_id, item_name, score, reward_files, in_time) "
                        + "values (0, ?, ?, ?, 1, ?, now())", user.getId(), user.getId(), unique("orphanItem"),
                "[{\"type\":\"video\",\"url\":\"" + CDN + orderFile + "\"}]");

        Set<String> names = orphanFileService.collectReferencedNames();
        for (String n : new String[]{avatar, tagIcon, topicImage, orderFile, commentVideo}) assertTrue(n, names.contains(n));
        assertFalse(names.contains(unused));

        Instant old = Instant.now().minus(Duration.ofDays(30));
        List<Map<String, Object>> objects = new ArrayList<>();
        for (String n : new String[]{avatar, tagIcon, topicImage, orderFile, commentVideo, unused}) objects.add(object(n, 1, old));
        assertEquals(java.util.Collections.singletonList(unused),
                keys(OrphanFileService.findOrphans(objects, names, 3, Instant.now())));
    }

    @Test
    public void autoCleanIsOffByDefaultAndAdminEndpointsAreAllowed() throws Exception {
        Map<String, String> config = systemConfigService.selectAllConfig();
        assertEquals("0", config.get(OrphanFileService.CONFIG_AUTO_CLEAN));
        assertEquals("3", config.get(OrphanFileService.CONFIG_GRACE_DAYS));

        String token = adminToken();
        // 测试环境没有存储桶，列表接口会返回“读取存储桶失败”的业务错误；这里只确认接口存在、超级管理员有权限
        mvc.perform(withToken(get("/admin/file/orphan/list"), token)).andExpect(status().isOk());
        String body = mvc.perform(withToken(post("/admin/file/orphan/delete"), token)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode root = json.readTree(body);
        assertEquals(body, 201, root.path("code").asInt());
        // 开关关着时，定时任务什么都不做（不会去连存储桶）
        orphanFileService.autoClean();
    }

    private String adminToken() throws Exception {
        String body = mvc.perform(post("/admin/api/login").sessionAttr("_captcha", CAPTCHA)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("username", AdminApiTest.SEED_ADMIN).param("password", AdminApiTest.SEED_PASSWORD).param("code", CAPTCHA))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertEquals(body, 200, json.readTree(body).path("code").asInt());
        return readDetail(body).path("token").asText();
    }
}
