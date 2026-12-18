package co.yiiu.pybbs.service.impl;

import co.yiiu.pybbs.model.ScoreLog;

import co.yiiu.pybbs.mapper.TopicMapper;
import co.yiiu.pybbs.util.TodayRange;
import co.yiiu.pybbs.model.Tag;
import co.yiiu.pybbs.model.Topic;
import co.yiiu.pybbs.model.User;
import co.yiiu.pybbs.service.*;
import co.yiiu.pybbs.util.FileUtil;
import co.yiiu.pybbs.util.MyPage;
import co.yiiu.pybbs.util.SensitiveWordUtil;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.jsoup.Jsoup;
import org.jsoup.safety.Whitelist;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import javax.annotation.Resource;
import java.util.Date;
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
public class TopicService implements ITopicService {

    @Resource
    private ScoreService scoreService;
    @Resource
    private TopicMapper topicMapper;
    @Resource
    private ISystemConfigService systemConfigService;
    @Resource
    private ITopicTagService topicTagService;
    @Resource
    private ITagService tagService;
    @Resource
    @Lazy
    private ICollectService collectService;
    @Resource
    @Lazy
    private ICommentService commentService;
    @Resource
    @Lazy
    private IUserService userService;
    @Resource
    private INotificationService notificationService;
    @Resource
    private IndexedService indexedService;
    @Resource
    private FileUtil fileUtil;

    @Override
    public MyPage<Map<String, Object>> search(Integer pageNo, Integer pageSize, String keyword) {
        if (pageSize == null)
            pageSize = Integer.parseInt(systemConfigService.selectAllConfig().get("page_size").toString());
        MyPage<Map<String, Object>> page = new MyPage<>(pageNo, pageSize);
        return topicMapper.search(page, keyword);
    }

    @Override
    public MyPage<Map<String, Object>> selectAll(Integer pageNo, String tab) {
        MyPage<Map<String, Object>> page = new MyPage<>(pageNo, Integer.parseInt(systemConfigService.selectAllConfig()
                .get("page_size").toString()));
        page = topicMapper.selectAll(page, tab);
        // 查询话题的标签
        tagService.selectTagsByTopicId(page);
        return page;
    }

    // 查询话题作者其它的话题
    @Override
    public List<Topic> selectAuthorOtherTopic(Integer userId, Integer topicId, Integer limit) {
        QueryWrapper<Topic> wrapper = new QueryWrapper<>();
        wrapper.eq("user_id", userId).orderByDesc("in_time");
        if (topicId != null) {
            wrapper.lambda().ne(Topic::getId, topicId);
        }
        if (limit != null) wrapper.last("limit " + limit);
        return topicMapper.selectList(wrapper);
    }

    // 查询用户的话题
    @Override
    public MyPage<Map<String, Object>> selectByUserId(Integer userId, Integer pageNo, Integer pageSize) {
        MyPage<Map<String, Object>> iPage = new MyPage<>(pageNo, pageSize == null ? Integer.parseInt(systemConfigService
                .selectAllConfig().get("page_size").toString()) : pageSize);
        MyPage<Map<String, Object>> page = topicMapper.selectByUserId(iPage, userId);
        for (Map<String, Object> map : page.getRecords()) {
            Object content = map.get("content");
            map.put("content", StringUtils.isEmpty(content) ? null : SensitiveWordUtil.replaceSensitiveWord(content
                    .toString(), "*", SensitiveWordUtil.MinMatchType));
        }
        return page;
    }

    // 保存话题
    @Override
    public Topic insert(String title, String content, String tags, User user) {
        Topic topic = new Topic();
        topic.setTitle(Jsoup.clean(title, Whitelist.simpleText()));
        topic.setStyle(systemConfigService.selectAllConfig().get("content_style"));
        topic.setContent(content);
        topic.setInTime(new Date());
        topic.setUserId(user.getId());
        topic.setTop(false);
        topic.setGood(false);
        // 新话题的浏览数从 0 开始，作者发帖后跳转到详情页的那一次打开才算第 1 次
        topic.setView(0);
        topic.setCollectCount(0);
        topic.setCommentCount(0);
        topicMapper.insert(topic);
        // 增加用户积分
        scoreService.change(user, Integer.parseInt(systemConfigService.selectAllConfig().get("create_topic_score").toString()),
                ScoreLog.TOPIC_CREATE, topic.getTitle(), topic.getId());
        if (!StringUtils.isEmpty(tags)) {
            // 保存标签
            List<Tag> tagList = tagService.insertTag(Jsoup.clean(tags, Whitelist.none()));
            // 处理标签与话题的关联
            topicTagService.insertTopicTag(topic.getId(), tagList);
        }
        // 索引话题
        indexedService.indexTopic(String.valueOf(topic.getId()), topic.getTitle(), topic.getContent());
        return topic;
    }

    // 根据id查询话题
    @Override
    public Topic selectById(Integer id) {
        return topicMapper.selectById(id);
    }

    @Override
    public Topic selectByIdForAdmin(Integer id) {
        return topicMapper.selectByIdForAdmin(id);
    }

    // 根据title查询话题，防止重复话题
    @Override
    public Topic selectByTitle(String title) {
        QueryWrapper<Topic> wrapper = new QueryWrapper<>();
        wrapper.lambda().eq(Topic::getTitle, title);
        return topicMapper.selectOne(wrapper);
    }

    // 处理话题的访问量
    @Override
    public Topic updateViewCount(Topic topic, String ip) {
        topic.setView(topic.getView() + 1);
        this.update(topic, null);
        return topic;
    }

    // 更新话题
    @Override
    public void update(Topic topic, String tags) {
        topicMapper.updateById(topic);
        // 处理标签
        if (!StringUtils.isEmpty(tags)) {
            // 旧标签每个topicCount都-1
            tagService.reduceTopicCount(topic.getId());
            if (!StringUtils.isEmpty(tags)) {
                // 保存标签
                List<Tag> tagList = tagService.insertTag(Jsoup.clean(tags, Whitelist.none()));
                // 处理标签与话题的关联
                topicTagService.insertTopicTag(topic.getId(), tagList);
            }
        }
        // 索引话题
        indexedService.indexTopic(String.valueOf(topic.getId()), topic.getTitle(), topic.getContent());
    }

    // 删除话题（逻辑删除）
    @Override
    public void delete(Topic topic) {
        // 减去用户积分
        scoreService.change(topic.getUserId(), -Integer.parseInt(systemConfigService.selectAllConfig().get("delete_topic_score")
                .toString()), ScoreLog.TOPIC_DELETE, topic.getTitle(), topic.getId());
        // 删除索引
        indexedService.deleteTopicIndex(String.valueOf(topic.getId()));
        // 逻辑删除话题（@TableLogic 自动改写为 UPDATE SET deleted=1）
        topicMapper.deleteById(topic.getId());
    }

    // 恢复已删除话题
    @Override
    public void restore(Topic topic) {
        // 加回用户积分
        scoreService.change(topic.getUserId(), Integer.parseInt(systemConfigService.selectAllConfig().get("delete_topic_score")
                .toString()), ScoreLog.TOPIC_RESTORE, topic.getTitle(), topic.getId());
        // 重新索引
        indexedService.indexTopic(String.valueOf(topic.getId()), topic.getTitle(), topic.getContent());
        // 恢复（使用自定义SQL绕过@TableLogic的deleted=0过滤）
        topicMapper.restoreById(topic.getId());
    }

    // 彻底删除话题（物理删除，同时清理话题内容引用的云端文件）
    @Override
    public void physicalDelete(Topic topic) {
        // 清理话题内容里引用的dljblob文件
        List<String> keys = fileUtil.extractBackblazeKeysFromContent(topic.getContent());
        fileUtil.deleteBackblazeObjects(keys);
        // 删除索引
        indexedService.deleteTopicIndex(String.valueOf(topic.getId()));
        // 物理删除数据库记录
        topicMapper.deletePhysicallyById(topic.getId());
    }

    // 根据用户id删除帖子（逻辑删除）
    @Override
    public void deleteByUserId(Integer userId) {
        QueryWrapper<Topic> wrapper = new QueryWrapper<>();
        wrapper.lambda().eq(Topic::getUserId, userId);
        List<Topic> topics = topicMapper.selectList(wrapper);
        topics.forEach(topic -> {
            // 删除索引
            indexedService.deleteTopicIndex(String.valueOf(topic.getId()));
        });
        // 逻辑删除（@TableLogic 自动改写为 UPDATE SET deleted=1）
        topicMapper.delete(wrapper);
    }

    // ---------------------------- admin ----------------------------

    @Override
    public MyPage<Map<String, Object>> selectAllForAdmin(Integer pageNo, String startDate, String endDate, String
            username) {
        MyPage<Map<String, Object>> iPage = new MyPage<>(pageNo, Integer.parseInt((String) systemConfigService
                .selectAllConfig().get("page_size")));
        return topicMapper.selectAllForAdmin(iPage, startDate, endDate, username);
    }

    // 查询今天新增的话题数
    @Override
    public int countToday() {
        return topicMapper.countToday(TodayRange.start(), TodayRange.end());
    }

    // ---------------------------- api ----------------------------

    @Override
    public int vote(Topic topic, User user) {
        String upIds = topic.getUpIds();
        // 将点赞用户id的字符串转成集合
        Set<String> strings = StringUtils.commaDelimitedListToSet(upIds);
        // 把新的点赞用户id添加进集合，这里用set，正好可以去重，如果集合里已经有用户的id了，那么这次动作被视为取消点赞
        int upScore = Integer.parseInt(systemConfigService.selectAllConfig().get("up_topic_score").toString());
        boolean cancel = strings.contains(String.valueOf(user.getId()));
        if (cancel) { // 取消点赞行为
            strings.remove(String.valueOf(user.getId()));
        } else { // 点赞行为
            strings.add(String.valueOf(user.getId()));
        }
        // 再把这些id按逗号隔开组成字符串
        topic.setUpIds(StringUtils.collectionToCommaDelimitedString(strings));
        // 更新评论
        this.update(topic, null);
        // 增加用户积分
        scoreService.change(user, cancel ? -upScore : upScore, cancel ? ScoreLog.TOPIC_UNVOTE : ScoreLog.TOPIC_VOTE,
                topic.getTitle(), topic.getId());
        return strings.size();
    }

}
