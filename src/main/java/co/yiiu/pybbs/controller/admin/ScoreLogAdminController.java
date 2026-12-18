package co.yiiu.pybbs.controller.admin;

import co.yiiu.pybbs.exception.ApiAssert;
import co.yiiu.pybbs.model.User;
import co.yiiu.pybbs.service.ICheckinService;
import co.yiiu.pybbs.service.IUserService;
import co.yiiu.pybbs.service.impl.ScoreService;
import co.yiiu.pybbs.util.Result;
import co.yiiu.pybbs.util.TodayRange;
import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.springframework.stereotype.Controller;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import javax.annotation.Resource;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

/** 后台：积分明细（谁、什么时候、因为什么、加减多少），以及给用户发补签卡 */
@Controller
@RequestMapping("/admin")
public class ScoreLogAdminController extends BaseAdminController {

    @Resource
    private ScoreService scoreService;
    @Resource
    private IUserService userService;
    @Resource
    private ICheckinService checkinService;

    /**
     * username：按用户名精确查；type：变动类型；start / end：日期 yyyy-MM-dd（含两端，按站点时区）
     */
    @RequiresPermissions("score_log:list")
    @GetMapping("/score_log/list")
    @ResponseBody
    public Result list(@RequestParam(defaultValue = "1") Integer pageNo, Integer pageSize, String username, String type,
                       String start, String end) {
        Integer userId = null;
        User user = null;
        if (!StringUtils.isEmpty(username)) {
            user = userService.selectByUsername(username.trim());
            if (user == null) {
                Map<String, Object> empty = scoreService.adminList(pageNo, pageSize, -1, type, null, null);
                empty.put("user", null);
                return success(empty);
            }
            userId = user.getId();
        }
        Map<String, Object> data = scoreService.adminList(pageNo, pageSize, userId, type, day(start, 0), day(end, 1));
        if (user != null) {
            Map<String, Object> u = new HashMap<>();
            u.put("id", user.getId());
            u.put("username", user.getUsername());
            u.put("score", user.getScore());
            u.put("checkinCards", checkinService.cardsOf(user.getId()));
            data.put("user", u);
        }
        return success(data);
    }

    // 给用户发补签卡；count 为负数表示收回
    @RequiresPermissions("checkin_card:grant")
    @PostMapping("/checkin_card/grant")
    @ResponseBody
    public Result grant(String username, Integer count) {
        ApiAssert.isTrue(!StringUtils.isEmpty(username), "请填写用户名");
        ApiAssert.notNull(count, "请填写张数");
        User user = userService.selectByUsername(username.trim());
        ApiAssert.notNull(user, "用户不存在");
        Map<String, Object> data = new HashMap<>();
        data.put("cards", checkinService.grantCards(user.getId(), count));
        return success(data);
    }

    /** 日期字符串 → 当天 0 点（plusDays=1 时是第二天 0 点，用作“含当天”的上界）；格式不对当作没填 */
    private static Date day(String s, int plusDays) {
        if (StringUtils.isEmpty(s)) return null;
        try {
            return Date.from(LocalDate.parse(s.trim()).plusDays(plusDays).atStartOfDay(TodayRange.zone()).toInstant());
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
