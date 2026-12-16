-- 用户集市：付款后的内容支持多个文件（图片、视频可以混着放）。
-- 新列 reward_files 存 JSON 数组 [{"type":"video","url":"..."}]；老数据的单个文件仍在 reward_type / reward_url，
-- 读取时两者合并，所以不用迁移老数据，老版本程序读新库也不会出错（只是看不到新列里的文件）。

ALTER TABLE `market_item` ADD COLUMN `reward_files` text DEFAULT NULL COMMENT '付款后可见的文件列表（JSON）';
ALTER TABLE `market_order` ADD COLUMN `reward_files` text DEFAULT NULL COMMENT '成交时的文件列表快照（JSON）';
