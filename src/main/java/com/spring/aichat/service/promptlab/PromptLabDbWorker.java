package com.spring.aichat.service.promptlab;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * [프롬프트 실험실 1c · 리뷰 중-1] 시험 호출·게이트의 DB 작업을 <b>요청 스레드 밖</b>에서 돌린다.
 *
 * <p>이 앱은 open-in-view가 기본값(켜짐)이라 요청 스레드에서 JPA를 한 번이라도 쓰면 그 커넥션을 요청이 끝날 때까지 쥔다
 * (트랜잭션을 커밋해도 놓지 않는다). 시험 호출·게이트 핑은 LLM 응답을 최대 수십 초~수 분 기다리므로, 그동안 Hikari 커넥션을 쥐면
 * 유저 턴이 풀을 기다릴 수 있다. 그래서 감사 기록·방 수집·dry-run은 이 워커 스레드(OSIV 바인딩 없음)의 트랜잭션에서 하고,
 * 트랜잭션이 끝나면 커넥션이 풀로 돌아간다. 요청 스레드는 결과(엔티티가 아닌 값)만 받아 LLM을 호출한다.
 * [미측정] Hikari 활성 연결 수로 실측하지 않았다.
 */
@Component
public class PromptLabDbWorker {

    private final Executor executor;
    private final ExecutorService owned;

    public PromptLabDbWorker() {
        this.owned = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "prompt-lab-db");
            t.setDaemon(true);
            return t;
        });
        this.executor = owned;
    }

    /** 테스트용 — 같은 스레드에서 바로 실행. */
    public static PromptLabDbWorker direct() {
        return new PromptLabDbWorker(Runnable::run);
    }

    private PromptLabDbWorker(Executor executor) {
        this.executor = executor;
        this.owned = null;
    }

    /** 워커 스레드에서 실행하고 결과를 기다린다. 런타임 예외는 그대로 다시 던진다. */
    public <T> T call(Supplier<T> work) {
        CompletableFuture<T> f = CompletableFuture.supplyAsync(work, executor);
        try {
            return f.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        } catch (ExecutionException e) {
            throw rethrow(e.getCause());
        }
    }

    public void run(Runnable work) {
        call(() -> {
            work.run();
            return null;
        });
    }

    private static RuntimeException rethrow(Throwable t) {
        if (t instanceof CompletionException && t.getCause() != null) t = t.getCause();
        if (t instanceof RuntimeException re) return re;
        if (t instanceof Error err) throw err;
        return new IllegalStateException(t);
    }

    @PreDestroy
    void shutdown() {
        if (owned != null) owned.shutdownNow();
    }
}
