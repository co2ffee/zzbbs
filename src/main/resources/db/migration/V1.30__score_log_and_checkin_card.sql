-- 积分明细：每一次积分变动记一条（只记录今后的变动，历史变动无从补记）。只新增表和配置，不改已有数据。
CREATE TABLE `score_log` (
  `id` int(11) NOT NULL AUTO_INCREMENT,
  `user_id` int(11) NOT NULL,
  `score` int(11) NOT NULL COMMENT '变动的积分，正数是增加、负数是减少',
  `balance` int(11) DEFAULT NULL COMMENT '变动后的积分余额',
  `type` varchar(32) NOT NULL COMMENT '变动类型，见 ScoreLog 里的常量',
  `detail` varchar(255) DEFAULT NULL COMMENT '说明，例如帖子标题、商品名、补签的日期',
  `ref_id` int(11) DEFAULT NULL COMMENT '相关记录的 id（帖子、评论、订单等）',
  `in_time` datetime NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_score_log_user` (`user_id`, `id`),
  KEY `idx_score_log_time` (`in_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 补签卡：每个用户持有的张数（单独一张表，避免和 user 表的整行更新互相覆盖）
CREATE TABLE `checkin_card` (
  `user_id` int(11) NOT NULL,
  `cards` int(11) NOT NULL DEFAULT 0,
  PRIMARY KEY (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;

-- 积分配置（pid 26）：补签卡价格、可以补签最近多少天
INSERT INTO `system_config` (`key`, `value`, `description`, `pid`, `type`, `option`, `reboot`)
SELECT 'checkin_card_price', '50', '补签卡价格（积分）；设成 0 表示不能用积分购买', 26, 'number', null, 0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_config` x WHERE x.`key` = 'checkin_card_price');
INSERT INTO `system_config` (`key`, `value`, `description`, `pid`, `type`, `option`, `reboot`)
SELECT 'checkin_card_days', '7', '补签卡可以补签最近多少天内漏掉的签到（不含今天）', 26, 'number', null, 0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_config` x WHERE x.`key` = 'checkin_card_days');

-- 后台权限：积分明细、给用户发补签卡，授予超级管理员
INSERT INTO `permission` (`name`, `value`, `pid`)
SELECT '积分明细', 'score_log', 0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `permission` x WHERE x.`value` = 'score_log');
INSERT INTO `permission` (`name`, `value`, `pid`)
SELECT '积分明细列表', 'score_log:list', p.`id` FROM `permission` p
WHERE p.`value` = 'score_log' AND NOT EXISTS (SELECT 1 FROM `permission` x WHERE x.`value` = 'score_log:list');
INSERT INTO `permission` (`name`, `value`, `pid`)
SELECT '发放补签卡', 'checkin_card:grant', p.`id` FROM `permission` p
WHERE p.`value` = 'score_log' AND NOT EXISTS (SELECT 1 FROM `permission` x WHERE x.`value` = 'checkin_card:grant');
INSERT INTO `role_permission` (`role_id`, `permission_id`)
SELECT 1, p.`id` FROM `permission` p
WHERE p.`value` IN ('score_log', 'score_log:list', 'checkin_card:grant')
  AND NOT EXISTS (SELECT 1 FROM `role_permission` rp WHERE rp.`role_id` = 1 AND rp.`permission_id` = p.`id`);
