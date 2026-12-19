-- 阶段十六：小程序运营位配置化（首页 Banner / 公告 / 热搜词）
-- 运营人员可在管理端「运营配置」中维护，小程序首页与搜索页读取后台配置；以下为初始默认内容（与原写死文案一致）。

CREATE TABLE ops_banner (
  id BIGINT NOT NULL AUTO_INCREMENT,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  tag VARCHAR(40) NOT NULL COMMENT '角标小字',
  title VARCHAR(80) NOT NULL COMMENT '主标题',
  subtitle VARCHAR(160) NOT NULL DEFAULT '' COMMENT '副标题',
  cta VARCHAR(40) NOT NULL COMMENT '按钮/行动文案',
  tone VARCHAR(16) NOT NULL DEFAULT 'b-green' COMMENT '配色 b-green/b-clay/b-ink',
  link_url VARCHAR(200) NOT NULL DEFAULT '' COMMENT '跳转路径（站内 /pages/...），留空不跳转',
  is_tab TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否 tabBar 页面（1 用 switchTab）',
  sort INT NOT NULL DEFAULT 0 COMMENT '排序，越小越靠前',
  enabled TINYINT(1) NOT NULL DEFAULT 1 COMMENT '是否启用',
  PRIMARY KEY (id),
  KEY idx_ops_banner_enabled (enabled, sort, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='小程序首页 Banner 运营配置';

CREATE TABLE ops_notice (
  id BIGINT NOT NULL AUTO_INCREMENT,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  content VARCHAR(200) NOT NULL COMMENT '公告内容',
  sort INT NOT NULL DEFAULT 0 COMMENT '排序，越小越靠前',
  enabled TINYINT(1) NOT NULL DEFAULT 1 COMMENT '是否启用',
  PRIMARY KEY (id),
  KEY idx_ops_notice_enabled (enabled, sort, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='小程序首页公告配置';

CREATE TABLE ops_hot_keyword (
  id BIGINT NOT NULL AUTO_INCREMENT,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  keyword VARCHAR(40) NOT NULL COMMENT '热搜词',
  sort INT NOT NULL DEFAULT 0 COMMENT '排序，越小越靠前',
  enabled TINYINT(1) NOT NULL DEFAULT 1 COMMENT '是否启用',
  PRIMARY KEY (id),
  UNIQUE KEY uk_ops_hot_keyword (keyword),
  KEY idx_ops_hot_keyword_enabled (enabled, sort, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_cs COMMENT='小程序热门搜索词配置';

INSERT INTO ops_banner(tag,title,subtitle,cta,tone,link_url,is_tab,sort,enabled) VALUES
  ('拾光集 · 旧物新生', '好书好衣，第二人生', '每件旧物都经过品相核验', '去逛逛', 'b-green', '/pages/category', 1, 10, 1),
  ('有偿回收', '旧书旧衣 上门回收', '质检后估价 · 确认即结算', '立即估价', 'b-clay', '/pages/recycle/create', 0, 20, 1),
  ('如实披露', '品相分级 瑕疵透明', '所见即所得，放心下单', '浏览分类', 'b-ink', '/pages/category', 1, 30, 1);

INSERT INTO ops_notice(content,sort,enabled) VALUES
  ('旧书旧衣有偿回收，质检后估价结算；下单后请在 30 分钟内完成支付。', 10, 1);

INSERT INTO ops_hot_keyword(keyword,sort,enabled) VALUES
  ('旧书', 10, 1), ('外套', 20, 1), ('衬衫', 30, 1), ('优衣库', 40, 1), ('山谷', 50, 1), ('棉质', 60, 1);
