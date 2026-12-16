package co.yiiu.pybbs.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 开启定时任务（目前只有废弃文件自动清理，后台开关默认关闭）。
 * <p>
 * 必须自己提供名为 taskScheduler 的调度器：项目开了 WebSocket，不提供的话 @EnableScheduling 会去找 WebSocket 的
 * defaultSockJsTaskScheduler（没启用 SockJS 时是 NullBean），导致启动失败。
 */
@Configuration
@EnableScheduling
public class ScheduleConfig {

    @Bean(name = "taskScheduler")
    public TaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("scheduled-");
        return scheduler;
    }
}
