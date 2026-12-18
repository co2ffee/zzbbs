package co.yiiu.pybbs.it;

import co.yiiu.pybbs.service.ISystemConfigService;
import co.yiiu.pybbs.util.FileUtil;
import com.alibaba.fastjson.JSON;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** 附件上传：getUploadUrl?type=file 保留扩展名、挡掉网页脚本类型、按配置限制大小 */
public class AttachmentUploadTest extends AbstractApiTest {

    private static final String[] KEYS = {"backblaze_keyid", "backblaze_key", "backblaze_domain", "upload_file_size_limit"};

    @Autowired
    private ISystemConfigService systemConfigService;
    @Autowired
    private javax.sql.DataSource dataSource;

    private org.springframework.jdbc.core.JdbcTemplate jdbc;
    /** 存储桶配置不在迁移里（线上是手工加的），测试里没有就临时插入，结束后删掉 */
    private final List<String> inserted = new ArrayList<>();

    private final Map<String, String> saved = new HashMap<>();

    private void setConfig(String key, String value) {
        Map<String, String> m = new HashMap<>();
        m.put("name", key);
        m.put("value", value);
        List<Map<String, String>> list = new ArrayList<>();
        list.add(m);
        systemConfigService.update(list);
    }

    @Before
    public void setUp() {
        jdbc = new org.springframework.jdbc.core.JdbcTemplate(dataSource);
        for (String k : KEYS) {
            Integer n = jdbc.queryForObject("select count(*) from system_config where `key` = ?", Integer.class, k);
            if (n == 0) {
                jdbc.update("insert into system_config (`key`, `value`, `description`, `pid`, `type`, `reboot`) values (?, '', 'test', 75, 'text', 0)", k);
                inserted.add(k);
            }
        }
        for (String k : KEYS) saved.put(k, jdbc.queryForObject("select `value` from system_config where `key` = ?", String.class, k));
        // 预签名只在本地计算，不会连网；用假的 keyId/key 即可
        setConfig("backblaze_keyid", "testkeyid");
        setConfig("backblaze_key", "testkey" + System.nanoTime());
        setConfig("backblaze_domain", "https://files.example.com");
        setConfig("upload_file_size_limit", "50");
    }

    @After
    public void restore() {
        for (String k : KEYS) setConfig(k, saved.get(k) == null ? "" : saved.get(k));
        for (String k : inserted) jdbc.update("delete from system_config where `key` = ?", k);
        inserted.clear();
        setConfig("upload_file_size_limit", saved.get("upload_file_size_limit")); // 顺便清掉配置缓存
    }

    private JsonNode request(String token, String query) throws Exception {
        String body = mvc.perform(withToken(post("/api/getUploadUrl?" + query), token))
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    @Test
    public void attachmentExtNormalizes() {
        assertEquals("zip", FileUtil.attachmentExt("ZIP"));
        assertEquals("pdf", FileUtil.attachmentExt(".pdf"));
        assertEquals("bin", FileUtil.attachmentExt(""));
        assertEquals("bin", FileUtil.attachmentExt(null));
        assertNull(FileUtil.attachmentExt("html"));
        assertNull(FileUtil.attachmentExt("SVG"));
        assertNull(FileUtil.attachmentExt("js"));
        assertNull(FileUtil.attachmentExt("tar.gz"));
        assertNull(FileUtil.attachmentExt("a/b"));
        assertNull(FileUtil.attachmentExt("verylongextension"));
    }

    @Test
    public void presignKeepsExtension() throws Exception {
        String token = loginToken(createUser("att").getUsername());
        JsonNode root = request(token, "type=file&ext=PDF&size=1024");
        assertEquals(root.toString(), 200, root.path("code").asInt());
        Map<?, ?> info = JSON.parseObject(root.path("detail").path("urls").get(0).asText(), Map.class);
        String fileUrl = (String) info.get("fileUrl");
        assertTrue(fileUrl, fileUrl.startsWith("https://files.example.com/") && fileUrl.endsWith(".pdf"));
        assertTrue(String.valueOf(info.get("uploadUrl")).contains(".pdf"));
    }

    @Test
    public void rejectsScriptTypesAndOversize() throws Exception {
        String token = loginToken(createUser("att").getUsername());
        assertTrue(request(token, "type=file&ext=html&size=10").path("code").asInt() != 200);
        assertTrue(request(token, "type=file&ext=svg&size=10").path("code").asInt() != 200);
        assertTrue(request(token, "type=file&ext=zip&size=" + (51L * 1024 * 1024)).path("code").asInt() != 200);
        setConfig("upload_file_size_limit", "0");
        assertTrue(request(token, "type=file&ext=zip&size=10").path("code").asInt() != 200);
        assertTrue(request(token, "type=other").path("code").asInt() != 200);
    }

    @Test
    public void siteExposesLimit() throws Exception {
        String token = loginToken(createUser("att").getUsername());
        String body = mvc.perform(withToken(get("/api/site"), token)).andReturn().getResponse().getContentAsString();
        assertEquals("50", readDetail(body).path("upload_file_size_limit").asText());
    }
}
