package co.yiiu.pybbs.service.impl;

import co.yiiu.pybbs.model.ScoreLog;

import co.yiiu.pybbs.config.service.EmailService;
import co.yiiu.pybbs.config.service.TelegramBotService;
import co.yiiu.pybbs.config.websocket.MyWebSocket;
import co.yiiu.pybbs.mapper.CommentMapper;
import co.yiiu.pybbs.util.TodayRange;
import co.yiiu.pybbs.model.Comment;
import co.yiiu.pybbs.model.Topic;
import co.yiiu.pybbs.model.User;
import co.yiiu.pybbs.model.vo.CommentsByTopic;
import co.yiiu.pybbs.service.*;
import co.yiiu.pybbs.util.Message;
import co.yiiu.pybbs.util.MyPage;
import co.yiiu.pybbs.util.SensitiveWordUtil;
import co.yiiu.pybbs.util.StringUtil;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import javax.annotation.Resource;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Created by tomoya.
 * Copyright (c) 2018, All Rights Reserved.
 * https://atjiu.github.io
 */
@Service
@Transactional
public class CommentService implements ICommentService {

    private final Logger log = LoggerFactory.getLogger(CommentService.class);

    @Resource
    private ScoreService scoreService;
    @Resource
    private CommentMapper commentMapper;
    @Resource
    @Lazy
    private ITopicService topicService;
    @Resource
    private ISystemConfigService systemConfigService;
    @Resource
    @Lazy
    private IUserService userService;
    @Resource
    private INotificationService notificationService;
    @Resource
    private EmailService emailService;
    @Resource
    private TelegramBotService telegramBotService;

    // 根据话题id查询评论
    @Override
    public List<CommentsByTopic> selectByTopicId(Integer topicId) {
        List<CommentsByTopic> commentsByTopics = commentMapper.selectByTopicId(topicId);
        // 对评论内容进行过滤，然后再写入redis
        for (CommentsByTopic commentsByTopic : commentsByTopics) {
            commentsByTopic.setContent(SensitiveWordUtil.replaceSensitiveWord(commentsByTopic.getContent(), "*",
                    SensitiveWordUtil.MinMatchType));
        }
        return commentsByTopics;
    }

    // 删除话题时删除相关的评论
    @Override
    public void deleteByTopicId(Integer topicId) {
        QueryWrapper<Comment> wrapper = new QueryWrapper<>();
        wrapper.lambda().eq(Comment::getTopicId, topicId);
        commentMapper.delete(wrapper);
    }

    // 根据用户id删除评论记录
    @Override
    public void deleteByUserId(Integer userId) {
        QueryWrapper<Comment> wrapper = new QueryWrapper<>();
        wrapper.lambda().eq(Comment::getUserId, userId);
        commentMapper.delete(wrapper);
    }

    // 保存评论
    @Override
    public Comment insert(Comment comment, Topic topic, User user) {
        if (systemConfigService.selectAllConfig().get("comment_need_examine").equals("1")) {
            comment.setStatus(false);// 审核中
        } else {
            comment.setStatus(true);// 无需审核
        }
        commentMapper.insert(comment);

        // 话题的评论数+1
        topic.setCommentCount(topic.getCommentCount() + 1);
        topicService.update(topic, null);

        // 增加用户积分
        scoreService.change(user, Integer.parseInt(systemConfigService.selectAllConfig().get("create_comment_score")),
                ScoreLog.COMMENT_CREATE, topic.getTitle(), comment.getId());

        // 通知
        // 给评论的作者发通知
        if (comment.getCommentId() != null) {
            Comment targetComment = this.selectById(comment.getCommentId());
            if (!user.getId().equals(targetComment.getUserId())) {
                notificationService.insert(user.getId(), targetComment.getUserId(), topic.getId(), "REPLY", comment
                        .getContent());

                String emailTitle = "你在话题 %s 下的评论被 %s 回复了，快去看看吧！";
                // 如果开启了websocket，就发网页通知
                if (systemConfigService.selectAllConfig().get("websocket").equals("1")) {
                    MyWebSocket.emit(targetComment.getUserId(), new Message("notifications", String.format(emailTitle, topic
                            .getTitle(), user.getUsername())));
                    MyWebSocket.emit(targetComment.getUserId(), new Message("notification_notread", 1));
                }
                // 发送邮件通知
                User targetUser = userService.selectById(targetComment.getUserId());
                if (!StringUtils.isEmpty(targetUser.getEmail()) && targetUser.getEmailNotification()) {
                    String emailContent = "回复内容: %s <br><a href='%s/topic/%s' target='_blank'>传送门</a>";
                    new Thread(() -> emailService.sendEmail(targetUser.getEmail(), String.format(emailTitle, topic.getTitle(),
                            user.getUsername()), String.format(emailContent, comment.getContent(), systemConfigService
                            .selectAllConfig().get("base_url"), topic.getId()))).start();
                }
            }
        }
        // 给话题作者发通知
        if (!user.getId().equals(topic.getUserId())) {
            notificationService.insert(user.getId(), topic.getUserId(), topic.getId(), "COMMENT", comment.getContent());
            // 发送邮件通知
            String emailTitle = "%s 评论你的话题 %s 快去看看吧！";
            // 如果开启了websocket，就发网页通知
            if (systemConfigService.selectAllConfig().get("websocket").equals("1")) {
                MyWebSocket.emit(topic.getUserId(), new Message("notifications", String.format(emailTitle, user.getUsername()
                        , topic.getTitle())));
                MyWebSocket.emit(topic.getUserId(), new Message("notification_notread", 1));
            }
            User targetUser = userService.selectById(topic.getUserId());
            if (!StringUtils.isEmpty(targetUser.getEmail()) && targetUser.getEmailNotification()) {
                String emailContent = "评论内容: %s <br><a href='%s/topic/%s' target='_blank'>传送门</a>";
                new Thread(() -> emailService.sendEmail(targetUser.getEmail(), String.format(emailTitle, user.getUsername(),
                        topic.getTitle()), String.format(emailContent, comment.getContent(), systemConfigService.selectAllConfig
                        ().get("base_url"), topic.getId()))).start();
            }
        }

        // 日志 TODO

        // 发送TG通知
        new Thread(() -> {
            String formatMessage;
            String domain = systemConfigService.selectAllConfig().get("base_url");
            if (systemConfigService.selectAllConfig().get("content_style").equals("MD")) {
                formatMessage = String.format("%s 评论了话题 [%s](%s) 内容： %s", user.getUsername(), topic.getTitle(), domain + "/topic/" + topic.getId(), StringUtil.removeSpecialChar(comment.getContent()));
            } else {
                formatMessage = String.format("%s 评论了话题 <a href=\"%s\">%s</a> 内容： %s", user.getUsername(), domain + "/topic/" + topic.getId(), topic.getTitle(), StringUtil.removeSpecialChar(comment.getContent()));
            }
            Integer message_id = telegramBotService.init().sendMessage(formatMessage, true, null);
            if (message_id != null) {
                Comment newComment = new Comment();
                newComment.setId(comment.getId());
                newComment.setTgMessageId(message_id);
                commentMapper.updateById(newComment);
            }

        }).start();

        return comment;
    }

    @Override
    public Comment selectById(Integer id) {
        return commentMapper.selectById(id);
    }

    @Override
    public Comment selectByIdForAdmin(Integer id) {
        return commentMapper.selectByIdForAdmin(id);
    }

    @Override
    public Comment selectByTgMessageId(Integer messageId) {
        QueryWrapper<Comment> wrapper = new QueryWrapper<>();
        wrapper.lambda().eq(Comment::getTgMessageId, messageId);
        List<Comment> comments = commentMapper.selectList(wrapper);
        return comments.size() > 0 ? comments.get(0) : null;
    }

    // 更新评论
    @Override
    public void update(Comment comment) {
        commentMapper.updateById(comment);
    }

    // 对评论点赞
    @Override
    public int vote(Comment comment, User user) {
        String upIds = comment.getUpIds();
        // 将点赞用户id的字符串转成集合
        Set<String> strings = StringUtils.commaDelimitedListToSet(upIds);
        // 把新的点赞用户id添加进集合，这里用set，正好可以去重，如果集合里已经有用户的id了，那么这次动作被视为取消点赞
        int upScore = Integer.parseInt(systemConfigService.selectAllConfig().get("up_comment_score"));
        boolean cancel = strings.contains(String.valueOf(user.getId()));
        if (cancel) { // 取消点赞行为
            strings.remove(String.valueOf(user.getId()));
        } else { // 点赞行为
            strings.add(String.valueOf(user.getId()));
        }
        // 再把这些id按逗号隔开组成字符串
        comment.setUpIds(StringUtils.collectionToCommaDelimitedString(strings));
        // 更新评论
        this.update(comment);
        // 增加用户积分
        scoreService.change(user, cancel ? -upScore : upScore, cancel ? ScoreLog.COMMENT_UNVOTE : ScoreLog.COMMENT_VOTE,
                excerpt(comment.getContent()), comment.getId());
        return strings.size();
    }

    // 删除评论
    @Override
    public void delete(Comment comment) {
        if (comment != null) {
            // 话题评论数-1。话题可能已被（软）删除或物理删除，selectById 带逻辑删除过滤会返回 null，
            // 所以用 selectByIdForAdmin 查；话题已删除时不改它的评论数（也不能再更新已删除的话题），只删评论、扣积分
            Topic topic = topicService.selectByIdForAdmin(comment.getTopicId());
            if (topic != null && (topic.getDeleted() == null || topic.getDeleted() != 1)) {
                topic.setCommentCount(topic.getCommentCount() - 1);
                topicService.update(topic, null);
            }
            // 减去用户积分（用户可能已被删除）
            User user = userService.selectById(comment.getUserId());
            if (user != null) {
                scoreService.change(user.getId(), -Integer.parseInt(systemConfigService.selectAllConfig().get
                        ("delete_comment_score").toString()), ScoreLog.COMMENT_DELETE, excerpt(comment.getContent()), comment.getId());
            }
            // 删除评论
            commentMapper.deleteById(comment.getId());
        }
    }

    // 恢复已删除评论
    @Override
    public void restore(Comment comment) {
        // 话题评论数+1
        Topic topic = topicService.selectByIdForAdmin(comment.getTopicId());
        if (topic.getDeleted() != null && topic.getDeleted() == 1) {
            throw new RuntimeException("该评论所属话题已被删除，请先恢复话题");
        }
        topic.setCommentCount(topic.getCommentCount() + 1);
        topicService.update(topic, null);
        // 加回用户积分
        scoreService.change(comment.getUserId(), Integer.parseInt(systemConfigService.selectAllConfig().get
                ("delete_comment_score").toString()), ScoreLog.COMMENT_RESTORE, excerpt(comment.getContent()), comment.getId());
        // 恢复（使用自定义SQL绕过@TableLogic的deleted=0过滤）
        commentMapper.restoreById(comment.getId());
    }

    // 查询用户的评论
    @Override
    public MyPage<Map<String, Object>> selectByUserId(Integer userId, Integer pageNo, Integer pageSize) {
        MyPage<Map<String, Object>> iPage = new MyPage<>(pageNo, pageSize == null ? Integer.parseInt(systemConfigService
                .selectAllConfig().get("page_size").toString()) : pageSize);
        MyPage<Map<String, Object>> page = commentMapper.selectByUserId(iPage, userId);
        for (Map<String, Object> map : page.getRecords()) {
            Object content = map.get("content");
            map.put("content", StringUtils.isEmpty(content) ? null : SensitiveWordUtil.replaceSensitiveWord(content
                    .toString(), "*", SensitiveWordUtil.MinMatchType));
        }
        return page;
    }

    // ---------------------------- admin ----------------------------

    @Override
    public MyPage<Map<String, Object>> selectAllForAdmin(Integer pageNo, String startDate, String endDate, String username) {
        MyPage<Map<String, Object>> iPage = new MyPage<>(pageNo, Integer.parseInt((String) systemConfigService.selectAllConfig().get("page_size")));
        return commentMapper.selectAllForAdmin(iPage, startDate, endDate, username);
    }

    // 查询今天新增的话题数
    @Override
    public int countToday() {
        return commentMapper.countToday(TodayRange.start(), TodayRange.end());
    }

    /** 积分明细里显示的评论摘要 */
    private static String excerpt(String content) {
        if (content == null) return null;
        String text = content.replaceAll("\\s+", " ").trim();
        return text.length() > 60 ? text.substring(0, 60) + "…" : text;
    }
}
