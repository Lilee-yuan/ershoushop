-- 阶段十二：定时任务多实例互斥（数据库租约锁）。
-- 单库 MySQL 即可保证同一任务同一时刻仅一个实例执行；不引入 Redis 锁/注册中心/消息队列等额外组件。
-- 持锁实例异常退出未释放时，租约（locked_until）到期后可被其他实例抢占。
CREATE TABLE scheduled_job_lock (
  job_name VARCHAR(96) NOT NULL COMMENT '任务名（主键，全局唯一）',
  owner VARCHAR(128) NOT NULL COMMENT '当前持锁实例标识（主机名-随机串，可用 job-lock.owner 指定）',
  locked_at DATETIME(3) NOT NULL COMMENT '最近一次加锁/续租时间',
  locked_until DATETIME(3) NOT NULL COMMENT '租约到期时间（到期后可被其他实例抢占）',
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (job_name),
  KEY idx_sjl_until (locked_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='定时任务互斥锁（租约）';
