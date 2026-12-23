package com.orange.service;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import java.util.concurrent.*;

/** 单实例共享 20 个执行名额，满载时拒绝提交，不排队保存凭据。 */
@Component
public class EfImportWorkers {
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(
            0, 20, 30, TimeUnit.SECONDS, new SynchronousQueue<>());

    public void execute(Runnable job) {
        pool.execute(job);
    }

    @PreDestroy
    public void stop() {
        pool.shutdownNow();
    }
}
