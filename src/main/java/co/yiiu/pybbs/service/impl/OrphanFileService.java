package co.yiiu.pybbs.service.impl;

import co.yiiu.pybbs.exception.ApiException;
import co.yiiu.pybbs.mapper.FileReferenceMapper;
import co.yiiu.pybbs.service.ISystemConfigService;
import co.yiiu.pybbs.util.FileUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.annotation.Resource;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 找出存储桶里“疑似废弃”的文件：数据库里任何地方都没引用、并且上传超过一定天数。
 * <p>
 * 典型来源：用户在发帖/集市/兑换商品的编辑框里选了文件（浏览器已经直传到存储桶），最后却取消了、关掉了页面或换了文件。
 * <p>
 * 判断“有没有被引用”故意做得宽松（宁可漏删，不能误删）：
 * 把下面白名单里所有文本拆成“文件名样子的词”，存储桶文件的文件名（key 的最后一段）只要在任何地方出现过就算被引用，
 * 不管前面是哪个域名、是不是在 JSON / Markdown / HTML 里、后面跟着什么标点。文件名里有特殊字符（中文、空格等）的文件一律保留。
 */
@Service
public class OrphanFileService {

    private static final Logger log = LoggerFactory.getLogger(OrphanFileService.class);

    /** 可能存放文件地址的列（表名, 列名）。新增了会保存文件地址的列，一定要加到这里，否则那些文件会被当成废弃文件 */
    public static final String[][] SOURCES = {
            {"topic", "content"}, {"topic", "title"},
            {"comment", "content"},
            {"notification", "content"},
            {"`user`", "avatar"}, {"`user`", "bio"}, {"`user`", "website"},
            {"tag", "icon"}, {"tag", "description"},
            {"system_config", "value"},
            {"exchange_product", "image"}, {"exchange_product", "reward_url"}, {"exchange_product", "reward_text"},
            {"exchange_product", "description"},
            {"exchange_order", "product_image"}, {"exchange_order", "reward_url"}, {"exchange_order", "reward_text"},
            {"market_item", "image"}, {"market_item", "reward_url"}, {"market_item", "reward_files"},
            {"market_item", "reward_text"}, {"market_item", "description"},
            {"market_order", "item_image"}, {"market_order", "reward_url"}, {"market_order", "reward_files"},
            {"market_order", "reward_text"},
    };

    public static final String CONFIG_AUTO_CLEAN = "orphan_file_auto_clean";
    public static final String CONFIG_GRACE_DAYS = "orphan_file_grace_days";
    static final int DEFAULT_GRACE_DAYS = 3;
    /** 上传地址 10 分钟过期，但用户可能传完文件后在编辑框里停很久才提交，所以最少留 1 天 */
    static final int MIN_GRACE_DAYS = 1;
    /** 自动清理的保险：疑似废弃的文件超过桶里文件总数的这个比例就不自动删（多半是配置变了，比如换了存储域名），留给人工看 */
    static final double AUTO_CLEAN_MAX_RATIO = 0.5;
    /** 自动清理每次最多删这么多 */
    static final int AUTO_CLEAN_MAX_FILES = 1000;

    private static final int PAGE = 500;
    /** “文件名样子的词”：遇到这些字符以外的字符就断开（/、引号、括号、中文标点、空白、? # & 等都会断开） */
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9._~%+\\-]+");

    @Resource
    private FileReferenceMapper fileReferenceMapper;
    @Resource
    private FileUtil fileUtil;
    @Resource
    private ISystemConfigService systemConfigService;

    private volatile Map<String, Object> lastAutoClean;

    /** 后台“疑似废弃文件”列表 */
    public Map<String, Object> scan(Integer graceDays) {
        int days = graceDays == null ? configGraceDays() : Math.max(MIN_GRACE_DAYS, graceDays);
        List<Map<String, Object>> objects = fileUtil.listAllBackblazeObjects();
        List<Map<String, Object>> orphans = findOrphans(objects, collectReferencedNames(), days, Instant.now());
        long totalSize = 0;
        for (Map<String, Object> f : orphans) totalSize += ((Number) f.get("size")).longValue();
        Map<String, Object> data = new HashMap<>();
        data.put("files", orphans);
        data.put("totalCount", orphans.size());
        data.put("totalSize", totalSize);
        data.put("bucketCount", objects.size());
        data.put("graceDays", days);
        data.put("autoClean", autoCleanEnabled());
        data.put("lastAutoClean", lastAutoClean);
        return data;
    }

    /**
     * 删除后台勾选的文件。删之前重新扫描一遍，只删此刻仍然是疑似废弃的（页面打开期间文件可能刚被用上）。
     */
    public Map<String, Object> delete(List<String> keys, Integer graceDays) {
        if (keys == null || keys.isEmpty()) throw new ApiException("请选择要删除的文件");
        int days = graceDays == null ? configGraceDays() : Math.max(MIN_GRACE_DAYS, graceDays);
        Set<String> orphanKeys = new HashSet<>();
        for (Map<String, Object> f : findOrphans(fileUtil.listAllBackblazeObjects(), collectReferencedNames(), days, Instant.now())) {
            orphanKeys.add((String) f.get("key"));
        }
        List<String> toDelete = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (String key : new LinkedHashMap<String, Boolean>() {{ keys.forEach(k -> put(k, true)); }}.keySet()) {
            if (orphanKeys.contains(key)) toDelete.add(key); else skipped.add(key);
        }
        List<String> deleted = fileUtil.deleteBackblazeObjectsChecked(toDelete);
        log.info("orphan files deleted by admin: {} deleted, {} skipped", deleted.size(), skipped.size());
        Map<String, Object> data = new HashMap<>();
        data.put("deleted", deleted.size());
        data.put("skipped", skipped);
        data.put("failed", toDelete.size() - deleted.size());
        return data;
    }

    /** 每天凌晨 4:23 检查一次；后台系统设置里的开关默认关闭，关闭时什么都不做 */
    @Scheduled(cron = "0 23 4 * * ?")
    public void autoClean() {
        if (!autoCleanEnabled()) return;
        Map<String, Object> result = new HashMap<>();
        result.put("time", Instant.now().toString());
        try {
            List<Map<String, Object>> objects = fileUtil.listAllBackblazeObjects();
            List<Map<String, Object>> orphans = findOrphans(objects, collectReferencedNames(), configGraceDays(), Instant.now());
            result.put("found", orphans.size());
            if (!objects.isEmpty() && orphans.size() > objects.size() * AUTO_CLEAN_MAX_RATIO) {
                result.put("deleted", 0);
                result.put("message", "疑似废弃文件超过总数的一半，可能是配置有变化，本次没有自动删除，请到后台人工检查");
                log.warn("orphan auto clean skipped: {} of {} files look orphaned", orphans.size(), objects.size());
            } else {
                List<String> keys = new ArrayList<>();
                for (int i = 0; i < orphans.size() && i < AUTO_CLEAN_MAX_FILES; i++) keys.add((String) orphans.get(i).get("key"));
                List<String> deleted = fileUtil.deleteBackblazeObjectsChecked(keys);
                result.put("deleted", deleted.size());
                log.info("orphan auto clean: {} found, {} deleted", orphans.size(), deleted.size());
            }
        } catch (Exception e) {
            result.put("deleted", 0);
            result.put("message", "自动清理失败：" + e.getMessage());
            log.error("orphan auto clean fail", e);
        }
        lastAutoClean = result;
    }

    /** 从白名单里的所有列收集“文件名样子的词”。任何一列读取失败都直接抛异常，绝不能在引用不全的情况下判定废弃 */
    public Set<String> collectReferencedNames() {
        Set<String> names = new HashSet<>();
        for (String[] source : SOURCES) {
            long afterId = 0;
            while (true) {
                List<FileReferenceMapper.Row> rows = fileReferenceMapper.page(source[0], source[1], afterId, PAGE);
                for (FileReferenceMapper.Row row : rows) addNames(row.getText(), names);
                if (rows.size() < PAGE) break;
                afterId = rows.get(rows.size() - 1).getId();
            }
        }
        return names;
    }

    public static void addNames(String text, Set<String> names) {
        if (StringUtils.isEmpty(text)) return;
        Matcher m = TOKEN.matcher(text);
        while (m.find()) {
            String token = trimDots(m.group());
            if (token.indexOf('.') <= 0 || token.length() > 300) continue;
            names.add(token);
            if (token.indexOf('%') >= 0) {
                try {
                    names.add(URLDecoder.decode(token, "UTF-8"));
                } catch (UnsupportedEncodingException | IllegalArgumentException ignored) {
                    // 不是合法的 URL 编码，原样保留就行
                }
            }
        }
    }

    private static String trimDots(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '.') end--;
        return s.substring(0, end);
    }

    /**
     * 纯计算：在 objects（存储桶文件列表）里挑出没被引用、且修改时间早于 now - graceDays 的文件，按大小从大到小排。
     */
    public static List<Map<String, Object>> findOrphans(List<Map<String, Object>> objects, Set<String> referencedNames,
                                                        int graceDays, Instant now) {
        Instant before = now.minus(Duration.ofDays(Math.max(MIN_GRACE_DAYS, graceDays)));
        List<Map<String, Object>> orphans = new ArrayList<>();
        for (Map<String, Object> f : objects) {
            String key = (String) f.get("key");
            if (StringUtils.isEmpty(key) || key.endsWith("/")) continue;
            String name = key.substring(key.lastIndexOf('/') + 1);
            // 文件名里有“词”以外的字符（中文、空格等），文本里拆不出完整的文件名，判断不准，一律保留
            if (!TOKEN.matcher(name).matches() || name.indexOf('.') <= 0) continue;
            if (referencedNames.contains(name)) continue;
            Instant modified;
            try {
                modified = Instant.parse(String.valueOf(f.get("lastModified")));
            } catch (Exception e) {
                continue;
            }
            if (!modified.isBefore(before)) continue;
            orphans.add(f);
        }
        orphans.sort((a, b) -> Long.compare(((Number) b.get("size")).longValue(), ((Number) a.get("size")).longValue()));
        return orphans;
    }

    private boolean autoCleanEnabled() {
        return "1".equals(systemConfigService.selectAllConfig().get(CONFIG_AUTO_CLEAN));
    }

    private int configGraceDays() {
        try {
            return Math.max(MIN_GRACE_DAYS, Integer.parseInt(systemConfigService.selectAllConfig().get(CONFIG_GRACE_DAYS).trim()));
        } catch (Exception e) {
            return DEFAULT_GRACE_DAYS;
        }
    }
}
