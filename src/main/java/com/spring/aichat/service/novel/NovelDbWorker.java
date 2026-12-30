package com.spring.aichat.service.novel;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * [docs/76] 이야기의 DB 작업을 <b>요청 스레드 밖의 새 트랜잭션</b>에서 돌린다({@code SimDbWorker}와 같은 이유 —
 * open-in-view가 켜져 있어 요청 스레드에서 JPA를 쓰면 LLM을 기다리는 동안 커넥션을 쥔다).
 * 영속성 컨텍스트가 늘 새것이라 잠금 조회가 낡은 객체를 돌려주는 함정도 함께 피한다.
 */
@Component
public class NovelDbWorker {

    private final TransactionTemplate tx;
    private final ExecutorService executor = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "novel-db");
        t.setDaemon(true);
        return t;
    });

    public NovelDbWorker(TransactionTemplate tx) {
        this.tx = tx;
    }

    public <T> T call(Supplier<T> work) {
        try {
            return executor.submit(() -> tx.execute(s -> work.get())).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException re) throw re;
            if (e.getCause() instanceof Error err) throw err;
            throw new IllegalStateException(e.getCause());
        }
    }

    public void run(Runnable work) {
        call(() -> {
            work.run();
            return null;
        });
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
