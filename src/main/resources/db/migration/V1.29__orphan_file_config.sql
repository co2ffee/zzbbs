-- 存储桶废弃文件清理（pid 75 = 云存储分组）。只新增配置，不改表结构、不动已有数据。
-- 自动清理默认关闭，主要靠后台“文件管理 → 疑似废弃文件”人工删除。
INSERT INTO `system_config` (`key`, `value`, `description`, `pid`, `type`, `option`, `reboot`)
SELECT 'orphan_file_auto_clean', '0', '每天凌晨自动删除存储桶里的疑似废弃文件（没有被任何帖子、评论、头像、商品、订单等引用的文件）', 75, 'radio', null, 0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_config` x WHERE x.`key` = 'orphan_file_auto_clean');

INSERT INTO `system_config` (`key`, `value`, `description`, `pid`, `type`, `option`, `reboot`)
SELECT 'orphan_file_grace_days', '3', '上传超过多少天仍没被引用才算疑似废弃文件（最少 1 天）', 75, 'number', null, 0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_config` x WHERE x.`key` = 'orphan_file_grace_days');
