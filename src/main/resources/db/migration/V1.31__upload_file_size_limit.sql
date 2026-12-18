-- 附件上传：单个附件的大小上限（MB）。只新增配置，不改已有数据。
INSERT INTO `system_config` (`key`, `value`, `description`, `pid`, `type`, `option`, `reboot`)
SELECT 'upload_file_size_limit', '50', '上传附件文件大小，单位MB，默认50MB；设成 0 表示不允许上传附件', 25, 'number', null, 0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `system_config` x WHERE x.`key` = 'upload_file_size_limit');
