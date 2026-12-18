package co.yiiu.pybbs.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;

import java.io.Serializable;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 积分明细：每一次积分变动一条
 */
public class ScoreLog implements Serializable {
    private static final long serialVersionUID = -2753905143826118450L;

    public static final String CHECKIN = "checkin";
    public static final String CHECKIN_MAKEUP = "checkin_makeup";
    public static final String CHECKIN_CARD_BUY = "checkin_card_buy";
    public static final String TOPIC_CREATE = "topic_create";
    public static final String TOPIC_DELETE = "topic_delete";
    public static final String TOPIC_RESTORE = "topic_restore";
    public static final String TOPIC_VOTE = "topic_vote";
    public static final String TOPIC_UNVOTE = "topic_unvote";
    public static final String COMMENT_CREATE = "comment_create";
    public static final String COMMENT_DELETE = "comment_delete";
    public static final String COMMENT_RESTORE = "comment_restore";
    public static final String COMMENT_VOTE = "comment_vote";
    public static final String COMMENT_UNVOTE = "comment_unvote";
    public static final String EXCHANGE = "exchange";
    public static final String EXCHANGE_REFUND = "exchange_refund";
    public static final String MARKET_BUY = "market_buy";
    public static final String MARKET_SELL = "market_sell";
    public static final String ADMIN_EDIT = "admin_edit";

    /** 类型 → 中文名（后台筛选下拉框和列表显示用），按这个顺序展示 */
    public static final Map<String, String> TYPE_NAMES;

    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(CHECKIN, "签到");
        m.put(CHECKIN_MAKEUP, "补签");
        m.put(CHECKIN_CARD_BUY, "购买补签卡");
        m.put(TOPIC_CREATE, "发帖");
        m.put(TOPIC_DELETE, "帖子被删除");
        m.put(TOPIC_RESTORE, "帖子被恢复");
        m.put(TOPIC_VOTE, "点赞帖子");
        m.put(TOPIC_UNVOTE, "取消点赞帖子");
        m.put(COMMENT_CREATE, "评论");
        m.put(COMMENT_DELETE, "评论被删除");
        m.put(COMMENT_RESTORE, "评论被恢复");
        m.put(COMMENT_VOTE, "点赞评论");
        m.put(COMMENT_UNVOTE, "取消点赞评论");
        m.put(EXCHANGE, "积分兑换");
        m.put(EXCHANGE_REFUND, "兑换取消退款");
        m.put(MARKET_BUY, "集市购买");
        m.put(MARKET_SELL, "集市卖出");
        m.put(ADMIN_EDIT, "后台修改");
        TYPE_NAMES = Collections.unmodifiableMap(m);
    }

    @TableId(type = IdType.AUTO)
    private Integer id;
    private Integer userId;
    // 变动的积分：正数增加、负数减少
    private Integer score;
    // 变动后的余额
    private Integer balance;
    private String type;
    private String detail;
    private Integer refId;
    private Date inTime;

    public Integer getId() { return id; }
    public void setId(Integer id) { this.id = id; }
    public Integer getUserId() { return userId; }
    public void setUserId(Integer userId) { this.userId = userId; }
    public Integer getScore() { return score; }
    public void setScore(Integer score) { this.score = score; }
    public Integer getBalance() { return balance; }
    public void setBalance(Integer balance) { this.balance = balance; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getDetail() { return detail; }
    public void setDetail(String detail) { this.detail = detail; }
    public Integer getRefId() { return refId; }
    public void setRefId(Integer refId) { this.refId = refId; }
    public Date getInTime() { return inTime; }
    public void setInTime(Date inTime) { this.inTime = inTime; }
}
