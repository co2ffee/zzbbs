package co.yiiu.pybbs.service.impl;

import co.yiiu.pybbs.exception.ApiAssert;
import co.yiiu.pybbs.mapper.ScoreLogMapper;
import co.yiiu.pybbs.mapper.UserMapper;
import co.yiiu.pybbs.model.ScoreLog;
import co.yiiu.pybbs.model.User;
import co.yiiu.pybbs.util.MyPage;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import javax.annotation.Resource;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

/**
 * 所有积分变动都从这里走：用一条 SQL 原子地加减 user.score，再记一条积分明细。
 * <p>
 * 不再用“读出 user → setScore → updateById 整行写回”的方式改积分：那样并发时会互相覆盖，也没法记明细。
 */
@Service
@Transactional
public class ScoreService {

    private static final int DETAIL_MAX = 200;

    @Resource
    private UserMapper userMapper;
    @Resource
    private ScoreLogMapper scoreLogMapper;

    /**
     * 加（delta 为正）或减（delta 为负）积分，允许减成负数（和原来删帖扣分的行为一致）。
     * 返回变动后的余额；delta 为 0 时什么都不做，返回 null。
     */
    public Integer change(Integer userId, int delta, String type, String detail, Integer refId) {
        if (userId == null || delta == 0) return null;
        userMapper.addScore(userId, delta);
        return log(userId, delta, type, detail, refId);
    }

    /** 同 {@link #change}，并把新余额写回传进来的 user 对象（调用方后面还要用它） */
    public void change(User user, int delta, String type, String detail, Integer refId) {
        if (user == null) return;
        Integer balance = change(user.getId(), delta, type, detail, refId);
        if (balance != null) user.setScore(balance);
    }

    /**
     * 扣积分，积分不够就抛出提示 {@code notEnoughMessage}（原子操作，并发也不会扣成负数）。返回扣完的余额。
     */
    public Integer spend(Integer userId, int amount, String type, String detail, Integer refId, String notEnoughMessage) {
        if (amount <= 0) return currentScore(userId);
        ApiAssert.isTrue(userMapper.deductScore(userId, amount) == 1, notEnoughMessage);
        return log(userId, -amount, type, detail, refId);
    }

    /** 积分已经被别的语句改过了（例如后台直接改了用户积分），只补一条明细 */
    public Integer log(Integer userId, int delta, String type, String detail, Integer refId) {
        ScoreLog log = new ScoreLog();
        log.setUserId(userId);
        log.setScore(delta);
        log.setBalance(currentScore(userId));
        log.setType(type);
        if (detail != null && detail.length() > DETAIL_MAX) detail = detail.substring(0, DETAIL_MAX) + "…";
        log.setDetail(detail);
        log.setRefId(refId);
        log.setInTime(new Date());
        scoreLogMapper.insert(log);
        return log.getBalance();
    }

    private Integer currentScore(Integer userId) {
        QueryWrapper<User> wrapper = new QueryWrapper<>();
        wrapper.select("score").eq("id", userId);
        User u = userMapper.selectOne(wrapper);
        return u == null ? null : u.getScore();
    }

    // ------------------------------ 后台 ------------------------------

    public Map<String, Object> adminList(Integer pageNo, Integer pageSize, Integer userId, String type, Date start, Date end) {
        if (StringUtils.isEmpty(type)) type = null;
        int size = pageSize == null || pageSize < 1 || pageSize > 200 ? 50 : pageSize;
        MyPage<Map<String, Object>> page = new MyPage<>(pageNo == null || pageNo < 1 ? 1 : pageNo, size);
        page.setRecords(scoreLogMapper.selectForAdmin(page, userId, type, start, end));
        IPage<Map<String, Object>> result = page;
        for (Map<String, Object> row : result.getRecords()) {
            Object t = row.get("type");
            row.put("typeName", t == null ? null : ScoreLog.TYPE_NAMES.getOrDefault(t.toString(), t.toString()));
        }
        Map<String, Object> sum = scoreLogMapper.sumForAdmin(userId, type, start, end);
        Map<String, Object> data = new HashMap<>();
        data.put("page", result);
        data.put("gain", number(sum, "gain"));
        data.put("spend", number(sum, "spend"));
        data.put("types", ScoreLog.TYPE_NAMES);
        return data;
    }

    private static long number(Map<String, Object> map, String key) {
        if (map == null) return 0;
        for (Map.Entry<String, Object> e : map.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key) && e.getValue() instanceof Number) return ((Number) e.getValue()).longValue();
        }
        return 0;
    }
}
