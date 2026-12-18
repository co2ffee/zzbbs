package co.yiiu.pybbs.service.impl;

import co.yiiu.pybbs.exception.ApiAssert;
import co.yiiu.pybbs.exception.ApiException;
import co.yiiu.pybbs.mapper.CheckinCardMapper;
import co.yiiu.pybbs.mapper.CheckinMapper;
import co.yiiu.pybbs.model.Checkin;
import co.yiiu.pybbs.model.ScoreLog;
import co.yiiu.pybbs.model.User;
import co.yiiu.pybbs.service.ICheckinService;
import co.yiiu.pybbs.service.ISystemConfigService;
import co.yiiu.pybbs.service.IUserService;
import co.yiiu.pybbs.util.TodayRange;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

@Service
@Transactional
public class CheckinService implements ICheckinService {

    // 配置没填或填错时的默认范围
    private static final int DEFAULT_MIN = 1;
    private static final int DEFAULT_MAX = 10;

    @Resource
    private CheckinMapper checkinMapper;
    @Resource
    private ISystemConfigService systemConfigService;
    @Resource
    private IUserService userService;
    @Resource
    private CheckinCardMapper checkinCardMapper;
    @Resource
    private ScoreService scoreService;

    // 补签卡默认价格、默认可以补签最近几天；补签天数最多 60 天
    private static final int DEFAULT_CARD_PRICE = 50;
    private static final int DEFAULT_CARD_DAYS = 7;
    private static final int MAX_CARD_DAYS = 60;

    private boolean enabled() {
        return "1".equals(systemConfigService.selectAllConfig().get("checkin_enabled"));
    }

    private int parse(String key, int def) {
        try {
            return Integer.parseInt(systemConfigService.selectAllConfig().get(key).trim());
        } catch (Exception e) {
            return def;
        }
    }

    /** 随机范围 [min, max]：负数按 0 算；最小值比最大值大时自动对调，不让签到因为配置填反了就失败 */
    int[] range() {
        int min = Math.max(0, parse("checkin_score_min", DEFAULT_MIN));
        int max = Math.max(0, parse("checkin_score_max", DEFAULT_MAX));
        return min <= max ? new int[]{min, max} : new int[]{max, min};
    }

    private ZoneId zone() {
        return TodayRange.zone();
    }

    private Checkin find(Integer userId, String date) {
        QueryWrapper<Checkin> wrapper = new QueryWrapper<>();
        wrapper.lambda().eq(Checkin::getUserId, userId).eq(Checkin::getCheckinDate, date);
        return checkinMapper.selectOne(wrapper);
    }

    @Override
    public Map<String, Object> status(User user) {
        int[] range = range();
        Map<String, Object> map = new HashMap<>();
        map.put("enabled", enabled());
        map.put("scoreMin", range[0]);
        map.put("scoreMax", range[1]);
        LocalDate today = LocalDate.now(zone());
        Checkin todayRecord = find(user.getId(), today.toString());
        map.put("checkedIn", todayRecord != null);
        map.put("cards", cards(user.getId()));
        map.put("cardPrice", cardPrice());
        map.put("makeupDays", cardDays());
        map.put("missedDays", missedDays(user, today));
        map.put("todayScore", todayRecord == null ? null : todayRecord.getScore());
        if (todayRecord != null) {
            map.put("streak", todayRecord.getStreak());
        } else {
            // 还没签到：展示到昨天为止的连续天数
            Checkin yesterday = find(user.getId(), today.minusDays(1).toString());
            map.put("streak", yesterday == null ? 0 : yesterday.getStreak());
        }
        return map;
    }

    @Override
    public Map<String, Object> checkin(User user) {
        ApiAssert.isTrue(enabled(), "签到功能没有开启");
        LocalDate today = LocalDate.now(zone());
        Checkin yesterday = find(user.getId(), today.minusDays(1).toString());

        int[] range = range();
        int score = ThreadLocalRandom.current().nextInt(range[0], range[1] + 1);

        Checkin checkin = new Checkin();
        checkin.setUserId(user.getId());
        checkin.setCheckinDate(today.toString());
        checkin.setScore(score);
        checkin.setStreak(yesterday == null ? 1 : yesterday.getStreak() + 1);
        checkin.setInTime(new Date());
        try {
            // 先插入记录：(user_id, checkin_date) 有唯一索引，并发重复提交只有一个能成功，后面的不会再加积分
            checkinMapper.insert(checkin);
        } catch (DuplicateKeyException e) {
            throw new ApiException("今天已经签到过了");
        }

        Integer balance = scoreService.change(user.getId(), score, ScoreLog.CHECKIN, today.toString(), checkin.getId());

        Map<String, Object> map = new HashMap<>();
        map.put("score", score);
        map.put("streak", checkin.getStreak());
        map.put("totalScore", balance != null ? balance : userService.selectByIdWithoutCache(user.getId()).getScore());
        return map;
    }

    // ------------------------------------------------------------------ 补签卡

    int cardPrice() {
        return Math.max(0, parse("checkin_card_price", DEFAULT_CARD_PRICE));
    }

    int cardDays() {
        return Math.min(MAX_CARD_DAYS, Math.max(0, parse("checkin_card_days", DEFAULT_CARD_DAYS)));
    }

    private int cards(Integer userId) {
        Integer n = checkinCardMapper.selectCards(userId);
        return n == null ? 0 : n;
    }

    /** 最近 cardDays 天里（不含今天、不早于注册那天）漏掉的日期，从近到远 */
    List<String> missedDays(User user, LocalDate today) {
        List<String> missed = new ArrayList<>();
        int days = cardDays();
        if (days <= 0) return missed;
        LocalDate first = today.minusDays(days);
        LocalDate registered = registeredDate(user);
        if (registered != null && registered.isAfter(first)) first = registered;
        QueryWrapper<Checkin> wrapper = new QueryWrapper<>();
        wrapper.lambda().eq(Checkin::getUserId, user.getId()).ge(Checkin::getCheckinDate, first.toString())
                .lt(Checkin::getCheckinDate, today.toString());
        Set<String> done = new HashSet<>();
        for (Checkin c : checkinMapper.selectList(wrapper)) done.add(c.getCheckinDate());
        for (LocalDate d = today.minusDays(1); !d.isBefore(first); d = d.minusDays(1)) {
            if (!done.contains(d.toString())) missed.add(d.toString());
        }
        return missed;
    }

    private LocalDate registeredDate(User user) {
        Date inTime = user.getInTime();
        if (inTime == null) {
            User latest = userService.selectByIdWithoutCache(user.getId());
            inTime = latest == null ? null : latest.getInTime();
        }
        return inTime == null ? null : inTime.toInstant().atZone(zone()).toLocalDate();
    }

    /** 给用户加 n 张补签卡（购买、后台发放） */
    void addCards(Integer userId, int n) {
        if (checkinCardMapper.add(userId, n) == 1) return;
        try {
            checkinCardMapper.insert(userId, n);
        } catch (DuplicateKeyException e) {
            // 并发时另一个请求刚插入了这一行，再加一次
            checkinCardMapper.add(userId, n);
        }
    }

    @Override
    public Map<String, Object> buyCard(User user) {
        ApiAssert.isTrue(enabled(), "签到功能没有开启");
        int price = cardPrice();
        ApiAssert.isTrue(price > 0 && cardDays() > 0, "补签卡暂时不能购买");
        Integer balance = scoreService.spend(user.getId(), price, ScoreLog.CHECKIN_CARD_BUY, "补签卡 ×1", null,
                "积分不够，补签卡要 " + price + " 积分");
        addCards(user.getId(), 1);
        Map<String, Object> map = new HashMap<>();
        map.put("cards", cards(user.getId()));
        map.put("cost", price);
        map.put("totalScore", balance);
        return map;
    }

    @Override
    public Map<String, Object> makeup(User user, String date) {
        ApiAssert.isTrue(enabled(), "签到功能没有开启");
        LocalDate day;
        try {
            day = LocalDate.parse(date == null ? "" : date.trim());
        } catch (DateTimeParseException e) {
            throw new ApiException("日期格式不对");
        }
        LocalDate today = LocalDate.now(zone());
        ApiAssert.isTrue(day.isBefore(today), "只能补签今天以前的日期，今天请直接签到");
        ApiAssert.isTrue(!day.isBefore(today.minusDays(cardDays())), "只能补签最近 " + cardDays() + " 天内的签到");
        LocalDate registered = registeredDate(user);
        ApiAssert.isTrue(registered == null || !day.isBefore(registered), "不能补签注册以前的日期");

        // 先用掉一张卡（原子，没有卡就失败）；后面任何一步失败整个事务回滚，卡也会退回
        ApiAssert.isTrue(checkinCardMapper.useOne(user.getId()) == 1, "没有补签卡了，先买一张吧");

        int[] range = range();
        int score = ThreadLocalRandom.current().nextInt(range[0], range[1] + 1);
        Checkin before = find(user.getId(), day.minusDays(1).toString());
        Checkin checkin = new Checkin();
        checkin.setUserId(user.getId());
        checkin.setCheckinDate(day.toString());
        checkin.setScore(score);
        checkin.setStreak(before == null ? 1 : before.getStreak() + 1);
        checkin.setInTime(new Date());
        try {
            checkinMapper.insert(checkin);
        } catch (DuplicateKeyException e) {
            throw new ApiException(day + " 已经签到过了，不用补签");
        }

        // 补上这一天后，后面连着的签到记录的连续天数都要重新算（最多到今天）
        int streak = checkin.getStreak();
        for (LocalDate d = day.plusDays(1); !d.isAfter(today); d = d.plusDays(1)) {
            Checkin next = find(user.getId(), d.toString());
            if (next == null) break;
            streak++;
            if (next.getStreak() == null || next.getStreak() != streak) {
                next.setStreak(streak);
                checkinMapper.updateById(next);
            }
        }

        Integer balance = scoreService.change(user.getId(), score, ScoreLog.CHECKIN_MAKEUP, day.toString(), checkin.getId());
        Map<String, Object> map = new HashMap<>();
        map.put("date", day.toString());
        map.put("score", score);
        map.put("streak", streak);
        map.put("cards", cards(user.getId()));
        map.put("totalScore", balance != null ? balance : userService.selectByIdWithoutCache(user.getId()).getScore());
        return map;
    }

    @Override
    public int grantCards(Integer userId, int n) {
        ApiAssert.isTrue(n != 0 && Math.abs(n) <= 1000, "张数要在 1 到 1000 之间（负数表示收回）");
        ApiAssert.notNull(userService.selectByIdWithoutCache(userId), "用户不存在");
        if (n > 0) {
            addCards(userId, n);
        } else {
            for (int i = 0; i < -n; i++) {
                if (checkinCardMapper.useOne(userId) != 1) break;
            }
        }
        return cards(userId);
    }

    @Override
    public int cardsOf(Integer userId) {
        return cards(userId);
    }
}
